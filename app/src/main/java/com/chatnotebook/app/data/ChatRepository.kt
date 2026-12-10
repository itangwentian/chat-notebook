package com.chatnotebook.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.annotation.StringRes
import androidx.room.Room
import com.chatnotebook.app.BuildConfig
import com.chatnotebook.app.R
import com.chatnotebook.app.data.sync.ClientInfoInterceptor
import com.chatnotebook.app.data.sync.CLOUD_SYNC_SERVER
import com.chatnotebook.app.data.sync.CloudIdentityStore
import com.chatnotebook.app.data.sync.CloudSyncScheduler
import com.chatnotebook.app.data.sync.GzipRequestInterceptor
import com.chatnotebook.app.data.sync.HttpCloudApi
import com.chatnotebook.app.data.sync.LanSyncManager
import com.chatnotebook.app.data.sync.ShareLinkStatus
import com.chatnotebook.app.data.sync.deviceId
import com.chatnotebook.app.data.sync.deviceNameOf
import com.chatnotebook.app.reminder.LocalReminderParser
import com.chatnotebook.app.reminder.LocalReminderSuggestion
import com.chatnotebook.app.reminder.ReminderNotifications
import com.chatnotebook.app.reminder.ReminderScheduler
import com.chatnotebook.app.security.LegacyLlmCleanup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal const val GENERIC_MIME = "application/octet-stream"

/** 分享文件保存时使用的 MIME 与扩展名。 */
internal data class SharedFileType(val mimeType: String, val extension: String)

/**
 * 分享方常把电子书等格式标成通用 MIME；此时优先按原始文件名的扩展名保存，
 * 避免 MIME 反查把 `.azw3` 之类的文件统一改成 `.bin`。
 */
internal fun sharedFileType(displayName: String, resolverMime: String?): SharedFileType {
    val normalizedMime = resolverMime?.takeIf { it.isNotBlank() }
    val displayExtension = displayName.substringAfterLast('.', "")
        .takeIf { it.isNotBlank() && it.length <= 12 && it.all(Char::isLetterOrDigit) }
        ?.lowercase()
    val extension = displayExtension
        ?: normalizedMime?.takeIf { it != GENERIC_MIME }
            ?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            ?.takeIf { it.isNotBlank() && it != "bin" }
        ?: "bin"
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        ?: normalizedMime?.takeIf { it != GENERIC_MIME }
        ?: GENERIC_MIME
    return SharedFileType(mime, extension)
}

/** 服务端已同步版本的可分享内容：访客可见消息与其气泡格式。 */
data class SyncedShareContent(
    val messages: List<MessageRecord>,
    val formats: Map<String, BubbleFormat> = emptyMap(),
)

/** Domain-facing access used by the chat screen; all writes must reach the long-term file first. */
interface ChatRepository {
    val directoryReady: StateFlow<Boolean>
    val sessions: Flow<List<SessionRecord>>
    fun messages(sessionId: String): Flow<List<MessageRecord>>
    fun sessionDocument(sessionId: String): Flow<SessionDocumentRecord?>
    fun quotes(sessionId: String): Flow<Map<String, QuoteRecord>>
    fun reactions(sessionId: String): Flow<Map<String, List<ReactionRecord>>>
    fun messageSources(sessionId: String): Flow<Map<String, String>>
    val unreadOrganizationSessions: StateFlow<Set<String>>
    val organizingSessions: StateFlow<Set<String>>
    val organizationErrors: StateFlow<Map<String, String>>

