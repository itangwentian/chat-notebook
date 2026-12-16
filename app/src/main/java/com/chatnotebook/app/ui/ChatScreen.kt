package com.chatnotebook.app.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.chatnotebook.app.R
import com.chatnotebook.app.data.BubbleColor
import com.chatnotebook.app.data.BubbleFormat
import com.chatnotebook.app.data.BubbleTextStyle
import com.chatnotebook.app.data.DocumentBlock
import com.chatnotebook.app.data.EditRecord
import com.chatnotebook.app.data.LinkCardRecord
import com.chatnotebook.app.data.MessageAttachment
import com.chatnotebook.app.data.MessageFormatSegment
import com.chatnotebook.app.data.MessageRecord
import com.chatnotebook.app.data.QuoteRecord
import com.chatnotebook.app.data.ReactionRecord
import com.chatnotebook.app.data.displayFileName
import com.chatnotebook.app.data.REMINDER_SCHEDULED
import com.chatnotebook.app.data.ReminderPreview
import com.chatnotebook.app.data.ReminderRecord
import com.chatnotebook.app.data.LOCAL_ORGANIZE_SNAPSHOT
import com.chatnotebook.app.data.LocalizedFormats
import com.chatnotebook.app.data.SessionDocumentBlocks
import com.chatnotebook.app.data.SessionRecord
import com.chatnotebook.app.data.SessionLabels
import com.chatnotebook.app.data.buildMergedSegments
import com.chatnotebook.app.reminder.LocalReminderSuggestion
import com.chatnotebook.app.reminder.defaultReminderInstant
import com.chatnotebook.app.reminder.reminderWheelInitialIndex
import com.chatnotebook.app.reminder.reminderWheelItemCount
import com.chatnotebook.app.reminder.reminderWheelValue
import com.chatnotebook.app.share.SharedContent
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

data class ChatActions(
    val onPickDirectory: () -> Unit = {},
    val onNewSession: () -> Unit = {},
    val onSelectSession: (String) -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onCloseSettings: () -> Unit = {},
    val onRequestRename: (SessionRecord) -> Unit = {},
    val onCancelRename: () -> Unit = {},
    val onConfirmRename: (String) -> Unit = {},
    val onRequestDelete: (SessionRecord) -> Unit = {},
    val onCancelDelete: () -> Unit = {},
    val onConfirmDelete: () -> Unit = {},
    val onMessageClick: (String) -> Unit = {},
    val onInputChange: (String) -> Unit = {},
    val onSend: () -> Unit = {},
    val onImagesPicked: (List<Uri>) -> Unit = {},
    val onRemoveDraftAttachment: (MessageAttachment) -> Unit = {},
    val onVoiceRecorded: (File, Long) -> Unit = { _, _ -> },
    val attachmentUri: (String) -> Uri? = { null },
    val openAttachmentWithOtherApp: (MessageAttachment) -> Unit = {},
    val saveImage: (MessageAttachment, Uri) -> Unit = { _, _ -> },
    val shareImage: (MessageAttachment, Uri) -> Unit = { _, _ -> },
    val onShowNotice: (String) -> Unit = {},
    val onRequestEdit: (MessageRecord) -> Unit = {},
    val onCancelEdit: () -> Unit = {},
    val onRequestQuote: (MessageRecord) -> Unit = {},
    val onCancelQuote: () -> Unit = {},
    val onApplyBubbleFormat: (String, String?) -> Unit = { _, _ -> },
    val onRequestDeleteMessages: (Set<String>) -> Unit = {},
    val onCancelDeleteMessages: () -> Unit = {},
    val onConfirmDeleteMessages: () -> Unit = {},
    val onStartMultiSelect: (MessageRecord) -> Unit = {},
    /** 拖拽排序提交：把第一条消息移动到第二条消息所在位置。 */
    val onReorderMessage: (String, String) -> Unit = { _, _ -> },
    val onCancelMultiSelect: () -> Unit = {},
    val onShowHistory: (MessageRecord) -> Unit = {},
    val onDismissHistory: () -> Unit = {},
    val onGoToQuotedMessage: (String) -> Unit = {},
    val onToggleSessionSort: () -> Unit = {},
    val onOpenOrganizationResults: (String) -> Unit = {},
    val onOpenSharePreview: (String) -> Unit = {},
    /** 抽屉打开时刷新已分享会话标记。 */
    val onRefreshShareLinks: () -> Unit = {},
    val onRequestMergeMessages: () -> Unit = {},
    val onCancelMergeMessages: () -> Unit = {},
    val onConfirmMergeMessages: () -> Unit = {},
    val onRequestForwardMessages: () -> Unit = {},
    val onForwardMessage: (MessageRecord) -> Unit = {},
    val onCancelForwardMessages: () -> Unit = {},
    val onConfirmForwardMessages: (String) -> Unit = {},
    val onShareForwardMessages: (ComponentName) -> Unit = {},
    val onCancelShare: () -> Unit = {},
    val onConfirmShareTarget: (String) -> Unit = {},
    val onRequestMessageReminder: (MessageRecord) -> Unit = {},
    val onCancelReminder: (String) -> Unit = {},
    val onConfirmReminder: (Long) -> Unit = {},
    val onDismissReminder: () -> Unit = {},
    val onOpenSuggestedReminder: (String) -> Unit = {},
    val onDismissReminderSuggestion: (String) -> Unit = {},
    val onOpenReminderList: () -> Unit = {},
    val onCloseReminderList: () -> Unit = {},
    val onOpenReminder: (String) -> Unit = {},
    val onDismissNotice: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: ChatUiState,
    actions: ChatActions,
    /** 启动检查发现的新版本号；非空时侧边栏设置入口显示更新提示。 */
    updateAvailableVersion: String? = null,
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    // 打开抽屉时按服务端刷新已分享标记，其他设备的状态变化也能及时反映。
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) actions.onRefreshShareLinks()
    }
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    val imeVisible = imeBottom > 0
    val compactScreen = LocalConfiguration.current.screenHeightDp < 600
    val compactIme = imeVisible && compactScreen
    val audio = rememberAudioController()
    val currentState by rememberUpdatedState(state)

    LaunchedEffect(snackbar) {
        snapshotFlow { currentState.notice }
            .filterNotNull()
            .collect { message ->
                actions.onDismissNotice()
                snackbar.showSnackbar(message)
            }
    }

    LaunchedEffect(state.messages) {
        val key = audio.playingKey ?: return@LaunchedEffect
        val stillPresent = state.messages.any { message ->
            message.attachments.any { it.id == key }
        }
        if (!stillPresent) audio.stop()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !state.multiSelect,
        drawerContent = {
            ChatDrawer(
                state = state,
                actions = actions,
                hasUpdate = updateAvailableVersion != null,
                onCloseDrawer = { scope.launch { drawerState.close() } },
            )
        },
    ) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                if (state.multiSelect) {
                    MultiSelectBar(
                        state = state,
                        actions = actions,
                        onCopy = {
                            val text = state.messages
                                .filter { it.id in state.selectedMessages }
                                .joinToString("\n") { it.currentContent }
                            if (text.isNotEmpty()) clipboard.setText(AnnotatedString(text))
                            actions.onCancelMultiSelect()
                        },
                    )
                } else if (!compactIme) {
                    TopAppBar(
                        title = {
                            Text(state.activeTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        navigationIcon = {
                            IconButton(
                                onClick = { scope.launch { drawerState.open() } },
                                modifier = Modifier.testTag("open_drawer"),
                            ) {
                                Text("☰", style = MaterialTheme.typography.headlineSmall)
                            }
                        },
                        actions = {
                            if (!state.directoryReady && !state.restoringDirectory && compactScreen) {
                                TextButton(onClick = actions.onPickDirectory, modifier = Modifier.testTag("pick_directory")) {
                                    Text(stringResource(R.string.directory_shortcut))
                                }
                            }
                            if (state.directoryReady && state.scheduledReminders.isNotEmpty()) {
                                IconButton(
                                    onClick = actions.onOpenReminderList,
                                    modifier = Modifier.testTag("reminder_list_button"),
                                ) {
                                    Text("⏰", style = MaterialTheme.typography.titleLarge)
                                }
                            }
                        },
                    )
                }
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .then(if (compactIme) Modifier.statusBarsPadding() else Modifier)
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                if (!state.directoryReady && !state.restoringDirectory && !imeVisible && !compactScreen) {
                    DirectoryPrompt(actions.onPickDirectory)
                }
                MessageList(
                    state = state,
                    modifier = Modifier.weight(1f),
                    actions = actions,
                    audio = audio,
                    imeBottom = imeBottom,
                    onCopy = { clipboard.setText(AnnotatedString(it)) },
                )
                if (!state.multiSelect) {
                    Composer(state, actions, compact = compactIme)
                }
            }
        }
    }

    state.renaming?.let { RenameDialog(it, actions) }
    state.pendingDelete?.let { DeleteSessionDialog(it, actions) }
    state.pendingDeleteMessages?.let { DeleteMessagesDialog(it, actions) }
    state.history?.let { HistoryDialog(it, actions) }
    if (state.pendingMergeMessages != null) {
        MergeMessagesDialog(state, actions)
    }
    if (state.forwardPickerVisible) {
        ForwardMessagesSheet(state, actions)
    }
    if (state.shareDraft != null) {
        ShareTargetSheet(state, actions)
    }
    state.reminderTarget?.let { ReminderDialog(it, state.reminders, actions) }
    if (state.reminderListVisible) {
        ReminderListSheet(state, actions)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MultiSelectBar(state: ChatUiState, actions: ChatActions, onCopy: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(R.string.selected_count, state.selectedMessages.size)) },
        navigationIcon = {
            IconButton(onClick = actions.onCancelMultiSelect, modifier = Modifier.testTag("cancel_multi")) {
                Text("✕", style = MaterialTheme.typography.titleMedium)
            }
        },
        actions = {
            TextButton(
                onClick = onCopy,
                enabled = state.selectedMessages.isNotEmpty(),
                modifier = Modifier.testTag("copy_selected"),
            ) {
                Text(stringResource(R.string.copy))
            }
            TextButton(
                onClick = { actions.onRequestDeleteMessages(state.selectedMessages) },
                enabled = state.selectedMessages.isNotEmpty(),
                modifier = Modifier.testTag("delete_selected"),
            ) {
                Text(stringResource(R.string.delete))
            }
            TextButton(
                onClick = actions.onRequestMergeMessages,
                enabled = state.selectedMessages.size >= 2,
                modifier = Modifier.testTag("merge_selected"),
            ) {
                Text(stringResource(R.string.merge))
            }
            TextButton(
                onClick = actions.onRequestForwardMessages,
                enabled = state.selectedMessages.isNotEmpty(),
                modifier = Modifier.testTag("forward_selected"),
            ) {
                Text(stringResource(R.string.forward_action))
            }
        },
    )
}

