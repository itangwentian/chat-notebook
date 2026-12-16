package com.chatnotebook.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

import com.chatnotebook.app.R
import com.chatnotebook.app.data.AndroidAppStrings
import com.chatnotebook.app.data.LocalizedFormats
import com.chatnotebook.app.data.sync.CloudAccountInfo
import com.chatnotebook.app.data.sync.CloudDeviceSummary
import com.chatnotebook.app.data.sync.CloudSessionSummary
import com.chatnotebook.app.data.sync.CloudSyncPhase
import com.chatnotebook.app.data.sync.CloudSyncScheduler
import com.chatnotebook.app.data.sync.CloudSyncStatus
import com.chatnotebook.app.data.sync.MnemonicValidation
import com.chatnotebook.app.data.sync.cloudFailure
import com.chatnotebook.app.security.BiometricDeviceAuthGate
import com.chatnotebook.app.security.DeviceAuthGate
import com.chatnotebook.app.security.requestDeviceAuth
import com.chatnotebook.app.security.requestMnemonic
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 设备列表可见时的自动刷新间隔，让其他设备的在线状态及时更新。 */
private const val DEVICE_REFRESH_INTERVAL_MS = 15_000L

/** 云端同步面板的展示状态；与调度器解耦，便于 Compose 测试覆盖各阶段。 */
internal data class CloudPanelState(
    val noticeAccepted: Boolean = false,
    val hasIdentity: Boolean = false,
    val hasMnemonic: Boolean = false,
    val loggedIn: Boolean = false,
    val accountId: String? = null,
    val status: CloudSyncStatus = CloudSyncStatus(),
    val account: CloudAccountInfo? = null,
    val sessions: List<CloudSessionSummary> = emptyList(),
    val devices: List<CloudDeviceSummary> = emptyList(),
    val busy: Boolean = false,
    val message: String = "",
    val mnemonic: List<String>? = null,
)

