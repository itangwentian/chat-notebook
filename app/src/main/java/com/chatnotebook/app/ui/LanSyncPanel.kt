package com.chatnotebook.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.chatnotebook.app.data.sync.LanPeerView
import com.chatnotebook.app.data.sync.LanSyncManager
import com.chatnotebook.app.data.sync.LanSyncStatus
import java.text.DateFormat
import java.util.Date

@Composable
internal fun LanSyncPanel(manager: LanSyncManager, onPickDirectory: () -> Unit) {
    val status by manager.status.collectAsState()
    LaunchedEffect(manager) { manager.refresh() }
    LanSyncSection(
        status = status,
        onRefresh = manager::refresh,
        onPause = manager::pause,
        onPickDirectory = onPickDirectory,
    )
}

/** 同名设备追加 deviceId 后缀，避免用户无法分辨是哪一台。 */
internal fun LanPeerView.displayName(peers: List<LanPeerView>): String {
    if (peers.count { it.name == name } <= 1) return name
    return "$name · ${deviceId.takeLast(4)}"
}

@Composable
internal fun LanSyncSection(
    status: LanSyncStatus,
    onRefresh: () -> Unit,
    onPause: (Boolean) -> Unit,
    onPickDirectory: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("局域网同步", style = MaterialTheme.typography.titleMedium)
            Text("文本会同步到服务器；附件只在这台设备与自己的其他设备同时在线时通过局域网传输，不会上传服务器。")
            if (!status.identityReady) {
                Text("需先创建或导入云端身份")
                Text("在云同步面板创建或导入身份后，同一账户的设备会自动发现并同步。")
            } else {
                if (status.peers.isEmpty()) {
                    Text(
                        when {
                            status.paused -> "同步已暂停"
                            status.discoveryReady -> "正在寻找自己的设备…"
                            else -> "正在准备局域网发现…"
                        },
                    )
                } else {
                    status.peers.forEach { device ->
                        Text("自己的设备 · ${device.displayName(status.peers)}")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onRefresh) { Text("立即同步") }
                    TextButton(onClick = { onPause(!status.paused) }) {
                        Text(if (status.paused) "继续同步" else "暂停同步")
                    }
                }
                status.lastSuccessAt?.let {
                    val localTime = remember(it) { DateFormat.getDateTimeInstance().format(Date(it)) }
                    Text("最近成功同步 $localTime", Modifier.testTag("lan_last_success"))
                }
                if (status.message.isNotBlank()) Text(status.message, Modifier.testTag("lan_status"))
                if (status.peers.isNotEmpty()) Text("只有两台设备都打开应用并连接同一局域网时，附件才会同步。")
            }
            TextButton(onClick = onPickDirectory) { Text("更换记录目录") }
        }
    }
}