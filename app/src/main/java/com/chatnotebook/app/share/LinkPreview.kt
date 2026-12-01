package com.chatnotebook.app.share

import com.chatnotebook.app.data.LinkCardRecord
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** 可替换的链接卡片抓取器：先 HTTP，必要时再交给执行脚本的兜底实现。 */
fun interface LinkPreviewFetcher {
    suspend fun fetch(url: String): LinkCardRecord?
}

/**
 * 同步抓取网页标题、站点名与简介，用于生成链接卡片。
 * 只读取响应前 64KB；抓取失败或页面没有可用的标题/简介时返回 null，
 * 由调用方回退显示链接原文，而不是生成只有域名的空卡片。
 */
open class LinkPreview(
    private val client: OkHttpClient = defaultClient(),
) : LinkPreviewFetcher {
    override suspend fun fetch(url: String): LinkCardRecord? = withContext(Dispatchers.IO) {
        val siteName = url.toHttpUrlOrNull()?.host.orEmpty()
        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", ACCEPT)
                .header("Accept-Language", ACCEPT_LANGUAGE)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body ?: return@withContext null
                val bytes = body.byteStream().use { readPrefix(it) }
                val html = bytes.toString(charsetOf(body.contentType()?.charset(), bytes))
                val meta = metaValues(html)
                val title = meta["og:title"]?.takeIf { it.isNotBlank() }
                    ?: titleTag(html)?.takeIf { it.isNotBlank() }
                val description = descriptionOf(html, meta)
                if (title == null && description.isEmpty()) return@withContext null
                val site = meta["og:site_name"]?.takeIf { it.isNotBlank() } ?: siteName
                LinkCardRecord(
                    url = url,
                    title = title?.let(::truncateTitle) ?: fallbackTitle(url, siteName),
                    siteName = site.take(SITE_LIMIT),
                    description = description,
                )
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun fallbackTitle(url: String, siteName: String): String =
        truncateTitle(if (siteName.isBlank()) url else "$siteName $url")

    private fun readPrefix(input: InputStream): ByteArray {
        val buffer = ByteArray(MAX_BYTES)
        var total = 0
        while (total < MAX_BYTES) {
            val read = input.read(buffer, total, MAX_BYTES - total)
            if (read <= 0) break
            total += read
        }
        return buffer.copyOf(total)
    }

    /**
     * 优先使用响应头声明的字符集，否则从 `<meta charset>` 推断。
     * 不少中文站点只在 HTML 里声明 GBK/GB2312，按 UTF-8 解码会让标题变成乱码。
     */
    private fun charsetOf(headerCharset: Charset?, bytes: ByteArray): Charset {
        // ISO-8859-1 / US-ASCII 常是服务器未配置时的默认值，优先相信页面内的声明。
        val reliableHeader = headerCharset?.takeIf {
            it != Charsets.ISO_8859_1 && it != Charsets.US_ASCII
        } ?: return sniffCharset(bytes) ?: headerCharset ?: Charsets.UTF_8
        return reliableHeader
    }

    private fun sniffCharset(bytes: ByteArray): Charset? {
        val head = String(bytes, 0, minOf(bytes.size, CHARSET_SNIFF_BYTES), Charsets.ISO_8859_1)
        val name = CHARSET_META.find(head)?.groupValues?.get(1)?.trim() ?: return null
        return runCatching { Charset.forName(name) }.getOrNull()
    }

    private fun metaValues(html: String): Map<String, String> {
        val values = mutableMapOf<String, String>()
        for (tag in META_TAG.findAll(html)) {
            val attrs = ATTRIBUTE.findAll(tag.value).associate {
                it.groupValues[1].lowercase() to
                    it.groupValues[2].ifEmpty { it.groupValues[3] }
            }
            val key = (attrs["property"] ?: attrs["name"])?.lowercase() ?: continue
            val content = attrs["content"]?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: continue
            values.putIfAbsent(key, content)
        }
        return values
    }

    private fun titleTag(html: String): String? =
        TITLE_TAG.find(html)?.groupValues?.get(1)?.let(::cleanText)

    /** 依次尝试 Open Graph、Twitter 与普通 meta 简介，最后退回首段正文。 */
    private fun descriptionOf(html: String, meta: Map<String, String>): String {
        val description = meta["og:description"]?.takeIf { it.isNotBlank() }
            ?: meta["twitter:description"]?.takeIf { it.isNotBlank() }
            ?: meta["description"]?.takeIf { it.isNotBlank() }
            ?: firstParagraph(html)
            ?: return ""
        return description.take(DESCRIPTION_LIMIT).trimEnd()
    }

    private fun firstParagraph(html: String): String? =
        PARAGRAPH_TAG.findAll(html)
            .map { cleanText(it.groupValues[1].replace(TAG, " ")) }
            .firstOrNull { it.length >= MIN_PARAGRAPH_LENGTH }

    private fun cleanText(value: String): String =
        decodeEntities(value).replace(WHITESPACE, " ").trim()

    private fun decodeEntities(value: String): String {
        var text = value
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&nbsp;", " ")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&ldquo;", "“")
            .replace("&rdquo;", "”")
            .replace("&lsquo;", "‘")
            .replace("&rsquo;", "’")
            .replace("&middot;", "·")
            .replace("&bull;", "•")
        text = NUMERIC_ENTITY.replace(text) { match ->
            val decimal = match.groupValues[1]
            val hex = match.groupValues[2]
            val code = if (decimal.isNotEmpty()) decimal.toIntOrNull() else hex.toIntOrNull(16)
            if (code == null) {
                match.value
            } else {
                runCatching { code.toChar().toString() }.getOrDefault(match.value)
            }
        }
        return text.replace("&amp;", "&")
    }

    private fun truncateTitle(title: String): String = title.take(TITLE_LIMIT).trimEnd()

    companion object {
        private const val MAX_BYTES = 64 * 1024
        private const val CHARSET_SNIFF_BYTES = 4 * 1024
        private const val TITLE_LIMIT = 120
        private const val SITE_LIMIT = 60
        private const val DESCRIPTION_LIMIT = 160
        private const val MIN_PARAGRAPH_LENGTH = 20
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
        private const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.8"

        private val WHITESPACE = Regex("\\s+")
        private val META_TAG = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
        private val ATTRIBUTE = Regex("([\\w:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
        private val TITLE_TAG = Regex(
            "<title[^>]*>(.*?)</title>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val PARAGRAPH_TAG = Regex(
            "<p\\b[^>]*>(.*?)</p>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val TAG = Regex("<[^>]+>")
        private val CHARSET_META = Regex(
            "<meta\\b[^>]*charset\\s*=\\s*[\"']?\\s*([\\w-]+)",
            RegexOption.IGNORE_CASE,
        )
        private val NUMERIC_ENTITY = Regex("&#(\\d+);|&#x([0-9a-fA-F]+);")

        private fun defaultClient() = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }
}