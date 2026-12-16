package com.chatnotebook.app.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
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

    suspend fun account(accessToken: String): CloudAccountInfo

    suspend fun sessions(accessToken: String): List<CloudSessionSummary>

    suspend fun revokeSession(accessToken: String, sessionId: String)

    suspend fun heartbeat(accessToken: String, deviceId: String, name: String?)

    suspend fun devices(accessToken: String): List<CloudDeviceSummary>

    suspend fun removeDevice(accessToken: String, deviceId: String)

    suspend fun logout(accessToken: String)

    suspend fun deleteAccount(accessToken: String, challengeId: String, signature: String)

    suspend fun shareStatus(accessToken: String, sessionId: String): ShareLinkStatus

    /** 当前账户的现行分享项，用于对话列表标记已分享会话。 */
    suspend fun shareLinks(accessToken: String): List<ShareSummary>

    suspend fun createShareLink(accessToken: String, sessionId: String): ShareLinkStatus

    suspend fun setShareEnabled(accessToken: String, sessionId: String, enabled: Boolean): ShareLinkStatus

    suspend fun regenerateShareLink(accessToken: String, sessionId: String): ShareLinkStatus

    fun peer(accessToken: String): SyncPeer
}

internal class CloudApiException(val status: Int, val code: String, message: String) : SyncPeerException(message)

/** 分享链接状态；[token]/[url] 为 null 表示从未分享。 */
@Serializable
data class ShareLinkStatus(
    val token: String? = null,
    val url: String? = null,
    val enabled: Boolean = false,
    val sessionSynced: Boolean = false,
)

/** 账户下的一条现行分享记录。 */
@Serializable
data class ShareSummary(
    val sessionId: String,
    val enabled: Boolean = false,
)

@Serializable
internal data class SharesResponse(val shares: List<ShareSummary> = emptyList())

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

/** 账户用量与配额；账户标识已由服务端掩码。 */
@Serializable
internal data class CloudAccountInfo(
    val accountId: String,
    val createdAt: Long,
    val usageBytes: Long,
    val quotas: CloudQuotas,
    val activeSessions: Int,
)

@Serializable
internal data class CloudQuotas(
    val accountBytes: Long,
    val conversationBytes: Long,
    val conversations: Int,
    val manifestBytes: Long,
)

/** 云端登录设备；[current] 表示当前设备正在使用的会话。 */
@Serializable
internal data class CloudSessionSummary(
    val id: String,
    /** 设备注册表中的稳定设备码；旧服务端或尚未心跳的会话为空。 */
    val deviceId: String? = null,
    val deviceName: String? = null,
    val platform: String? = null,
    val createdAt: Long,
    val lastActiveAt: Long,
    val current: Boolean = false,
)

/** 账户下注册的设备；[online] 由服务端按最近心跳判定，[current] 表示当前登录会话所在设备。 */
@Serializable
internal data class CloudDeviceSummary(
    val deviceId: String,
    val name: String? = null,
    val platform: String? = null,
    val createdAt: Long,
    val lastSeenAt: Long,
    val online: Boolean = false,
    val current: Boolean = false,
)

