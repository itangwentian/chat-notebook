package com.chatnotebook.app.data.sync

import java.util.Locale
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Test

class ClientInfoInterceptorTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
    }

    @After fun tearDown() {
        server.shutdown()
    }

    @Test fun acceptsLanguageHeaderFollowsSystemLocale() {
        assertEquals("zh-CN", languageOf(Locale.SIMPLIFIED_CHINESE))
        assertEquals("ja-JP", languageOf(Locale.JAPANESE))
        assertEquals("en-US", languageOf(Locale.US))
        // 不支持的语言回退英文，与服务端消息目录一致。
        assertEquals("en-US", languageOf(Locale.FRANCE))
    }

    @Test fun doesNotOverrideExplicitLanguageHeader() {
        server.enqueue(MockResponse().setResponseCode(200))
        val client = OkHttpClient.Builder()
            .addInterceptor(ClientInfoInterceptor("1.5.5", "Pixel", { Locale.US }))
            .build()
        client.newCall(
            Request.Builder()
                .url(server.url("/x"))
                .header("Accept-Language", "ko-KR")
                .build(),
        ).execute().close()

        assertEquals("ko-KR", server.takeRequest().getHeader("Accept-Language"))
    }

    private fun languageOf(locale: Locale): String {
        server.enqueue(MockResponse().setResponseCode(200))
        val client = OkHttpClient.Builder()
            .addInterceptor(ClientInfoInterceptor("1.5.5", "Pixel", { locale }))
            .build()
        client.newCall(Request.Builder().url(server.url("/x")).build()).execute().close()
        return server.takeRequest().getHeader("Accept-Language").orEmpty()
    }
}
