package com.chatnotebook.app.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.chatnotebook.app.data.sync.CLOUD_SYNC_SERVER
import com.chatnotebook.app.data.sync.CloudAccountInfo
import com.chatnotebook.app.data.sync.CloudCrypto
import com.chatnotebook.app.data.sync.CloudDeviceSummary
import com.chatnotebook.app.data.sync.CloudSessionSummary
import com.chatnotebook.app.data.sync.CloudSyncPhase
import com.chatnotebook.app.data.sync.CloudSyncScheduler
import com.chatnotebook.app.data.sync.CloudSyncStatus
import com.chatnotebook.app.data.sync.PairingQr
import com.chatnotebook.app.data.sync.cloudFailure
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class RecoveryExport(val json: String, val qr: String)

/** 云端同步面板的展示状态；与调度器解耦，便于 Compose 测试覆盖各阶段。 */
internal data class CloudPanelState(
    val noticeAccepted: Boolean = false,
    val hasIdentity: Boolean = false,
    val loggedIn: Boolean = false,
    val accountId: String? = null,
    val status: CloudSyncStatus = CloudSyncStatus(),
    val account: CloudAccountInfo? = null,
    val sessions: List<CloudSessionSummary> = emptyList(),
    val devices: List<CloudDeviceSummary> = emptyList(),
    val busy: Boolean = false,
    val message: String = "",
    val recovery: RecoveryExport? = null,
)

@Composable
internal fun CloudSyncPanel(scheduler: CloudSyncScheduler) {
    val status by scheduler.status.collectAsState()
    val scope = rememberCoroutineScope()
    var noticeAccepted by remember { mutableStateOf(scheduler.noticeAccepted) }
    var hasIdentity by remember { mutableStateOf(scheduler.hasIdentity) }
    var loggedIn by remember { mutableStateOf(scheduler.hasSession()) }
    var account by remember { mutableStateOf<CloudAccountInfo?>(null) }
    var sessions by remember { mutableStateOf(emptyList<CloudSessionSummary>()) }
    var devices by remember { mutableStateOf(emptyList<CloudDeviceSummary>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var recovery by remember { mutableStateOf<RecoveryExport?>(null) }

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

    CloudSyncSection(
        state = CloudPanelState(
            noticeAccepted = noticeAccepted,
            hasIdentity = hasIdentity,
            loggedIn = loggedIn,
            accountId = scheduler.accountId,
            status = status,
            account = account,
            sessions = sessions,
            devices = devices,
            busy = busy,
            message = message,
            recovery = recovery,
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
                    message = "已创建云端身份，请立即导出恢复文件并离线保存"
                }
                .onFailure { failed(it) }
            busy = false
        },
        onImportIdentity = { text, password ->
            scope.launch {
                busy = true
                runCatching {
                    val file = CloudCrypto.decodeRecovery(text)
                    withContext(Dispatchers.Default) { scheduler.importIdentity(file, password.toCharArray()) }
                }.onSuccess {
                    hasIdentity = true
                    message = "已导入云端身份，请登录"
                }.onFailure { message = "导入失败：${it.message ?: "恢复文件或口令不正确"}" }
                busy = false
            }
        },
        onExportRecovery = { password ->
            scope.launch {
                busy = true
                runCatching {
                    withContext(Dispatchers.Default) { scheduler.exportRecovery(password.toCharArray()) }
                }.onSuccess {
                    recovery = RecoveryExport(CloudCrypto.encodeJson(it), CloudCrypto.encodeQr(it))
                }.onFailure { message = it.message ?: "导出恢复文件失败" }
                busy = false
            }
        },
        onDismissRecovery = { recovery = null },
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
            recovery = null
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
internal fun CloudSyncSection(
    state: CloudPanelState,
    onAcceptNotice: () -> Unit,
    onCreateIdentity: () -> Unit,
    onImportIdentity: (String, String) -> Unit,
    onExportRecovery: (String) -> Unit,
    onDismissRecovery: () -> Unit,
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
                    onExport = { dialog = CloudDialog.Export },
                    onForget = { dialog = CloudDialog.Forget },
                )
                else -> CloudLoggedIn(
                    state = state,
                    onSyncNow = onSyncNow,
                    onTogglePause = onTogglePause,
                    onRefresh = onRefreshAccount,
                    onRevoke = { pendingRevoke = it },
                    onRemoveDevice = { pendingRemove = it },
                    onExport = { dialog = CloudDialog.Export },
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
                Text("将生成本机专用的密钥。私钥只保存在本机，服务器只保存公钥。创建后请立即导出恢复文件；私钥或恢复文件丢失后无法找回账户，但不影响本机笔记与附件。")
            },
            confirmButton = {
                TextButton(
                    onClick = { dialog = null; onCreateIdentity() },
                    modifier = Modifier.testTag("cloud_confirm_create"),
                ) { Text("创建身份") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } },
        )
        CloudDialog.Import -> ImportRecoveryDialog(
            onDismiss = { dialog = null },
            onConfirm = { text, password -> dialog = null; onImportIdentity(text, password) },
        )
        CloudDialog.Export -> ExportRecoveryDialog(
            recovery = state.recovery,
            onDismiss = { dialog = null; onDismissRecovery() },
            onConfirm = onExportRecovery,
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
            text = { Text("将删除本机保存的私钥与令牌。若尚未导出恢复文件，将永久失去该云端账户的访问权，但云端已同步的笔记不会被删除。本机笔记与附件不受影响，仍可离线使用。") },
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
    Text("账户由本机生成的密钥标识，没有邮箱和密码；私钥只保存在本机。恢复文件与私钥丢失后无法找回云端账户，但不影响本机笔记与附件。本地数据安全由你自行负责。")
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
            Text("导入恢复文件")
        }
    }
}