@Composable
private fun DirectoryPrompt(onPickDirectory: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(8.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(stringResource(R.string.directory_required), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.directory_hint),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
            Button(onClick = onPickDirectory, modifier = Modifier.testTag("pick_directory")) {
                Text(stringResource(R.string.choose_directory))
            }
        }
    }
}

/** Index in the flattened list, counting date headers (inserted when the display date changes) and suggestion bubbles. */
private fun itemIndexOf(
    messages: List<MessageRecord>,
    messageId: String,
    suggestions: Map<String, LocalReminderSuggestion>,
    zone: ZoneId,
): Int? {
    var index = 0
    var lastDate: LocalDate? = null
    messages.forEach { message ->
        val date = Instant.ofEpochMilli(message.createdAt).atZone(zone).toLocalDate()
        if (date != lastDate) {
            index += 1
            lastDate = date
        }
        if (message.id == messageId) return index
        index += 1
        if (suggestions[message.id]?.contentVersion == message.contentVersion) index += 1
    }
    return null
}

@Composable
private fun MessageList(
    state: ChatUiState,
    modifier: Modifier,
    actions: ChatActions,
    audio: AudioController,
    imeBottom: Int,
    onCopy: (String) -> Unit,
) {
    val zone = remember { ZoneId.systemDefault() }
    // 手动顺序只在同一天内生效：这里按本地日期稳定排序，确保日期标题每天只出现一次，
    // 同时保留同一天内由 ViewModel 计算好的相对顺序。
    val ordered = remember(state.messages, zone) {
        state.messages.sortedWith(
            compareBy { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() },
        )
    }
    val headerCount = remember(ordered, zone) {
        var count = 0
        var lastDate: LocalDate? = null
        ordered.forEach { message ->
            val date = Instant.ofEpochMilli(message.createdAt).atZone(zone).toLocalDate()
            if (date != lastDate) {
                count += 1
                lastDate = date
            }
        }
        count
    }
    val today = remember { LocalDate.now(zone) }
    val itemCount = ordered.size + headerCount
    val listCount = itemCount + ordered.count { message ->
        state.reminderSuggestions[message.id]?.contentVersion == message.contentVersion
    }
    val listState = rememberLazyListState()
    var previousSession by remember { mutableStateOf<String?>(null) }
    var lastScrollSignal by remember { mutableStateOf(state.scrollSignal) }
    var previousItemCount by remember { mutableStateOf(0) }

    // ---- 左滑露出排序按钮与拖拽排序状态 ----
    var revealedHandleId by remember(state.activeSessionId) { mutableStateOf<String?>(null) }
    var draggingId by remember(state.activeSessionId) { mutableStateOf<String?>(null) }
    var dragOffsetY by remember(state.activeSessionId) { mutableFloatStateOf(0f) }
    var dragCenterY by remember(state.activeSessionId) { mutableFloatStateOf(0f) }
    var insertionBeforeId by remember(state.activeSessionId) { mutableStateOf<String?>(null) }
    var insertionAfterId by remember(state.activeSessionId) { mutableStateOf<String?>(null) }
    var dropTargetId by remember(state.activeSessionId) { mutableStateOf<String?>(null) }
    val edgePx = with(LocalDensity.current) { 72.dp.toPx() }
    val scrollStepPx = with(LocalDensity.current) { 12.dp.toPx() }
    val orderedIds = remember(ordered) { ordered.map { it.id } }
    val dateByMessageId = remember(ordered, zone) {
        ordered.associate { message ->
            message.id to Instant.ofEpochMilli(message.createdAt).atZone(zone).toLocalDate()
        }
    }

    fun recomputeDropTarget() {
        val dragged = draggingId ?: return
        val draggedPos = orderedIds.indexOf(dragged)
        if (draggedPos < 0) return
        // 拖动排序只在同一天的消息之间生效，其他日期的气泡不作为落点。
        val draggedDay = dateByMessageId[dragged] ?: return
        val messageInfos = listState.layoutInfo.visibleItemsInfo
            .filter { info ->
                val key = info.key as? String
                key != null && key in orderedIds && dateByMessageId[key] == draggedDay
            }
            .sortedBy { it.index }
        val below = messageInfos.firstOrNull {
            it.key != dragged && it.offset + it.size / 2f >= dragCenterY
        }
        val fullInsertSlot = if (below != null) {
            orderedIds.indexOf(below.key as String)
        } else {
            val lastPos = messageInfos.lastOrNull { it.key != dragged }
                ?.let { orderedIds.indexOf(it.key as String) } ?: draggedPos
            lastPos + 1
        }
        val insertIndex = if (fullInsertSlot > draggedPos) fullInsertSlot - 1 else fullInsertSlot
        if (insertIndex == draggedPos) {
            insertionBeforeId = null
            insertionAfterId = null
            dropTargetId = null
            return
        }
        val others = orderedIds.filter { it != dragged }
        if (insertIndex > draggedPos) {
            val target = others.getOrNull(insertIndex - 1)
            insertionBeforeId = null
            insertionAfterId = target
            dropTargetId = target
        } else {
            val target = others.getOrNull(insertIndex)
            insertionBeforeId = target
            insertionAfterId = null
            dropTargetId = target
        }
    }

    LaunchedEffect(state.multiSelect) {
        if (state.multiSelect) revealedHandleId = null
    }
    LaunchedEffect(state.activeSessionId) {
        revealedHandleId = null
        draggingId = null
        dragOffsetY = 0f
    }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) revealedHandleId = null
    }
    // 拖到列表上下边缘时持续滚动，并在滚动后重新计算落点。
    LaunchedEffect(draggingId) {
        if (draggingId == null) return@LaunchedEffect
        while (isActive) {
            val info = listState.layoutInfo
            val delta = when {
                dragCenterY < info.viewportStartOffset + edgePx -> -scrollStepPx
                dragCenterY > info.viewportEndOffset - edgePx -> scrollStepPx
                else -> 0f
            }
            if (delta != 0f) {
                listState.scrollBy(delta)
                recomputeDropTarget()
            }
            delay(16)
        }
    }

    // 末条气泡可能高于视口：scrollToItem 只能对齐到该气泡顶部，需再补足剩余距离，一次性贴底。
    suspend fun scrollListToBottom(animated: Boolean) {
        if (listCount == 0) return
        val lastIndex = (listCount - 1).coerceAtLeast(0)
        if (animated) listState.animateScrollToItem(lastIndex) else listState.scrollToItem(lastIndex)
        val info = listState.layoutInfo
        val lastItem = info.visibleItemsInfo.lastOrNull() ?: return
        val remaining = lastItem.offset + lastItem.size - info.viewportEndOffset
        if (remaining <= 0) return
        if (animated) listState.animateScrollBy(remaining.toFloat()) else listState.scrollBy(remaining.toFloat())
    }

    LaunchedEffect(state.activeSessionId, state.scrollSignal, listCount) {
        if (listCount == 0) {
            previousItemCount = 0
            return@LaunchedEffect
        }
        val switched = previousSession != state.activeSessionId
        previousSession = state.activeSessionId
        val moved = state.scrollSignal != lastScrollSignal
        lastScrollSignal = state.scrollSignal
        val grew = !switched && listCount > previousItemCount
        previousItemCount = listCount
        if (switched || moved || grew) {
            val target = state.scrollTargetId?.let { id ->
                itemIndexOf(ordered, id, state.reminderSuggestions, zone)
            }
            if (target != null) {
                listState.animateScrollToItem(target.coerceIn(0, listCount - 1))
            } else {
                // 打开或切换会话时直接贴底，避免超高末条气泡出现多段滚动动画。
                scrollListToBottom(animated = !switched)
            }
        }
    }

    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    // 点击可见区域最下方的气泡展开时间时，时间行会撑高列表，需要贴底才能完整显示。
    LaunchedEffect(state.revealedMessageId) {
        val id = state.revealedMessageId ?: return@LaunchedEffect
        if (listCount == 0) return@LaunchedEffect
        val index = itemIndexOf(ordered, id, state.reminderSuggestions, zone) ?: return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        if (visible.isNotEmpty() && visible.last().index == index) {
            scrollListToBottom(animated = true)
        }
    }
    var atBottomBeforeIme by remember { mutableStateOf(true) }
    LaunchedEffect(imeBottom, atBottom, itemCount) {
        if (imeBottom == 0 && itemCount > 0) atBottomBeforeIme = atBottom
    }
    // 键盘弹出动画期间，输入法高度每帧变化都会触发一次贴底；动画结束后不再干预，手动滚动不会被拉回。
    LaunchedEffect(imeBottom) {
        if (imeBottom > 0 && itemCount > 0 && atBottomBeforeIme) {
            scrollListToBottom(animated = false)
        }
    }

    if (ordered.isEmpty()) {
        Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (state.restoringDirectory && !state.directoryReady) {
                CircularProgressIndicator(
                    modifier = Modifier.size(32.dp).testTag("restoring_directory"),
                )
            } else {
                Text(
                    stringResource(
                        if (state.directoryReady) R.string.no_messages else R.string.empty_chat,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth().testTag("chat_messages"),
    ) {
        var lastDate: LocalDate? = null
        ordered.forEach { message ->
            val date = Instant.ofEpochMilli(message.createdAt).atZone(zone).toLocalDate()
            if (date != lastDate) {
                item(key = "date-${message.id}") {
                    Text(
                        text = dateLabel(date, today),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                lastDate = date
            }
            item(key = message.id) {
                MessageBubble(
                    message = message,
                    quote = state.quotes[message.id],
                    reactions = state.reactions[message.id].orEmpty(),
                    sourceTitle = state.messageSources[message.id],
                    revealed = state.revealedMessageId == message.id,
                    highlighted = state.highlightMessageId == message.id,
                    hasReminder = message.id in state.reminderMessageIds,
                    multiSelect = state.multiSelect,
                    selected = message.id in state.selectedMessages,
                    directoryReady = state.directoryReady,
                    swipeEnabled = !state.multiSelect,
                    handleRevealed = revealedHandleId == message.id,
                    onHandleReveal = { reveal ->
                        if (reveal) {
                            revealedHandleId = message.id
                        } else if (revealedHandleId == message.id) {
                            revealedHandleId = null
                        }
                    },
                    dragging = draggingId == message.id,
                    dragOffsetY = if (draggingId == message.id) dragOffsetY else 0f,
                    onDragStart = {
                        val info = listState.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.key == message.id }
                        draggingId = message.id
                        dragOffsetY = 0f
                        dragCenterY = info?.let { it.offset + it.size / 2f } ?: 0f
                        insertionBeforeId = null
                        insertionAfterId = null
                        dropTargetId = null
                    },
                    onDrag = { deltaY ->
                        dragOffsetY += deltaY
                        dragCenterY += deltaY
                        recomputeDropTarget()
                    },
                    onDragEnd = {
                        val dragged = draggingId
                        val target = dropTargetId
                        draggingId = null
                        dragOffsetY = 0f
                        insertionBeforeId = null
                        insertionAfterId = null
                        dropTargetId = null
                        revealedHandleId = null
                        if (dragged != null && target != null) {
                            actions.onReorderMessage(dragged, target)
                        }
                    },
                    insertLineAbove = insertionBeforeId == message.id,
                    insertLineBelow = insertionAfterId == message.id,
                    actions = actions,
                    audio = audio,
                    zone = zone,
                    today = today,
                    onCopy = onCopy,
                )
            }
            val suggestion = state.reminderSuggestions[message.id]
                ?.takeIf { it.contentVersion == message.contentVersion }
            if (suggestion != null) {
                item(key = "suggestion-${message.id}") {
                    ReminderSuggestionBubble(
                        suggestion = suggestion,
                        zone = zone,
                        today = today,
                        actions = actions,
                    )
                }
            }
        }
    }
}

@Composable
private fun dateLabel(date: LocalDate, today: LocalDate): String =
    LocalizedFormats.dayLabel(date, today)

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
private const val MAX_PICK_IMAGES = 9

@Composable
private fun ReminderSuggestionBubble(
    suggestion: LocalReminderSuggestion,
    zone: ZoneId,
    today: LocalDate,
    actions: ChatActions,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Start,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.widthIn(max = 320.dp).testTag("suggestion_${suggestion.messageId}"),
        ) {
            Column(modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 4.dp)) {
                Text(stringResource(R.string.reminder_suggestion_title), style = MaterialTheme.typography.labelSmall)
                Text(
                    text = stringResource(
                        R.string.reminder_suggestion_at,
                        reminderTimeLabel(suggestion.triggerAt, zone, today),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 2.dp).testTag("suggestion_reminder"),
                )
                if (suggestion.phrase.isNotBlank()) {
                    Text(
                        text = "「${suggestion.phrase}」",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                SuggestionActions(
                    onApply = { actions.onOpenSuggestedReminder(suggestion.messageId) },
                    onIgnore = { actions.onDismissReminderSuggestion(suggestion.messageId) },
                )
            }
        }
    }
}

@Composable
private fun SuggestionActions(
    onApply: () -> Unit,
    onIgnore: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = onIgnore,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier.testTag("suggestion_ignore_reminder"),
        ) {
            Text(stringResource(R.string.ignore), style = MaterialTheme.typography.labelMedium)
        }
        TextButton(
            onClick = onApply,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier.testTag("suggestion_apply_reminder"),
        ) {
            Text(stringResource(R.string.create_event), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun reminderTimeLabel(triggerAt: Long, zone: ZoneId, today: LocalDate): String {
    val time = Instant.ofEpochMilli(triggerAt).atZone(zone)
    val clock = time.format(clockFormat)
    return when (time.toLocalDate()) {
        today -> stringResource(R.string.today_at, clock)
        today.plusDays(1) -> stringResource(R.string.tomorrow_at, clock)
        else -> LocalizedFormats.formatDateTime(triggerAt, zone)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: MessageRecord,
    quote: QuoteRecord?,
    reactions: List<ReactionRecord>,
    sourceTitle: String?,
    revealed: Boolean,
    highlighted: Boolean,
    hasReminder: Boolean,
    multiSelect: Boolean,
    selected: Boolean,
    directoryReady: Boolean,
    swipeEnabled: Boolean,
    handleRevealed: Boolean,
    onHandleReveal: (Boolean) -> Unit,
    dragging: Boolean,
    dragOffsetY: Float,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    insertLineAbove: Boolean,
    insertLineBelow: Boolean,
    actions: ChatActions,
    audio: AudioController,
    zone: ZoneId,
    today: LocalDate,
    onCopy: (String) -> Unit,
) {
    val isUser = message.role == "user"
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // 竖屏沿用 320dp 上限；横屏等宽屏场景按当前屏幕宽度放宽到 61.8%，避免气泡过窄。
    val maxBubbleWidth = maxOf(320f, LocalConfiguration.current.screenWidthDp * 0.618f).dp
    val maxSwipePx = with(density) { 56.dp.toPx() }
    val swipeOffset = remember(message.id) { Animatable(0f) }
    // 同一时刻只允许一个气泡露出排序按钮；失去露出资格、进入多选或禁用时收起。
    LaunchedEffect(handleRevealed, multiSelect, swipeEnabled) {
        if ((!handleRevealed || multiSelect || !swipeEnabled) && swipeOffset.value > 0f) {
            swipeOffset.animateTo(0f)
        }
    }
    val swipeModifier = if (!swipeEnabled) {
        Modifier
    } else {
        Modifier.pointerInput(message.id, swipeEnabled) {
            awaitEachGesture {
                // 在 Initial 阶段先于图片等可滚动子节点判定，避免横向滚动抢占排序手势。
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial,
                )
                val touchSlop = viewConfiguration.touchSlop
                var captured = false
                var totalX = 0f
                var canceled = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    if (change.isConsumed) {
                        canceled = true
                        break
                    }
                    val dx = change.positionChange().x
                    var delta = 0f
                    if (!captured) {
                        totalX += dx
                        if (abs(totalX) <= touchSlop) continue
                        // 未露出按钮时只接管左滑，右滑放行给外层抽屉；已露出时右滑用于收起。
                        if (totalX > 0f && swipeOffset.value <= 0f) break
                        captured = true
                        onHandleReveal(true)
                        delta = totalX
                        totalX = 0f
                    } else {
                        delta = dx
                    }
                    change.consume()
                    if (delta != 0f) {
                        scope.launch {
                            swipeOffset.snapTo(
                                (swipeOffset.value - delta).coerceIn(0f, maxSwipePx),
                            )
                        }
                    }
                }
                if (!captured) return@awaitEachGesture
                scope.launch {
                    if (canceled) {
                        swipeOffset.animateTo(0f)
                        onHandleReveal(false)
                    } else if (swipeOffset.value >= maxSwipePx / 2f) {
                        swipeOffset.animateTo(maxSwipePx)
                        onHandleReveal(true)
                    } else {
                        swipeOffset.animateTo(0f)
                        onHandleReveal(false)
                    }
                }
            }
        }
    }
    val format = reactions.firstNotNullOfOrNull { BubbleFormat.fromId(it.emoji) }
    var menuOpen by remember(message.id) { mutableStateOf(false) }
    var preview by remember(message.id) { mutableStateOf<MessageAttachment?>(null) }
    val images = message.attachments.filter { it.kind == "image" }
    val recording = message.attachments.firstOrNull { it.kind == "audio" }
    val files = message.attachments.filter { it.kind == "file" }
    val linkCard = message.linkCard
    val loneLink = if (linkCard == null && message.formatSegments.isEmpty()) {
        SharedContent.loneLinkInText(message.currentContent)
    } else {
        null
    }
    val hasText = (message.currentContent.isNotBlank() || message.formatSegments.isNotEmpty()) &&
        (linkCard == null || message.currentContent.trim() != linkCard.url)
    val context = LocalContext.current
    val openFailedText = stringResource(R.string.link_open_failed)
    val openLink: (String) -> Unit = { url ->
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { actions.onShowNotice(openFailedText) }
    }
    val baseColor = if (isUser) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    // 有尚未触发的提醒时底色略偏红，便于在列表中一眼识别。
    val restingColor = if (hasReminder) {
        lerp(baseColor, MaterialTheme.colorScheme.errorContainer, 0.5f)
    } else {
        baseColor
    }
    // 通知定位到该消息时，底色在常态色与高亮色之间来回切换，约 5 秒后由 ViewModel 清除。
    val bubbleColor = if (highlighted) {
        val blink by rememberInfiniteTransition(label = "message_highlight")
            .animateFloat(
                initialValue = 0.15f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(durationMillis = 400), RepeatMode.Reverse),
                label = "message_highlight_alpha",
            )
        lerp(restingColor, MaterialTheme.colorScheme.tertiaryContainer, blink)
    } else {
        restingColor
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (dragging) 1f else 0f)
            .graphicsLayer { translationY = dragOffsetY },
    ) {
        if (insertLineAbove) {
            Box(
                Modifier.fillMaxWidth().height(2.dp)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("message_row_${message.id}"),
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
        Column(horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
            if (sourceTitle != null) {
                Text(
                    text = stringResource(R.string.source_label, sourceTitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 2.dp).testTag("source_${message.id}"),
                )
            }
            quote?.let { QuotePreview(it, onGoToOriginal = actions.onGoToQuotedMessage) }
            Box {
                Surface(
                    color = bubbleColor,
                    shape = RoundedCornerShape(16.dp),
                    border = if (selected) {
                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        null
                    },
                    modifier = Modifier
                        .widthIn(max = maxBubbleWidth)
                        .testTag("message_${message.id}")
                        .then(swipeModifier)
                        .combinedClickable(
                            onClick = {
                                if (swipeOffset.value > 0f) {
                                    scope.launch { swipeOffset.animateTo(0f) }
                                    onHandleReveal(false)
                                } else {
                                    when {
                                        multiSelect -> actions.onMessageClick(message.id)
                                        loneLink != null -> openLink(loneLink)
                                        else -> actions.onMessageClick(message.id)
                                    }
                                }
                            },
                            onLongClick = {
                                if (swipeOffset.value > 0f) {
                                    scope.launch { swipeOffset.animateTo(0f) }
                                    onHandleReveal(false)
                                } else if (!multiSelect) {
                                    menuOpen = true
                                }
                            },
                        ),
                ) {
                    Column {
                        if (hasText) {
                            val messageText = if (message.formatSegments.isEmpty()) {
                                AnnotatedString(message.currentContent)
                            } else {
                                buildSegmentsText(message.formatSegments)
                            }
                            Text(
                                text = if (loneLink != null) {
                                    AnnotatedString(
                                        messageText.text,
                                        spanStyle = SpanStyle(
                                            color = MaterialTheme.colorScheme.primary,
                                            textDecoration = TextDecoration.Underline,
                                        ),
                                    )
                                } else {
                                    linkified(
                                        messageText,
                                        MaterialTheme.colorScheme.primary,
                                        enabled = !multiSelect,
                                        onOpen = openLink,
                                    )
                                },
                                style = formatTextStyle(format),
                                color = formatColor(format),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                        if (linkCard != null) {
                            LinkCardBubble(
                                card = linkCard,
                                modifier = Modifier.testTag("link_card_${message.id}"),
                                onClick = {
                                    if (multiSelect) {
                                        actions.onMessageClick(message.id)
                                    } else {
                                        openLink(linkCard.url)
                                    }
                                },
                                onLongClick = { if (!multiSelect) menuOpen = true },
                            )
                        }
                        if (images.isNotEmpty()) {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                contentPadding = PaddingValues(
                                    start = 8.dp,
                                    end = 8.dp,
                                    top = if (hasText || linkCard != null) 0.dp else 8.dp,
                                    bottom = 8.dp,
                                ),
                            ) {
                                items(images, key = { it.id }) { attachment ->
                                    AttachmentThumbnail(
                                        attachment = attachment,
                                        uri = actions.attachmentUri(attachment.relativePath),
                                        directoryReady = directoryReady,
                                        onClick = {
                                            if (multiSelect) {
                                                actions.onMessageClick(message.id)
                                            } else {
                                                preview = attachment
                                            }
                                        },
                                        onLongClick = { if (!multiSelect) menuOpen = true },
                                    )
                                }
                            }
                        }
                        if (recording != null) {
                            AudioAttachmentRow(
                                attachment = recording,
                                playing = audio.playingKey == recording.id,
                                onToggle = {
                                    if (multiSelect) {
                                        actions.onMessageClick(message.id)
                                    } else {
                                        audio.toggle(recording.id, actions.attachmentUri(recording.relativePath))
                                    }
                                },
                            )
                        }
                        if (files.isNotEmpty()) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(
                                    start = 8.dp,
                                    end = 8.dp,
                                    top = if (hasText || images.isNotEmpty() || recording != null) 0.dp else 8.dp,
                                    bottom = 8.dp,
                                ),
                            ) {
                                files.forEach { attachment ->
                                    FileAttachmentRow(
                                        attachment = attachment,
                                        selectMode = multiSelect,
                                        onSelect = { actions.onMessageClick(message.id) },
                                        onLongPress = {
                                            if (multiSelect) {
                                                actions.onMessageClick(message.id)
                                            } else {
                                                menuOpen = true
                                            }
                                        },
                                        onOpen = {
                                            if (multiSelect) {
                                                actions.onMessageClick(message.id)
                                            } else {
                                                actions.openAttachmentWithOtherApp(attachment)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                if (menuOpen) {
                    MessageActionSheet(
                        message = message,
                        reactions = reactions,
                        actions = actions,
                        onDismiss = { menuOpen = false },
                        onCopy = onCopy,
                    )
                }
            }
            if (revealed) {
                val dateTime = Instant.ofEpochMilli(message.createdAt).atZone(zone)
                val label = if (dateTime.toLocalDate() == today) {
                    dateTime.format(clockFormat)
                } else {
                    LocalizedFormats.formatDateTime(message.createdAt, zone)
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp)
                        .testTag("time_${message.id}"),
                )
            }
        }
        if (swipeOffset.value > 0.5f) {
            DragSortHandle(
                messageId = message.id,
                width = with(density) { swipeOffset.value.toDp() },
                onDragStart = onDragStart,
                onDrag = onDrag,
                onDragEnd = onDragEnd,
            )
        }
        }
        if (insertLineBelow) {
            Box(
                Modifier.fillMaxWidth().height(2.dp)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
    preview?.let { attachment ->
        AttachmentPreviewDialog(
            attachment = attachment,
            uri = actions.attachmentUri(attachment.relativePath),
            onDismiss = { preview = null },
            actions = actions,
        )
    }
}

/** 56dp 排序按钮：按住后直接上下拖动，宽度随左滑距离露出。 */
@Composable
private fun DragSortHandle(
    messageId: String,
    width: Dp,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val label = stringResource(R.string.drag_to_reorder)
    Box(
        modifier = Modifier
            .width(width)
            .height(56.dp)
            .clipToBounds()
            .testTag("drag_handle_$messageId")
            .semantics { contentDescription = label }
            .pointerInput(messageId) {
                detectDragGestures(
                    onDragStart = { onDragStart() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount.y)
                    },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragEnd() },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .height(56.dp)
                .padding(6.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                repeat(3) {
                    Box(
                        Modifier.width(18.dp).height(2.dp)
                            .background(
                                MaterialTheme.colorScheme.onSecondaryContainer,
                                RoundedCornerShape(1.dp),
                            ),
                    )
                }
            }
        }
    }
}

/** 链接卡片：整块可点击打开浏览器，长按与气泡一样弹出菜单。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LinkCardBubble(
    card: LinkCardRecord,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .padding(8.dp)
            .widthIn(max = 300.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = card.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (card.description.isNotBlank()) {
                Text(
                    text = card.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (card.siteName.isNotBlank()) {
                Text(
                    text = card.siteName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Text(
                text = card.url,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** 引用预览：点击查看完整内容，长按弹出菜单可跳转到原文。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuotePreview(quote: QuoteRecord, onGoToOriginal: (String) -> Unit) {
    var menuOpen by remember(quote.messageId) { mutableStateOf(false) }
    var showFull by remember(quote.messageId) { mutableStateOf(false) }
    Box {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .padding(bottom = 2.dp)
                .widthIn(max = 320.dp)
                .testTag("quote_${quote.messageId}")
                .combinedClickable(
                    onClick = { showFull = true },
                    onLongClick = { menuOpen = true },
                ),
        ) {
            Text(
                text = if (quote.preview.isEmpty()) {
                    stringResource(R.string.original_message_deleted)
                } else {
                    quote.preview
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(8.dp),
            )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.go_to_original)) },
                onClick = {
                    menuOpen = false
                    onGoToOriginal(quote.quotedMessageId)
                },
                modifier = Modifier.testTag("quote_go_original"),
            )
        }
    }
    if (showFull) {
        AlertDialog(
            onDismissRequest = { showFull = false },
            title = { Text(stringResource(R.string.quoted_content_title)) },
            text = {
                Text(
                    text = if (quote.preview.isEmpty()) {
                        stringResource(R.string.original_message_deleted)
                    } else {
                        quote.preview
                    },
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .testTag("quote_full_${quote.messageId}"),
                )
            },
            confirmButton = {
                TextButton(onClick = { showFull = false }) {
                    Text(stringResource(R.string.close))
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AttachmentThumbnail(
    attachment: MessageAttachment,
    uri: Uri?,
    directoryReady: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val image by produceState(AttachmentImageState(), uri, directoryReady) {
        value = AttachmentImageState(
            bitmap = uri?.let {
                withContext(Dispatchers.IO) { decodeSampledBitmap(context.contentResolver, it, 360) }
            },
            loaded = true,
        )
    }
    Box(
        modifier = Modifier
            .size(width = 132.dp, height = 96.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.4f))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("message_image_${attachment.id}"),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = image.bitmap
        when {
            loaded != null -> Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            image.loaded -> Text(
                text = stringResource(
                    if (attachment.isCloudMissing()) R.string.attachment_not_synced else R.string.attachment_unavailable,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(4.dp),
            )
        }
    }
}

private data class AttachmentImageState(val bitmap: Bitmap? = null, val loaded: Boolean = false)

@Composable
private fun AttachmentPreviewDialog(
    attachment: MessageAttachment,
    uri: Uri?,
    onDismiss: () -> Unit,
    actions: ChatActions = ChatActions(),
) {
    val context = LocalContext.current
    val image by produceState(AttachmentImageState(), uri) {
        value = AttachmentImageState(
            bitmap = uri?.let {
                withContext(Dispatchers.IO) { decodeSampledBitmap(context.contentResolver, it, 1600) }
            },
            loaded = true,
        )
    }
    val canAct = image.bitmap != null && uri != null
    var pendingSave by remember { mutableStateOf(false) }

    fun save() {
        val target = uri ?: return
        actions.saveImage(attachment, target)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted && pendingSave) {
            save()
        } else if (!granted) {
            actions.onShowNotice(context.getString(R.string.save_to_gallery_permission_denied))
        }
        pendingSave = false
    }

    fun requestSave() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            save()
        } else {
            pendingSave = true
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .padding(start = 16.dp, end = 4.dp, top = 4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.image_preview),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("preview_close")) {
                        Icon(
                            painter = painterResource(R.drawable.ic_close),
                            contentDescription = stringResource(R.string.close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Box(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 480.dp)
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val loaded = image.bitmap
                    when {
                        loaded != null -> Image(
                            bitmap = loaded.asImageBitmap(),
                            contentDescription = attachment.relativePath,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)
                                .testTag("attachment_preview"),
                        )
                        image.loaded -> Text(
                            text = stringResource(
                                if (attachment.isCloudMissing()) {
                                    R.string.attachment_not_synced
                                } else {
                                    R.string.attachment_unavailable
                                },
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(
                                if (attachment.isCloudMissing()) "attachment_not_synced" else "attachment_unavailable",
                            ),
                        )
                        else -> CircularProgressIndicator()
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { requestSave() },
                        enabled = canAct,
                        modifier = Modifier.size(48.dp).testTag("preview_save"),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_save_to_gallery),
                            contentDescription = stringResource(R.string.preview_save),
                        )
                    }
                    IconButton(
                        onClick = { uri?.let { actions.shareImage(attachment, it) } },
                        enabled = canAct,
                        modifier = Modifier.size(48.dp).testTag("preview_share"),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_share),
                            contentDescription = stringResource(R.string.preview_share),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioAttachmentRow(
    attachment: MessageAttachment,
    playing: Boolean,
    onToggle: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag("message_audio_${attachment.id}"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = onToggle,
                modifier = Modifier.testTag("play_audio_${attachment.id}"),
            ) {
                Text(if (playing) "■" else "▶")
            }
            Text(
                text = formatDuration(attachment.durationMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 10.dp),
            )
            if (attachment.isCloudMissing()) {
                Text(
                    text = stringResource(R.string.attachment_not_synced),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 10.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileAttachmentRow(
    attachment: MessageAttachment,
    selectMode: Boolean,
    onSelect: () -> Unit,
    onLongPress: () -> Unit,
    onOpen: () -> Unit,
) {
    val typeLabel = fileTypeLabel(attachment)
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .widthIn(max = 280.dp)
            .combinedClickable(
                onClick = { if (selectMode) onSelect() else onOpen() },
                onLongClick = onLongPress,
            )
            .testTag("message_file_${attachment.id}"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = typeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
            Column(modifier = Modifier.padding(start = 10.dp)) {
                Text(
                    text = attachment.displayFileName(),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (attachment.isCloudMissing()) {
                        stringResource(R.string.attachment_not_synced)
                    } else {
                        stringResource(R.string.file_type_label, typeLabel)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 文件类型标签：优先使用文件名扩展名，缺失时回退 MIME 子类型。 */
private fun fileTypeLabel(attachment: MessageAttachment): String {
    val extension = attachment.displayFileName().substringAfterLast('.', "")
    if (extension.isNotBlank() && extension.length <= 12) return extension.uppercase()
    return attachment.mimeType.substringAfter('/', "").ifBlank { "FILE" }.uppercase()
}

/** 云端同步只传附件元数据，缺失媒体以占位路径标记。 */
private fun MessageAttachment.isCloudMissing(): Boolean =
    relativePath.substringAfterLast('/').startsWith("cloud-missing-")

@Composable
private fun DraftAttachmentStrip(attachments: List<MessageAttachment>, actions: ChatActions) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        modifier = Modifier.fillMaxWidth().testTag("draft_attachments"),
    ) {
        items(attachments, key = { it.id }) { attachment ->
            DraftAttachmentItem(attachment, actions)
        }
    }
}

@Composable
private fun DraftAttachmentItem(attachment: MessageAttachment, actions: ChatActions) {
    val context = LocalContext.current
    val uri = actions.attachmentUri(attachment.relativePath)
    Box(modifier = Modifier.testTag("draft_attachment_${attachment.id}")) {
        if (attachment.kind == "image") {
            val bitmap by produceState<Bitmap?>(initialValue = null, uri) {
                value = uri?.let {
                    withContext(Dispatchers.IO) { decodeSampledBitmap(context.contentResolver, it, 200) }
                }
            }
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center,
            ) {
                val loaded = bitmap
                if (loaded != null) {
                    Image(
                        bitmap = loaded.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = stringResource(R.string.image),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else if (attachment.kind == "audio") {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.4f),
                shape = RoundedCornerShape(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.height(72.dp).padding(horizontal = 12.dp),
                ) {
                    Text("▶", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = formatDuration(attachment.durationMs),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        } else {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.4f),
                shape = RoundedCornerShape(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.height(72.dp).widthIn(max = 200.dp).padding(horizontal = 10.dp),
                ) {
                    Text(
                        text = fileTypeLabel(attachment),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = attachment.displayFileName(),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(22.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.error)
                .clickable { actions.onRemoveDraftAttachment(attachment) }
                .testTag("remove_draft_${attachment.id}"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "×",
                color = MaterialTheme.colorScheme.onError,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun RecordingStrip(elapsedMs: Long, onStop: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("recording_strip"),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(Color(0xFFD32F2F))
                .testTag("recording_dot"),
        )
        Text(
            text = stringResource(R.string.recording),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(start = 8.dp),
        )
        Text(
            text = formatDuration(elapsedMs),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp).testTag("recording_time"),
        )
        Spacer(modifier = Modifier.weight(1f))
        TextButton(onClick = onStop, modifier = Modifier.testTag("stop_recording")) {
            Text(stringResource(R.string.stop_recording))
        }
    }
}

private class AudioController(private val context: android.content.Context) {
    private var player: MediaPlayer? = null
    var playingKey by mutableStateOf<String?>(null)
        private set

    fun toggle(key: String, uri: Uri?) {
        if (playingKey == key) {
            stop()
            return
        }
        stop()
        if (uri == null) return
        val next = MediaPlayer()
        try {
            next.setDataSource(context, uri)
            next.setOnCompletionListener { stop() }
            next.setOnErrorListener { _, _, _ ->
                stop()
                true
            }
            next.prepare()
            next.start()
            player = next
            playingKey = key
        } catch (_: Exception) {
            runCatching { next.release() }
            player = null
            playingKey = null
        }
    }

    fun stop() {
        player?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        player = null
        playingKey = null
    }

    fun release() = stop()
}

@Composable
private fun rememberAudioController(): AudioController {
    val context = LocalContext.current
    val controller = remember { AudioController(context) }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    return controller
}

private fun formatDuration(durationMs: Long): String {
    val seconds = (durationMs / 1000).coerceAtLeast(0)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

@Composable
internal fun buildSegmentsText(segments: List<MessageFormatSegment>): AnnotatedString =
    buildAnnotatedString {
        segments.forEachIndexed { index, segment ->
            if (index > 0) append('\n')
            val format = BubbleFormat.fromId(segment.formatId)
            withStyle(
                SpanStyle(
                    color = formatColor(format),
                    fontWeight = if (format != null && BubbleTextStyle.Bold in format.styles) {
                        FontWeight.Bold
                    } else {
                        null
                    },
                    fontStyle = if (format != null && BubbleTextStyle.Italic in format.styles) {
                        FontStyle.Italic
                    } else {
                        null
                    },
                    textDecoration = if (format != null && BubbleTextStyle.StrikeThrough in format.styles) {
                        TextDecoration.LineThrough
                    } else {
                        null
                    },
                ),
            ) {
                append(segment.text)
            }
        }
    }

/** 气泡正文里的网页链接：遇到空白、引号或中文句读即结束，避免把后续正文并进地址。 */
private val MESSAGE_URL = Regex("https?://[^\\s<>\"'。，、；：！？）》】」』‘’“”]+", RegexOption.IGNORE_CASE)
private const val URL_TRAILING_CHARS = "。，；：！？、）》】」』,.;:!?'\""

/**
 * 给气泡正文中的网页链接加上可点击注解，点击后交给系统打开浏览器；
 * 多选状态下不加注解，让整条气泡的点击继续用于切换选中。
 */
internal fun linkified(
    text: AnnotatedString,
    linkColor: Color,
    enabled: Boolean,
    onOpen: (String) -> Unit,
): AnnotatedString {
    if (!enabled) return text
    val builder = AnnotatedString.Builder(text)
    for (match in MESSAGE_URL.findAll(text.text)) {
        val url = match.value.trimEnd(*URL_TRAILING_CHARS.toCharArray())
        if (url.length <= "https://".length) continue
        builder.addLink(
            LinkAnnotation.Url(
                url = url,
                styles = TextLinkStyles(
                    style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                ),
                linkInteractionListener = { onOpen(url) },
            ),
            start = match.range.first,
            end = match.range.first + url.length,
        )
    }
    return builder.toAnnotatedString()
}

@Composable
private fun formatTextStyle(
    format: BubbleFormat?,
    base: TextStyle = MaterialTheme.typography.bodyLarge,
): TextStyle = base.copy(
    fontWeight = if (format != null && BubbleTextStyle.Bold in format.styles) {
        FontWeight.Bold
    } else {
        base.fontWeight
    },
    fontStyle = if (format != null && BubbleTextStyle.Italic in format.styles) {
        FontStyle.Italic
    } else {
        base.fontStyle
    },
    textDecoration = if (format != null && BubbleTextStyle.StrikeThrough in format.styles) {
        TextDecoration.LineThrough
    } else {
        base.textDecoration
    },
)

@Composable
private fun FormatOption(
    format: BubbleFormat?,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            )
            .border(
                width = 2.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                shape = CircleShape,
            )
            .clickable(onClick = onClick)
            .testTag(tag),
    ) {
        Text(
            text = "Aa",
            style = formatTextStyle(format, MaterialTheme.typography.titleLarge),
            color = formatColor(format),
        )
    }
}

@Composable
private fun formatColor(format: BubbleFormat?): Color = when (format?.color) {
    BubbleColor.Red -> Color(0xFFC62828)
    BubbleColor.Yellow -> Color(0xFFB26A00)
    BubbleColor.Green -> Color(0xFF2E7D32)
    null -> Color.Unspecified
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageActionSheet(
    message: MessageRecord,
    reactions: List<ReactionRecord>,
    actions: ChatActions,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
) {
    val applied = reactions.firstNotNullOfOrNull { BubbleFormat.fromId(it.emoji) }
    val copiedText = stringResource(R.string.copied)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(bottom = 16.dp)) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                val apply = { next: BubbleFormat? ->
                    actions.onApplyBubbleFormat(message.id, next?.id)
                }
                items(BubbleTextStyle.entries, key = { it.id }) { style ->
                    FormatOption(
                        format = BubbleFormat(styles = setOf(style)),
                        selected = applied?.styles?.contains(style) == true,
                        tag = "format_option_${style.id}",
                    ) { apply((applied ?: BubbleFormat()).toggleStyle(style)) }
                }
                item { Spacer(modifier = Modifier.width(12.dp)) }
                items(BubbleColor.entries, key = { it.id }) { color ->
                    FormatOption(
                        format = BubbleFormat(color = color),
                        selected = applied?.color == color,
                        tag = "format_option_${color.id}",
                    ) { apply((applied ?: BubbleFormat()).toggleColor(color)) }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                MessageActionCard("“", stringResource(R.string.quote), "menu_quote", Modifier.weight(1f)) {
                    onDismiss()
                    actions.onRequestQuote(message)
                }
                MessageActionCard("↪", stringResource(R.string.forward_title), "menu_forward", Modifier.weight(1f)) {
                    onDismiss()
                    actions.onForwardMessage(message)
                }
                MessageActionCard("⧉", stringResource(R.string.copy), "menu_copy", Modifier.weight(1f)) {
                    onDismiss()
                    onCopy(message.linkCard?.url ?: message.currentContent)
                    if (message.linkCard != null) actions.onShowNotice(copiedText)
                }
                if (message.role == "user" && message.linkCard == null) {
                    MessageActionCard("✎", stringResource(R.string.edit), "menu_edit", Modifier.weight(1f)) {
                        onDismiss()
                        actions.onRequestEdit(message)
                    }
                }
                MessageActionCard("☑", stringResource(R.string.multi_select), "menu_multi", Modifier.weight(1f)) {
                    onDismiss()
                    actions.onStartMultiSelect(message)
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Column {
                    SheetRow(
                        label = stringResource(R.string.set_reminder),
                        tag = "menu_reminder",
                    ) {
                        onDismiss()
                        actions.onRequestMessageReminder(message)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SheetRow(
                        label = stringResource(R.string.show_history),
                        enabled = message.contentVersion > 1,
                        tag = "menu_history",
                    ) {
                        onDismiss()
                        actions.onShowHistory(message)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SheetRow(
                        label = stringResource(R.string.delete),
                        color = MaterialTheme.colorScheme.error,
                        tag = "menu_delete",
                    ) {
                        onDismiss()
                        actions.onRequestDeleteMessages(setOf(message.id))
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageActionCard(
    symbol: String,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.testTag(tag).clickable(onClick = onClick),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(vertical = 14.dp),
        ) {
            Text(symbol, style = MaterialTheme.typography.titleLarge)
            Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun SheetRow(
    label: String,
    tag: String,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        color = color.copy(alpha = if (enabled) 1f else 0.38f),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrganizationResultsScreen(
    state: ChatUiState,
    onBack: () -> Unit,
    onRegenerate: () -> Unit,
    onExport: (DocumentExportFormat) -> Unit,
    actions: ChatActions = ChatActions(),
) {
    val sessionId = state.resultSessionId ?: return
    val title = state.sessions.firstOrNull { it.id == sessionId }?.title
        ?: stringResource(R.string.organization_result_title)
    val document = state.resultDocument
    val organizing = sessionId in state.organizingSessions
    val error = state.resultError ?: state.organizationErrors[sessionId]
    var preview by remember { mutableStateOf<MessageAttachment?>(null) }
    val resultOrder = remember(state.resultSessionId, state.sessions) {
        state.sessions.firstOrNull { it.id == state.resultSessionId }?.messageOrder.orEmpty()
    }
    val blocks = remember(document, state.resultMessages, resultOrder) {
        document?.let {
            SessionDocumentBlocks.build(it, state.resultMessages, messageOrder = resultOrder)
        }.orEmpty()
    }
    val imageCache = remember { mutableMapOf<String, Bitmap>() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.result_title_with_name, title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.back)) } },
                actions = {
                    TextButton(
                        onClick = onRegenerate,
                        enabled = !organizing,
                        modifier = Modifier.testTag("regenerate_organization"),
                    ) {
                        Text(
                            if (organizing) {
                                stringResource(R.string.organizing_action)
                            } else {
                                stringResource(R.string.reprocess)
                            },
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).testTag("organization_results")) {
            if (document == null) {
                Box(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (organizing) {
                            stringResource(R.string.organizing_status)
                        } else {
                            error ?: stringResource(R.string.result_not_generated)
                        },
                        color = if (!organizing && error != null) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp).testTag("organization_empty"),
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        text = stringResource(
                            R.string.generated_at,
                            LocalizedFormats.formatDateTime(
                                document.generatedAt,
                                ZoneId.systemDefault(),
                            ),
                        ) +
                            " · " + stringResource(R.string.message_count, document.messageCount) +
                            if (document.modelSnapshot.isNotBlank() &&
                                document.modelSnapshot != LOCAL_ORGANIZE_SNAPSHOT
                            ) {
                                " · ${document.modelSnapshot}"
                            } else {
                                ""
                            },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (document.isMock) {
                        Text(
                            text = stringResource(R.string.history_results),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    if (organizing) {
                        Text(
                            text = stringResource(R.string.organizing_status),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp).testTag("organization_running"),
                        )
                    }
                    if (error != null) {
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(top = 4.dp).testTag("organization_error"),
                        )
                    }
                }
                HorizontalDivider()
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    itemsIndexed(blocks) { index, block ->
                        when (block) {
                            is DocumentBlock.Text -> Text(
                                text = markdownAnnotatedString(block.markdown),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                    .then(if (index == 0) Modifier.testTag("organization_document") else Modifier),
                            )
                            is DocumentBlock.Images -> Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                block.attachments.forEach { attachment ->
                                    DocumentImage(
                                        attachment = attachment,
                                        uri = actions.attachmentUri(attachment.relativePath),
                                        cache = imageCache,
                                        onClick = { preview = attachment },
                                    )
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    DocumentExportFormat.values().forEach { format ->
                        TextButton(
                            onClick = { onExport(format) },
                            enabled = !organizing,
                            modifier = Modifier.testTag("export_${format.extension}"),
                        ) {
                            Text(stringResource(format.labelRes))
                        }
                    }
                }
            }
        }
    }
    preview?.let { attachment ->
        AttachmentPreviewDialog(
            attachment = attachment,
            uri = actions.attachmentUri(attachment.relativePath),
            onDismiss = { preview = null },
            actions = actions,
        )
    }
}

@Composable
private fun DocumentImage(
    attachment: MessageAttachment,
    uri: Uri?,
    cache: MutableMap<String, Bitmap>,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val image by produceState(AttachmentImageState(), uri) {
        val cached = cache[attachment.relativePath]
        if (cached != null) {
            value = AttachmentImageState(cached, true)
            return@produceState
        }
        val bitmap = uri?.let {
            withContext(Dispatchers.IO) { decodeSampledBitmap(context.contentResolver, it, 1600) }
        }
        if (bitmap != null) cache[attachment.relativePath] = bitmap
        value = AttachmentImageState(bitmap, true)
    }
    Box(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = 80.dp, max = 320.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.4f))
            .clickable(enabled = image.bitmap != null, onClick = onClick)
            .testTag("document_image_${attachment.id}"),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = image.bitmap
        when {
            loaded != null -> Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = attachment.relativePath,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
            )
            image.loaded -> Text(
                text = stringResource(R.string.attachment_unavailable),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(8.dp),
            )
        }
    }
}

@Composable
private fun Composer(state: ChatUiState, actions: ChatActions, compact: Boolean) {
    val context = LocalContext.current
    // 进入编辑或引用时都要聚焦输入框并拉起输入法。
    val inputFocusRequester = rememberEditInputFocus(state.editing?.id ?: state.quoteTarget?.id)
    var inputValue by remember {
        mutableStateOf(TextFieldValue(state.input, TextRange(state.input.length)))
    }
    // 进入编辑时把光标放到正文末尾，避免落在开头。
    LaunchedEffect(state.editing?.id) {
        if (state.editing != null) {
            inputValue = TextFieldValue(state.input, TextRange(state.input.length))
        }
    }
    LaunchedEffect(state.input) {
        if (state.input != inputValue.text) {
            inputValue = TextFieldValue(state.input, TextRange(state.input.length))
        }
    }

    val recorder = remember { VoiceRecorder(context) }
    var recording by remember { mutableStateOf(false) }
    var elapsedMs by remember { mutableLongStateOf(0L) }

    fun startRecording() {
        recorder.start()
            .onSuccess {
                recording = true
                elapsedMs = 0L
            }
            .onFailure { actions.onShowNotice(it.message ?: context.getString(R.string.record_failed)) }
    }

    fun stopRecording(auto: Boolean = false) {
        if (!recording) return
        recording = false
        elapsedMs = 0L
        recorder.stop()
            .onSuccess { clip ->
                if (clip == null) {
                    actions.onShowNotice(context.getString(R.string.record_too_short))
                } else {
                    if (auto) actions.onShowNotice(context.getString(R.string.record_auto_stopped))
                    actions.onVoiceRecorded(clip.file, clip.durationMs)
                }
            }
            .onFailure { actions.onShowNotice(it.message ?: context.getString(R.string.record_failed)) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startRecording()
        } else {
            actions.onShowNotice(context.getString(R.string.record_permission_denied))
        }
    }

    fun requestOrStartRecording() {
        when {
            recording -> stopRecording()
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED -> startRecording()
            else -> permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK_IMAGES),
    ) { uris -> if (uris.isNotEmpty()) actions.onImagesPicked(uris) }

    DisposableEffect(recorder) {
        onDispose { recorder.cancel() }
    }

    LaunchedEffect(recording) {
        if (!recording) return@LaunchedEffect
        while (recording) {
            delay(200)
            elapsedMs = recorder.elapsedMs()
            if (elapsedMs >= VoiceRecorder.MAX_DURATION_MS) {
                stopRecording(auto = true)
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = if (compact) 0.dp else 6.dp),
    ) {
        val editingMessage = state.editing
        if (editingMessage != null) {
            StatusStrip(
                text = composerStatusText(
                    prefix = stringResource(R.string.editing_prefix),
                    hint = stringResource(R.string.editing_hint),
                    message = editingMessage,
                ),
                onCancel = actions.onCancelEdit,
                testTag = "cancel_edit",
            )
        }
        val quoteMessage = state.quoteTarget
        if (quoteMessage != null) {
            StatusStrip(
                text = composerStatusText(
                    prefix = stringResource(R.string.quoting_prefix),
                    hint = stringResource(R.string.quoting_hint),
                    message = quoteMessage,
                ),
                onCancel = actions.onCancelQuote,
                testTag = "cancel_quote",
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth().testTag("composer"),
            color = if (isSystemInDarkTheme()) Color(0xFF26272A) else Color(0xFFF0F2F2),
            shape = RoundedCornerShape(28.dp),
        ) {
            Column(
                modifier = Modifier.padding(
                    start = 8.dp,
                    end = 8.dp,
                    top = if (compact) 4.dp else 14.dp,
                    bottom = if (compact) 2.dp else 8.dp,
                ),
            ) {
                if (recording) {
                    RecordingStrip(elapsedMs = elapsedMs, onStop = { stopRecording() })
                } else if (state.draftAttachments.isNotEmpty()) {
                    DraftAttachmentStrip(state.draftAttachments, actions)
                }
                BasicTextField(
                    value = inputValue,
                    onValueChange = {
                        inputValue = it
                        actions.onInputChange(it.text)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = if (compact) 24.dp else 36.dp)
                        .padding(horizontal = 12.dp)
                        .focusRequester(inputFocusRequester)
                        .testTag("chat_input"),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    singleLine = compact,
                    maxLines = if (compact) 1 else 4,
                    decorationBox = { innerTextField ->
                        val sharing = state.activeSessionId?.let { it in state.sharedSessionIds } == true
                        Box {
                            if (inputValue.text.isEmpty()) {
                                Text(
                                    stringResource(if (sharing) R.string.input_hint_shared else R.string.input_hint),
                                    style = MaterialTheme.typography.bodyLarge,
                                    // 分享提示保留占位提示的常规字重，仅用柔和的红色区分，避免与正文争夺视觉焦点。
                                    color = if (sharing) {
                                        MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                imagePicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                            enabled = !state.busy && state.editing == null && !recording,
                            modifier = Modifier.testTag("image_button"),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_attach),
                                contentDescription = stringResource(R.string.image),
                            )
                        }
                        if (!recording && (state.draftAttachments.isNotEmpty() || state.input.isNotBlank())) {
                            IconButton(
                                onClick = { requestOrStartRecording() },
                                enabled = !state.busy && state.editing == null,
                                modifier = Modifier.testTag("voice_attach_button"),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_waveform),
                                    contentDescription = stringResource(R.string.voice),
                                )
                            }
                        }
                    }
                    val hasContent = state.input.isNotBlank() || state.draftAttachments.isNotEmpty()
                    if (state.editing != null) {
                        Button(
                            onClick = actions.onSend,
                            enabled = state.input.isNotBlank() && !state.busy,
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.testTag("send_button"),
                        ) {
                            Text(stringResource(R.string.save))
                        }
                    } else if (hasContent) {
                        FilledIconButton(
                            onClick = actions.onSend,
                            enabled = !state.busy && state.directoryReady && !recording,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.onSurface,
                                contentColor = MaterialTheme.colorScheme.surface,
                            ),
                            modifier = Modifier.testTag("send_button"),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_send_up),
                                contentDescription = stringResource(R.string.send),
                            )
                        }
                    } else {
                        Button(
                            onClick = { requestOrStartRecording() },
                            enabled = !state.busy,
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.testTag("voice_button"),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_waveform),
                                contentDescription = null,
                            )
                            Text(
                                text = if (recording) {
                                    stringResource(R.string.stop_recording)
                                } else {
                                    stringResource(R.string.voice)
                                },
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 编辑 / 引用提示条展示消息正文摘要，内容过长时由 [StatusStrip] 单行截断；
 * 没有文字时显示首个附件的文件名与后缀，再没有附件才回退到原提示语。
 */
private fun composerStatusText(prefix: String, hint: String, message: MessageRecord): String {
    val content = message.currentContent.ifBlank { message.rawContent }.trim()
    if (content.isNotEmpty()) return prefix + content
    val attachment = message.attachments.firstOrNull() ?: return hint
    return prefix + attachment.displayFileName()
}

@Composable
private fun StatusStrip(text: String, onCancel: () -> Unit, testTag: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onCancel, modifier = Modifier.testTag(testTag)) {
            Text(stringResource(R.string.cancel))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatDrawer(
    state: ChatUiState,
    actions: ChatActions,
    hasUpdate: Boolean,
    onCloseDrawer: () -> Unit,
) {
    var menuSessionId by remember { mutableStateOf<String?>(null) }
    // 长按落点（相对当前行），让弹出的菜单出现在手指附近。
    var menuAnchor by remember { mutableStateOf(Offset.Zero) }
    ModalDrawerSheet {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onCloseDrawer()
                        actions.onOpenSettings()
                    }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp)
                    .testTag("settings_entry"),
            ) {
                Text(
                    "⚙",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (hasUpdate) MaterialTheme.colorScheme.error else Color.Unspecified,
                )
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier.padding(start = 12.dp),
                ) {
                    Text(
                        stringResource(R.string.settings),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (hasUpdate) {
                        Surface(
                            color = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
                        ) {
                            Text(
                                stringResource(R.string.update_available_badge),
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                modifier = Modifier
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                                    .testTag("update_badge"),
                            )
                        }
                    }
                }
            }
            Button(
                onClick = {
                    onCloseDrawer()
                    actions.onNewSession()
                },
                enabled = state.directoryReady,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("new_chat"),
            ) {
                Text(stringResource(R.string.new_chat))
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, end = 8.dp, bottom = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.history),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                val byCreated = state.sessionSortOrder == SessionSortOrder.Created
                val context = LocalContext.current
                FilledTonalIconButton(
                    onClick = {
                        actions.onToggleSessionSort()
                        Toast.makeText(
                            context,
                            context.getString(
                                if (byCreated) R.string.sort_modified_done else R.string.sort_created_done,
                            ),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    modifier = Modifier.testTag("session_sort"),
                ) {
                    Icon(
                        painter = painterResource(
                            if (byCreated) R.drawable.ic_sort_created else R.drawable.ic_sort_modified,
                        ),
                        contentDescription = if (byCreated) {
                            stringResource(R.string.sort_created_hint)
                        } else {
                            stringResource(R.string.sort_modified_hint)
                        },
                    )
                }
            }
            LazyColumn(modifier = Modifier.weight(1f)) {
                if (state.sessions.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(R.string.empty_history),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
                items(state.sessions, key = { it.id }) { session ->
                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (session.id == state.activeSessionId) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .pointerInput(session.id) {
                                    // 只记录按下位置，不消费事件，保持点击与长按原有行为。
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        menuAnchor = down.position
                                        do {
                                            val event = awaitPointerEvent()
                                        } while (event.changes.any { it.pressed })
                                    }
                                }
                                .combinedClickable(
                                    onClick = {
                                        onCloseDrawer()
                                        actions.onSelectSession(session.id)
                                    },
                                    onLongClick = { menuSessionId = session.id },
                                )
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .testTag("session_${session.id}"),
                        ) {
                            Text(
                                session.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (session.id in state.unreadOrganizationSessions) {
                                Text(
                                    "●",
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(start = 12.dp)
                                        .testTag("organization_unread_${session.id}")
                                        .clickable {
                                            onCloseDrawer()
                                            actions.onOpenOrganizationResults(session.id)
                                        },
                                )
                            }
                            if (session.id in state.sharedSessionIds) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_link),
                                    contentDescription = stringResource(R.string.sharing_on),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 12.dp)
                                        .size(16.dp)
                                        .testTag("shared_session_${session.id}"),
                                )
                            }
                        }
                        // 以落点为锚：零尺寸容器定位到手指处，菜单从该点向右下展开。
                        Box(
                            modifier = Modifier.offset {
                                IntOffset(menuAnchor.x.roundToInt(), menuAnchor.y.roundToInt())
                            },
                        ) {
                            DropdownMenu(
                                expanded = menuSessionId == session.id,
                                onDismissRequest = { menuSessionId = null },
                                offset = DpOffset(8.dp, 8.dp),
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.rename)) },
                                    onClick = {
                                        menuSessionId = null
                                        actions.onRequestRename(session)
                                    },
                                )
                                if (state.sessions.size > 1) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.delete)) },
                                        onClick = {
                                            menuSessionId = null
                                            actions.onRequestDelete(session)
                                        },
                                        modifier = Modifier.testTag("delete_session_${session.id}"),
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.share)) },
                                    onClick = {
                                        menuSessionId = null
                                        onCloseDrawer()
                                        actions.onOpenSharePreview(session.id)
                                    },
                                    modifier = Modifier.testTag("share_session_${session.id}"),
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.export)) },
                                    onClick = {
                                        menuSessionId = null
                                        onCloseDrawer()
                                        actions.onOpenOrganizationResults(session.id)
                                    },
                                    modifier = Modifier.testTag("export_session_${session.id}"),
                                )
                            }
                        }
                    }
                }
                if (state.sessions.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(R.string.empty_history),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 主界面闹钟入口：逐行展示全部待触发提醒，支持快捷取消与跳转。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderListSheet(state: ChatUiState, actions: ChatActions) {
    val zone = remember { ZoneId.systemDefault() }
    val timeFormatter = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm") }
    ModalBottomSheet(
        onDismissRequest = actions.onCloseReminderList,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(
                stringResource(R.string.reminder_list_title),
                style = MaterialTheme.typography.titleLarge,
            )
            if (state.scheduledReminders.isEmpty()) {
                Text(
                    stringResource(R.string.reminder_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                state.scheduledReminders.forEach { preview ->
                    ReminderPreviewRow(preview, zone, timeFormatter, actions)
                }
            }
        }
    }
}

@Composable
private fun ReminderPreviewRow(
    preview: ReminderPreview,
    zone: ZoneId,
    formatter: DateTimeFormatter,
    actions: ChatActions,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { actions.onOpenReminder(preview.id) }
            .testTag("reminder_preview_${preview.id}")
            .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                Instant.ofEpochMilli(preview.triggerAt).atZone(zone).format(formatter),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                preview.text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(
            onClick = { actions.onCancelReminder(preview.id) },
            modifier = Modifier.testTag("reminder_preview_cancel_${preview.id}"),
        ) {
            Text(stringResource(R.string.reminder_cancel))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderDialog(
    target: ReminderTarget,
    reminders: List<ReminderRecord>,
    actions: ChatActions,
) {
    val zone = remember { ZoneId.systemDefault() }
    val dateFormatter = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd") }
    val timeFormatter = remember { DateTimeFormatter.ofPattern("HH:mm") }
    val now = remember { LocalDateTime.now() }
    val nowMillis = remember { System.currentTimeMillis() }
    val initialTime = remember {
        defaultReminderInstant(nowMillis, target.suggestedAt, zone)
            .atZone(zone)
            .toLocalDateTime()
    }
    var date by remember { mutableStateOf(initialTime.toLocalDate()) }
    var time by remember {
        mutableStateOf(initialTime.toLocalTime().withSecond(0).withNano(0))
    }
    var preset by remember { mutableStateOf<String?>(null) }
    var choosingDate by remember { mutableStateOf(false) }
    var choosingTime by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val pastTimeError = stringResource(R.string.reminder_past_time)
    // 单条消息的提醒面板只展示这条消息自己的提醒计划，不列出整个会话的提醒。
    val pending = reminders.filter {
        it.status == REMINDER_SCHEDULED && it.triggerAt > nowMillis && it.messageId == target.messageId
    }
    val triggerAt = remember(date, time) {
        LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()
    }
    val applyPreset: (String) -> Unit = { key ->
        val targetTime = when (key) {
            "hour" -> now.plusHours(1)
            "tomorrow" -> now.toLocalDate().plusDays(1).atTime(LocalTime.of(9, 0))
            else -> now.toLocalDate().plusDays(2).atTime(LocalTime.of(9, 0))
        }.withSecond(0).withNano(0)
        preset = key
        date = targetTime.toLocalDate()
        time = targetTime.toLocalTime()
        error = null
    }
    ModalBottomSheet(
        onDismissRequest = actions.onDismissReminder,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(
                stringResource(R.string.reminder_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                target.messagePreview?.let {
                    stringResource(R.string.reminder_target_message, it)
                } ?: target.sessionTitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    ReminderPresetRow(
                        label = stringResource(R.string.reminder_preset_hour),
                        selected = preset == "hour",
                        tag = "reminder_preset_hour",
                    ) { applyPreset("hour") }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ReminderPresetRow(
                        label = stringResource(R.string.reminder_preset_tomorrow),
                        selected = preset == "tomorrow",
                        tag = "reminder_preset_tomorrow",
                    ) { applyPreset("tomorrow") }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ReminderPresetRow(
                        label = stringResource(R.string.reminder_preset_day_after),
                        selected = preset == "dayAfter",
                        tag = "reminder_preset_day_after",
                    ) { applyPreset("dayAfter") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { choosingDate = true },
                    modifier = Modifier.weight(1f),
                ) { Text(date.format(dateFormatter)) }
                OutlinedButton(
                    onClick = { choosingTime = true },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("reminder_time_button"),
                ) { Text(time.format(timeFormatter)) }
            }
            Text(
                stringResource(
                    R.string.reminder_scheduled_at,
                    LocalizedFormats.formatDateTime(
                        LocalDateTime.of(date, time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                        ZoneId.systemDefault(),
                    ),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(R.string.reminder_background_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (pending.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    stringResource(R.string.reminder_pending_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    pending.forEach { reminder ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                LocalizedFormats.formatDateTime(reminder.triggerAt, zone),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { actions.onCancelReminder(reminder.id) }) {
                                Text(stringResource(R.string.cancel_reminder_action))
                            }
                        }
                    }
                }
            }
            error?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(onClick = actions.onDismissReminder) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    onClick = {
                        if (triggerAt <= System.currentTimeMillis()) {
                            error = pastTimeError
                        } else {
                            actions.onConfirmReminder(triggerAt)
                        }
                    },
                    modifier = Modifier.testTag("reminder_confirm"),
                ) { Text(stringResource(R.string.reminder_confirm)) }
            }
        }
    }
    if (choosingDate) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(zone).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { choosingDate = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let {
                        date = Instant.ofEpochMilli(it).atZone(ZoneId.of("UTC")).toLocalDate()
                        preset = null
                    }
                    choosingDate = false
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { choosingDate = false }) { Text(stringResource(R.string.cancel)) }
            },
        ) { DatePicker(state = pickerState) }
    }
    if (choosingTime) {
        ReminderTimeWheelDialog(
            initial = time,
            onDismiss = { choosingTime = false },
            onConfirm = {
                time = it
                preset = null
                choosingTime = false
            },
        )
    }
}

private val ReminderWheelItemHeight = 40.dp
private const val ReminderWheelVisibleItems = 5

/** 时、分用上下滚轮选择；圆盘（表盘）在小屏上拖动不便。 */
@Composable
private fun ReminderTimeWheelDialog(
    initial: LocalTime,
    onDismiss: () -> Unit,
    onConfirm: (LocalTime) -> Unit,
) {
    var hour by remember { mutableIntStateOf(initial.hour) }
    var minute by remember { mutableIntStateOf(initial.minute) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.choose_time)) },
        text = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ReminderWheelColumn(
                    count = 24,
                    initialIndex = initial.hour,
                    tag = "reminder_hour_wheel",
                    onSelected = { hour = it },
                    modifier = Modifier.weight(1f),
                )
                Text(":", style = MaterialTheme.typography.headlineSmall)
                ReminderWheelColumn(
                    count = 60,
                    initialIndex = initial.minute,
                    tag = "reminder_minute_wheel",
                    onSelected = { minute = it },
                    modifier = Modifier.weight(1f),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(LocalTime.of(hour, minute)) }) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** 单列滚轮：停在中间的一行即选中值，滑动结束后吸附到整行；虚拟长列表实现首尾循环。 */
@Composable
private fun ReminderWheelColumn(
    count: Int,
    initialIndex: Int,
    tag: String,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val itemCount = remember(count) { reminderWheelItemCount(count) }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = remember(count, initialIndex) {
            reminderWheelInitialIndex(count, initialIndex)
        },
    )
    val wheelHeight = ReminderWheelItemHeight * ReminderWheelVisibleItems
    val selected by remember(count, itemCount) {
        derivedStateOf {
            val info = listState.layoutInfo
            val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
            info.visibleItemsInfo
                .minByOrNull { abs(it.offset + it.size / 2f - center) }
                ?.index
                ?.coerceIn(0, itemCount - 1)
                ?: reminderWheelInitialIndex(count, initialIndex)
        }
    }
    val selectedValue = reminderWheelValue(selected, count)
    LaunchedEffect(selectedValue) { onSelected(selectedValue) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.height(wheelHeight),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ReminderWheelItemHeight)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer),
        )
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                vertical = (wheelHeight - ReminderWheelItemHeight) / 2,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            flingBehavior = rememberSnapFlingBehavior(lazyListState = listState),
            modifier = Modifier
                .fillMaxSize()
                .testTag(tag),
        ) {
            items(itemCount) { index ->
                val value = reminderWheelValue(index, count)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.height(ReminderWheelItemHeight),
                ) {
                    Text(
                        value.toString().padStart(2, '0'),
                        style = if (index == selected) {
                            MaterialTheme.typography.titleLarge
                        } else {
                            MaterialTheme.typography.bodyLarge
                        },
                        color = if (index == selected) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReminderPresetRow(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            )
            .clickable(onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Text(
                "✓",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

@Composable
private fun RenameDialog(session: SessionRecord, actions: ChatActions) {
    var title by remember(session.id) { mutableStateOf(session.title) }
    AlertDialog(
        onDismissRequest = actions.onCancelRename,
        title = { Text(stringResource(R.string.rename_title)) },
        text = {
            val focusRequester = rememberEditInputFocus(session.id, focusBeforeWindow = true)
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                modifier = Modifier.focusRequester(focusRequester).testTag("rename_input"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { actions.onConfirmRename(title) },
                enabled = title.isNotBlank(),
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = actions.onCancelRename) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun DeleteSessionDialog(session: SessionRecord, actions: ChatActions) {
    AlertDialog(
        onDismissRequest = actions.onCancelDelete,
        title = { Text(stringResource(R.string.delete_title)) },
        text = { Text(stringResource(R.string.delete_message, session.title)) },
        confirmButton = {
            TextButton(onClick = actions.onConfirmDelete) {
                Text(stringResource(R.string.delete))
            }
        },
        dismissButton = {
            TextButton(onClick = actions.onCancelDelete) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun DeleteMessagesDialog(ids: Set<String>, actions: ChatActions) {
    AlertDialog(
        onDismissRequest = actions.onCancelDeleteMessages,
        title = {
            Text(
                if (ids.size > 1) {
                    stringResource(R.string.delete_messages_title, ids.size)
                } else {
                    stringResource(R.string.delete_message_title)
                },
            )
        },
        text = { Text(stringResource(R.string.delete_message_hint)) },
        confirmButton = {
            TextButton(onClick = actions.onConfirmDeleteMessages, modifier = Modifier.testTag("confirm_delete")) {
                Text(stringResource(R.string.delete))
            }
        },
        dismissButton = {
            TextButton(onClick = actions.onCancelDeleteMessages) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun MergeMessagesDialog(state: ChatUiState, actions: ChatActions) {
    val ids = state.pendingMergeMessages ?: return
    val selected = state.messages.filter { it.id in ids }
        .sortedWith(compareBy<MessageRecord> { it.createdAt }.thenBy { it.id })
    val labels = SessionLabels(
        assistantName = stringResource(R.string.assistant_name),
        assistantSegmentFormat = stringResource(R.string.merged_assistant_segment),
    )
    val previewSegments = buildMergedSegments(
        selected,
        formatOf = { id ->
            state.reactions[id].orEmpty().firstNotNullOfOrNull { BubbleFormat.fromId(it.emoji) }
        },
        labels = labels,
    )
    AlertDialog(
        onDismissRequest = actions.onCancelMergeMessages,
        title = { Text(stringResource(R.string.merge_title, selected.size)) },
        text = {
            Column(modifier = Modifier.heightIn(max = 300.dp)) {
                Text(stringResource(R.string.merge_hint),
                    style = MaterialTheme.typography.bodySmall)
                LazyColumn(modifier = Modifier.padding(top = 8.dp)) {
                    item {
                        Text(buildSegmentsText(previewSegments), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = actions.onConfirmMergeMessages,
                enabled = selected.size >= 2 && !state.busy,
                modifier = Modifier.testTag("confirm_merge_messages"),
            ) {
                Text(stringResource(R.string.merge))
            }
        },
        dismissButton = {
            TextButton(onClick = actions.onCancelMergeMessages) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun HistoryDialog(history: List<EditRecord>, actions: ChatActions) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copiedLabel = stringResource(R.string.copied)
    val copy = { text: String ->
        clipboard.setText(AnnotatedString(text))
        Toast.makeText(context, copiedLabel, Toast.LENGTH_SHORT).show()
    }
    AlertDialog(
        onDismissRequest = actions.onDismissHistory,
        title = { Text(stringResource(R.string.history_title)) },
        text = {
            if (history.isEmpty()) {
                Text(stringResource(R.string.no_edit_history))
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    item {
                        Text(
                            stringResource(R.string.original_content, history.first().oldContent),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { copy(history.first().oldContent) }
                                .padding(bottom = 8.dp),
                        )
                    }
                    items(history, key = { it.toVersion }) { edit ->
                        Text(
                            text = stringResource(R.string.edit_version, edit.toVersion, edit.newContent),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { copy(edit.newContent) }
                                .padding(vertical = 4.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = actions.onDismissHistory) {
                Text(stringResource(R.string.close))
            }
        },
    )
}
