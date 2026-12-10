package com.chatnotebook.app.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.chatnotebook.app.R
import com.chatnotebook.app.data.AppStrings
import com.chatnotebook.app.data.AttachmentStore
import com.chatnotebook.app.data.RecordRepository
import com.chatnotebook.app.data.SyncedShareContent
import com.chatnotebook.app.data.UserMessageException
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/** 云端同步服务器使用受信任域名，TLS 校验交回系统 CA。 */
internal const val CLOUD_SYNC_SERVER = "https://sync.cazdjbbx.cn:10443"

internal enum class CloudSyncPhase { Off, Idle, Syncing, Waiting, Paused, NeedsLogin }

internal data class CloudSyncStatus(
    val phase: CloudSyncPhase = CloudSyncPhase.Off,
    val message: String = "",
    val lastSuccessAt: Long? = null,
    val retryAt: Long? = null,
    /** 云端数据格式或协议不兼容，需要用户更新应用后才能继续同步。 */
    val upgradeRequired: Boolean = false,
)

internal data class CloudSyncFailure(
    val message: String,
    val fatal: Boolean,
    val upgradeRequired: Boolean = false,
)

/** 判断异常是否由协议/数据格式不兼容引起；这类失败重试也不会成功。 */
private fun Throwable.isIncompatibleData(): Boolean = when (this) {
    // 旧服务端缺少新字段或结构变化时，反序列化会直接失败。
    is SerializationException -> true
    is SyncRemoteException -> status == 426 || code == "protocol_mismatch" || code == "invalid_payload"
    else -> false
}

/** 助记词导入结果；[loginError] 非空表示身份已恢复但自动登录失败。 */
internal data class ImportedIdentity(val identity: CloudIdentity, val loginError: Throwable?)

/** 把底层异常归类为“可重试”或“需要用户处理”，供界面展示稳定原因。 */
internal fun cloudFailure(error: Throwable, strings: AppStrings): CloudSyncFailure = when {
    error.isIncompatibleData() ->
        CloudSyncFailure(strings.get(R.string.sync_upgrade_message), fatal = true, upgradeRequired = true)
    error is UserMessageException ->
        CloudSyncFailure(strings.get(error.messageRes, *error.messageArgs), fatal = false)
    error is SyncAuthException -> CloudSyncFailure(strings.get(R.string.cloud_failure_login_expired), fatal = true)
    error is SyncRateLimitException -> CloudSyncFailure(
        strings.get(
            R.string.cloud_failure_rate_limited,
            (error.retryAfterMillis / 1000).coerceAtLeast(1),
        ),
        fatal = false,
    )
    error is CloudApiException -> when {
        error.status == 401 || error.status == 403 ->
            CloudSyncFailure(strings.get(R.string.cloud_failure_rejected, error.message.orEmpty()), fatal = true)
        error.status >= 500 -> CloudSyncFailure(strings.get(R.string.cloud_failure_unavailable), fatal = false)
        else -> CloudSyncFailure(strings.get(R.string.cloud_failure_generic, error.message.orEmpty()), fatal = false)
    }
    error is SyncConflictException -> CloudSyncFailure(strings.get(R.string.cloud_failure_conflict), fatal = false)
    error is IOException -> CloudSyncFailure(strings.get(R.string.cloud_failure_offline), fatal = false)
    else -> CloudSyncFailure(
        strings.get(
            R.string.cloud_failure_generic,
            error.message ?: strings.get(R.string.cloud_unknown_error),
        ),
        fatal = false,
    )
}

internal fun cloudBackoffMillis(attempt: Int): Long =
    (30_000L shl (attempt - 1).coerceIn(0, 5)).coerceAtMost(15 * 60_000L)

/**
 * 云端自动同步调度：仅在前台且本机有身份时运行（令牌缺失会自动登录），本地保存后防抖触发，
 * 每分钟再做一次校正同步；失败按指数退避重试，网络恢复或新的本地保存会立即唤醒等待。
 */
