package com.chatnotebook.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chatnotebook.app.R

/** 外部分享的目标对话选择；当前对话置顶并标记，取消时丢弃本次分享。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareTargetSheet(state: ChatUiState, actions: ChatActions) {
    val draft = state.shareDraft ?: return
    val colors = MaterialTheme.colorScheme
    val targets = remember(state.sessions, state.activeSessionId) {
        val visible = state.sessions.filterNot { it.isDeleted }
        visible.filter { it.id == state.activeSessionId } +
            visible.filterNot { it.id == state.activeSessionId }
    }
    val attachmentCount = draft.uris.size

    ModalBottomSheet(
        onDismissRequest = { if (!state.busy) actions.onCancelShare() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = !state.busy,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = colors.surface,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.72f).dp)
                .testTag("share_target_sheet"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.share_target_title),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    TextButton(onClick = actions.onCancelShare, enabled = !state.busy) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
            if (draft.text.isNotBlank() || attachmentCount > 0) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = colors.surfaceContainerHigh,
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (draft.text.isNotBlank()) {
                                Text(draft.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            if (attachmentCount > 0) {
                                Text(
                                    stringResource(R.string.forward_attachment_count, attachmentCount),
                                    color = colors.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
            item { HorizontalDivider() }
            item { Text(stringResource(R.string.share_choose_chat), style = MaterialTheme.typography.titleSmall) }
            if (targets.isEmpty()) {
                item { Text(stringResource(R.string.share_no_chats), color = colors.onSurfaceVariant) }
            }
            items(targets, key = { it.id }) { session ->
                Surface(
                    onClick = { actions.onConfirmShareTarget(session.id) },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth().testTag("share_target_${session.id}"),
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainerLow,
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            session.title,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (session.id == state.activeSessionId) {
                            Text(
                                stringResource(R.string.share_current_chat),
                                color = colors.primary,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}