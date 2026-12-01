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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.chatnotebook.app.data.sync.CLOUD_SYNC_SERVER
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
import java.text.DateFormat
import java.util.Date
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
        message = cloudFailure(error).message
        if (cloudFailure(error).fatal) {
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
                    message = "已创建云端身份，请抄写并离线保存 12 个助记词"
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
                        message = "已恢复云端身份并登录"
                    } else {
                        message = "身份已恢复，但登录失败：${cloudFailure(loginError).message}；可稍后手动登录"
                    }
                }.onFailure { message = "导入失败：${it.message ?: "助记词不正确"}" }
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
                        message = "已登录云端"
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
                    .onSuccess { message = "已移除该设备" }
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
                        message = "云端账户已删除，本机笔记保留"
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
            Text("云端同步", style = MaterialTheme.typography.titleMedium)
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
            if (state.busy) Text("处理中…", Modifier.testTag("cloud_busy"))
        }
    }

    when (dialog) {
        CloudDialog.Create -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("创建云端身份？") },
            text = {
                Text("将生成 12 个英文助记词，并由它派生本机专用的 P-256 密钥。助记词是恢复账户的唯一凭据，请按顺序抄写并离线保存；丢失后无法找回账户，但不影响本机笔记与附件。")
            },
            confirmButton = {
                TextButton(
                    onClick = { dialog = null; onCreateIdentity() },
                    modifier = Modifier.testTag("cloud_confirm_create"),
                ) { Text("创建身份") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } },
        )
        CloudDialog.Import -> ImportMnemonicDialog(
            inspect = inspectMnemonic,
            onDismiss = { dialog = null },
            onConfirm = { text -> dialog = null; onImportIdentity(text) },
        )
        CloudDialog.Logout -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("退出云端登录？") },
            text = { Text("将清除本机令牌并停止自动同步，本机笔记与云端身份保留，可随时重新登录。") },
            confirmButton = {
                TextButton(
                    onClick = { dialog = null; onLogOut() },
                    modifier = Modifier.testTag("cloud_confirm_logout"),
                ) { Text("退出登录") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } },
        )
        CloudDialog.Forget -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("清除本机云端身份？") },
            text = { Text("将删除本机保存的私钥、助记词与令牌。若尚未抄写助记词，将永久失去该云端账户的访问权，但云端已同步的笔记不会被删除。本机笔记与附件不受影响，仍可离线使用。") },
            confirmButton = {
                TextButton(
                    onClick = { dialog = null; onForgetIdentity() },
                    modifier = Modifier.testTag("cloud_confirm_forget"),
                ) { Text("清除身份") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } },
        )
        CloudDialog.Delete -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("删除云端账户？") },
            text = { Text("将重新挑战签名并删除服务器上的全部笔记与登录设备。本机笔记保留，但此操作不可撤销。") },
            confirmButton = {
                TextButton(
                    onClick = { dialog = null; onDeleteAccount() },
                    modifier = Modifier.testTag("cloud_confirm_delete"),
                ) { Text("删除云端账户") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } },
        )
        null -> Unit
    }

    state.mnemonic?.let { words -> MnemonicDialog(words, onDismissMnemonic) }

    val revoke = pendingRevoke
    if (revoke != null) {
        val ids = revoke.revocableSessions.map { it.id }
        AlertDialog(
            onDismissRequest = { pendingRevoke = null },
            title = { Text(if (revoke.current) "清理旧登录？" else "退出该设备？") },
            text = {
                Text(
                    if (revoke.current) {
                        "将立即吊销「${revoke.label}」的 ${ids.size} 个旧登录会话，保留当前登录。"
                    } else {
                        "将立即吊销「${revoke.label}」的 ${ids.size} 个登录会话，此操作不可撤销。"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { pendingRevoke = null; onRevokeSessions(ids) },
                    modifier = Modifier.testTag("cloud_confirm_revoke"),
                ) { Text(if (revoke.current) "清理旧登录" else "退出该设备") }
            },
            dismissButton = { TextButton(onClick = { pendingRevoke = null }) { Text("取消") } },
        )
    }

    val remove = pendingRemove
    if (remove != null) {
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text("移除设备？") },
            text = {
                Text(
                    "将从云端设备列表移除「${deviceLabel(remove)}」并吊销其全部登录会话。" +
                        "该设备的局域网同步依赖同一私钥，移除后仍可能在局域网内与你同步。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { pendingRemove = null; onRemoveDevice(remove.deviceId) },
                    modifier = Modifier.testTag("cloud_confirm_remove_device"),
                ) { Text("移除设备") }
            },
            dismissButton = { TextButton(onClick = { pendingRemove = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun CloudNotice(onAccept: () -> Unit) {
    Text("云端同步把笔记文字保存到 $CLOUD_SYNC_SERVER，用于多设备同步。只同步文字，不上传图片与语音。开启后随保存自动同步，并每分钟校正一次。")
    Text("账户由本机生成的密钥标识，没有邮箱和密码；私钥只保存在本机。12 个助记词与私钥丢失后无法找回云端账户，但不影响本机笔记与附件。本地数据安全由你自行负责。")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onAccept, modifier = Modifier.testTag("cloud_accept_notice")) {
            Text("了解并启用")
        }
        TextButton(onClick = {}) { Text("暂不启用") }
    }
}

@Composable
private fun CloudNoIdentity(onCreate: () -> Unit, onImport: () -> Unit) {
    Text("尚未创建云端身份。创建后会生成一对只属于你的密钥，可在多台设备登录同一账户。")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onCreate, modifier = Modifier.testTag("cloud_create_identity")) {
            Text("创建新身份")
        }
        TextButton(onClick = onImport, modifier = Modifier.testTag("cloud_import_identity")) {
            Text("导入助记词")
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
    Text("账户 ${maskAccountId(state.accountId)}", Modifier.testTag("cloud_account_id"))
    Text("已创建身份，尚未登录云端。登录后才能同步笔记。")
    MnemonicNotice(state.hasMnemonic)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onLogIn, modifier = Modifier.testTag("cloud_login")) { Text("登录云端") }
        TextButton(
            onClick = onViewMnemonic,
            enabled = state.hasMnemonic,
            modifier = Modifier.testTag("cloud_view_mnemonic"),
        ) { Text("查看助记词") }
        TextButton(onClick = onForget, modifier = Modifier.testTag("cloud_forget_identity")) {
            Text("清除本机身份")
        }
    }
}

