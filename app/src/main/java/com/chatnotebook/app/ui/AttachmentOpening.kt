package com.chatnotebook.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.chatnotebook.app.R
import com.chatnotebook.app.data.GENERIC_MIME
import com.chatnotebook.app.data.MessageAttachment
import com.chatnotebook.app.data.displayFileName
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 用系统“打开方式”打开附件。
 *
 * 附件在记录目录里按内容哈希命名，旧记录还可能因为分享方给出通用 MIME 而存成 `.bin`。
 * 这里先把内容复制成带原始文件名与扩展名的临时文件，再通过 FileProvider 授权，
 * 让第三方应用能按真实扩展名识别格式（例如 `.azw3` 电子书）。
 */
internal object AttachmentOpening {
    suspend fun prepare(
        context: Context,
        attachment: MessageAttachment,
        attachmentUri: (String) -> Uri?,
        contentUri: (File) -> Uri = {
            FileProvider.getUriForFile(context, "${context.packageName}.message-share", it)
        },
    ): Intent = withContext(Dispatchers.IO) {
        val source = attachmentUri(attachment.relativePath)
            ?: throw IOException(context.getString(R.string.open_file_failed))
        val name = openFileName(attachment, context.getString(R.string.share_attachment_default_name))
        val extension = name.substringAfterLast('.', "")
        val mime = openMimeType(attachment.mimeType, extension)
        val cache = File(context.cacheDir, "open-files")
        val expiry = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        cache.listFiles()?.filter { it.lastModified() < expiry }?.forEach { it.deleteRecursively() }
        if (!cache.exists() && !cache.mkdirs()) {
            throw IOException(context.getString(R.string.open_file_failed))
        }
        // 每次打开放进独立目录，既能保留原始文件名，又不会与历史临时文件重名。
        val request = File(cache, UUID.randomUUID().toString())
        if (!request.mkdirs()) throw IOException(context.getString(R.string.open_file_failed))
        val file = File(request, name)
        try {
            val input = context.contentResolver.openInputStream(source)
                ?: throw IOException(context.getString(R.string.open_file_failed))
            input.use { from -> file.outputStream().use { to -> from.copyTo(to) } }
        } catch (error: Exception) {
            request.deleteRecursively()
            if (error is CancellationException) throw error
            throw IOException(context.getString(R.string.open_file_failed), error)
        }
        val uri = contentUri(file)
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            clipData = ClipData.newUri(context.contentResolver, name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

/** 打开时使用的文件名：优先原始文件名，缺扩展名时补上记录目录里的扩展名。 */
internal fun openFileName(attachment: MessageAttachment, defaultName: String = "File"): String {
    val stored = attachment.relativePath.substringAfterLast('/')
    val display = attachment.displayFileName().trim()
    val base = display.ifBlank { stored }
    val storedExtension = stored.substringAfterLast('.', "").takeIf(::usableExtension)
    val name = if (base.substringAfterLast('.', "").let(::usableExtension)) {
        base
    } else if (storedExtension != null) {
        "$base.$storedExtension"
    } else {
        base
    }
    val extension = name.substringAfterLast('.', "").takeIf(::usableExtension)
    val stem = (if (extension == null) name else name.dropLast(extension.length + 1))
        .map { char -> if (char.isLetterOrDigit() || char in "._- ()[]") char else '_' }
        .joinToString("")
        .trim()
        .trimStart('.')
        .take(80)
        .ifBlank { defaultName }
    return if (extension == null) stem else "$stem.$extension"
}

/** 记录里的 MIME 为通用类型时，按扩展名重新推断；仍无法确定就交给系统列出全部应用。 */
internal fun openMimeType(recorded: String, extension: String): String {
    if (recorded.isNotBlank() && recorded != GENERIC_MIME) return recorded
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase()) ?: "*/*"
}

private fun usableExtension(extension: String): Boolean =
    extension.isNotBlank() && extension.length <= 12 && extension.all(Char::isLetterOrDigit)
