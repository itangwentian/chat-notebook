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

/** 云端同步通道：manifest / note / commit，附件只同步元数据，不传输二进制。 */
internal class HttpSyncPeer(
    private val client: OkHttpClient,
    baseUrl: String,
    private val token: suspend () -> String,
) : SyncPeer {
    private val base: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()

    override suspend fun manifest(): SyncManifest {
        val manifest = execute(request("v1", "sync", "manifest").get().build())
            .use { response -> response.requireSuccessful().decode<SyncManifest>() }
        if (manifest.protocol != LAN_SYNC_VERSION) {
            throw SyncRemoteException(426, "protocol_mismatch", "云端同步协议版本不一致")
        }
        return manifest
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

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val VERSIONS = MapSerializer(String.serializer(), Long.serializer())
    }
}