/** 旧身份没有助记词，无法导出；换机或清除数据后将失去该账户。 */
@Composable
private fun MnemonicNotice(hasMnemonic: Boolean) {
    if (!hasMnemonic) {
        Text(
            "当前身份创建于助记词功能之前，无法查看或导出助记词；换机或清除本机数据后将无法找回该云端账户。",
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
    Text("账户 ${state.account?.accountId ?: maskAccountId(state.accountId)}", Modifier.testTag("cloud_account_id"))
    Text("服务器 $CLOUD_SYNC_SERVER")
    Text(cloudStatusLine(state.status), Modifier.testTag("cloud_status"))
    state.status.lastSuccessAt?.let {
        Text("最近成功同步 ${formatDate(it)}", Modifier.testTag("cloud_last_success"))
    }
    state.status.retryAt?.let { Text("预计 ${formatDate(it)} 重试") }
    state.account?.let { account ->
        Text("云端用量 ${formatBytes(account.usageBytes)} / ${formatBytes(account.quotas.accountBytes)}")
        Text(
            if (state.devices.isEmpty()) {
                val count = if (groups.isEmpty()) account.activeSessions else groups.size
                "活跃设备 $count 台"
            } else {
                "活跃设备 ${state.devices.count { it.online }} / ${state.devices.size} 台"
            },
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onSyncNow, modifier = Modifier.testTag("cloud_sync_now")) { Text("立即同步") }
        TextButton(onClick = onTogglePause, modifier = Modifier.testTag("cloud_pause")) {
            Text(if (state.status.phase == CloudSyncPhase.Paused) "继续同步" else "暂停同步")
        }
        TextButton(onClick = onRefresh, modifier = Modifier.testTag("cloud_refresh")) { Text("刷新用量") }
    }
    Text("已登录设备", style = MaterialTheme.typography.titleSmall)
    when {
        state.devices.isNotEmpty() -> state.devices.forEach { device ->
            val currentGroup = groups.firstOrNull { it.current }
            DeviceRow(
                label = deviceLabel(device) + if (device.current) "（当前设备）" else "",
                subtitle = "${if (device.online) "在线" else "离线"} · 最近活跃 ${formatDate(device.lastSeenAt)}",
                action = when {
                    device.current -> currentGroup?.revocableSessions?.isNotEmpty() == true
                    else -> true
                },
                actionLabel = if (device.current) "清理旧登录" else "移除设备",
                onAction = {
                    if (device.current) currentGroup?.let(onRevoke) else onRemoveDevice(device)
                },
            )
        }
        groups.isNotEmpty() -> groups.forEach { group ->
            DeviceRow(
                label = if (group.current) "${group.label}（当前设备）" else group.label,
                subtitle = "最近活跃 ${formatDate(group.lastActiveAt)}",
                action = (group.current && group.revocableSessions.isNotEmpty()) || !group.current,
                actionLabel = if (group.current) "清理旧登录" else "退出该设备",
                onAction = { onRevoke(group) },
            )
        }
        else -> Text("暂未获取到设备列表")
    }
    MnemonicNotice(state.hasMnemonic)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(
            onClick = onViewMnemonic,
            enabled = state.hasMnemonic,
            modifier = Modifier.testTag("cloud_view_mnemonic"),
        ) { Text("查看助记词") }
        TextButton(onClick = onLogOut, modifier = Modifier.testTag("cloud_logout")) { Text("退出登录") }
        TextButton(onClick = onDelete, modifier = Modifier.testTag("cloud_delete_account")) {
            Text("删除云端账户")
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

private fun deviceLabel(device: CloudDeviceSummary): String =
    device.name?.trim()?.takeIf { it.isNotEmpty() } ?: device.platform ?: device.deviceId.take(8)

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
        title = { Text("导入助记词") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("输入或粘贴 12 个英文单词，用空格或换行分隔。导入会替换本机当前身份并自动登录，本机笔记与附件不受影响。")
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("12 个助记词") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth().testTag("cloud_mnemonic_text"),
                )
                Text(
                    "已识别 ${validation.wordCount}/12 个单词",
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
            ) { Text("导入并登录") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun MnemonicDialog(words: List<String>, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("抄写助记词") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("这 12 个单词是恢复云端账户的唯一凭据。请按顺序抄写到离线位置，不要截图或发送给他人。")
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
                ) { Text(if (copied) "已复制" else "复制助记词") }
                Text("复制后请及时清空剪贴板。", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = confirmed,
                        onCheckedChange = { confirmed = it },
                        modifier = Modifier.testTag("mnemonic_confirmed"),
                    )
                    Text("我已按顺序抄写并离线保存")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                enabled = confirmed,
                modifier = Modifier.testTag("mnemonic_done"),
            ) { Text("完成") }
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
        val key = session.deviceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: session.platform
            ?: session.id
        grouped.getOrPut(key) { mutableListOf() }.add(session)
    }
    return grouped.values.map { members ->
        DeviceSessionGroup(
            label = members.first().let { it.deviceName ?: it.platform ?: "未知设备" },
            sessions = members.sortedByDescending { it.lastActiveAt },
        )
    }
}

internal fun maskAccountId(accountId: String?): String {
    if (accountId.isNullOrBlank()) return "—"
    return if (accountId.length <= 16) "…" else "${accountId.take(8)}…${accountId.takeLast(8)}"
}

private fun cloudStatusLine(status: CloudSyncStatus): String = when (status.phase) {
    CloudSyncPhase.Off -> "云端同步未启用"
    CloudSyncPhase.Idle -> status.message.ifBlank { "等待同步" }
    CloudSyncPhase.Syncing -> "正在同步…"
    CloudSyncPhase.Waiting -> status.message.ifBlank { "等待重试" }
    CloudSyncPhase.Paused -> "已暂停云端同步"
    CloudSyncPhase.NeedsLogin -> status.message.ifBlank { "需要重新登录" }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatDate(millis: Long): String = DateFormat.getDateTimeInstance().format(Date(millis))