@Serializable
internal data class DevicesResponse(val devices: List<CloudDeviceSummary>)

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

    override suspend fun account(accessToken: String): CloudAccountInfo =
        get("v1", "account", accessToken = accessToken)

    override suspend fun sessions(accessToken: String): List<CloudSessionSummary> =
        get("v1", "sessions", accessToken = accessToken)

    override suspend fun revokeSession(accessToken: String, sessionId: String) {
        delete(accessToken, "v1", "sessions", sessionId)
    }

    override suspend fun heartbeat(accessToken: String, deviceId: String, name: String?) {
        // 只发送非空字段：服务端校验是严格模式，不接受 null。
        val body = buildJsonObject {
            put("deviceId", deviceId)
            if (name != null) put("name", name)
        }
        postUnit("v1", "devices", "heartbeat", body = body.toString(), accessToken = accessToken)
    }

    override suspend fun devices(accessToken: String): List<CloudDeviceSummary> =
        get<DevicesResponse>("v1", "devices", accessToken = accessToken).devices

    override suspend fun removeDevice(accessToken: String, deviceId: String) {
        delete(accessToken, "v1", "devices", deviceId)
    }

    override suspend fun logout(accessToken: String) {
        execute(
            builder("v1", "auth", "logout")
                .post("{}".toRequestBody(JSON))
                .header("authorization", "Bearer $accessToken")
                .build(),
        )
    }

    override suspend fun deleteAccount(accessToken: String, challengeId: String, signature: String) {
        delete(
            accessToken,
            "v1", "account",
            headers = mapOf("x-challenge-id" to challengeId, "x-challenge-signature" to signature),
        )
    }

    override suspend fun shareStatus(accessToken: String, sessionId: String): ShareLinkStatus =
        get("v1", "share", sessionId, accessToken = accessToken)

    override suspend fun shareLinks(accessToken: String): List<ShareSummary> =
        get<SharesResponse>("v1", "shares", accessToken = accessToken).shares

    override suspend fun createShareLink(accessToken: String, sessionId: String): ShareLinkStatus =
        post("v1", "share", sessionId, accessToken = accessToken)

    override suspend fun setShareEnabled(accessToken: String, sessionId: String, enabled: Boolean): ShareLinkStatus =
        post(
            "v1", "share", sessionId, "enable",
            body = buildJsonObject { put("enabled", enabled) }.toString(),
            accessToken = accessToken,
        )

    override suspend fun regenerateShareLink(accessToken: String, sessionId: String): ShareLinkStatus =
        post("v1", "share", sessionId, "regenerate", accessToken = accessToken)

    override fun peer(accessToken: String): SyncPeer {
        // 同一令牌期间的多次同步复用 ETag 缓存；令牌轮换后自然失效，且限制缓存条目数。
        if (manifestCaches.size > MAX_MANIFEST_CACHES) manifestCaches.clear()
        val cache = manifestCaches.getOrPut(accessToken) { ManifestCache() }
        return HttpSyncPeer(client, base.toString(), { accessToken }, cache)
    }

    private val manifestCaches = java.util.concurrent.ConcurrentHashMap<String, ManifestCache>()

    private suspend inline fun <reified T> get(vararg segments: String, accessToken: String): T =
        responseJson.decodeFromString(
            execute(builder(*segments).get().header("authorization", "Bearer $accessToken").build()),
        )

    private suspend fun delete(
        accessToken: String,
        vararg segments: String,
        headers: Map<String, String> = emptyMap(),
    ) {
        val request = builder(*segments)
            .delete()
            .header("authorization", "Bearer $accessToken")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        execute(request)
    }

    private suspend inline fun <reified T> post(vararg segments: String, body: String): T =
        responseJson.decodeFromString(execute(postRequest(*segments, body = body)))

    private suspend inline fun <reified T> post(
        vararg segments: String,
        body: String = "{}",
        accessToken: String,
    ): T = responseJson.decodeFromString(
        execute(
            builder(*segments)
                .post(body.toRequestBody(JSON))
                .header("authorization", "Bearer $accessToken")
                .build(),
        ),
    )

    private suspend fun postUnit(vararg segments: String, body: String, accessToken: String) {
        execute(
            builder(*segments)
                .post(body.toRequestBody(JSON))
                .header("authorization", "Bearer $accessToken")
                .build(),
        )
    }

    private fun postRequest(vararg segments: String, body: String): Request =
        builder(*segments).post(body.toRequestBody(JSON)).build()

    private fun builder(vararg segments: String): Request.Builder {
        val url = segments.fold(base) { current, segment -> current.newBuilder().addPathSegment(segment).build() }
        return Request.Builder().url(url).header("accept", "application/json")
    }

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw response.error()
            response.body?.string().orEmpty()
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
        val responseJson = Json(syncJson) { ignoreUnknownKeys = true }
        const val MAX_MANIFEST_CACHES = 8
    }
}