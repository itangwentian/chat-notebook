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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.chatnotebook.app.data.sync.LanSyncManager
import com.chatnotebook.app.data.sync.LanSyncStatus

@Composable
internal fun LanSyncPanel(manager: LanSyncManager) {
    val status by manager.status.collectAsState()
    LaunchedEffect(manager) { manager.refresh() }
    LanSyncSection(
        status = status,
        onRefresh = manager::refresh,
        onPause = manager::pause,
    )
}

@Composable
internal fun LanSyncSection(
    status: LanSyncStatus,
    onRefresh: () -> Unit,
    onPause: (Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("局域网同步", style = MaterialTheme.typography.titleMedium)
            Text("同一账户的设备在同一局域网内直接同步。")
            if (!status.identityReady) {
                Text("需先创建或导入云端身份")
            } else {
                Text(
                    when {
                        status.paused -> "同步已暂停"
                        status.peers.isEmpty() && status.discoveryReady -> "正在寻找自己的设备…"
                        status.peers.isEmpty() -> "正在准备局域网发现…"
                        else -> "已连接 ${status.peers.size} 台设备"
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onRefresh) { Text("立即同步") }
                    TextButton(onClick = { onPause(!status.paused) }) {
                        Text(if (status.paused) "继续同步" else "暂停同步")
                    }
                }
                if (status.message.isNotBlank()) Text(status.message, Modifier.testTag("lan_status"))
            }
        }
    }
}