    suspend fun selectDirectory(treeUri: String): Result<Unit>
    /** 是否保存过记录目录；用于启动时直接进入恢复中状态，避免闪现目录提示。 */
    fun hasSavedDirectory(): Boolean
    /** null: no directory was saved yet; false: a saved directory is no longer usable. */
    suspend fun restoreSavedDirectory(): Boolean?
    suspend fun createSession(title: String = ""): String
    suspend fun renameSession(id: String, title: String)
    suspend fun deleteSession(id: String)
    suspend fun markSessionOpened(id: String)
    fun reminders(sessionId: String): Flow<List<ReminderRecord>>
    suspend fun saveReminder(
        sessionId: String,
        messageId: String?,
        triggerAt: Long,
    ): Result<ReminderSaveOutcome>
    suspend fun cancelReminder(id: String): Result<Unit>
    /** 全部待触发提醒的预览；会话已删除的不包含，绑定消息已删除时消息 id 为空。 */
    fun scheduledReminders(): Flow<List<ReminderPreview>>
    /** 幂等重排全部待触发提醒的闹钟；已过点未触发的提醒先标记为已取消。 */
    suspend fun rescheduleReminders()
    /** 到点且仍待触发时返回通知内容，否则 null。 */
    suspend fun reminderDelivery(id: String): ReminderDelivery?
    /** 把提醒记为已触发；文件写入失败时返回 false 并保持 scheduled。 */
    suspend fun markReminderFired(id: String): Boolean
    suspend fun sendMessage(
        sessionId: String,
        text: String,
        attachments: List<MessageAttachment> = emptyList(),
        quotedMessageId: String? = null,
        linkCard: LinkCardRecord? = null,
    ): String?
    suspend fun importImage(uri: Uri): Result<MessageAttachment>
    /** 第三方分享的文件（非图片）导入为 `file` 附件，保留原始文件名与 MIME 类型。 */
    suspend fun importFile(uri: Uri): Result<MessageAttachment>
    /** 分享流的 MIME 类型；读取失败或未知时返回 null。 */
    fun mimeType(uri: Uri): String?
    suspend fun importVoiceRecording(file: File, durationMs: Long): Result<MessageAttachment>
    suspend fun deleteAttachment(relativePath: String)
    fun attachmentUri(relativePath: String): Uri?
    suspend fun editMessage(messageId: String, text: String)
    /** 抓取完成后把链接卡片回写到已有消息；消息已删除或已有卡片时不写入。 */
    suspend fun updateLinkCard(messageId: String, linkCard: LinkCardRecord)
    /** 编辑后替换或清除链接卡片；传 null 表示正文已不含链接。 */
    suspend fun replaceLinkCard(messageId: String, linkCard: LinkCardRecord?)
    suspend fun deleteMessages(messageIds: Set<String>)
    suspend fun mergeMessages(sessionId: String, messageIds: Set<String>): String
    /** 提交一次拖拽排序；非法或重复的消息 ID 会被忽略。 */
    suspend fun reorderMessages(sessionId: String, orderedIds: List<String>): Boolean
    suspend fun forwardMessages(sourceSessionId: String, messageIds: Set<String>, targetSessionId: String): Int
    suspend fun setBubbleFormat(messageId: String, formatId: String?)
    suspend fun editHistory(messageId: String): List<EditRecord>
    /** 用本地规则从用户消息中识别日程；不访问网络，失败返回 null。 */
    suspend fun detectReminder(messageId: String): LocalReminderSuggestion?
    suspend fun organizeSession(sessionId: String): Result<Boolean>
    suspend fun markOrganizationViewed(sessionId: String)

    // ------------------------------------------------------------------ 分享链接

    suspend fun shareStatus(sessionId: String): ShareLinkStatus
    /** 本地缓存的已开启分享会话 id；App 启动时用于立即恢复列表分享图标。 */
    fun cachedSharedSessionIds(): Set<String> = emptySet()
    /** 已开启分享的会话 id 集合；未登录或请求失败时由调用方处理异常。 */
    suspend fun sharedSessionIds(): Set<String>
    suspend fun createShareLink(sessionId: String): ShareLinkStatus
    suspend fun setShareEnabled(sessionId: String, enabled: Boolean): ShareLinkStatus
    suspend fun regenerateShareLink(sessionId: String): ShareLinkStatus
    /** 服务端已同步版本的内容（访客可见文字与格式）；未登录或云端无该会话时返回 null。 */
    suspend fun fetchSyncedMessages(sessionId: String): SyncedShareContent?
}

