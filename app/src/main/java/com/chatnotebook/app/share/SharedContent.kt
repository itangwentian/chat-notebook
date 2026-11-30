package com.chatnotebook.app.share

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 第三方应用分享进来的内容；文字与图片至少有一项非空。 */
data class SharedPayload(
    val text: String,
    val uris: List<Uri>,
)

/** 解析系统分享 Intent，并判断分享文字是否只是一个网页链接。 */
object SharedContent {
    private val supportedMimePrefixes = listOf("text/plain", "image/")

    fun isShareIntent(intent: Intent): Boolean =
        intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE

    /** 是否属于本应用声明接收的类型；用于给出「暂不支持」的提示。 */
    fun isSupportedType(intent: Intent): Boolean {
        val type = intent.type?.lowercase().orEmpty()
        if (type.isEmpty()) return true
        return supportedMimePrefixes.any { type.startsWith(it) }
    }

    fun parse(intent: Intent): SharedPayload? {
        if (!isShareIntent(intent)) return null
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> singleStream(intent)
            else -> multipleStreams(intent)
        }.filter { it.scheme == "content" || it.scheme == "file" }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty() && uris.isEmpty()) return null
        return SharedPayload(text, uris)
    }

    /** 去除首尾空白后只有一段 http/https 链接时返回该链接，否则返回 null。 */
    fun linkUrl(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val url = trimmed.toHttpUrlOrNull() ?: return null
        return trimmed.takeIf { url.scheme == "http" || url.scheme == "https" }
    }

    private fun singleStream(intent: Intent): List<Uri> {
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (uri != null) return listOf(uri)
        // 部分应用只把图片放进 ClipData，没有写 EXTRA_STREAM。
        return intent.clipData?.let(::clipUris).orEmpty()
    }

    private fun multipleStreams(intent: Intent): List<Uri> {
        val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
        }
        if (!uris.isNullOrEmpty()) return uris
        return intent.clipData?.let(::clipUris).orEmpty()
    }

    private fun clipUris(clip: ClipData): List<Uri> =
        (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
}