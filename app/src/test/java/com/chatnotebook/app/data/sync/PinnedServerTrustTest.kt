package com.chatnotebook.app.data.sync

import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Assert.assertThrows
import org.junit.Test

class PinnedServerTrustTest {
    private lateinit var server: MockWebServer
    private lateinit var held: HeldCertificate

    @Before
    fun setUp() {
        held = HeldCertificate.Builder()
            .commonName("127.0.0.1")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        server = MockWebServer()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(held).build().sslSocketFactory(), false)
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun pinnedIpCertificateIsAccepted() {
        server.enqueue(MockResponse().setBody("ok"))
        val client = OkHttpClient.Builder().trustCloudServer(held.certificate.fingerprint()).build()

        client.newCall(Request.Builder().url("https://127.0.0.1:${server.port}/healthz").build())
            .execute()
            .use { response ->
                assertEquals(200, response.code)
                assertEquals("ok", response.body?.string())
            }
    }

    @Test
    fun mismatchedPinIsRejected() {
        server.enqueue(MockResponse().setBody("ok"))
        val client = OkHttpClient.Builder().trustCloudServer("00".repeat(32)).build()

        assertThrows(IOException::class.java) {
            client.newCall(Request.Builder().url("https://127.0.0.1:${server.port}/healthz").build()).execute()
        }
    }
}