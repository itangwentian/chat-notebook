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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.chatnotebook.app.R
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
            Text(stringResource(R.string.lan_sync_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.lan_sync_hint))
            if (!status.identityReady) {
                Text(stringResource(R.string.lan_sync_identity_required))
            } else {
                Text(
                    when {
                        status.paused -> stringResource(R.string.lan_paused)
                        status.peers.isEmpty() && status.discoveryReady -> stringResource(R.string.lan_searching)
                        status.peers.isEmpty() -> stringResource(R.string.lan_preparing)
                        else -> stringResource(R.string.lan_connected, status.peers.size)
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onRefresh) { Text(stringResource(R.string.lan_sync_now)) }
                    TextButton(onClick = { onPause(!status.paused) }) {
                        Text(
                            if (status.paused) {
                                stringResource(R.string.lan_resume)
                            } else {
                                stringResource(R.string.lan_pause)
                            },
                        )
                    }
                }
                if (status.message.isNotBlank()) Text(status.message, Modifier.testTag("lan_status"))
            }
        }
    }
}