internal class CloudSyncScheduler(
    context: Context,
    private val mutations: Mutex,
    private val identity: CloudIdentityStore,
    private val api: CloudApi,
    private val device: String,
    private val deviceName: String,
    private val strings: AppStrings,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("cloud_sync_scheduler", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val statusFlow = MutableStateFlow(
        CloudSyncStatus(
            phase = if (prefs.getBoolean(KEY_PAUSED, false)) CloudSyncPhase.Paused else CloudSyncPhase.Off,
            message = if (prefs.getBoolean(KEY_PAUSED, false)) strings.get(R.string.cloud_status_paused) else "",
            lastSuccessAt = prefs.getLong(KEY_LAST_SUCCESS, 0L).takeIf { it > 0 },
        ),
    )
    val status: StateFlow<CloudSyncStatus> = statusFlow.asStateFlow()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var workspace: CloudWorkspace? = null
    private var foreground = false
    private var paused = prefs.getBoolean(KEY_PAUSED, false)
    /** 仅存在于本次进程：用户主动退出后不再自动登录，下次启动恢复。 */
    private var manualLogOut = false
    private var attempt = 0
    private var syncJob: Job? = null
    private var pending = false
    private var debounceJob: Job? = null

    init {
        watchNetwork()
        scope.launch {
            while (true) {
                delay(CORRECTION_INTERVAL_MS)
                val phase = statusFlow.value.phase
                if (canRun() && (phase == CloudSyncPhase.Off || phase == CloudSyncPhase.Idle)) requestNow()
            }
        }
    }

    /** 记录目录打开或切换时更新工作区；传 null 表示目录不可用。 */
    fun directory(records: RecordRepository?, attachments: AttachmentStore?) {
        workspace = if (records != null && attachments != null) {
            SyncLibraryWorkspace(
                records,
                SyncLibrary(records, SyncAttachments(attachments, File(appContext.cacheDir, "cloud-sync")), mutations),
            )
        } else {
            null
        }
        if (workspace == null) syncJob?.cancel()
        requestNow()
    }

    fun foreground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        if (value) {
            requestNow()
        } else {
            syncJob?.cancel()
            publish(strings.get(R.string.cloud_status_background))
        }
    }

    fun pause(value: Boolean) {
        paused = value
        prefs.edit().putBoolean(KEY_PAUSED, value).apply()
        if (value) {
            syncJob?.cancel()
            publish(strings.get(R.string.cloud_status_paused), CloudSyncPhase.Paused)
        } else {
            requestNow()
        }
    }

    /** 本地保存后调用；防抖合并短时间内的连续编辑。 */
    fun notifyLocalChange() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            requestNow()
        }
    }

    fun requestNow() {
        pending = true
        if (syncJob?.isActive == true) wake.trySend(Unit) else syncJob = scope.launch { syncUntilSettled() }
    }

    val hasIdentity: Boolean get() = identity.hasIdentity

    val accountId: String? get() = identity.accountId

    fun hasSession(): Boolean = identity.tokens() != null

    /** 用户是否已阅读云同步告知并同意启用。 */
    val noticeAccepted: Boolean get() = prefs.getBoolean(KEY_NOTICE, false)

    fun acceptNotice() {
        prefs.edit().putBoolean(KEY_NOTICE, true).apply()
        requestNow()
    }

    fun createIdentity(): CreatedCloudIdentity =
        identity.create().also {
            manualLogOut = false
            publish(strings.get(R.string.cloud_status_created), CloudSyncPhase.NeedsLogin)
        }

    fun importIdentity(mnemonic: String): CloudIdentity =
        identity.importMnemonic(mnemonic).also {
            manualLogOut = false
            publish(strings.get(R.string.cloud_status_restoring), CloudSyncPhase.NeedsLogin)
        }

    /** 导入助记词后立即尝试登录；登录失败时保留已恢复的身份，由界面提示重试。 */
    suspend fun importAndLogin(mnemonic: String): ImportedIdentity {
        val imported = importIdentity(mnemonic)
        return ImportedIdentity(imported, runCatching { logIn() }.exceptionOrNull())
    }

    fun inspectMnemonic(mnemonic: String): MnemonicValidation = identity.inspectMnemonic(mnemonic)

    fun viewMnemonic(): List<String>? = identity.viewMnemonic()

    val hasMnemonic: Boolean get() = identity.hasMnemonic

    /** 忘记本机身份：私钥与令牌一起删除，云端数据不受影响。 */
    fun forgetIdentity() {
        identity.clearIdentity()
        syncJob?.cancel()
        publish(strings.get(R.string.cloud_status_identity_cleared), CloudSyncPhase.NeedsLogin)
    }

    suspend fun accountInfo(): CloudAccountInfo = manager().account()

    suspend fun sessions(): List<CloudSessionSummary> = manager().sessions()

    suspend fun revokeSession(sessionId: String) = manager().revokeSession(sessionId)

    /** 账户下的设备注册表；旧服务端不支持时抛异常，由调用方回退到会话列表。 */
    suspend fun devices(): List<CloudDeviceSummary> = manager().devices()

    suspend fun removeDevice(deviceId: String) = manager().removeDevice(deviceId)

    suspend fun deleteAccount() {
        manager().deleteAccount()
        syncJob?.cancel()
        publish(strings.get(R.string.cloud_status_account_deleted), CloudSyncPhase.NeedsLogin)
    }

    // ------------------------------------------------------------------ 分享链接

    suspend fun shareStatus(sessionId: String): ShareLinkStatus = manager().shareStatus(sessionId)

    suspend fun shareLinks(): List<ShareSummary> = manager().shareLinks()

    suspend fun createShareLink(sessionId: String): ShareLinkStatus = manager().createShareLink(sessionId)

    suspend fun setShareEnabled(sessionId: String, enabled: Boolean): ShareLinkStatus =
        manager().setShareEnabled(sessionId, enabled)

    suspend fun regenerateShareLink(sessionId: String): ShareLinkStatus =
        manager().regenerateShareLink(sessionId)

    suspend fun fetchSyncedMessages(sessionId: String): SyncedShareContent? =
        manager().fetchSyncedMessages(sessionId)

    /** 退出登录并吊销当前服务端会话；网络不可用时仍完成本地退出。 */
    suspend fun logOutAndRevoke() {
        try {
            manager().logOutRemotely()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // 本地退出优先，忽略远端吊销失败。
        }
        manualLogOut = true
        syncJob?.cancel()
        publish(strings.get(R.string.cloud_status_logged_out), CloudSyncPhase.NeedsLogin)
    }

    suspend fun logIn(): CloudIdentity =
        manager().logIn().also {
            manualLogOut = false
            requestNow()
        }

    private fun manager() =
        CloudSyncManager(workspace, identity, api, device, deviceName, strings) { manualLogOut }

    /** 退出登录：清除令牌并停止重试，本机身份与数据保留。 */
    fun logOut() {
        manualLogOut = true
        identity.clearTokens()
        syncJob?.cancel()
        publish(strings.get(R.string.cloud_status_logged_out), CloudSyncPhase.NeedsLogin)
    }

    fun close() {
        debounceJob?.cancel()
        scope.cancel()
    }

    private suspend fun syncUntilSettled() {
        try {
            while (true) {
                pending = false
                if (!attemptOnce()) return
                if (!pending) return
            }
        } finally {
            syncJob = null
        }
    }

    /** 在退避等待中可被网络恢复或新的本地保存唤醒；成功返回 true。 */
    private suspend fun attemptOnce(): Boolean {
        var waitMillis = 0L
        while (true) {
            if (!canRun()) {
                publishInactive()
                return false
            }
            if (waitMillis > 0) {
                val woken = withTimeoutOrNull(waitMillis) { wake.receive() }
                if (woken != null) {
                    attempt = 0
                    waitMillis = 0
                }
            }
            if (!canRun()) {
                publishInactive()
                return false
            }
            statusFlow.value = statusFlow.value.copy(
                phase = CloudSyncPhase.Syncing,
                message = strings.get(R.string.cloud_status_syncing),
                retryAt = null,
            )
            try {
                val active = workspace
                    ?: throw UserMessageException(R.string.cloud_status_directory_missing)
                CloudSyncManager(active, identity, api, device, deviceName, strings) { manualLogOut }.sync()
                attempt = 0
                val successAt = now()
                prefs.edit().putLong(KEY_LAST_SUCCESS, successAt).apply()
                statusFlow.value = CloudSyncStatus(
                    CloudSyncPhase.Idle,
                    strings.get(R.string.cloud_status_synced),
                    successAt,
                    null,
                )
                return true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("CloudSync", "sync attempt failed", error)
                val failure = cloudFailure(error, strings)
                if (failure.fatal) {
                    if (error is SyncAuthException) identity.clearTokens()
                    statusFlow.value = statusFlow.value.copy(
                        // 格式不兼容与登录无关，保持空闲态并保留明确的更新提示。
                        phase = if (failure.upgradeRequired) CloudSyncPhase.Idle else CloudSyncPhase.NeedsLogin,
                        message = failure.message,
                        retryAt = null,
                        upgradeRequired = failure.upgradeRequired,
                    )
                    return false
                }
                attempt++
                waitMillis = cloudBackoffMillis(attempt)
                statusFlow.value = statusFlow.value.copy(
                    phase = CloudSyncPhase.Waiting,
                    message = failure.message,
                    retryAt = now() + waitMillis,
                )
            }
        }
    }

    private fun canRun(): Boolean =
        foreground && !paused && workspace != null && identity.hasIdentity && !manualLogOut

    private fun publishInactive() {
        when {
            !identity.hasIdentity -> publish(strings.get(R.string.cloud_status_no_identity))
            workspace == null -> publish(strings.get(R.string.cloud_status_directory_missing))
            paused -> publish(strings.get(R.string.cloud_status_paused), CloudSyncPhase.Paused)
            !foreground -> publish(strings.get(R.string.cloud_status_foreground))
            manualLogOut -> publish(strings.get(R.string.cloud_status_logged_out), CloudSyncPhase.NeedsLogin)
            else -> publish(strings.get(R.string.cloud_status_login_required), CloudSyncPhase.NeedsLogin)
        }
    }

    private fun publish(message: String, phase: CloudSyncPhase = CloudSyncPhase.Idle) {
        statusFlow.value = statusFlow.value.copy(phase = phase, message = message)
    }

    private fun watchNetwork() {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            connectivity.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (foreground) requestNow()
                    }
                },
            )
        }
    }

    private companion object {
        const val KEY_PAUSED = "paused"
        const val KEY_LAST_SUCCESS = "last_success"
        const val KEY_NOTICE = "notice_accepted"
        const val DEBOUNCE_MS = 1_500L
        const val CORRECTION_INTERVAL_MS = 60_000L
    }
}