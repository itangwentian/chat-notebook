package com.chatnotebook.app.data.sync

import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GzipRequestInterceptorTest {
    private lateinit var server: MockWebServer
    private val json = "application/json; charset=utf-8".toMediaType()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun largeBodyIsCompressedWhenServerAcceptsIt() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(204)
        }
        val client = OkHttpClient.Builder().addInterceptor(GzipRequestInterceptor()).build()
        val payload = "{\"text\":\"${"x".repeat(2_000)}\"}"

        val response = client.newCall(
            Request.Builder()
                .url(server.url("/v1/sync/notes/batch"))
                .post(payload.toRequestBody(json))
                .build(),
        ).execute()

        assertEquals(204, response.code)
        response.close()
        assertEquals(1, server.requestCount)
        val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("gzip", recorded.getHeader("Content-Encoding"))
        assertEquals(payload, GZIPInputStream(recorded.body.inputStream()).readBytes().decodeToString())
    }

    @Test
    fun serverWithoutGzipSupportFallsBackToPlainBody() {
        val seen = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val encoding = request.getHeader("Content-Encoding")
                seen += encoding
                // 旧服务端把压缩体当普通 JSON 解析，直接拒绝。
                return if (encoding == "gzip") {
                    MockResponse().setResponseCode(400)
                } else {
                    MockResponse().setResponseCode(204)
                }
            }
        }
        val client = OkHttpClient.Builder().addInterceptor(GzipRequestInterceptor()).build()
        val payload = "{\"text\":\"${"y".repeat(2_000)}\"}"

        val response = client.newCall(
            Request.Builder()
                .url(server.url("/v1/sync/notes/batch"))
                .post(payload.toRequestBody(json))
                .build(),
        ).execute()

        assertEquals(204, response.code)
        response.close()
        assertEquals(2, server.requestCount)
        assertEquals(listOf("gzip", null), seen)
        assertEquals("gzip", server.takeRequest(2, TimeUnit.SECONDS)!!.getHeader("Content-Encoding"))
        val retried = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertNull(retried.getHeader("Content-Encoding"))
        assertEquals(payload, retried.body.readUtf8())
    }

    @Test
    fun smallBodyIsNeverCompressed() {
        server.enqueue(MockResponse().setResponseCode(204))
        val client = OkHttpClient.Builder().addInterceptor(GzipRequestInterceptor()).build()

        val response = client.newCall(
            Request.Builder()
                .url(server.url("/v1/auth/logout"))
                .post("{}".toRequestBody(json))
                .build(),
        ).execute()

        assertEquals(204, response.code)
        response.close()
        val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertNull(recorded.getHeader("Content-Encoding"))
        assertTrue(recorded.body.size > 0)
    }
}