@Composable
internal fun CloudSyncPanel(
    scheduler: CloudSyncScheduler,
    authGate: DeviceAuthGate = rememberDeviceAuthGate(),
) {
    val status by scheduler.status.collectAsState()
    val activity = LocalActivity.current
    val strings = LocalContext.current
    val appStrings = remember(strings) { AndroidAppStrings(strings) }
    val scope = rememberCoroutineScope()
    var noticeAccepted by remember { mutableStateOf(scheduler.noticeAccepted) }
    var hasIdentity by remember { mutableStateOf(scheduler.hasIdentity) }
    var loggedIn by remember { mutableStateOf(scheduler.hasSession()) }
    var account by remember { mutableStateOf<CloudAccountInfo?>(null) }
    var sessions by remember { mutableStateOf(emptyList<CloudSessionSummary>()) }
    var devices by remember { mutableStateOf(emptyList<CloudDeviceSummary>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var mnemonic by remember { mutableStateOf<List<String>?>(null) }

    fun failed(error: Throwable) {
        val failure = cloudFailure(error, appStrings)
        message = failure.message
        if (failure.fatal) {
            loggedIn = false
            account = null
            sessions = emptyList()
            devices = emptyList()
        }
    }

    val refresh: () -> Unit = {
        if (loggedIn) scope.launch {
            busy = true
            runCatching { scheduler.accountInfo() }.onSuccess { account = it }.onFailure { failed(it) }
            runCatching { scheduler.sessions() }.onSuccess { sessions = it }.onFailure { failed(it) }
            // 旧服务端没有设备接口：失败时回退到会话聚合展示。
            runCatching { scheduler.devices() }.onSuccess { devices = it }
            busy = false
        }
    }
    // 自动登录在后台完成，同步状态变化时同步面板的登录态。
    LaunchedEffect(status.phase) {
        val session = scheduler.hasSession()
        if (!session && loggedIn) {
            loggedIn = false
            account = null
            sessions = emptyList()
            devices = emptyList()
        } else if (session && !loggedIn && status.phase != CloudSyncPhase.NeedsLogin) {
            loggedIn = true
        }
    }
    LaunchedEffect(loggedIn) { refresh() }
    // 面板可见期间定时刷新设备列表；另一台设备退出登录或超时后无需手动刷新即可看到离线。
    LaunchedEffect(loggedIn) {
        if (!loggedIn) return@LaunchedEffect
        while (true) {
            delay(DEVICE_REFRESH_INTERVAL_MS)
            runCatching { scheduler.devices() }.onSuccess { devices = it }
        }
    }

    CloudSyncSection(
        state = CloudPanelState(
            noticeAccepted = noticeAccepted,
            hasIdentity = hasIdentity,
            hasMnemonic = scheduler.hasMnemonic,
            loggedIn = loggedIn,
            accountId = scheduler.accountId,
            status = status,
            account = account,
            sessions = sessions,
            devices = devices,
            busy = busy,
            message = message,
            mnemonic = mnemonic,
        ),
        onAcceptNotice = {
            scheduler.acceptNotice()
            noticeAccepted = true
        },
        onCreateIdentity = {
            busy = true
            runCatching { scheduler.createIdentity() }
                .onSuccess {
                    hasIdentity = true
                    mnemonic = it.words
                    message = strings.getString(R.string.cloud_identity_created)
                }
                .onFailure { failed(it) }
            busy = false
        },
        onImportIdentity = { text ->
            scope.launch {
                busy = true
                runCatching {
                    withContext(Dispatchers.Default) { scheduler.importAndLogin(text) }
                }.onSuccess { result ->
                    hasIdentity = true
                    val loginError = result.loginError
                    if (loginError == null) {
                        loggedIn = true
                        message = strings.getString(R.string.cloud_identity_restored)
                    } else {
                        message = strings.getString(
                            R.string.cloud_identity_restored_login_failed,
                            cloudFailure(loginError, appStrings).message,
                        )
                    }
                }.onFailure {
                    message = strings.getString(
                        R.string.cloud_import_failed,
                        it.message ?: strings.getString(R.string.cloud_mnemonic_invalid),
                    )
                }
                busy = false
            }
        },
        inspectMnemonic = scheduler::inspectMnemonic,
        onViewMnemonic = {
            scope.launch {
                val access = requestMnemonic(
                    gate = authGate,
                    activity = activity,
                    hasMnemonic = scheduler.hasMnemonic,
                    strings = appStrings,
                    load = scheduler::viewMnemonic,
                )
                access.message?.let { message = it }
                access.words?.let { mnemonic = it }
            }
        },
        onDismissMnemonic = { mnemonic = null },
        onLogIn = {
            scope.launch {
                busy = true
                runCatching { scheduler.logIn() }
                    .onSuccess {
                        loggedIn = true
                        message = strings.getString(R.string.cloud_logged_in)
                    }
                    .onFailure { failed(it) }
                busy = false
            }
        },
        onLogOut = {
            scope.launch {
                busy = true
                scheduler.logOutAndRevoke()
                loggedIn = false
                account = null
                sessions = emptyList()
                devices = emptyList()
                busy = false
            }
        },
        onForgetIdentity = {
            scheduler.forgetIdentity()
            hasIdentity = false
            loggedIn = false
            account = null
            sessions = emptyList()
            devices = emptyList()
            mnemonic = null
        },
        onTogglePause = { scheduler.pause(status.phase != CloudSyncPhase.Paused) },
        onSyncNow = { scheduler.requestNow() },
        onRefreshAccount = refresh,
        onRevokeSessions = { ids ->
            scope.launch {
                busy = true
                ids.forEach { id ->
                    runCatching { scheduler.revokeSession(id) }.onFailure { failed(it) }
                }
                runCatching { scheduler.sessions() }.onSuccess { sessions = it }
                busy = false
            }
        },
        onRemoveDevice = { deviceId ->
            scope.launch {
                busy = true
                runCatching { scheduler.removeDevice(deviceId) }
                    .onSuccess { message = strings.getString(R.string.cloud_device_removed) }
                    .onFailure { failed(it) }
                runCatching { scheduler.sessions() }.onSuccess { sessions = it }
                runCatching { scheduler.devices() }.onSuccess { devices = it }
                busy = false
            }
        },
        onDeleteAccount = {
            scope.launch {
                val decision = requestDeviceAuth(authGate, activity)
                decision.message?.let { message = it }
                if (!decision.allowed) return@launch
                busy = true
                runCatching { scheduler.deleteAccount() }
                    .onSuccess {
                        hasIdentity = false
                        loggedIn = false
                        account = null
                        sessions = emptyList()
                        devices = emptyList()
                        message = strings.getString(R.string.cloud_account_deleted)
                    }
                    .onFailure { failed(it) }
                busy = false
            }
        },
    )
}

@Composable
private fun rememberDeviceAuthGate(): DeviceAuthGate {
    val context = LocalContext.current.applicationContext
    return remember(context) { BiometricDeviceAuthGate(context) }
}

@Composable
internal fun CloudSyncSection(
    state: CloudPanelState,
    onAcceptNotice: () -> Unit,
    onCreateIdentity: () -> Unit,
    onImportIdentity: (String) -> Unit,
    inspectMnemonic: (String) -> MnemonicValidation,
    onViewMnemonic: () -> Unit,
    onDismissMnemonic: () -> Unit,
    onLogIn: () -> Unit,
    onLogOut: () -> Unit,
    onForgetIdentity: () -> Unit,
    onTogglePause: () -> Unit,
    onSyncNow: () -> Unit,
    onRefreshAccount: () -> Unit,
    onRevokeSessions: (List<String>) -> Unit,
    onRemoveDevice: (String) -> Unit,
    onDeleteAccount: () -> Unit,
) {
    var dialog by remember { mutableStateOf<CloudDialog?>(null) }
    var pendingRevoke by remember { mutableStateOf<DeviceSessionGroup?>(null) }
    var pendingRemove by remember { mutableStateOf<CloudDeviceSummary?>(null) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("cloud_section"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.cloud_sync_title), style = MaterialTheme.typography.titleMedium)
            when {
                !state.noticeAccepted -> CloudNotice(onAcceptNotice)
                !state.hasIdentity -> CloudNoIdentity(
                    onCreate = { dialog = CloudDialog.Create },
                    onImport = { dialog = CloudDialog.Import },
                )
                !state.loggedIn -> CloudLoggedOut(
                    state = state,
                    onLogIn = onLogIn,
                    onViewMnemonic = onViewMnemonic,
                    onForget = { dialog = CloudDialog.Forget },
                )
                else -> CloudLoggedIn(
                    state = state,
                    onSyncNow = onSyncNow,
                    onTogglePause = onTogglePause,
                    onRefresh = onRefreshAccount,
                    onRevoke = { pendingRevoke = it },
                    onRemoveDevice = { pendingRemove = it },
                    onViewMnemonic = onViewMnemonic,
                    onLogOut = { dialog = CloudDialog.Logout },
                    onDelete = { dialog = CloudDialog.Delete },
                )
            }
            if (state.message.isNotBlank()) {
                Text(state.message, Modifier.testTag("cloud_message"))
            }
            if (state.busy) Text(stringResource(R.string.cloud_busy), Modifier.testTag("cloud_busy"))
        }
    }

    when (dialog) {
        CloudDialog.Create -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.cloud_create_dialog_title)) },
            text = {
                Text(stringResource(R.string.cloud_create_dialog_body))
            },
            confirmButton = {
                TextButton(
                    onClick = { dialog = null; onCreateIdentity() },
                    modifier = Modifier.testTag("cloud_confirm_create"),
                ) { Text(stringResource(R.string.cloud_create_confirm)) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
        )
        CloudDialog.Import -> ImportMnemonicDialog(
            inspect = inspectMnemonic,
            onDismiss = { dialog = null },
            onConfirm = { text -> dialog = null; onImportIdentity(text) },
        )
        CloudDialog.Logout -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.cloud_logout_dialog_title)) },
            text = { Text(stringResource(R.string.cloud_logout_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = { dialog = null; onLogOut() },
                    modifier = Modifier.testTag("cloud_confirm_logout"),
                ) { Text(stringResource(R.string.cloud_logout_action)) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
        )
        CloudDialog.Forget -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.cloud_forget_dialog_title)) },
            text = { Text(stringResource(R.string.cloud_forget_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = { dialog = null; onForgetIdentity() },
                    modifier = Modifier.testTag("cloud_confirm_forget"),
                ) { Text(stringResource(R.string.cloud_forget_confirm)) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
        )
        CloudDialog.Delete -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.cloud_delete_dialog_title)) },
            text = { Text(stringResource(R.string.cloud_delete_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = { dialog = null; onDeleteAccount() },
                    modifier = Modifier.testTag("cloud_confirm_delete"),
                ) { Text(stringResource(R.string.cloud_delete_confirm)) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
        )
        null -> Unit
    }

    state.mnemonic?.let { words -> MnemonicDialog(words, onDismissMnemonic) }

    val revoke = pendingRevoke
    if (revoke != null) {
        val ids = revoke.revocableSessions.map { it.id }
        AlertDialog(
            onDismissRequest = { pendingRevoke = null },
            title = {
                Text(
                    stringResource(
                        if (revoke.current) {
                            R.string.cloud_revoke_title_old
                        } else {
                            R.string.cloud_revoke_title_device
                        },
                    ),
                )
            },
            text = {
                Text(
                    if (revoke.current) {
                        stringResource(R.string.cloud_revoke_body_old, revoke.label, ids.size)
                    } else {
                        stringResource(R.string.cloud_revoke_body_device, revoke.label, ids.size)
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { pendingRevoke = null; onRevokeSessions(ids) },
                    modifier = Modifier.testTag("cloud_confirm_revoke"),
                ) {
                    Text(
                        stringResource(
                            if (revoke.current) {
                                R.string.cloud_revoke_confirm_old
                            } else {
                                R.string.cloud_revoke_confirm_device
                            },
                        ),
                    )
                }
            },
            dismissButton = { TextButton(onClick = { pendingRevoke = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    val remove = pendingRemove
    if (remove != null) {
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text(stringResource(R.string.cloud_remove_dialog_title)) },
            text = {
                Text(stringResource(R.string.cloud_remove_dialog_body, deviceLabel(remove)))
            },
            confirmButton = {
                TextButton(
                    onClick = { pendingRemove = null; onRemoveDevice(remove.deviceId) },
                    modifier = Modifier.testTag("cloud_confirm_remove_device"),
                ) { Text(stringResource(R.string.cloud_remove_confirm)) }
            },
            dismissButton = { TextButton(onClick = { pendingRemove = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun CloudNotice(onAccept: () -> Unit) {
    Text(stringResource(R.string.cloud_notice_body_one))
    Text(stringResource(R.string.cloud_notice_body_two))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onAccept, modifier = Modifier.testTag("cloud_accept_notice")) {
            Text(stringResource(R.string.cloud_notice_accept))
        }
        TextButton(onClick = {}) { Text(stringResource(R.string.cloud_notice_later)) }
    }
}

@Composable
private fun CloudNoIdentity(onCreate: () -> Unit, onImport: () -> Unit) {
    Text(stringResource(R.string.cloud_no_identity_body))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onCreate, modifier = Modifier.testTag("cloud_create_identity")) {
            Text(stringResource(R.string.cloud_create_new))
        }
        TextButton(onClick = onImport, modifier = Modifier.testTag("cloud_import_identity")) {
            Text(stringResource(R.string.cloud_import_mnemonic))
        }
    }
}

@Composable
private fun CloudLoggedOut(
    state: CloudPanelState,
    onLogIn: () -> Unit,
    onViewMnemonic: () -> Unit,
    onForget: () -> Unit,
) {
    Text(stringResource(R.string.cloud_logged_out_body))
    MnemonicNotice(state.hasMnemonic)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onLogIn, modifier = Modifier.testTag("cloud_login")) {
            Text(stringResource(R.string.cloud_login))
        }
        TextButton(
            onClick = onViewMnemonic,
            enabled = state.hasMnemonic,
            modifier = Modifier.testTag("cloud_view_mnemonic"),
        ) { Text(stringResource(R.string.cloud_view_mnemonic)) }
        TextButton(onClick = onForget, modifier = Modifier.testTag("cloud_forget_identity")) {
            Text(stringResource(R.string.cloud_forget_local))
        }
    }
}

/** 旧身份没有助记词，无法导出；换机或清除数据后将失去该账户。 */
@Composable
private fun MnemonicNotice(hasMnemonic: Boolean) {
    if (!hasMnemonic) {
        Text(
            stringResource(R.string.cloud_legacy_no_mnemonic),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun CloudLoggedIn(
    state: CloudPanelState,
    onSyncNow: () -> Unit,
    onTogglePause: () -> Unit,
    onRefresh: () -> Unit,
    onRevoke: (DeviceSessionGroup) -> Unit,
    onRemoveDevice: (CloudDeviceSummary) -> Unit,
    onViewMnemonic: () -> Unit,
    onLogOut: () -> Unit,
    onDelete: () -> Unit,
) {
    val groups = groupSessionsByDevice(state.sessions)
    Text(cloudStatusLine(state.status), Modifier.testTag("cloud_status"))
    state.status.lastSuccessAt?.let {
        Text(stringResource(R.string.cloud_last_success, formatDate(it)), Modifier.testTag("cloud_last_success"))
    }
    state.status.retryAt?.let { Text(stringResource(R.string.cloud_retry_at, formatDate(it))) }
    state.account?.let { account ->
        Text(
            stringResource(
                R.string.cloud_usage,
                formatBytes(account.usageBytes),
                formatBytes(account.quotas.accountBytes),
            ),
        )
        Text(
            if (state.devices.isEmpty()) {
                val count = if (groups.isEmpty()) account.activeSessions else groups.size
                stringResource(R.string.cloud_active_devices, count)
            } else {
                stringResource(
                    R.string.cloud_active_devices_online,
                    state.devices.count { it.online },
                    state.devices.size,
                )
            },
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onSyncNow, modifier = Modifier.testTag("cloud_sync_now")) {
            Text(stringResource(R.string.cloud_sync_now))
        }
        TextButton(onClick = onTogglePause, modifier = Modifier.testTag("cloud_pause")) {
            Text(
                stringResource(
                    if (state.status.phase == CloudSyncPhase.Paused) R.string.cloud_resume else R.string.cloud_pause,
                ),
            )
        }
        TextButton(onClick = onRefresh, modifier = Modifier.testTag("cloud_refresh")) {
            Text(stringResource(R.string.cloud_refresh_usage))
        }
    }
    Text(stringResource(R.string.cloud_logged_in_devices), style = MaterialTheme.typography.titleSmall)
    when {
        state.devices.isNotEmpty() -> state.devices.forEach { device ->
            val currentGroup = groups.firstOrNull { it.current }
            DeviceRow(
                label = deviceLabel(device) + if (device.current) stringResource(R.string.cloud_current_device) else "",
                subtitle = stringResource(
                    R.string.cloud_device_status,
                    stringResource(if (device.online) R.string.cloud_online else R.string.cloud_offline),
                    stringResource(R.string.cloud_active_at, formatDate(device.lastSeenAt)),
                ),
                action = when {
                    device.current -> currentGroup?.revocableSessions?.isNotEmpty() == true
                    else -> true
                },
                actionLabel = stringResource(
                    if (device.current) R.string.cloud_revoke_confirm_old else R.string.cloud_remove_confirm,
                ),
                onAction = {
                    if (device.current) currentGroup?.let(onRevoke) else onRemoveDevice(device)
                },
            )
        }
        groups.isNotEmpty() -> groups.forEach { group ->
            val label = groupLabel(group.label)
            DeviceRow(
                label = if (group.current) label + stringResource(R.string.cloud_current_device) else label,
                subtitle = stringResource(R.string.cloud_active_at, formatDate(group.lastActiveAt)),
                action = (group.current && group.revocableSessions.isNotEmpty()) || !group.current,
                actionLabel = stringResource(
                    if (group.current) R.string.cloud_revoke_confirm_old else R.string.cloud_revoke_confirm_device,
                ),
                onAction = { onRevoke(group) },
            )
        }
        else -> Text(stringResource(R.string.cloud_no_devices))
    }
    MnemonicNotice(state.hasMnemonic)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(
            onClick = onViewMnemonic,
            enabled = state.hasMnemonic,
            modifier = Modifier.testTag("cloud_view_mnemonic"),
        ) { Text(stringResource(R.string.cloud_view_mnemonic)) }
        TextButton(onClick = onLogOut, modifier = Modifier.testTag("cloud_logout")) {
            Text(stringResource(R.string.cloud_logout_action))
        }
        TextButton(onClick = onDelete, modifier = Modifier.testTag("cloud_delete_account")) {
            Text(stringResource(R.string.cloud_delete_confirm))
        }
    }
}

@Composable
private fun DeviceRow(
    label: String,
    subtitle: String,
    action: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(label)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        if (action) TextButton(onClick = onAction) { Text(actionLabel) }
    }
}

@Composable
private fun deviceLabel(device: CloudDeviceSummary): String =
    device.name?.trim()?.takeIf { it.isNotEmpty() } ?: device.platform ?: device.deviceId.take(8)

@Composable
private fun groupLabel(label: String): String =
    if (label == UNKNOWN_DEVICE_LABEL) stringResource(R.string.cloud_unknown_device) else label

@Composable
private fun ImportMnemonicDialog(
    inspect: (String) -> MnemonicValidation,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val validation = remember(text) { inspect(text) }
    val showError = text.isNotBlank() && !validation.valid
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cloud_import_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.cloud_import_body))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.cloud_import_label)) },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth().testTag("cloud_mnemonic_text"),
                )
                Text(
                    stringResource(R.string.cloud_import_count, validation.wordCount),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("cloud_mnemonic_count"),
                )
                if (showError) {
                    Text(
                        validation.error.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("cloud_mnemonic_error"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text) },
                enabled = validation.valid,
                modifier = Modifier.testTag("cloud_confirm_import"),
            ) { Text(stringResource(R.string.cloud_import_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun MnemonicDialog(words: List<String>, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.cloud_mnemonic_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.cloud_mnemonic_dialog_body))
                words.chunked(3).forEachIndexed { rowIndex, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEachIndexed { columnIndex, word ->
                            val index = rowIndex * 3 + columnIndex + 1
                            Text(
                                "$index. $word",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f).testTag("mnemonic_word_$index"),
                            )
                        }
                    }
                }
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(words.joinToString(" ")))
                        copied = true
                    },
                    modifier = Modifier.testTag("mnemonic_copy"),
                ) {
                    Text(
                        stringResource(
                            if (copied) R.string.cloud_copied else R.string.cloud_copy_mnemonic,
                        ),
                    )
                }
                Text(stringResource(R.string.cloud_copy_hint), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = confirmed,
                        onCheckedChange = { confirmed = it },
                        modifier = Modifier.testTag("mnemonic_confirmed"),
                    )
                    Text(stringResource(R.string.cloud_mnemonic_confirmed))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                enabled = confirmed,
                modifier = Modifier.testTag("mnemonic_done"),
            ) { Text(stringResource(R.string.cloud_done)) }
        },
    )
}

