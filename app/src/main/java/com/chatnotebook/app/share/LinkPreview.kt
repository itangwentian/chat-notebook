package com.chatnotebook.app.share

import com.chatnotebook.app.data.LinkCardRecord
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 同步抓取网页标题与站点名，用于生成链接卡片。
 * 只读取响应前 64KB，任何失败或超时都回退为「域名 + 完整链接」，不阻断消息发送。
 */
open class LinkPreview(
    private val client: OkHttpClient = defaultClient(),
) {
    open suspend fun fetch(url: String): LinkCardRecord = withContext(Dispatchers.IO) {
        val siteName = url.toHttpUrlOrNull()?.host.orEmpty()
        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext fallback(url, siteName)
                val body = response.body ?: return@withContext fallback(url, siteName)
                val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                val html = body.byteStream().use { readPrefix(it) }.toString(charset)
                val meta = metaValues(html)
                val title = meta["og:title"]?.takeIf { it.isNotBlank() }
                    ?: titleTag(html)?.takeIf { it.isNotBlank() }
                val site = meta["og:site_name"]?.takeIf { it.isNotBlank() } ?: siteName
                LinkCardRecord(
                    url = url,
                    title = title?.let(::truncateTitle) ?: fallbackTitle(url, siteName),
                    siteName = site.take(SITE_LIMIT),
                )
            }
        } catch (_: IOException) {
            fallback(url, siteName)
        } catch (_: IllegalArgumentException) {
            fallback(url, siteName)
        }
    }

    private fun fallback(url: String, siteName: String) = LinkCardRecord(
        url = url,
        title = fallbackTitle(url, siteName),
        siteName = siteName.take(SITE_LIMIT),
    )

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

    private fun cleanText(value: String): String =
        decodeEntities(value).replace(WHITESPACE, " ").trim()

    private fun decodeEntities(value: String): String {
        var text = value
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&nbsp;", " ")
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
        private const val TITLE_LIMIT = 120
        private const val SITE_LIMIT = 60
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 (KHTML, like Gecko) ChatNotebook"

        private val WHITESPACE = Regex("\\s+")
        private val META_TAG = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
        private val ATTRIBUTE = Regex("([\\w:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
        private val TITLE_TAG = Regex(
            "<title[^>]*>(.*?)</title>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val NUMERIC_ENTITY = Regex("&#(\\d+);|&#x([0-9a-fA-F]+);")

        private fun defaultClient() = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }
}