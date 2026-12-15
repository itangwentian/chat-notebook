package com.chatnotebook.app

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.TypedValue
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.core.view.WindowCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.chatnotebook.app.compliance.PrivacyConsent
import com.chatnotebook.app.data.DocumentBlock
import com.chatnotebook.app.data.MessageAttachment
import com.chatnotebook.app.data.PersistentChatRepository
import com.chatnotebook.app.data.SessionDocumentBlocks
import com.chatnotebook.app.reminder.ReminderLockScreenController
import com.chatnotebook.app.reminder.ReminderNotifications
import com.chatnotebook.app.reminder.ReminderScheduler
import com.chatnotebook.app.share.LinkPreviewService
import com.chatnotebook.app.share.SharedContent
import com.chatnotebook.app.share.SharedPayload
import com.chatnotebook.app.share.WebViewLinkPreview
import com.chatnotebook.app.update.UpdateCheck
import com.chatnotebook.app.data.AndroidAppStrings
import com.chatnotebook.app.data.UserMessageException
import com.chatnotebook.app.ui.AppBackHandler
import com.chatnotebook.app.ui.AttachmentOpening
import com.chatnotebook.app.ui.ChatActions
import com.chatnotebook.app.ui.ChatScreen
import com.chatnotebook.app.ui.ChatViewModel
import com.chatnotebook.app.ui.DocumentExportFormat
import com.chatnotebook.app.ui.DocumentExporter
import com.chatnotebook.app.ui.GalleryImageWriter
import com.chatnotebook.app.ui.ImageSharing
import com.chatnotebook.app.ui.MessageSharing
import com.chatnotebook.app.ui.PrivacyConsentScreen
import com.chatnotebook.app.ui.ReminderPermission
import com.chatnotebook.app.ui.SettingsRoute
import com.chatnotebook.app.ui.OrganizationResultsScreen
import com.chatnotebook.app.ui.SessionShareScreen
import com.chatnotebook.app.ui.SharePageState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val repository by lazy { PersistentChatRepository.shared(this) }

    /** 链接卡片抓取：轻量 HTTP 优先，脚本校验页再用 WebView 兜底。 */
    private val linkPreview by lazy { LinkPreviewService(fallback = WebViewLinkPreview(this)) }

    /** 通知点击带来的跳转目标，Compose 侧消费后置空。 */
    private val notificationRoute = MutableStateFlow<ReminderNotifications.Route?>(null)

    /** 其他应用分享进来的内容，Compose 侧消费后置空。 */
    private val sharedPayload = MutableStateFlow<SharedPayload?>(null)

    private fun handleIntent(intent: Intent?) {
        if (intent != null && SharedContent.isShareIntent(intent)) {
            // 系统在 Activity 重建时会重复投递同一 Intent；先换成空 Intent，保证一次分享只处理一次。
            setIntent(Intent(this, MainActivity::class.java))
            val payload = intent.takeIf(SharedContent::isSupportedType)?.let(SharedContent::parse)
            if (payload == null) {
                showToast(R.string.share_unsupported)
            } else {
                sharedPayload.value = payload
            }
            return
        }
        val route = ReminderNotifications.consumeRoute(intent) ?: return
        notificationRoute.value = route
        showOverLockScreen()
    }

    /** 从提醒进入时允许越过锁屏展示对话，确保点亮的屏幕直接显示提醒。 */
    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
    }

    /** 跳转完成后撤销锁屏可见，避免应用之后长期停留在锁屏之上。 */
    private fun clearLockScreenFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(false)
            setTurnScreenOn(false)
        } else {
            @Suppress("DEPRECATION")
            window.clearFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
    }

    private fun showToast(messageRes: Int) {
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
    }

    /** 删除导出失败留下的零字节文件；已有内容的文件保持不变。 */
    private fun discardEmptyDocument(uri: Uri) {
        val empty = runCatching {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length == 0L } ?: false
        }.getOrDefault(false)
        if (empty) runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
    }

    /** 前台更新检查任务；重试尚未结束时不再重复启动。 */
    private var updateCheckJob: Job? = null

    /** 锁屏常驻提醒的同步任务：目录就绪与提醒变化时重新评估展示。 */
    private var lockScreenSyncJob: Job? = null

    private fun startLockScreenSync() {
        if (lockScreenSyncJob?.isActive == true) return
        lockScreenSyncJob = lifecycleScope.launch {
            launch { ReminderLockScreenController.sync(this@MainActivity) }
            launch {
                repository.directoryReady.collect { ready ->
                    if (ready) ReminderLockScreenController.sync(this@MainActivity)
                }
            }
            launch {
                repository.scheduledReminders().collect {
                    ReminderLockScreenController.sync(this@MainActivity)
                }
            }
        }
    }

    /**
     * 前台期间周期性检查更新：每次回到前台立即检查一次，失败会短暂重试；
     * 应用长期停留在前台时也按固定间隔复查，新版本发布后红点能自动出现。
     * 进入后台时任务会被取消，避免在后台发起网络请求。
     */
    private fun startForegroundUpdateChecks() {
        if (updateCheckJob?.isActive == true) return
        updateCheckJob = lifecycleScope.launch {
            while (isActive) {
                var succeeded = false
                var attempt = 0
                while (attempt < UPDATE_CHECK_ATTEMPTS) {
                    if (UpdateCheck.refresh(BuildConfig.VERSION_NAME)) {
                        succeeded = true
                        break
                    }
                    attempt++
                    if (attempt < UPDATE_CHECK_ATTEMPTS) delay(UPDATE_CHECK_RETRY_DELAY_MILLIS)
                }
                // 成功后进入定时复查；全部失败也等待较长时间再试，避免持续空转请求。
                delay(if (succeeded) UPDATE_CHECK_INTERVAL_MILLIS else UPDATE_CHECK_RETRY_INTERVAL_MILLIS)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (PrivacyConsent.isAccepted(this)) {
            repository.lanSync.foreground(true)
            repository.cloudSync.foreground(true)
            lifecycleScope.launch { runCatching { repository.rescheduleReminders() } }
            startForegroundUpdateChecks()
            startLockScreenSync()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStop() {
        // 更新检查与锁屏同步只在前台进行，切到后台时停止；前台服务继续展示。
        updateCheckJob?.cancel()
        updateCheckJob = null
        lockScreenSyncJob?.cancel()
        lockScreenSyncJob = null
        repository.lanSync.foreground(false)
        repository.cloudSync.foreground(false)
        super.onStop()
    }

    /** 应用固定浅色外观，状态栏改用深色内容，避免白色图标在浅色背景上看不清。 */
    private fun applyLightStatusBar() {
        WindowCompat.getInsetsController(window, window.decorView)
            .isAppearanceLightStatusBars = true
        // Android 15 起强制全屏边到边，状态栏透明并由应用背景填充，无需再设置颜色。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val value = TypedValue()
            val background = if (
                theme.resolveAttribute(android.R.attr.colorBackground, value, true) &&
                value.type >= TypedValue.TYPE_FIRST_COLOR_INT &&
                value.type <= TypedValue.TYPE_LAST_COLOR_INT
            ) {
                value.data
            } else {
                Color.WHITE
            }
            @Suppress("DEPRECATION")
            window.statusBarColor = background
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLightStatusBar()
        handleIntent(intent)
        setContent {
            MaterialTheme {
                var consented by remember {
                    mutableStateOf(PrivacyConsent.isAccepted(this@MainActivity))
                }
                if (!consented) {
                    PrivacyConsentScreen(
                        onAgree = {
                            PrivacyConsent.accept(this@MainActivity)
                            consented = true
                            repository.lanSync.foreground(true)
                            repository.cloudSync.foreground(true)
                            // 首次同意隐私政策时 Activity 已处于前台，不会再次触发 onStart，这里补一次检查。
                            startForegroundUpdateChecks()
                            startLockScreenSync()
                        },
                        onExit = { finish() },
                    )
                } else {
                val model: ChatViewModel = viewModel(
                    factory = ChatViewModel.factory(
                        repository,
                        AndroidAppStrings(applicationContext),
                        linkPreview,
                    ),
                )
                val state by model.uiState.collectAsState()
                // 前台检查结果用于侧边栏设置入口的红点提示；检查由 onStart 触发。
                val availableUpdate by UpdateCheck.available.collectAsState()
                val cloudStatus by repository.cloudSync.status.collectAsState()
                // 格式不兼容属于不可恢复失败，进入升级提示后直到状态恢复前只提醒一次。
                var upgradePromptDismissed by remember { mutableStateOf(false) }
                LaunchedEffect(cloudStatus.upgradeRequired) {
                    if (!cloudStatus.upgradeRequired) upgradePromptDismissed = false
                }
                val incomingRoute by notificationRoute.collectAsState()
                val incomingShare by sharedPayload.collectAsState()
                val notificationPermission = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted -> model.notifyPermissionResult(granted) }
                val exactAlarmLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult(),
                ) {
                    if (ReminderScheduler(this@MainActivity).canScheduleExact()) {
                        model.rescheduleReminders()
                    } else {
                        model.showNotice(getString(R.string.reminder_exact_denied))
                    }
                }
                LaunchedEffect(incomingRoute) {
                    val route = incomingRoute
                    if (route != null) {
                        model.openSessionFromNotification(route.sessionId, route.messageId)
                        notificationRoute.value = null
                        clearLockScreenFlags()
                    }
                }
                LaunchedEffect(incomingShare) {
                    val payload = incomingShare
                    if (payload != null) {
                        sharedPayload.value = null
                        model.receiveShare(payload.text, payload.uris)
                    }
                }
                LaunchedEffect(state.reminderPermission) {
                    when (state.reminderPermission) {
                        ReminderPermission.Notifications -> {
                            model.consumeReminderPermission()
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                model.showNotice(getString(R.string.reminder_notification_denied))
                            }
                        }
                        ReminderPermission.ExactAlarm -> {
                            model.consumeReminderPermission()
                            runCatching {
                                exactAlarmLauncher.launch(
                                    Intent(
                                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.parse("package:$packageName"),
                                    ),
                                )
                            }.onFailure {
                                model.showNotice(getString(R.string.reminder_exact_denied))
                            }
                        }
                        null -> Unit
                    }
                }
                val picker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree(),
                ) { uri -> uri?.let { model.selectDirectory(it.toString()) } }
                // 用带结果的方式启动分享目标，让微信等应用拿到 callingPackage，
                // 分享完成后的“返回原应用”才能回到本应用。
                val forwardShare = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult(),
                ) { }
                val scope = rememberCoroutineScope()
                val saveImage: (MessageAttachment, Uri) -> Unit = { attachment, uri ->
                    scope.launch {
                        runCatching { GalleryImageWriter(applicationContext).save(attachment, uri) }
                            .onSuccess { showToast(R.string.save_to_gallery_done) }
                            .onFailure { showToast(R.string.save_to_gallery_failed) }
                    }
                }
                val shareImage: (MessageAttachment, Uri) -> Unit = { attachment, _ ->
                    scope.launch {
                        runCatching { ImageSharing.prepare(applicationContext, attachment, model::attachmentUri) }
                            .onSuccess { send ->
                                runCatching { startActivity(Intent.createChooser(send, getString(R.string.preview_share))) }
                                    .onFailure { showToast(R.string.share_image_failed) }
                            }
                            .onFailure { showToast(R.string.share_image_failed) }
                    }
                }
                val openAttachmentWithOtherApp: (MessageAttachment) -> Unit = { attachment ->
                    scope.launch {
                        runCatching {
                            AttachmentOpening.prepare(applicationContext, attachment, model::attachmentUri)
                        }.onSuccess { intent ->
                            runCatching {
                                startActivity(
                                    Intent.createChooser(intent, getString(R.string.open_with_other_app)),
                                )
                            }.onFailure { model.showNotice(getString(R.string.open_file_failed)) }
                        }.onFailure { model.showNotice(getString(R.string.open_file_failed)) }
                    }
                }
                var pendingExport by remember { mutableStateOf<PendingExport?>(null) }
                val exportPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult(),
                ) { result ->
                    val request = pendingExport
                    pendingExport = null
                    val uri = result.data?.data
                    if (result.resultCode != Activity.RESULT_OK || uri == null || request == null) {
                        return@rememberLauncherForActivityResult
                    }
                    scope.launch {
                        DocumentExporter.export(
                            applicationContext,
                            uri,
                            request.format,
                            request.content,
                            request.blocks,
                            model::attachmentUri,
                        )
                            .onSuccess { model.showNotice(getString(R.string.save_done)) }
                            .onFailure {
                                discardEmptyDocument(uri)
                                val localized = (it as? UserMessageException)?.let { error ->
                                    getString(error.messageRes, *error.messageArgs)
                                }
                                model.showNotice(localized ?: it.message ?: getString(R.string.export_failed))
                            }
                    }
                }
                AppBackHandler(
                    settingsOpen = state.settingsOpen,
                    resultOpen = state.resultSessionId != null,
                    onCloseSettings = model::closeSettings,
                    onCloseResults = model::closeOrganizationResults,
                    shareOpen = state.shareSessionId != null,
                    onCloseShare = model::closeSharePreview,
                )
                if (cloudStatus.upgradeRequired && !upgradePromptDismissed) {
                    AlertDialog(
                        onDismissRequest = { upgradePromptDismissed = true },
                        title = { Text(getString(R.string.sync_upgrade_title)) },
                        text = { Text(getString(R.string.sync_upgrade_message)) },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    upgradePromptDismissed = true
                                    model.openSettings()
                                },
                            ) { Text(getString(R.string.sync_upgrade_action)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { upgradePromptDismissed = true }) {
                                Text(getString(R.string.cancel))
                            }
                        },
                    )
                }
                if (state.settingsOpen) {
                    SettingsRoute(
                        repository = repository,
                        onBack = model::closeSettings,
                        onPickDirectory = { picker.launch(null) },
                    )
                } else if (state.resultSessionId != null) {
                    OrganizationResultsScreen(
                        state = state,
                        onBack = model::closeOrganizationResults,
                        onRegenerate = model::regenerateOrganization,
                        actions = ChatActions(
                            attachmentUri = model::attachmentUri,
                            saveImage = saveImage,
                            shareImage = shareImage,
                            onShowNotice = model::showNotice,
                        ),
                        onExport = { format ->
                            val document = state.resultDocument
                            if (document != null) {
                                val title = state.sessions
                                    .firstOrNull { it.id == state.resultSessionId }?.title
                            ?: getString(R.string.organization_result_title)
                                pendingExport = PendingExport(
                                    format = format,
                                    content = document.content,
                                    blocks = SessionDocumentBlocks.build(
                                        document,
                                        state.resultMessages,
                                        messageOrder = state.sessions
                                            .firstOrNull { it.id == state.resultSessionId }
                                            ?.messageOrder.orEmpty(),
                                    ),
                                )
                                exportPicker.launch(
                                    Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                        addCategory(Intent.CATEGORY_OPENABLE)
                                        type = format.mimeType
                                        putExtra(
                                            Intent.EXTRA_TITLE,
                                            DocumentExporter.defaultFileName(
                                                title,
                                                format,
                                                fallbackTitle = getString(R.string.organization_result_title),
                                            ),
                                        )
                                    },
                                )
                            }
                        },
                    )
                } else if (state.shareSessionId != null) {
                    SessionShareScreen(
                        title = state.shareTitle,
                        messages = state.shareMessages,
                        formats = state.shareFormats,
                        page = state.sharePage ?: SharePageState.Loading,
                        busy = state.shareBusy,
                        notice = state.shareNotice,
                        onBack = model::closeSharePreview,
                        onStartShare = model::requestStartShare,
                        onCopyLink = model::shareCopied,
                        onStopShare = model::requestStopShare,
                        onReopenShare = model::reopenShare,
                        onRegenerateShare = model::requestRegenerateShare,
                    )
                    if (state.pendingShareStart) {
                        AlertDialog(
                            onDismissRequest = model::cancelStartShare,
                            title = { Text(getString(R.string.share_start_title)) },
                            text = { Text(getString(R.string.share_start_hint)) },
                            confirmButton = {
                                TextButton(onClick = model::startShare) { Text(getString(R.string.confirm)) }
                            },
                            dismissButton = {
                                TextButton(onClick = model::cancelStartShare) { Text(getString(R.string.cancel)) }
                            },
                        )
                    }
                    if (state.pendingShareStop) {
                        AlertDialog(
                            onDismissRequest = model::cancelStopShare,
                            title = { Text(getString(R.string.share_stop_title)) },
                            text = { Text(getString(R.string.share_stop_hint)) },
                            confirmButton = {
                                TextButton(onClick = model::stopShare) { Text(getString(R.string.confirm)) }
                            },
                            dismissButton = {
                                TextButton(onClick = model::cancelStopShare) { Text(getString(R.string.cancel)) }
                            },
                        )
                    }
                    if (state.pendingShareRegenerate) {
                        AlertDialog(
                            onDismissRequest = model::cancelRegenerateShare,
                            title = { Text(getString(R.string.share_regenerate_title)) },
                            text = { Text(getString(R.string.share_regenerate_hint)) },
                            confirmButton = {
                                TextButton(onClick = model::regenerateShare) { Text(getString(R.string.confirm)) }
                            },
                            dismissButton = {
                                TextButton(onClick = model::cancelRegenerateShare) { Text(getString(R.string.cancel)) }
                            },
                        )
                    }
                } else {
                    ChatScreen(
                        state = state,
                        updateAvailableVersion = availableUpdate?.version,
                        actions = ChatActions(
                            onPickDirectory = { picker.launch(null) },
                            onNewSession = model::createSession,
                            onSelectSession = model::selectSession,
                            onOpenSettings = model::openSettings,
                            onCloseSettings = model::closeSettings,
                            onRequestRename = model::requestRename,
                            onCancelRename = model::cancelRename,
                            onConfirmRename = model::confirmRename,
                            onRequestDelete = model::requestDelete,
                            onCancelDelete = model::cancelDelete,
                            onConfirmDelete = model::confirmDelete,
                            onMessageClick = model::onMessageClick,
                            onInputChange = model::updateInput,
                            onSend = model::send,
                            onImagesPicked = model::attachImages,
                            onRemoveDraftAttachment = model::removeDraftAttachment,
                            onVoiceRecorded = model::addVoiceRecording,
                            attachmentUri = model::attachmentUri,
                            openAttachmentWithOtherApp = openAttachmentWithOtherApp,
                            saveImage = saveImage,
                            shareImage = shareImage,
                            onShowNotice = model::showNotice,
                            onRequestEdit = model::requestEdit,
                            onCancelEdit = model::cancelEdit,
                            onRequestQuote = model::requestQuote,
                            onCancelQuote = model::cancelQuote,
                            onApplyBubbleFormat = model::applyBubbleFormat,
                            onRequestDeleteMessages = model::requestDeleteMessages,
                            onCancelDeleteMessages = model::cancelDeleteMessages,
                            onConfirmDeleteMessages = model::confirmDeleteMessages,
                            onStartMultiSelect = model::startMultiSelect,
                            onReorderMessage = model::reorderMessage,
                            onCancelMultiSelect = model::cancelMultiSelect,
                            onShowHistory = model::showHistory,
                            onDismissHistory = model::dismissHistory,
                            onGoToQuotedMessage = model::goToMessage,
                            onToggleSessionSort = model::toggleSessionSort,
                            onRequestForwardMessages = model::requestForwardMessages,
                            onForwardMessage = model::forwardMessage,
                            onCancelForwardMessages = model::cancelForwardMessages,
                            onConfirmForwardMessages = model::confirmForwardMessages,
                            onShareForwardMessages = { target ->
                                model.shareForwardMessages { messages ->
                                    val send = MessageSharing.prepare(applicationContext, messages, attachmentUri = model::attachmentUri)
                                    try {
                                        forwardShare.launch(send.setComponent(target))
                                    } catch (error: ActivityNotFoundException) {
                                        throw IllegalStateException(getString(R.string.share_launch_failed), error)
                                    } catch (error: SecurityException) {
                                        throw IllegalStateException(getString(R.string.share_launch_failed), error)
                                    }
                                }
                            },
                            onCancelShare = model::cancelShareDraft,
                            onConfirmShareTarget = model::confirmShareTarget,
                            onOpenOrganizationResults = model::openOrganizationResults,
                            onOpenSharePreview = model::openSharePreview,
                            onRefreshShareLinks = model::refreshShareLinks,
                            onRequestMergeMessages = model::requestMergeMessages,
                            onCancelMergeMessages = model::cancelMergeMessages,
                            onConfirmMergeMessages = model::confirmMergeMessages,
                            onRequestMessageReminder = model::requestMessageReminder,
                            onCancelReminder = model::cancelReminder,
                            onConfirmReminder = model::saveReminder,
                            onDismissReminder = model::dismissReminder,
                            onOpenSuggestedReminder = model::openSuggestedReminder,
                            onDismissReminderSuggestion = model::dismissReminderSuggestion,
                            onOpenReminderList = model::openReminderList,
                            onCloseReminderList = model::closeReminderList,
                            onOpenReminder = model::openReminder,
                            onDismissNotice = model::dismissNotice,
                        ),
                    )
                }
                }
            }
        }
    }
}

private const val UPDATE_CHECK_ATTEMPTS = 3
private const val UPDATE_CHECK_RETRY_DELAY_MILLIS = 30_000L
// 应用长期停留在前台时的复查间隔。
private const val UPDATE_CHECK_INTERVAL_MILLIS = 2L * 60 * 60 * 1000
// 连续失败后等待更久再试，避免无网络时空转。
private const val UPDATE_CHECK_RETRY_INTERVAL_MILLIS = 5L * 60 * 1000

private data class PendingExport(
    val format: DocumentExportFormat,
    val content: String,
    val blocks: List<DocumentBlock> = emptyList(),
)

