package com.chatnotebook.app.share

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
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
            val webView = runCatching { createWebView() }
                .onFailure { Log.d(TAG, "create failed: ${it.javaClass.simpleName}: ${it.message}") }
                .getOrNull() ?: return@withContext null
            try {
                withTimeoutOrNull(TIMEOUT_MS) { awaitCard(webView, url) }
            } catch (error: Exception) {
                Log.d(TAG, "failed: ${error.javaClass.simpleName}: ${error.message}")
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
            // 默认 WebView UA 带 “wv” 标记，容易被站点识别为内嵌浏览器并拦截。
            userAgentString = USER_AGENT
            useWideViewPort = true
            loadWithOverviewMode = true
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
            var generation = 0
            var verificationReloads = 0

            fun finish(card: LinkCardRecord?) {
                if (settled) return
                settled = true
                handler.removeCallbacksAndMessages(null)
                if (continuation.isActive) continuation.resume(card)
            }

            fun poll(gen: Int, attempt: Int) {
                if (settled || gen != generation) return
                webView.evaluateJavascript(EXTRACT_SCRIPT) { raw ->
                    if (settled || gen != generation) return@evaluateJavascript
                    if (isVerificationPage(raw)) {
                        Log.d(TAG, "verification page detected")
                        if (verificationReloads < MAX_VERIFICATION_RELOADS) {
                            verificationReloads += 1
                            handler.postDelayed({ webView.reload() }, PAGE_SETTLE_MS)
                            return@evaluateJavascript
                        }
                    }
                    val card = parseCard(raw, url)
                    when {
                        card != null -> {
                            Log.d(TAG, "extracted title=${card.title.length} description=${card.description.length}")
                            finish(card)
                        }

                        attempt + 1 < MAX_POLLS ->
                            handler.postDelayed({ poll(gen, attempt + 1) }, POLL_INTERVAL_MS)

                        else -> {
                            Log.d(TAG, "poll exhausted without usable content")
                            finish(null)
                        }
                    }
                }
            }

            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                    // 校验页会先结束一次、执行脚本后再跳转，每次结束都重启轮询。
                    generation += 1
                    val gen = generation
                    Log.d(TAG, "page finished")
                    handler.postDelayed({ poll(gen, 0) }, PAGE_SETTLE_MS)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        Log.d(TAG, "main frame error")
                        finish(null)
                    }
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
        val extracted = decode(raw) ?: return null
        val title = extracted.title.trim()
        val description = extracted.description.trim()
        if (title.isEmpty() && description.isEmpty()) return null
        if (isVerificationTitle(title)) return null
        val host = url.toHttpUrlOrNull()?.host.orEmpty()
        // 校验页或站点首页常只留下“知乎”这类占位标题，继续等待真实内容。
        if (description.isEmpty() && (title.isEmpty() || title.equals(host, true) || title in PLACEHOLDER_TITLES)) {
            return null
        }
        return LinkCardRecord(
            url = url,
            title = (title.ifEmpty { host.ifEmpty { url } }).take(TITLE_LIMIT).trimEnd(),
            siteName = host.take(SITE_LIMIT),
            description = description.take(DESCRIPTION_LIMIT).trimEnd(),
        )
    }

    private fun isVerificationPage(raw: String?): Boolean =
        isVerificationTitle(decode(raw)?.title?.trim().orEmpty())

    private fun isVerificationTitle(title: String): Boolean =
        title.contains("安全验证") ||
            title.contains("访问验证") ||
            title.contains("验证码") ||
            title.contains("Just a moment", ignoreCase = true) ||
            title.contains("Attention Required", ignoreCase = true)

    private fun decode(raw: String?): ExtractedDto? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching { json.decodeFromString<ExtractedDto>(raw) }.getOrNull()
    }

    @Serializable
    private data class ExtractedDto(
        val title: String = "",
        val description: String = "",
    )

    private companion object {
        private const val TAG = "WebViewLinkPreview"
        private const val TIMEOUT_MS = 12_000L
        private const val PAGE_SETTLE_MS = 500L
        private const val POLL_INTERVAL_MS = 400L
        private const val MAX_POLLS = 30
        private const val MAX_VERIFICATION_RELOADS = 1
        private const val TITLE_LIMIT = 120
        private const val SITE_LIMIT = 60
        private const val DESCRIPTION_LIMIT = 160

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val PLACEHOLDER_TITLES = setOf(
            "知乎",
            "知乎 - 有问题，就会有答案",
            "安全验证",
            "Just a moment...",
        )

        private val json = Json { ignoreUnknownKeys = true }

        private val EXTRACT_SCRIPT = """
            (function () {
              function meta(selector) {
                var el = document.querySelector(selector);
                return el && el.content ? el.content : '';
              }
              function text(selector) {
                var el = document.querySelector(selector);
                return el && el.innerText ? el.innerText : '';
              }
              var title = meta('meta[property="og:title"]') ||
                meta('meta[name="og:title"]') ||
                meta('meta[name="twitter:title"]') ||
                text('h1') ||
                document.title || '';
              var description = meta('meta[property="og:description"]') ||
                meta('meta[name="description"]') ||
                meta('meta[name="twitter:description"]') ||
                text('.QuestionRichText') ||
                text('article p') ||
                text('p') || '';
              if (!title || !description) {
                var scripts = document.querySelectorAll('script[type="application/ld+json"]');
                for (var i = 0; i < scripts.length; i++) {
                  try {
                    var data = JSON.parse(scripts[i].textContent);
                    var nodes = data['@graph'] || (Array.isArray(data) ? data : [data]);
                    for (var j = 0; j < nodes.length; j++) {
                      var node = nodes[j];
                      if (!title && node.headline) title = node.headline;
                      if (!description && node.description) description = node.description;
                    }
                  } catch (e) {}
                }
              }
              return { title: (title || '').trim(), description: (description || '').trim() };
            })()
        """.trimIndent()
    }
}
