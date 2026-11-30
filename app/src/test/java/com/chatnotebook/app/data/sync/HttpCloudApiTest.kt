package com.chatnotebook.app.data.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class HttpCloudApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: HttpCloudApi

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        api = HttpCloudApi(OkHttpClient(), server.url("/").toString())
    }

    @After fun tearDown() = server.shutdown()

    @Test fun registerSendsPublicKeyAndPlatform() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"accountId":"abc","created":true}"""))

        val response = api.register("public-key", "手机A")

        assertTrue(response.created)
        assertEquals("abc", response.accountId)
        val request = server.takeRequest()
        assertEquals("/v1/auth/register", request.path)
        assertEquals("POST", request.method)
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("public-key", body.getValue("publicKey").jsonPrimitive.content)
        assertEquals("手机A", body.getValue("deviceName").jsonPrimitive.content)
        assertEquals("android", body.getValue("platform").jsonPrimitive.content)
    }

    @Test fun loginParsesTokensAndSession() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"accessToken":"a1","refreshToken":"r1","expiresIn":900,"accountId":"abc","sessionId":"s1"}""",
            ),
        )

        val tokens = api.login("challenge-1", "signature", "手机A")

        assertEquals("a1", tokens.accessToken)
        assertEquals("r1", tokens.refreshToken)
        assertEquals(900, tokens.expiresIn)
        assertEquals("s1", tokens.sessionId)
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("challenge-1", body.getValue("challengeId").jsonPrimitive.content)
        assertEquals("signature", body.getValue("signature").jsonPrimitive.content)
    }

    @Test fun refreshRotationIsPostedToRefreshEndpoint() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"accessToken":"a2","refreshToken":"r2","expiresIn":900,"accountId":"abc","sessionId":"s1"}""",
            ),
        )

        val tokens = api.refresh("refresh-1", "signature")

        assertEquals("a2", tokens.accessToken)
        assertEquals("/v1/auth/refresh", server.takeRequest().path)
    }

    @Test fun unauthorizedMapsToStableCode() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":"challenge_expired","message":"挑战已过期"}"""))

        val error = assertThrows(CloudApiException::class.java) {
            runBlocking { api.login("challenge-1", "signature", "手机A") }
        }

        assertEquals(401, error.status)
        assertEquals("challenge_expired", error.code)
    }

    @Test fun rateLimitUsesRetryAfterHeader() {
        server.enqueue(
            MockResponse().setResponseCode(429)
                .setHeader("Retry-After", "7")
                .setBody("""{"code":"rate_limited","message":"请求过于频繁"}"""),
        )

        val error = assertThrows(SyncRateLimitException::class.java) {
            runBlocking { api.register("public-key", "手机A") }
        }

        assertEquals(7_000, error.retryAfterMillis)
    }

    @Test fun refreshReplayKeepsServerErrorCode() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":"token_reused","message":"令牌已失效"}"""))

        val error = assertThrows(CloudApiException::class.java) {
            runBlocking { api.refresh("refresh-1", "signature") }
        }

        assertEquals(401, error.status)
        assertEquals("token_reused", error.code)
    }

    @Test fun disconnectSurfacesAsIoException() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))

        assertThrows(IOException::class.java) { runBlocking { api.register("public-key", "手机A") } }
    }

    @Test fun readTimeoutSurfacesAsIoException() {
        val slowApi = HttpCloudApi(
            OkHttpClient.Builder().readTimeout(200, TimeUnit.MILLISECONDS).build(),
            server.url("/").toString(),
        )
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        assertThrows(IOException::class.java) { runBlocking { slowApi.challenge("account", "login") } }
    }
}