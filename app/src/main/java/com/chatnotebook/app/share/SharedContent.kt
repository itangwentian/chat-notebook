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
    fun isShareIntent(intent: Intent): Boolean =
        intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE

    /** 清单注册为任意 MIME 类型，所有分享都接收，由导入阶段按类型分流。 */
    fun isSupportedType(intent: Intent): Boolean = isShareIntent(intent)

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

    /** 从分享文字中取出第一个 http/https 链接，忽略前后的说明文字。 */
    fun linkInText(text: String): String? {
        val candidate = URL_IN_TEXT.find(text)?.value ?: return null
        return trimUrl(candidate).takeIf { it.toHttpUrlOrNull() != null }
    }

    /**
     * 整条文字只有一个网页链接时返回该链接，附带任何其他文字时返回 null。
     * 分享网页时应用常同时附带封面图，可据此判断应生成链接卡片而不是图片消息。
     */
    fun loneLinkInText(text: String): String? {
        val trimmed = text.trim()
        val match = URL_IN_TEXT.find(trimmed) ?: return null
        if (match.range.first != 0) return null
        val url = trimUrl(match.value)
        if (url.length <= "https://".length || url.toHttpUrlOrNull() == null) return null
        val rest = trimmed.substring(match.range.first + url.length)
        return url.takeIf { rest.all { ch -> ch.isWhitespace() || ch in TRIM_CHARS } }
    }

    /** 链接本身指向图片文件，分享时应保留图片而不是生成链接卡片。 */
    fun isImageLink(url: String): Boolean {
        val path = url.toHttpUrlOrNull()?.encodedPath.orEmpty()
        return path.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
    }

    private fun trimUrl(value: String): String = value.trimEnd { ch ->
        ch.isWhitespace() || ch in TRIM_CHARS || ch in '\u4E00'..'\u9FFF'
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

    private const val TRIM_CHARS = "。，；：！？、）》】」』,.;:!?'\""
    private val URL_IN_TEXT = Regex("https?://[^\\s<>\"']+", RegexOption.IGNORE_CASE)
    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "svg",
    )
}