class PersistentChatRepository(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ChatRepository {
    private val appContext = context.applicationContext
    private val appStrings: AppStrings = AndroidAppStrings(appContext)
    private val sessionLabels by lazy {
        SessionLabels(
            defaultTitle = appStrings.get(R.string.default_session_title),
            importantTitle = appStrings.get(R.string.seed_important_title),
            draftTitle = appStrings.get(R.string.seed_draft_title),
            assistantName = appStrings.get(R.string.assistant_name),
            assistantSegmentFormat = appStrings.get(R.string.merged_assistant_segment),
        )
    }
    private val documentLabels by lazy {
        DocumentLabels(
            defaultTitle = appStrings.get(R.string.document_default_title),
            messageCountFormat = appStrings.get(R.string.document_message_count),
            timeRangeFormat = appStrings.get(R.string.document_time_range),
            dayPattern = appStrings.get(R.string.document_day_pattern),
            assistantLabel = appStrings.get(R.string.document_assistant_label),
            systemLabel = appStrings.get(R.string.document_system_label),
            roleSeparator = appStrings.get(R.string.document_role_separator),
        )
    }
    private val documentLocale: Locale = Locale.forLanguageTag(LocalizedFormats.languageOf().tag)
    internal val lanSync by lazy { LanSyncManager(appContext, lock, cloudIdentity, appStrings) }
    private val cloudIdentity by lazy { CloudIdentityStore(appContext) }
    internal val cloudSync by lazy {
        CloudSyncScheduler(
            context = appContext,
            mutations = lock,
            identity = cloudIdentity,
            api = HttpCloudApi(
                OkHttpClient.Builder()
                    .addInterceptor(ClientInfoInterceptor(BuildConfig.VERSION_NAME, android.os.Build.MODEL))
                    .addInterceptor(GzipRequestInterceptor())
                    .build(),
                CLOUD_SYNC_SERVER,
            ),
            device = deviceId(appContext),
            deviceName = deviceNameOf(appContext),
            strings = appStrings,
        )
    }
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val database = Room.databaseBuilder(appContext, RecordDatabase::class.java, DATABASE_NAME)
        .addMigrations(
            RecordDatabase.MIGRATION_1_2,
            RecordDatabase.MIGRATION_2_3,
            RecordDatabase.MIGRATION_3_4,
            RecordDatabase.MIGRATION_4_5,
            RecordDatabase.MIGRATION_5_6,
            RecordDatabase.MIGRATION_6_7,
            RecordDatabase.MIGRATION_7_8,
            RecordDatabase.MIGRATION_8_9,
            RecordDatabase.MIGRATION_9_10,
            RecordDatabase.MIGRATION_10_11,
        )
        .build()
    private val lock = Mutex()
    private val reminderScheduler by lazy { ReminderScheduler(appContext) }
    private val organizationLock = Mutex()
    private val organizationScope = CoroutineScope(SupervisorJob() + io)

    private val _directoryReady = MutableStateFlow(false)
    override val directoryReady: StateFlow<Boolean> = _directoryReady.asStateFlow()

    private val _unreadOrganizationSessions = MutableStateFlow<Set<String>>(emptySet())
    override val unreadOrganizationSessions: StateFlow<Set<String>> = _unreadOrganizationSessions.asStateFlow()
    private val _organizingSessions = MutableStateFlow<Set<String>>(emptySet())
    override val organizingSessions: StateFlow<Set<String>> = _organizingSessions.asStateFlow()
    private val _organizationErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    override val organizationErrors: StateFlow<Map<String, String>> = _organizationErrors.asStateFlow()

    private var records: RecordRepository? = null
    private var chat: ChatSessionService? = null
    private var attachmentStore: AttachmentStore? = null

    override val sessions: Flow<List<SessionRecord>> =
        database.records().observeSessions().map { rows -> rows.map { it.toRecord() } }

    override fun messages(sessionId: String): Flow<List<MessageRecord>> =
        database.records().observeMessages(sessionId).map { rows -> rows.map { it.toRecord() } }

    override fun scheduledReminders(): Flow<List<ReminderPreview>> =
        database.records().observeScheduledReminderPreviews().map { rows ->
            rows.map { row ->
                ReminderPreview(
                    id = row.id,
                    sessionId = row.sessionId,
                    messageId = row.messageId,
                    triggerAt = row.triggerAt,
                    text = reminderPreviewText(row.content, row.sessionTitle),
                    sessionTitle = row.sessionTitle,
                )
            }
        }

    override fun hasSavedDirectory(): Boolean = prefs.getString(KEY_TREE_URI, null) != null

    override fun sessionDocument(sessionId: String): Flow<SessionDocumentRecord?> =
        database.records().observeSessionDocument(sessionId).map { row -> row?.toRecord() }

    override fun quotes(sessionId: String): Flow<Map<String, QuoteRecord>> =
        database.records().observeQuotes(sessionId).map { rows -> rows.associate { it.messageId to it.toRecord() } }

    override fun reactions(sessionId: String): Flow<Map<String, List<ReactionRecord>>> =
        database.records().observeReactions(sessionId).map { rows ->
            rows.map { it.toRecord() }.groupBy { it.messageId }
        }

    override fun messageSources(sessionId: String): Flow<Map<String, String>> =
        database.records().observeMergeRoots(sessionId).map { rows ->
            rows.mapNotNull { row ->
                val messageId = row.targetMessageId
                val title = row.sourceTitle
                if (messageId != null && title != null) messageId to title else null
            }.toMap()
        }

    override suspend fun selectDirectory(treeUri: String): Result<Unit> = withContext(io) {
        lock.withLock {
            try {
                val uri = Uri.parse(treeUri)
                ensurePersistedPermission(uri)
                open(uri)
                prefs.edit().putString(KEY_TREE_URI, treeUri).apply()
                Result.success(Unit)
            } catch (error: Exception) {
                Log.w("ChatNotebook", "打开记录目录失败：$treeUri", error)
                _directoryReady.value = false
                attachmentStore = null
                lanSync.directory(null, null)
                cloudSync.directory(null, null)
                Result.failure(error)
            }
        }
    }

    override suspend fun restoreSavedDirectory(): Boolean? = withContext(io) {
        lock.withLock {
            val saved = prefs.getString(KEY_TREE_URI, null) ?: return@withLock null
            val uri = Uri.parse(saved)
            if (!hasPersistedPermission(uri)) {
                _directoryReady.value = false
                attachmentStore = null
                lanSync.directory(null, null)
                cloudSync.directory(null, null)
                return@withLock false
            }
            try {
                open(uri)
                runCatching { cleanupOrphanAttachments() }
                    .onFailure { Log.w("ChatNotebook", "清理无引用附件失败", it) }
                true
            } catch (error: Exception) {
                Log.w("ChatNotebook", "恢复记录目录失败：$saved", error)
                _directoryReady.value = false
                attachmentStore = null
                lanSync.directory(null, null)
                cloudSync.directory(null, null)
                false
            }
        }
    }

    override suspend fun createSession(title: String): String = withContext(io) {
        chat().create(title)
    }

    override suspend fun renameSession(id: String, title: String) = withContext(io) {
        chat().rename(id, title)
    }

    /** 启动恢复目录后清理历史上不再被任何未删除气泡引用的附件文件。 */
    private suspend fun cleanupOrphanAttachments() {
        val store = attachmentStore ?: return
        val repository = records ?: return
        val referenced = referencedAttachmentPaths(repository.current())
            .map(::attachmentFileName)
            .toSet()
        store.list().forEach { name ->
            if (name == MediaStore.MEDIA_IGNORE_FILENAME || name in referenced) return@forEach
            runCatching { store.delete(name) }
                .onFailure { Log.w("ChatNotebook", "清理无引用附件失败：$name", it) }
        }
    }

    override suspend fun deleteSession(id: String) = withContext(io) {
        lock.withLock {
            organizationLock.withLock {
                val service = chat()
                val reminderIds = try {
                    records?.current()?.reminders
                        ?.filter { it.sessionId == id }
                        ?.map { it.id }
                        .orEmpty()
                } catch (_: Exception) {
                    emptyList()
                }
                try {
                    service.delete(id) { name ->
                        val store = attachmentStore
                            ?: throw UserMessageException(R.string.directory_unavailable)
                        store.delete(name)
                    }
                } finally {
                    reminderIds.forEach(reminderScheduler::cancel)
                    records?.current()?.let(::publishUnread)
                }
            }
        }
    }

    override suspend fun markSessionOpened(id: String) = withContext(io) {
        chat().markOpened(id)
    }

    override fun reminders(sessionId: String): Flow<List<ReminderRecord>> =
        database.records().observeReminders(sessionId).map { rows -> rows.map { it.toRecord() } }

    override suspend fun saveReminder(
        sessionId: String,
        messageId: String?,
        triggerAt: Long,
    ): Result<ReminderSaveOutcome> = withContext(io) {
        lock.withLock {
            val repository = records ?: return@withLock Result.failure(
                UserMessageException(R.string.directory_required_plain),
            )
            val now = System.currentTimeMillis()
            if (triggerAt <= now) {
                return@withLock Result.failure(UserMessageException(R.string.reminder_past_time))
            }
            try {
                var saved: ReminderRecord? = null
                repository.update { before ->
                    if (before.sessions.none { it.id == sessionId && !it.isDeleted }) {
                        throw UserMessageException(R.string.session_not_found)
                    }
                    if (messageId != null && before.messages.none {
                            it.id == messageId && it.sessionId == sessionId && !it.isDeleted
                        }
                    ) {
                        throw UserMessageException(R.string.message_not_found)
                    }
                    val timestamp = System.currentTimeMillis()
                    val record = ReminderRecord(
                        id = UUID.randomUUID().toString(),
                        sessionId = sessionId,
                        messageId = messageId,
                        triggerAt = triggerAt,
                        createdAt = timestamp,
                        updatedAt = timestamp,
                    )
                    saved = record
                    before.copy(reminders = before.reminders + record)
                }
                val record = checkNotNull(saved)
                val exact = reminderScheduler.schedule(record)
                Result.success(
                    ReminderSaveOutcome(
                        reminder = record,
                        exact = exact,
                        notificationsAllowed = ReminderNotifications.allowed(appContext),
                    ),
                )
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
    }

    override suspend fun cancelReminder(id: String): Result<Unit> = withContext(io) {
        lock.withLock {
            val repository = records ?: return@withLock Result.failure(
                UserMessageException(R.string.directory_required_plain),
            )
            try {
                repository.update { before ->
                    if (before.reminders.none { it.id == id && it.status == REMINDER_SCHEDULED }) {
                        return@update before
                    }
                    before.copy(
                        reminders = before.reminders.map {
                            if (it.id == id) {
                                it.copy(
                                    status = REMINDER_CANCELLED,
                                    updatedAt = System.currentTimeMillis(),
                                )
                            } else {
                                it
                            }
                        },
                    )
                }
                reminderScheduler.cancel(id)
                Result.success(Unit)
            } catch (error: Exception) {
                Result.failure(error)
            }
        }
    }

    override suspend fun rescheduleReminders() = withContext(io) {
        lock.withLock {
            val repository = records ?: return@withLock
            try {
                repository.update { before ->
                    val expiry = expirePastDueReminders(before.reminders, System.currentTimeMillis())
                    if (expiry.expiredIds.isEmpty()) before else before.copy(reminders = expiry.reminders)
                }
                reminderScheduler.rescheduleAll(repository.current().reminders)
            } catch (_: Exception) {
                // 文件暂不可读时保持现状，等待下次启动重排。
            }
        }
    }

    override suspend fun reminderDelivery(id: String): ReminderDelivery? = withContext(io) {
        val repository = records ?: return@withContext null
        reminderDeliveryOf(repository.current(), id, System.currentTimeMillis())
    }

    override suspend fun markReminderFired(id: String): Boolean = withContext(io) {
        val repository = records ?: return@withContext false
        var updated = false
        try {
            repository.update { before ->
                if (before.reminders.none { it.id == id && it.status == REMINDER_SCHEDULED }) {
                    return@update before
                }
                updated = true
                before.copy(
                    reminders = before.reminders.map {
                        if (it.id == id) {
                            it.copy(status = REMINDER_FIRED, updatedAt = System.currentTimeMillis())
                        } else {
                            it
                        }
                    },
                )
            }
        } catch (_: Exception) {
            return@withContext false
        }
        updated
    }

    override suspend fun sendMessage(
        sessionId: String,
        text: String,
        attachments: List<MessageAttachment>,
        quotedMessageId: String?,
        linkCard: LinkCardRecord?,
    ): String? = withContext(io) {
        lock.withLock {
            chat().send(sessionId, text, attachments, quotedMessageId, linkCard)
        }
    }

    /**
     * 附件按内容哈希命名，相同内容直接复用已存在的文件，避免同一份数据被重复写入。
     */
    private fun reuseOrWrite(store: AttachmentStore, source: File, extension: String): String {
        val name = "${sha256Hex(source)}.$extension"
        return if (store.exists(name)) name else store.writeFromFile(name, source)
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    override suspend fun importImage(uri: Uri): Result<MessageAttachment> = withContext(io) {
        val store = attachmentStore ?: return@withContext Result.failure(
            UserMessageException(R.string.directory_required_plain),
        )
        try {
            val resolverType = appContext.contentResolver.getType(uri)
            val mime = resolverType?.takeIf { it.startsWith("image/") }
                ?: queryDisplayName(uri)?.substringAfterLast('.', "")?.lowercase()
                    ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
                    ?.takeIf { it.startsWith("image/") }
                ?: "image/jpeg"
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                ?.takeIf { it.isNotBlank() } ?: "jpg"
            val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw UserMessageException(R.string.attachment_image_read_failed)
            if (bytes.isEmpty()) throw UserMessageException(R.string.attachment_image_empty)
            val id = UUID.randomUUID().toString()
            val name = store.writeReusing(bytes, extension)
            Result.success(
                MessageAttachment(
                    id = id,
                    kind = "image",
                    relativePath = attachmentRelativePath(name),
                    mimeType = mime,
                    sizeBytes = bytes.size.toLong(),
                    createdAt = System.currentTimeMillis(),
                ),
            )
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    override fun mimeType(uri: Uri): String? {
        val resolverType = runCatching { appContext.contentResolver.getType(uri) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
        if (resolverType != null && resolverType != GENERIC_MIME) return resolverType
        // 部分分享方只给通用 MIME，按展示名或路径末段的扩展名重新推断，图片才不会被当成文件。
        val name = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/')
        val extension = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: resolverType
    }

    override suspend fun importFile(uri: Uri): Result<MessageAttachment> = withContext(io) {
        val store = attachmentStore ?: return@withContext Result.failure(
            UserMessageException(R.string.directory_required_plain),
        )
        var temp: File? = null
        try {
            val resolver = appContext.contentResolver
            val displayName = queryDisplayName(uri)
                ?.substringAfterLast('/')
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                // 少数应用仍以 file:// 分享，查询不到展示名时退回路径末段。
                ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotBlank() }
                ?: appContext.getString(R.string.attachment_default_file_name)
            val type = sharedFileType(displayName, resolver.getType(uri))
            val source = File.createTempFile("shared-file-", null, appContext.cacheDir)
            temp = source
            resolver.openInputStream(uri)?.use { input ->
                source.outputStream().use { output -> input.copyTo(output) }
            } ?: throw UserMessageException(R.string.attachment_file_read_failed)
            if (source.length() <= 0L) throw UserMessageException(R.string.attachment_file_empty)
            val id = UUID.randomUUID().toString()
            val name = reuseOrWrite(store, source, type.extension)
            Result.success(
                MessageAttachment(
                    id = id,
                    kind = "file",
                    relativePath = attachmentRelativePath(name),
                    mimeType = type.mimeType,
                    sizeBytes = source.length(),
                    createdAt = System.currentTimeMillis(),
                    fileName = displayName,
                ),
            )
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            temp?.delete()
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

    override suspend fun importVoiceRecording(file: File, durationMs: Long): Result<MessageAttachment> =
        withContext(io) {
            val store = attachmentStore ?: return@withContext Result.failure(
                UserMessageException(R.string.directory_required_plain),
            )
            try {
                val bytes = file.readBytes()
                if (bytes.isEmpty()) throw UserMessageException(R.string.attachment_recording_empty)
                val id = UUID.randomUUID().toString()
                val name = store.writeReusing(bytes, "m4a")
                Result.success(
                    MessageAttachment(
                        id = id,
                        kind = "audio",
                        relativePath = attachmentRelativePath(name),
                        mimeType = "audio/mp4",
                        sizeBytes = bytes.size.toLong(),
                        durationMs = durationMs,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                file.delete()
            }
        }

    override suspend fun deleteAttachment(relativePath: String) = withContext(io) {
        val store = attachmentStore ?: return@withContext
        runCatching { store.delete(attachmentFileName(relativePath)) }
        Unit
    }

    override fun attachmentUri(relativePath: String): Uri? =
        attachmentStore?.uri(attachmentFileName(relativePath))

    override suspend fun editMessage(messageId: String, text: String) = withContext(io) {
        chat().edit(messageId, text)
    }

    override suspend fun updateLinkCard(messageId: String, linkCard: LinkCardRecord) = withContext(io) {
        chat().updateLinkCard(messageId, linkCard)
    }

    override suspend fun replaceLinkCard(messageId: String, linkCard: LinkCardRecord?) = withContext(io) {
        chat().replaceLinkCard(messageId, linkCard)
    }

    override suspend fun deleteMessages(messageIds: Set<String>) = withContext(io) {
        lock.withLock {
            chat().deleteMessages(messageIds) { name ->
                val store = attachmentStore
                    ?: throw UserMessageException(R.string.directory_unavailable)
                store.delete(name)
            }
        }
    }

    override suspend fun mergeMessages(sessionId: String, messageIds: Set<String>): String = withContext(io) {
        chat().mergeMessages(sessionId, messageIds)
    }

    override suspend fun reorderMessages(sessionId: String, orderedIds: List<String>): Boolean =
        withContext(io) {
            lock.withLock { chat().reorderMessages(sessionId, orderedIds) }
        }

    override suspend fun forwardMessages(
        sourceSessionId: String,
        messageIds: Set<String>,
        targetSessionId: String,
    ): Int = withContext(io) {
        lock.withLock {
            chat().forwardMessages(sourceSessionId, messageIds, targetSessionId)
        }
    }

    override suspend fun setBubbleFormat(messageId: String, formatId: String?) = withContext(io) {
        chat().setBubbleFormat(messageId, formatId)
    }

    override suspend fun editHistory(messageId: String): List<EditRecord> = withContext(io) {
        database.records().editHistory(messageId).map { it.toRecord() }
    }

    override suspend fun detectReminder(messageId: String): LocalReminderSuggestion? = withContext(io) {
        val repository = records ?: return@withContext null
        val message = runCatching {
            repository.current().messages.firstOrNull { it.id == messageId && !it.isDeleted }
        }.getOrNull() ?: return@withContext null
        if (message.role != "user" || message.currentContent.isBlank()) return@withContext null
        if (message.attachments.any { it.kind == "audio" }) return@withContext null
        val detected = LocalReminderParser.detect(message.currentContent, message.createdAt)
            ?: return@withContext null
        LocalReminderSuggestion(
            messageId = message.id,
            contentVersion = message.contentVersion,
            triggerAt = detected.triggerAt,
            phrase = detected.phrase,
        )
    }

    override suspend fun organizeSession(sessionId: String): Result<Boolean> = withContext(io) {
        organizationLock.withLock {
            val recordStore = records ?: return@withLock Result.failure(
                UserMessageException(R.string.directory_required_plain),
            )
            val snapshot = recordStore.current()
            val session = snapshot.sessions.firstOrNull { it.id == sessionId && !it.isDeleted }
                ?: return@withLock Result.failure(UserMessageException(R.string.session_not_found))
            val messages = snapshot.messages
                .filter { it.sessionId == sessionId && !it.isDeleted }
                .sortedWith(compareBy<MessageRecord> { it.createdAt }.thenBy { it.id })
            val formats = snapshot.reactions.mapNotNull { reaction ->
                BubbleFormat.fromId(reaction.emoji)?.let { reaction.messageId to it }
            }.toMap()
            if (messages.isEmpty()) {
                val text = appContext.getString(R.string.organize_no_messages)
                _organizationErrors.value = _organizationErrors.value + (sessionId to text)
                return@withLock Result.failure(UserMessageException(R.string.organize_no_messages))
            }
            if (sessionId in _organizingSessions.value) return@withLock Result.success(false)
            _organizationErrors.value = _organizationErrors.value - sessionId
            _organizingSessions.value = _organizingSessions.value + sessionId
            organizationScope.launch {
                try {
                    val document = SessionDocumentService(
                        labels = documentLabels,
                        locale = documentLocale,
                    ).generateLocal(session, messages, formats)
                    organizationLock.withLock {
                        if (recordStore.current().sessions.none { it.id == sessionId && !it.isDeleted }) {
                            return@launch
                        }
                        val updated = recordStore.update { payload ->
                            val previous = payload.organizationStates.firstOrNull { it.sessionId == sessionId }
                            payload.copy(
                                sessionDocuments = payload.sessionDocuments.filterNot {
                                    it.sessionId == sessionId
                                } + document,
                                organizationStates = payload.organizationStates.filterNot {
                                    it.sessionId == sessionId
                                } + SessionOrganizationState(
                                    sessionId,
                                    (previous?.completedVersion ?: 0) + 1,
                                    previous?.viewedVersion ?: 0,
                                ),
                            )
                        }
                        publishUnread(updated)
                    }
                } catch (error: Exception) {
                    _organizationErrors.value = _organizationErrors.value +
                        (sessionId to error.userMessage(R.string.organize_failed_plain))
                } finally {
                    organizationLock.withLock {
                        _organizingSessions.value = _organizingSessions.value - sessionId
                    }
                }
            }
            Result.success(true)
        }
    }

    override suspend fun markOrganizationViewed(sessionId: String) = withContext(io) {
        val recordStore = records ?: return@withContext
        organizationLock.withLock {
            val updated = recordStore.update { payload ->
                payload.copy(organizationStates = payload.organizationStates.map {
                    if (it.sessionId == sessionId) it.copy(viewedVersion = it.completedVersion) else it
                })
            }
            publishUnread(updated)
        }
    }

    override suspend fun shareStatus(sessionId: String): ShareLinkStatus =
        cloudSync.shareStatus(sessionId).also { cacheShareState(sessionId, it.enabled) }

    override fun cachedSharedSessionIds(): Set<String> =
        prefs.getStringSet(KEY_SHARED_SESSION_IDS, emptySet())?.toSet() ?: emptySet()

    override suspend fun sharedSessionIds(): Set<String> {
        val ids = cloudSync.shareLinks().filter { it.enabled }.map { it.sessionId }.toSet()
        writeSharedSessionIds(ids)
        return ids
    }

    override suspend fun createShareLink(sessionId: String): ShareLinkStatus =
        cloudSync.createShareLink(sessionId).also { cacheShareState(sessionId, it.enabled) }

    override suspend fun setShareEnabled(sessionId: String, enabled: Boolean): ShareLinkStatus =
        cloudSync.setShareEnabled(sessionId, enabled).also { cacheShareState(sessionId, it.enabled) }

    override suspend fun regenerateShareLink(sessionId: String): ShareLinkStatus =
        cloudSync.regenerateShareLink(sessionId).also { cacheShareState(sessionId, it.enabled) }

    /** 分享状态变更后同步更新本地缓存，保证重启后列表图标与服务端一致。 */
    private fun cacheShareState(sessionId: String, enabled: Boolean) {
        writeSharedSessionIds(
            if (enabled) cachedSharedSessionIds() + sessionId else cachedSharedSessionIds() - sessionId,
        )
    }

    private fun writeSharedSessionIds(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_SHARED_SESSION_IDS, ids).apply()
    }

    override suspend fun fetchSyncedMessages(sessionId: String): SyncedShareContent? =
        cloudSync.fetchSyncedMessages(sessionId)

    private fun publishUnread(payload: RecordPayload) {
        _unreadOrganizationSessions.value = payload.organizationStates.filter {
            it.completedVersion > it.viewedVersion
        }.map { it.sessionId }.toSet()
    }

    private suspend fun open(uri: Uri) {
        val previous = prefs.getString(KEY_TREE_URI, null)
        if (previous != null && previous != uri.toString()) lanSync.switchDirectory() else lanSync.detachDirectory()
        val store = SafSnapshotStore(appContext, uri)
        val repository = RecordRepository(store, database, onMutated = { cloudSync.notifyLocalChange() })
        repository.restore()
        repository.ensureWritable()
        LegacyLlmCleanup.run(appContext)
        if (repository.current().llmConfigs.isNotEmpty()) {
            repository.update { it.copy(llmConfigs = emptyList()) }
        }
        val service = ChatSessionService(repository, labels = sessionLabels)
        chat = service
        records = repository
        attachmentStore = SafAttachmentStore(appContext, uri).also { it.protectExistingMedia() }
        // 目录被手动清空等极端情况下恢复后没有任何可见对话，补回默认对话，避免打开后没有可用的对话。
        service.seedDefaultConversations()
        publishUnread(repository.current())
        _directoryReady.value = true
        lanSync.directory(repository, attachmentStore)
        cloudSync.directory(repository, attachmentStore)
    }

    private fun chat(): ChatSessionService =
        chat ?: throw UserMessageException(R.string.directory_required_plain)

    /** 把数据层错误按当前语言解析；内部异常的原始消息保留作为诊断信息。 */
    private fun Throwable.userMessage(@StringRes fallback: Int): String = when (this) {
        is UserMessageException -> appContext.getString(messageRes, *messageArgs)
        is SessionAttachmentCleanupException -> when (messageRes) {
            R.string.message_cleanup_failed ->
                appContext.getString(R.string.message_cleanup_failed, failures.size)
            else -> appContext.getString(R.string.session_cleanup_failed, failures.size)
        }
        else -> message ?: appContext.getString(fallback)
    }

    private fun hasPersistedPermission(uri: Uri): Boolean =
        appContext.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }

    private fun ensurePersistedPermission(uri: Uri) {
        if (hasPersistedPermission(uri)) return
        appContext.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
    }

    companion object {
        private const val PREFS = "record_environment"
        private const val KEY_TREE_URI = "tree_uri"
        private const val KEY_SHARED_SESSION_IDS = "shared_session_ids"
        private const val DATABASE_NAME = "record-index.db"

        @Volatile
        private var shared: PersistentChatRepository? = null

        fun shared(context: Context): PersistentChatRepository = shared ?: synchronized(this) {
            shared ?: PersistentChatRepository(context.applicationContext).also { shared = it }
        }
    }
}
