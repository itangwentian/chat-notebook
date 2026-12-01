package com.chatnotebook.app.data.sync

import com.chatnotebook.app.data.ATTACHMENT_DIRECTORY
import com.chatnotebook.app.data.AttachmentMetadata
import com.chatnotebook.app.data.AttachmentStore
import com.chatnotebook.app.data.attachmentRelativePath
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class SyncAttachments(private val store: AttachmentStore, private val cache: File) {
    /** 已确认过的附件指纹，命中时不再读取整个文件重算 SHA-256。 */
    private val identified = ConcurrentHashMap<String, Pair<AttachmentMetadata, AttachmentContent>>()

    fun open(path: String): InputStream = store.open(fileName(path))

    fun identify(path: String): AttachmentContent = identify(path, known = null)

    /**
     * 优先信任记录目录里的附件索引：文件大小一致时直接复用已知摘要；
     * 文件大小或修改时间与缓存一致时也不再重算，只有三者都无法确认时才读取内容。
     */
    fun identify(path: String, known: AttachmentContent?): AttachmentContent {
        val metadata = store.metadata(fileName(path))
        val cached = identified[path]
        if (metadata != null) {
            if (cached != null && cached.first == metadata) return cached.second
            // 没有缓存指纹时才信任索引；指纹变过说明文件被改写过，必须重新读取确认。
            if (cached == null && known != null && metadata.sizeBytes == known.sizeBytes) {
                identified[path] = metadata to known
                return known
            }
        }
        return open(path).use(::attachmentContent).also { content ->
            if (metadata != null) identified[path] = metadata to content
        }
    }

    fun delete(path: String) {
        identified.remove(path)
        store.delete(fileName(path))
    }

    /**
     * 云端通道使用：已有附件复用路径，缺失附件写入占位路径而不下载二进制，
     * 由界面显示“媒体未同步”。
     */
    fun placeholders(
        required: Collection<SyncAttachment>,
        available: Map<AttachmentContent, String>,
    ): PreparedSyncAttachments {
        val missing = mutableSetOf<AttachmentContent>()
        val paths = required.distinctBy { it.content }.associate { item ->
            val known = available[item.content]?.takeIf { verify(it, item.content) }
            if (known == null) missing += item.content
            item.content to (known ?: cloudMissingPath(item.content))
        }
        return PreparedSyncAttachments(paths, emptyList(), store, missing)
    }

    suspend fun prepare(
        required: Collection<SyncAttachment>,
        available: Map<AttachmentContent, String>,
        fetch: suspend (AttachmentContent) -> InputStream,
    ): PreparedSyncAttachments {
        val created = mutableListOf<String>()
        val paths = mutableMapOf<AttachmentContent, String>()
        try {
            for (item in required.distinctBy { it.content }) {
                currentCoroutineContext().ensureActive()
                val known = available[item.content]
                val correct = known != null && verify(known, item.content)
                paths[item.content] = if (correct) {
                    checkNotNull(known)
                } else {
                    receive(item, created, fetch)
                }
            }
            return PreparedSyncAttachments(paths.toMap(), created.toList(), store)
        } catch (error: Exception) {
            created.forEach { name -> runCatching { store.delete(name) } }
            throw error
        }
    }

    private suspend fun receive(
        item: SyncAttachment,
        created: MutableList<String>,
        fetch: suspend (AttachmentContent) -> InputStream,
    ): String {
        if (!cache.isDirectory && !cache.mkdirs()) throw IOException("无法创建附件缓存目录")
        val staged = File.createTempFile("attachment-", ".part", cache)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            fetch(item.content).use { input ->
                staged.outputStream().use { output ->
                    val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
                    var remaining = item.content.sizeBytes
                    while (remaining > 0) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(bytes, 0, minOf(remaining, bytes.size.toLong()).toInt())
                        if (count < 0) throw IOException("附件传输未完成")
                        if (count == 0) continue
                        remaining -= count
                        digest.update(bytes, 0, count)
                        output.write(bytes, 0, count)
                    }
                    if (input.read() != -1) throw IOException("附件长度不符")
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != item.content.sha256) {
                throw IOException("附件校验失败")
            }
            val filename = "sync-${UUID.randomUUID()}.${extension(item)}"
            val stored = store.writeFromFile(filename, staged)
            created += stored
            val path = attachmentRelativePath(stored)
            if (!verify(path, item.content)) throw IOException("附件写入校验失败")
            return path
        } finally {
            staged.delete()
        }
    }

    fun verify(path: String, content: AttachmentContent): Boolean {
        store.metadata(fileName(path))?.let { metadata ->
            identified[path]?.let { (cached, known) -> if (cached == metadata) return known == content }
        }
        return try { identify(path) == content } catch (_: IOException) { false }
    }

    private fun fileName(path: String): String {
        require(path.startsWith(ATTACHMENT_DIRECTORY))
        val name = path.removePrefix(ATTACHMENT_DIRECTORY)
        require(name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name)
        return name
    }

    private fun extension(item: SyncAttachment): String {
        if (item.kind == "file") {
            // 文件附件沿用原始文件名的扩展名，避免电子书等格式在对端被存成 .bin。
            return item.fileName.substringAfterLast('.', "")
                .takeIf { it.isNotBlank() && it.length <= 12 && it.all(Char::isLetterOrDigit) }
                ?.lowercase()
                ?: "bin"
        }
        return when (item.mimeType) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/heic" -> "heic"
            "image/jpeg" -> "jpg"
            "audio/mp4", "audio/m4a" -> "m4a"
            else -> if (item.kind == "audio") "m4a" else "jpg"
        }
    }
}

private val cloudMissingPattern =
    Regex("^${Regex.escape(ATTACHMENT_DIRECTORY)}cloud-missing-([0-9a-f]{64})$")

private fun cloudMissingPath(content: AttachmentContent): String =
    attachmentRelativePath("cloud-missing-${content.sha256}")

/**
 * 云端通道不下载附件，缺失附件在会话文件里写入占位路径。
 * 快照需要按占位路径还原原始摘要，否则摘要与云端记录不一致且每次同步都会失败。
 */
internal fun cloudMissingContent(path: String, sizeBytes: Long): AttachmentContent? =
    cloudMissingPattern.matchEntire(path)?.groupValues?.get(1)?.let { sha ->
        runCatching { AttachmentContent(sha, sizeBytes) }.getOrNull()
    }

internal class PreparedSyncAttachments(
    val paths: Map<AttachmentContent, String>,
    private val created: List<String>,
    private val store: AttachmentStore,
    val missing: Set<AttachmentContent> = emptySet(),
) {
    fun discard() {
        created.forEach { name -> runCatching { store.delete(name) } }
    }
}
