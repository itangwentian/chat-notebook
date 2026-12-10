package com.chatnotebook.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chatnotebook.app.R
import com.chatnotebook.app.data.BubbleFormat
import com.chatnotebook.app.data.LocalizedFormats
import com.chatnotebook.app.data.MessageFormatSegment
import com.chatnotebook.app.data.MessageRecord
import java.time.ZoneId

/** 分享预览页的分享状态；由服务端状态驱动。 */
sealed interface SharePageState {
    data object Loading : SharePageState

    /** 从未分享；[synced] 表示服务端已有该会话的成功同步版本。 */
    data class NeverShared(val synced: Boolean) : SharePageState

    /** 分享中；[url] 为当前有效链接。 */
    data class Shared(val url: String) : SharePageState

    /** 已停止；链接保留但当前不可访问。 */
    data class Stopped(val url: String) : SharePageState
}

/** 分享预览的日期分组；[label] 按当前语言格式输出日期。 */
internal data class ShareDay(val label: String, val messages: List<MessageRecord>)

internal fun shareDayGroups(messages: List<MessageRecord>, zone: ZoneId): List<ShareDay> {
    val result = mutableListOf<ShareDay>()
    for (message in messages) {
        val label = LocalizedFormats.formatDay(message.createdAt, zone)
        val last = result.lastOrNull()
        if (last?.label == label) {
            result[result.size - 1] = last.copy(messages = last.messages + message)
        } else {
            result += ShareDay(label, listOf(message))
        }
    }
    return result
}

/**
 * 独立的分享预览页：按网页文字规则渲染（标题、日期分组、「HH:mm」、粗体/斜体/删除线/颜色/换行），
 * 日期分组按当前语言格式输出；不展示附件、不去重、无导出按钮；打开不自动开启分享。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionShareScreen(
    title: String,
    messages: List<MessageRecord>,
    /** 每条消息的气泡格式；与访客页对同一同步版本保持一致。 */
    formats: Map<String, BubbleFormat>,
    page: SharePageState,
    busy: Boolean,
    notice: String?,
    onBack: () -> Unit,
    onStartShare: () -> Unit,
    onCopyLink: () -> Unit,
    onStopShare: () -> Unit,
    onReopenShare: () -> Unit,
    onRegenerateShare: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val zone = remember { ZoneId.systemDefault() }
    val days = remember(messages, zone) { shareDayGroups(messages, zone) }
    val url = when (page) {
        is SharePageState.Shared -> page.url
        is SharePageState.Stopped -> page.url
        else -> null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.share_preview_title, title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).testTag("share_preview")) {
            ShareStatusSection(page, url, notice)
            HorizontalDivider()
            if (days.isEmpty()) {
                Text(
                    text = stringResource(R.string.share_preview_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp).testTag("share_empty"),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    days.forEach { day ->
                        item(key = "day-${day.label}") {
                            Text(
                                text = day.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            )
                        }
                        items(day.messages, key = { it.id }) { message ->
                            ShareMessageRow(message, formats[message.id], zone)
                        }
                    }
                }
            }
            HorizontalDivider()
            ShareActionsRow(
                page = page,
                busy = busy,
                url = url,
                onCopy = { copied ->
                    clipboard.setText(AnnotatedString(copied))
                    onCopyLink()
                },
                onStartShare = onStartShare,
                onStopShare = onStopShare,
                onReopenShare = onReopenShare,
                onRegenerateShare = onRegenerateShare,
            )
        }
    }
}

@Composable
private fun ShareMessageRow(message: MessageRecord, format: BubbleFormat?, zone: ZoneId) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("share_message_${message.id}"),
    ) {
        Text(
            text = LocalizedFormats.formatTime(message.createdAt, zone),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val text = when {
            message.formatSegments.isNotEmpty() -> buildSegmentsText(message.formatSegments)
            // 普通气泡的格式保存在消息级表情记录中，整段正文按同一格式渲染。
            format != null -> buildSegmentsText(listOf(MessageFormatSegment(message.currentContent, format.id)))
            else -> AnnotatedString(message.currentContent)
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 2.dp).testTag("share_text_${message.id}"),
        )
    }
}

@Composable
private fun ShareStatusSection(page: SharePageState, url: String?, notice: String?) {
    Column(modifier = Modifier.padding(16.dp).testTag("share_status")) {
        when (page) {
            is SharePageState.Loading -> Text(stringResource(R.string.share_status_loading))
            is SharePageState.NeverShared -> {
                Text(stringResource(R.string.share_status_never_shared), style = MaterialTheme.typography.titleSmall)
                Text(
                    text = if (page.synced) {
                        stringResource(R.string.share_start_hint)
                    } else {
                        stringResource(R.string.share_preview_pending_hint)
                    },
                    modifier = Modifier.padding(top = 4.dp).testTag("share_sync_hint"),
                )
            }
            is SharePageState.Shared -> {
                Text(stringResource(R.string.share_status_shared), style = MaterialTheme.typography.titleSmall)
                if (!url.isNullOrBlank()) {
                    Text(
                        text = url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp).testTag("share_link"),
                    )
                }
            }
            is SharePageState.Stopped -> {
                Text(
                    text = stringResource(R.string.share_status_stopped),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                if (!url.isNullOrBlank()) {
                    Text(
                        text = url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp).testTag("share_link"),
                    )
                }
            }
        }
        if (notice != null) {
            Text(
                text = notice,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp).testTag("share_notice"),
            )
        }
    }
}

@Composable
private fun ShareActionsRow(
    page: SharePageState,
    busy: Boolean,
    url: String?,
    onCopy: (String) -> Unit,
    onStartShare: () -> Unit,
    onStopShare: () -> Unit,
    onReopenShare: () -> Unit,
    onRegenerateShare: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        when (page) {
            is SharePageState.Loading -> Unit
            is SharePageState.NeverShared -> TextButton(
                onClick = onStartShare,
                enabled = !busy,
                modifier = Modifier.testTag("share_start"),
            ) { Text(stringResource(R.string.share_action_start)) }
            is SharePageState.Shared -> {
                TextButton(
                    onClick = { url?.let(onCopy) },
                    enabled = !busy && !url.isNullOrBlank(),
                    modifier = Modifier.testTag("share_copy"),
                ) { Text(stringResource(R.string.share_action_copy)) }
                TextButton(
                    onClick = onRegenerateShare,
                    enabled = !busy,
                    modifier = Modifier.testTag("share_regenerate"),
                ) { Text(stringResource(R.string.share_action_regenerate)) }
                TextButton(
                    onClick = onStopShare,
                    enabled = !busy,
                    modifier = Modifier.testTag("share_stop"),
                ) { Text(stringResource(R.string.share_action_stop)) }
            }
            is SharePageState.Stopped -> {
                TextButton(
                    onClick = onReopenShare,
                    enabled = !busy,
                    modifier = Modifier.testTag("share_reopen"),
                ) { Text(stringResource(R.string.share_action_reopen)) }
                TextButton(
                    onClick = onRegenerateShare,
                    enabled = !busy,
                    modifier = Modifier.testTag("share_regenerate"),
                ) { Text(stringResource(R.string.share_action_regenerate)) }
            }
        }
    }
}
