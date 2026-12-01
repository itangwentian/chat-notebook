package com.chatnotebook.app.share

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.chatnotebook.app.data.LinkCardRecord
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 需要执行页面脚本时的链接抓取兜底：用 WebView 加载页面后读取标题与简介。
 * 只在 HTTP 抓取失败时创建；关闭图片、文件与内容访问，不注入任何 JS 桥接，结束后立即销毁。
 */
internal class WebViewLinkPreview(private val context: Context) : LinkPreviewFetcher {
    override suspend fun fetch(url: String): LinkCardRecord? {
        if (url.toHttpUrlOrNull() == null) return null
        return withContext(Dispatchers.Main) {
            val webView = runCatching { createWebView() }.getOrNull() ?: return@withContext null
            try {
                withTimeoutOrNull(TIMEOUT_MS) { awaitCard(webView, url) }
            } catch (_: Exception) {
                null
            } finally {
                runCatching { webView.stopLoading() }
                runCatching { webView.loadUrl("about:blank") }
                runCatching { webView.destroy() }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val webView = WebView(context.applicationContext)
        webView.setBackgroundColor(Color.TRANSPARENT)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = false
            blockNetworkImage = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        return webView
    }

    private suspend fun awaitCard(webView: WebView, url: String): LinkCardRecord? =
        suspendCancellableCoroutine { continuation ->
            val handler = Handler(Looper.getMainLooper())
            var settled = false

            fun finish(card: LinkCardRecord?) {
                if (settled) return
                settled = true
                handler.removeCallbacksAndMessages(null)
                if (continuation.isActive) continuation.resume(card)
            }

            fun poll(attempt: Int) {
                if (settled) return
                webView.evaluateJavascript(EXTRACT_SCRIPT) { raw ->
                    val card = parseCard(raw, url)
                    when {
                        card != null -> finish(card)
                        attempt + 1 < MAX_POLLS ->
                            handler.postDelayed({ poll(attempt + 1) }, POLL_INTERVAL_MS)

                        else -> finish(null)
                    }
                }
            }

            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                    handler.postDelayed({ poll(0) }, PAGE_SETTLE_MS)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) finish(null)
                }
            }
            continuation.invokeOnCancellation {
                settled = true
                handler.removeCallbacksAndMessages(null)
                webView.stopLoading()
            }
            webView.loadUrl(url)
        }

    private fun parseCard(raw: String?, url: String): LinkCardRecord? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val extracted = runCatching { json.decodeFromString<ExtractedDto>(raw) }.getOrNull() ?: return null
        val title = extracted.title.trim()
        val description = extracted.description.trim()
        if (title.isEmpty() && description.isEmpty()) return null
        val host = url.toHttpUrlOrNull()?.host.orEmpty()
        return LinkCardRecord(
            url = url,
            title = (title.ifEmpty { host.ifEmpty { url } }).take(TITLE_LIMIT).trimEnd(),
            siteName = host.take(SITE_LIMIT),
            description = description.take(DESCRIPTION_LIMIT).trimEnd(),
        )
    }

    @Serializable
    private data class ExtractedDto(
        val title: String = "",
        val description: String = "",
    )

    private companion object {
        private const val TIMEOUT_MS = 8_000L
        private const val PAGE_SETTLE_MS = 300L
        private const val POLL_INTERVAL_MS = 300L
        private const val MAX_POLLS = 20
        private const val TITLE_LIMIT = 120
        private const val SITE_LIMIT = 60
        private const val DESCRIPTION_LIMIT = 160

        private val json = Json { ignoreUnknownKeys = true }

        private val EXTRACT_SCRIPT = """
            (function () {
              function meta(selector) {
                var el = document.querySelector(selector);
                return el && el.content ? el.content : '';
              }
              var title = meta('meta[property="og:title"]') ||
                meta('meta[name="og:title"]') ||
                meta('meta[name="twitter:title"]') ||
                document.title || '';
              var description = meta('meta[property="og:description"]') ||
                meta('meta[name="description"]') ||
                meta('meta[name="twitter:description"]') || '';
              if (!description) {
                var paragraph = document.querySelector('article p, p');
                if (paragraph && paragraph.innerText) description = paragraph.innerText;
              }
              return { title: title.trim(), description: description.trim() };
            })()
        """.trimIndent()
    }
}
