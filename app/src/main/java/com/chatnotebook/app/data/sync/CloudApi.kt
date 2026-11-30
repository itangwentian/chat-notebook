package com.chatnotebook.app.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** 云端认证与同步通道；测试可替换为内存实现。 */
internal interface CloudApi {
    suspend fun register(publicKey: String, deviceName: String): RegisterResponse

    suspend fun challenge(accountId: String, purpose: String = "login"): ChallengeResponse

    suspend fun login(challengeId: String, signature: String, deviceName: String): TokenResponse

    suspend fun refresh(refreshToken: String, signature: String): TokenResponse

    fun peer(accessToken: String): SyncPeer
}

internal class CloudApiException(val status: Int, val code: String, message: String) : SyncPeerException(message)

@Serializable
internal data class RegisterResponse(val accountId: String, val created: Boolean)

@Serializable
internal data class ChallengeResponse(val challengeId: String, val nonce: String, val expiresAt: Long)

@Serializable
internal data class TokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresIn: Long,
    val accountId: String,
    val sessionId: String,
)

/** OkHttp 实现：只发送公钥、挑战与签名，响应错误码映射为稳定异常类型。 */
internal class HttpCloudApi(
    private val client: OkHttpClient,
    baseUrl: String,
) : CloudApi {
    private val base: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()

    override suspend fun register(publicKey: String, deviceName: String): RegisterResponse =
        post(
            "v1", "auth", "register",
            body = syncJson.encodeToString(RegisterRequest.serializer(), RegisterRequest(publicKey, deviceName)),
        )

    override suspend fun challenge(accountId: String, purpose: String): ChallengeResponse =
        post(
            "v1", "auth", "challenge",
            body = syncJson.encodeToString(ChallengeRequest.serializer(), ChallengeRequest(accountId, purpose)),
        )

    override suspend fun login(challengeId: String, signature: String, deviceName: String): TokenResponse =
        post(
            "v1", "auth", "login",
            body = syncJson.encodeToString(LoginRequest.serializer(), LoginRequest(challengeId, signature, deviceName)),
        )

    override suspend fun refresh(refreshToken: String, signature: String): TokenResponse =
        post(
            "v1", "auth", "refresh",
            body = syncJson.encodeToString(RefreshRequest.serializer(), RefreshRequest(refreshToken, signature)),
        )

    override fun peer(accessToken: String): SyncPeer = HttpSyncPeer(client, base.toString()) { accessToken }

    private suspend inline fun <reified T> post(vararg segments: String, body: String): T = withContext(Dispatchers.IO) {
        val url = segments.fold(base) { current, segment -> current.newBuilder().addPathSegment(segment).build() }
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON))
            .header("accept", "application/json")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw response.error()
            syncJson.decodeFromString<T>(response.body?.string().orEmpty())
        }
    }

    private fun Response.error(): Exception {
        val status = code
        val json = runCatching { Json.parseToJsonElement(body?.string().orEmpty()).jsonObject }.getOrNull()
        val errorCode = json?.get("code")?.jsonPrimitive?.content ?: "http_$status"
        val message = json?.get("message")?.jsonPrimitive?.content ?: "云端请求失败"
        if (status == 429) {
            val retryAfter = header("retry-after")?.toLongOrNull()?.times(1000)
                ?: json?.get("retryAfterSeconds")?.jsonPrimitive?.content?.toLongOrNull()?.times(1000)
                ?: 60_000
            return SyncRateLimitException(retryAfter)
        }
        return CloudApiException(status, errorCode, message)
    }

    @Serializable
    private class RegisterRequest(val publicKey: String, val deviceName: String, val platform: String = "android")

    @Serializable
    private class ChallengeRequest(val accountId: String, val purpose: String)

    @Serializable
    private class LoginRequest(
        val challengeId: String,
        val signature: String,
        val deviceName: String,
        val platform: String = "android",
    )

    @Serializable
    private class RefreshRequest(val refreshToken: String, val signature: String)

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}