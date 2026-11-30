package com.chatnotebook.app.data.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** 跨同步轮次复用的云端清单缓存：内容未变时服务端返回 304，避免重复下载整份清单。 */
internal class ManifestCache {
    private var etag: String? = null
    private var manifest: SyncManifest? = null

    @Synchronized
    fun load(): Pair<String, SyncManifest>? {
        val tag = etag ?: return null
        val value = manifest ?: return null
        return tag to value
    }

    @Synchronized
    fun store(etag: String?, manifest: SyncManifest) {
        this.etag = etag
        this.manifest = manifest
    }
}

/** 云端同步通道：manifest / note / commit，附件只同步元数据，不传输二进制。 */
internal class HttpSyncPeer(
    private val client: OkHttpClient,
    baseUrl: String,
    private val token: suspend () -> String,
    private val cache: ManifestCache? = null,
) : SyncPeer {
    private val base: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()

    override suspend fun manifest(): SyncManifest {
        val cached = cache?.load()
        val builder = request("v1", "sync", "manifest").get()
        if (cached != null) builder.header("if-none-match", cached.first)
        val response = execute(builder.build())
        if (response.code == 304) {
            response.close()
            val manifest = cached?.second
                ?: throw SyncRemoteException(304, "not_modified", "云端清单未变化但本地缺少缓存")
            return manifest
        }
        val etag = response.header("etag")
        val manifest = response.use { it.requireSuccessful().decode<SyncManifest>() }
        if (manifest.protocol != LAN_SYNC_VERSION) {
            throw SyncRemoteException(426, "protocol_mismatch", "云端同步协议版本不一致")
        }
        cache?.store(etag, manifest)
        return manifest
    }

    override suspend fun fetchNotes(ids: List<String>): Map<String, SyncConversation?> {
        if (ids.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, SyncConversation?>()
        for (chunk in ids.chunked(FETCH_CHUNK)) {
            val fetched = try {
                val encoded = syncJson.encodeToString(FetchRequest.serializer(), FetchRequest(chunk))
                execute(request("v1", "sync", "notes", "fetch").post(encoded.toRequestBody(JSON)).build())
                    .use { it.requireSuccessful().decode<FetchResponse>() }
            } catch (error: SyncRemoteException) {
                // 旧服务端没有批量端点，或响应超过服务端配额时退回逐条读取。
                if (error.status == 404 || error.status == 405 || error.status == 413) {
                    for (id in chunk) result[id] = note(id)
                    continue
                }
                throw error
            }
            val byId = fetched.notes.associateBy { it.id }
            for (id in chunk) {
                val payload = byId[id]?.payload
                result[id] = payload?.let { syncJson.decodeFromString(SyncConversation.serializer(), it) }
            }
        }
        return result
    }

    override suspend fun commitAll(items: List<SyncCommitItem>): List<SyncCommitOutcome> {
        if (items.isEmpty()) return emptyList()
        val wires = items.map { it.toWire() }
        val outcomes = arrayOfNulls<SyncCommitOutcome>(items.size)
        var start = 0
        while (start < items.size) {
            var end = start
            var bytes = 0L
            while (end < items.size && end - start < MAX_BATCH_ITEMS) {
                val size = wires[end].payload?.toByteArray(Charsets.UTF_8)?.size?.toLong() ?: 0L
                if (end > start && bytes + size > MAX_BATCH_BYTES) break
                bytes += size
                end += 1
            }
            val chunk = wires.subList(start, end)
            val encoded = syncJson.encodeToString(BatchRequest.serializer(), BatchRequest(chunk))
            val responseBody = try {
                execute(request("v1", "sync", "notes", "batch").post(encoded.toRequestBody(JSON)).build())
                    .use { it.requireSuccessful().decode<BatchResponse>() }
            } catch (error: SyncRemoteException) {
                // 旧服务端没有批量端点或批量体过大时，退回逐条提交以保持兼容。
                if (error.status == 404 || error.status == 405 || error.status == 413) {
                    for (index in start until end) outcomes[index] = commitSingle(items[index])
                    start = end
                    continue
                }
                throw error
            }
            if (responseBody.results.size != chunk.size) {
                throw SyncPeerException("云端批量提交返回数量不一致")
            }
            for (index in chunk.indices) {
                outcomes[start + index] = responseBody.results[index].toOutcome()
            }
            start = end
        }
        @Suppress("UNCHECKED_CAST")
        return outcomes.asList() as List<SyncCommitOutcome>
    }

    private suspend fun commitSingle(item: SyncCommitItem): SyncCommitOutcome = try {
        SyncCommitOutcome.Applied(commit(item.base, item.entry, item.conversation))
    } catch (error: SyncConflictException) {
        SyncCommitOutcome.Conflict(error.entry)
    }

    private fun SyncCommitItem.toWire(): BatchItem {
        if (conversation == null) {
            requireNotNull(base?.digest) { "删除墓碑必须提供基线摘要" }
        }
        return BatchItem(
            id = entry.id,
            payload = conversation?.let { syncJson.encodeToString(SyncConversation.serializer(), it.canonical()) },
            digest = entry.digest,
            versions = entry.versions,
            author = entry.author,
            baseDigest = base?.digest,
            createOnly = base == null,
        )
    }

    private fun BatchResult.toOutcome(): SyncCommitOutcome = when (status) {
        "applied" -> SyncCommitOutcome.Applied(
            entry ?: throw SyncPeerException("云端批量提交缺少条目"),
        )
        "conflict" -> SyncCommitOutcome.Conflict(entry)
        else -> SyncCommitOutcome.Failed(
            code ?: "batch_item_failed",
            message ?: "云端拒绝该条目",
        )
    }

    override suspend fun note(id: String): SyncConversation? {
        val response = execute(request("v1", "sync", "notes", id).get().build())
        if (response.code == 404) {
            response.close()
            return null
        }
        return response.use { it.requireSuccessful().decode<SyncConversation>() }
    }

    override suspend fun commit(
        base: SyncManifestEntry?,
        entry: SyncManifestEntry,
        conversation: SyncConversation?,
    ): SyncManifestEntry {
        val versions = syncJson.encodeToString(VERSIONS, entry.versions)
        val builder = if (conversation == null) {
            request("v1", "sync", "notes", entry.id)
                .delete()
                .header("x-sync-versions", versions)
                .header("x-sync-author", entry.author)
                .header("if-match", requireNotNull(base?.digest) { "删除墓碑必须提供基线摘要" })
        } else {
            val body = syncJson.encodeToString(SyncConversation.serializer(), conversation.canonical())
            request("v1", "sync", "notes", entry.id)
                .put(body.toRequestBody(JSON))
                .header("x-sync-digest", checkNotNull(entry.digest) { "提交内容必须带摘要" })
                .header("x-sync-versions", versions)
                .header("x-sync-author", entry.author)
                .apply {
                    if (base == null) header("if-none-match", "*")
                    else header("if-match", base.digest ?: "null")
                }
        }
        return execute(builder.build()).use { it.requireSuccessful().decode<CommitResponse>().entry }
    }

    private fun request(vararg segments: String): Request.Builder {
        val url = segments.fold(base) { current, segment -> current.newBuilder().addPathSegment(segment).build() }
        return Request.Builder().url(url).header("accept", "application/json")
    }

    private suspend fun execute(request: Request): Response {
        val authorized = request.newBuilder().header("authorization", "Bearer ${token()}").build()
        val response = client.newCall(authorized).execute()
        if (response.code == 401) {
            response.close()
            throw SyncAuthException()
        }
        return response
    }

    private inline fun <reified T> Response.decode(): T = syncJson.decodeFromString(body?.string().orEmpty())

    private fun Response.requireSuccessful(): Response {
        if (isSuccessful) return this
        val status = code
        val text = body?.string().orEmpty()
        val json = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
        val errorCode = json?.get("code")?.jsonPrimitive?.content ?: "http_$status"
        val message = json?.get("message")?.jsonPrimitive?.content ?: "云端请求失败"
        close()
        throw when (status) {
            409 -> SyncConflictException(
                json?.get("entry")?.let { element ->
                    runCatching {
                        syncJson.decodeFromJsonElement(SyncManifestEntry.serializer(), element.jsonObject)
                    }.getOrNull()
                },
            )
            429 -> SyncRateLimitException(
                header("retry-after")?.toLongOrNull()?.times(1000)
                    ?: json?.get("retryAfterSeconds")?.jsonPrimitive?.longOrNull?.times(1000)
                    ?: 60_000,
            )
            else -> SyncRemoteException(status, errorCode, message)
        }
    }

    @Serializable
    private class CommitResponse(val entry: SyncManifestEntry)

    @Serializable
    private class FetchRequest(val ids: List<String>)

    @Serializable
    private class FetchResponse(val notes: List<FetchedNote>)

    @Serializable
    private class FetchedNote(
        val id: String,
        val entry: SyncManifestEntry? = null,
        val payload: String? = null,
    )

    @Serializable
    private class BatchRequest(val items: List<BatchItem>)

    @Serializable
    private class BatchItem(
        val id: String,
        val payload: String?,
        val digest: String?,
        val versions: Map<String, Long>,
        val author: String,
        val baseDigest: String?,
        val createOnly: Boolean,
    )

    @Serializable
    private class BatchResponse(val results: List<BatchResult>)

    @Serializable
    private class BatchResult(
        val id: String,
        val status: String,
        val entry: SyncManifestEntry? = null,
        val code: String? = null,
        val message: String? = null,
    )

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val VERSIONS = MapSerializer(String.serializer(), Long.serializer())

        /** 单次批量拉取的会话数。 */
        const val FETCH_CHUNK = 50

        /** 单次批量提交的最大条目数与未压缩字节数。 */
        const val MAX_BATCH_ITEMS = 20
        const val MAX_BATCH_BYTES = 512 * 1024L
    }
}