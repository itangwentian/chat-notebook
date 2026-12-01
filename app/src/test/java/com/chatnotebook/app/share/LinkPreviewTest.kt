package com.chatnotebook.app.share

import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        val card = LinkPreview().fetch(url)!!
        assertEquals("示例 & 标题", card.title)
        assertEquals("示例站点", card.siteName)
        assertEquals(url, card.url)
    }

    @Test fun fallsBackToTitleTag() = runBlocking {
        server.enqueue(MockResponse().setBody("<html><head><title>页面标题</title></head></html>"))
        val card = LinkPreview().fetch(server.url("/a").toString())!!
        assertEquals("页面标题", card.title)
        assertEquals(server.url("/").host, card.siteName)
    }

    @Test fun readsOpenGraphDescription() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><head>
                  <meta property="og:title" content="示例标题">
                  <meta property="og:description" content="这是  页面简介
                  第二行">
                </head><body></body></html>
                """.trimIndent(),
            ),
        )
        val card = LinkPreview().fetch(server.url("/post").toString())!!
        assertEquals("示例标题", card.title)
        assertEquals("这是 页面简介 第二行", card.description)
    }

    @Test fun fallsBackToMetaDescription() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                "<html><head><meta name=\"description\" content=\"普通简介\"></head></html>",
            ),
        )
        val card = LinkPreview().fetch(server.url("/meta").toString())!!
        assertEquals("普通简介", card.description)
    }

    @Test fun fallsBackToFirstParagraphWhenNoMetaDescription() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                <html><body>
                  <p>短</p>
                  <p>这是一段足够长的正文简介，用来在没有 meta 描述时作为卡片简介。</p>
                </body></html>
                """.trimIndent(),
            ),
        )
        val card = LinkPreview().fetch(server.url("/paragraph").toString())!!
        assertEquals("这是一段足够长的正文简介，用来在没有 meta 描述时作为卡片简介。", card.description)
    }

    @Test fun decodesGbkPageWithoutCharsetHeader() = runBlocking {
        val html = """
            <html><head>
              <meta charset="gbk">
              <title>中文标题</title>
              <meta name="description" content="中文简介内容超过二十个字符用于测试字符集解析">
            </head></html>
        """.trimIndent()
        server.enqueue(
            MockResponse()
                .addHeader("Content-Type", "text/html")
                .setBody(Buffer().write(html.toByteArray(Charset.forName("GBK")))),
        )
        val card = LinkPreview().fetch(server.url("/gbk").toString())!!
        assertEquals("中文标题", card.title)
        assertEquals("中文简介内容超过二十个字符用于测试字符集解析", card.description)
    }

    @Test fun ignoresDefaultLatin1HeaderWhenPageDeclaresUtf8() = runBlocking {
        val html = """
            <html><head><meta charset="utf-8"><title>中文标题</title></head></html>
        """.trimIndent()
        server.enqueue(
            MockResponse()
                .addHeader("Content-Type", "text/html; charset=ISO-8859-1")
                .setBody(Buffer().write(html.toByteArray(Charsets.UTF_8))),
        )
        val card = LinkPreview().fetch(server.url("/mislabeled").toString())!!
        assertEquals("中文标题", card.title)
    }

    @Test fun longDescriptionIsTruncated() = runBlocking {
        val longDescription = "简".repeat(300)
        server.enqueue(
            MockResponse().setBody(
                "<html><head><meta property=\"og:description\" content=\"$longDescription\"></head></html>",
            ),
        )
        val card = LinkPreview().fetch(server.url("/long-description").toString())!!
        assertEquals(160, card.description.length)
    }

    @Test fun unsuccessfulResponseReturnsNull() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(LinkPreview().fetch(server.url("/missing").toString()))
    }

    @Test fun pageWithoutTitleOrDescriptionReturnsNull() = runBlocking {
        server.enqueue(MockResponse().setBody("<html><head></head><body><div>正文</div></body></html>"))
        assertNull(LinkPreview().fetch(server.url("/empty").toString()))
    }

    @Test fun longTitleIsTruncated() = runBlocking {
        val longTitle = "标".repeat(200)
        server.enqueue(MockResponse().setBody("<html><head><title>$longTitle</title></head></html>"))
        val card = LinkPreview().fetch(server.url("/long").toString())!!
        assertEquals(120, card.title.length)
    }

    @Test fun titleBeyondPrefixIsIgnored() = runBlocking {
        val padding = "x".repeat(64 * 1024)
        server.enqueue(MockResponse().setBody("<html><head>$padding<title>太晚的标题</title></head></html>"))
        assertNull(LinkPreview().fetch(server.url("/big").toString()))
    }

    @Test fun timeoutReturnsNullInsteadOfThrowing() = runBlocking {
        server.enqueue(MockResponse().setBody("<title>太慢</title>").setBodyDelay(1, TimeUnit.SECONDS))
        val client = OkHttpClient.Builder()
            .connectTimeout(200, TimeUnit.MILLISECONDS)
            .readTimeout(200, TimeUnit.MILLISECONDS)
            .build()
        assertNull(LinkPreview(client).fetch(server.url("/slow").toString()))
    }

    @Test fun sendsBrowserLikeHeaders() = runBlocking {
        server.enqueue(MockResponse().setBody("<html><head><title>标题</title></head></html>"))

        LinkPreview().fetch(server.url("/headers").toString())

        val request = server.takeRequest()
        val userAgent = request.getHeader("User-Agent").orEmpty()
        assertTrue(userAgent.contains("Mozilla/5.0"))
        assertTrue(userAgent.contains("Chrome/"))
        assertTrue(userAgent.contains("Mobile Safari"))
        assertEquals("zh-CN,zh;q=0.9,en;q=0.8", request.getHeader("Accept-Language"))
        assertTrue(request.getHeader("Accept").orEmpty().contains("text/html"))
    }
}