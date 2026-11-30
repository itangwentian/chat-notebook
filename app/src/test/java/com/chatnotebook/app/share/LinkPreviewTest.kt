package com.chatnotebook.app.share

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LinkPreviewTest {
    private lateinit var server: MockWebServer

    @Before fun setup() {
        server = MockWebServer()
        server.start()
    }

    @After fun close() {
        server.shutdown()
    }

    @Test fun readsOpenGraphTitleAndSiteName() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head>
                  <meta property="og:site_name" content="示例站点">
                  <meta property="og:title" content="示例 &amp; 标题">
                </head><body></body></html>
                """.trimIndent(),
            ),
        )
        val url = server.url("/post").toString()
        val card = LinkPreview().fetch(url)
        assertEquals("示例 & 标题", card.title)
        assertEquals("示例站点", card.siteName)
        assertEquals(url, card.url)
    }

    @Test fun fallsBackToTitleTag() = runBlocking {
        server.enqueue(MockResponse().setBody("<html><head><title>页面标题</title></head></html>"))
        val card = LinkPreview().fetch(server.url("/a").toString())
        assertEquals("页面标题", card.title)
        assertEquals(server.url("/").host, card.siteName)
    }

    @Test fun unsuccessfulResponseFallsBackToHostAndUrl() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        val url = server.url("/missing").toString()
        val host = server.url("/").host
        val card = LinkPreview().fetch(url)
        assertEquals("$host $url", card.title)
        assertEquals(host, card.siteName)
    }

    @Test fun longTitleIsTruncated() = runBlocking {
        val longTitle = "标".repeat(200)
        server.enqueue(MockResponse().setBody("<html><head><title>$longTitle</title></head></html>"))
        val card = LinkPreview().fetch(server.url("/long").toString())
        assertEquals(120, card.title.length)
    }

    @Test fun titleBeyondPrefixIsIgnored() = runBlocking {
        val padding = "x".repeat(64 * 1024)
        server.enqueue(MockResponse().setBody("<html><head>$padding<title>太晚的标题</title></head></html>"))
        val url = server.url("/big").toString()
        val card = LinkPreview().fetch(url)
        assertEquals("${server.url("/").host} $url", card.title)
    }

    @Test fun timeoutFallsBackInsteadOfThrowing() = runBlocking {
        server.enqueue(MockResponse().setBody("<title>太慢</title>").setBodyDelay(1, TimeUnit.SECONDS))
        val client = OkHttpClient.Builder()
            .connectTimeout(200, TimeUnit.MILLISECONDS)
            .readTimeout(200, TimeUnit.MILLISECONDS)
            .build()
        val url = server.url("/slow").toString()
        val card = LinkPreview(client).fetch(url)
        assertEquals("${server.url("/").host} $url", card.title)
        assertTrue(card.siteName.isNotBlank())
    }
}