@Composable
private fun CloudLoggedOut(
    state: CloudPanelState,
    onLogIn: () -> Unit,
    onExport: () -> Unit,
    onForget: () -> Unit,
) {
    Text("账户 ${maskAccountId(state.accountId)}", Modifier.testTag("cloud_account_id"))
    Text("已创建身份，尚未登录云端。登录后才能同步笔记。")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onLogIn, modifier = Modifier.testTag("cloud_login")) { Text("登录云端") }
        TextButton(onClick = onExport, modifier = Modifier.testTag("cloud_export_recovery")) {
            Text("导出恢复文件")
        }
        TextButton(onClick = onForget, modifier = Modifier.testTag("cloud_forget_identity")) {
            Text("清除本机身份")
        }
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
    onExport: () -> Unit,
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
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onExport, modifier = Modifier.testTag("cloud_export_recovery")) {
            Text("导出恢复文件")
        }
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
private fun ImportRecoveryDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit,
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { readText(context, uri) }
                .onSuccess {
                    text = it
                    error = ""
                }
                .onFailure { error = "无法读取所选文件" }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入恢复文件") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("粘贴恢复文件内容，或从文件选择。导入会替换本机当前身份，本机笔记与附件不受影响。")
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("恢复文件内容") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth().testTag("cloud_recovery_text"),
                )
                TextButton(
                    onClick = { picker.launch(arrayOf("*/*")) },
                    modifier = Modifier.testTag("cloud_pick_recovery"),
                ) { Text("选择文件") }
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("恢复口令") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("cloud_recovery_password"),
                )
                if (error.isNotBlank()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text, password) },
                enabled = text.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.testTag("cloud_confirm_import"),
            ) { Text("导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ExportRecoveryDialog(
    recovery: RecoveryExport?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    val tooShort = password.isNotEmpty() && password.length < CloudCrypto.MIN_PASSWORD_LENGTH
    val mismatch = confirmation.isNotEmpty() && password != confirmation
    val valid = password.length >= CloudCrypto.MIN_PASSWORD_LENGTH && password == confirmation

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导出恢复文件") },
        text = {
            if (recovery == null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("恢复文件用于在新设备上找回账户。请离线保存，不要发送给他人。")
                    Text(
                        "口令强度提示：至少 ${CloudCrypto.MIN_PASSWORD_LENGTH} 个字符，建议混合字母、数字与符号。忘记口令将无法恢复身份。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("设置恢复口令") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth().testTag("cloud_export_password"),
                    )
                    OutlinedTextField(
                        value = confirmation,
                        onValueChange = { confirmation = it },
                        label = { Text("再次输入口令") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth().testTag("cloud_export_password_confirm"),
                    )
                    if (tooShort) {
                        Text(
                            "口令至少 ${CloudCrypto.MIN_PASSWORD_LENGTH} 个字符",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (mismatch) {
                        Text("两次输入的口令不一致", color = MaterialTheme.colorScheme.error)
                    }
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text("请把下面的二维码或文本保存到离线位置。")
                    Image(
                        remember(recovery.qr) { PairingQr.displayText(recovery.qr).asImageBitmap() },
                        contentDescription = "恢复文件二维码",
                        modifier = Modifier.size(220.dp),
                    )
                    Text(
                        recovery.json,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("cloud_recovery_json"),
                    )
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(recovery.json))
                        copied = true
                    }) { Text(if (copied) "已复制" else "复制恢复文件") }
                }
            }
        },
        confirmButton = {
            if (recovery == null) {
                TextButton(
                    onClick = { onConfirm(password) },
                    enabled = valid,
                    modifier = Modifier.testTag("cloud_confirm_export"),
                ) { Text("生成恢复文件") }
            } else {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("cloud_done_recovery")) {
                    Text("我已保存")
                }
            }
        },
        dismissButton = if (recovery == null) {
            { TextButton(onClick = onDismiss) { Text("取消") } }
        } else {
            null
        },
    )
}

private enum class CloudDialog { Create, Import, Export, Logout, Forget, Delete }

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

private fun readText(context: Context, uri: Uri): String =
    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        ?: throw IllegalStateException("无法读取文件")