private enum class CloudDialog { Create, Import, Logout, Forget, Delete }

/** 同一台设备重复登录产生的多个会话在列表中合并为一条。 */
internal data class DeviceSessionGroup(
    val label: String,
    val sessions: List<CloudSessionSummary>,
) {
    val current: Boolean get() = sessions.any { it.current }
    val lastActiveAt: Long get() = sessions.maxOf { it.lastActiveAt }
    val revocableSessions: List<CloudSessionSummary> get() = sessions.filterNot { it.current }
}

internal fun groupSessionsByDevice(sessions: List<CloudSessionSummary>): List<DeviceSessionGroup> {
    val grouped = LinkedHashMap<String, MutableList<CloudSessionSummary>>()
    sessions.forEach { session ->
        // 稳定设备码优先，避免同型号同名的两台设备被合并成一行。
        val key = session.deviceId?.trim()?.takeIf { it.isNotEmpty() }
            ?: session.deviceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: session.platform
            ?: session.id
        grouped.getOrPut(key) { mutableListOf() }.add(session)
    }
    return grouped.values.map { members ->
        DeviceSessionGroup(
            label = members.first().let { it.deviceName ?: it.platform ?: UNKNOWN_DEVICE_LABEL },
            sessions = members.sortedByDescending { it.lastActiveAt },
        )
    }
}

/** 会话缺少设备信息时使用的占位标签，界面展示时再按当前语言替换。 */
internal const val UNKNOWN_DEVICE_LABEL = "\u0000unknown-device"

@Composable
private fun cloudStatusLine(status: CloudSyncStatus): String = when (status.phase) {
    CloudSyncPhase.Off -> stringResource(R.string.cloud_phase_off)
    CloudSyncPhase.Idle -> status.message.ifBlank { stringResource(R.string.cloud_phase_waiting) }
    CloudSyncPhase.Syncing -> stringResource(R.string.cloud_phase_syncing)
    CloudSyncPhase.Waiting -> status.message.ifBlank { stringResource(R.string.cloud_phase_waiting_retry) }
    CloudSyncPhase.Paused -> stringResource(R.string.cloud_phase_paused)
    CloudSyncPhase.NeedsLogin -> status.message.ifBlank { stringResource(R.string.cloud_phase_needs_login) }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatDate(millis: Long): String =
    LocalizedFormats.formatDateTime(millis, ZoneId.systemDefault())