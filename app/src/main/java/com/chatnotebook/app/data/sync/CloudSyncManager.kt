package com.chatnotebook.app.data.sync

import com.chatnotebook.app.R
import com.chatnotebook.app.data.AppStrings
import com.chatnotebook.app.data.BubbleFormat
import com.chatnotebook.app.data.MessageRecord
import com.chatnotebook.app.data.RecordRepository
import com.chatnotebook.app.data.SyncedShareContent
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 云端同步所需的本地记录能力；生产实现见 [SyncLibraryWorkspace]。 */
internal interface CloudWorkspace {
    suspend fun startTracking(device: String)

    suspend fun snapshot(): LibrarySnapshot

    suspend fun receive(
        snapshot: LibrarySnapshot,
        changes: Collection<ConversationRevision>,
    ): Map<AttachmentContent, String>
}

internal class SyncLibraryWorkspace(
    private val records: RecordRepository,
    private val library: SyncLibrary,
) : CloudWorkspace {
    override suspend fun startTracking(device: String) {
        records.startSyncTracking(device)
    }

    override suspend fun snapshot(): LibrarySnapshot = library.snapshot()

    override suspend fun receive(
        snapshot: LibrarySnapshot,
        changes: Collection<ConversationRevision>,
    ): Map<AttachmentContent, String> = library.receive(snapshot, changes, allowMissingAttachments = true) {
        throw IOException("云端同步只同步文字，不下载附件")
    }
}

internal data class CloudSyncResult(val rounds: Int, val pushed: Int, val pulled: Int)

/**
 * 云端同步主流程：注册公钥、挑战签名登录、令牌刷新，以及“拉取 → 合并 → 提交 → 409 重试”。
 * 合并仍由客户端的 [differences] / [resolveConflict] 完成，服务端只做带前置条件的内容存储。
 */
internal class CloudSyncManager(
    private val workspace: CloudWorkspace?,
    private val identity: CloudIdentityStore,
    private val api: CloudApi,
    private val device: String,
    private val deviceName: String,
    private val strings: AppStrings,
    /** 手动退出登录后抑制自动登录，避免把用户主动退出立即撤销。 */
    private val autoLoginBlocked: () -> Boolean = { false },
) {
    fun hasSession(): Boolean = identity.tokens() != null

    suspend fun logIn(): CloudIdentity = withContext(Dispatchers.IO) {
        val accountId = checkNotNull(identity.accountId) { strings.get(R.string.cloud_identity_missing) }
        val publicKey = checkNotNull(identity.publicKey) { strings.get(R.string.cloud_identity_missing) }
        check(api.register(publicKey, deviceName).accountId == accountId) {
            strings.get(R.string.cloud_reply_account_mismatch)
        }

        val challenge = api.challenge(accountId)
        val signature = identity.sign("chat-notebook-auth-v1:${challenge.challengeId}:${challenge.nonce}")
        val tokens = api.login(challenge.challengeId, signature, deviceName)
        check(tokens.accountId == accountId) { strings.get(R.string.cloud_reply_account_mismatch) }
        identity.saveTokens(CloudTokens(tokens.accessToken, tokens.refreshToken))
        runCatching { api.heartbeat(tokens.accessToken, device, deviceName) }
        runCatching { revokeStaleSessions(tokens.accessToken) }
        CloudIdentity(accountId, publicKey)
    }

    /** 本设备遗留的旧会话：优先按稳定设备码识别，旧服务端不返回设备码时才退回设备名。 */
    private fun staleSessions(sessions: List<CloudSessionSummary>): List<CloudSessionSummary> {
        val name = deviceName.trim()
        return sessions.filter { session ->
            !session.current && when (val id = session.deviceId) {
                null -> session.deviceName?.trim() == name
                else -> id == device
            }
        }
    }

    /** 吊销本设备遗留的旧会话；失败不影响调用方。 */
    private suspend fun revokeStaleSessions(accessToken: String) {
        staleSessions(api.sessions(accessToken))
            .forEach { session -> runCatching { api.revokeSession(accessToken, session.id) } }
    }

    /** 退出登录：只清除令牌，保留本机身份与本地数据。 */
    fun logOut() {
        identity.clearTokens()
    }

    /** 退出登录并尽力吊销服务端会话；网络失败不阻塞本地退出。 */
    suspend fun logOutRemotely() = withContext(Dispatchers.IO) {
        val tokens = identity.tokens()
        if (tokens != null) runCatching { api.logout(tokens.accessToken) }
        identity.clearTokens()
    }

    suspend fun account(): CloudAccountInfo = authorized { token -> api.account(token) }

    /**
     * 读取会话列表，并顺带清理本设备遗留的旧会话。
     *
     * 旧版本登录可能留下多条同设备会话，登录时清理只覆盖“之后再次登录”的场景；
     * 每次读取都自检一次，设置页才不会长期显示“清理旧登录”。
     */
    suspend fun sessions(): List<CloudSessionSummary> = authorized { token ->
        val listed = api.sessions(token)
        val staleIds = staleSessions(listed).map { it.id }.toSet()
        if (staleIds.isEmpty()) {
            listed
        } else {
            staleIds.forEach { id -> runCatching { api.revokeSession(token, id) } }
            listed.filterNot { it.id in staleIds }
        }
    }

    suspend fun revokeSession(sessionId: String) {
        authorized { token -> api.revokeSession(token, sessionId) }
    }

    /** 上报当前设备在线；失败不影响同步（旧服务端没有该接口）。 */
    suspend fun heartbeat() = withContext(Dispatchers.IO) {
        runCatching { authorized { token -> api.heartbeat(token, device, deviceName) } }
        Unit
    }

    /** 账户下的设备注册表；仅当服务端支持该接口时可用。 */
    suspend fun devices(): List<CloudDeviceSummary> = authorized { token -> api.devices(token) }

    suspend fun removeDevice(deviceId: String) {
        authorized { token -> api.removeDevice(token, deviceId) }
    }

    /** 用新的删除账户挑战签名后删除云端数据，成功后清除本机身份。 */
    suspend fun deleteAccount(): Unit = withContext(Dispatchers.IO) {
        val accountId = checkNotNull(identity.accountId) { strings.get(R.string.cloud_identity_missing) }
        val challenge = api.challenge(accountId, purpose = "delete_account")
        val signature = identity.sign("chat-notebook-delete-account-v1:${challenge.challengeId}:${challenge.nonce}")
        authorized { token -> api.deleteAccount(token, challenge.challengeId, signature) }
        identity.clearIdentity()
    }

    // ------------------------------------------------------------------ 分享链接

    suspend fun shareStatus(sessionId: String): ShareLinkStatus =
        authorized { token -> api.shareStatus(token, sessionId) }

    suspend fun shareLinks(): List<ShareSummary> =
        authorized { token -> api.shareLinks(token) }

    suspend fun createShareLink(sessionId: String): ShareLinkStatus =
        authorized { token -> api.createShareLink(token, sessionId) }

    suspend fun setShareEnabled(sessionId: String, enabled: Boolean): ShareLinkStatus =
        authorized { token -> api.setShareEnabled(token, sessionId, enabled) }

    suspend fun regenerateShareLink(sessionId: String): ShareLinkStatus =
        authorized { token -> api.regenerateShareLink(token, sessionId) }

    /**
     * 拉取服务端已同步版本的内容（访客可见文字与格式）；未添加身份或云端无该会话时返回 null。
     * 分享预览不读取附件字节，附件路径使用占位值。
     */
    suspend fun fetchSyncedMessages(sessionId: String): SyncedShareContent? = withContext(Dispatchers.IO) {
        if (!identity.hasIdentity) return@withContext null
        val conversation = runCatching {
            authorized { token -> api.peer(token).note(sessionId) }
        }.getOrElse { error ->
            if (error is SyncPeerException) null else throw error
        } ?: return@withContext null
        val messages = conversation.toSession { "share/${it.sha256}" }.messages
            .filterNot { it.isDeleted }
            .sortedWith(compareBy<MessageRecord> { it.createdAt }.thenBy { it.id })
        // 气泡格式以表情记录（emoji 即格式 ID）保存，与客户端本地读取规则一致。
        val formats = conversation.reactions
            .mapNotNull { reaction -> BubbleFormat.fromId(reaction.emoji)?.let { reaction.messageId to it } }
            .toMap()
        SyncedShareContent(messages = messages, formats = formats)
    }

    suspend fun sync(): CloudSyncResult = withContext(Dispatchers.IO) {
        val local = checkNotNull(workspace) { strings.get(R.string.cloud_status_directory_missing) }
        local.startTracking(device)
        runCatching { authorized { token -> api.heartbeat(token, device, deviceName) } }
        try {
            incrementalSync(local)
        } catch (error: SyncAuthException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 常规同步出现异常时退回基础版全量并集同步，优先保证数据内容不丢失。
            basicSync(local)
        }
    }

    private suspend fun incrementalSync(local: CloudWorkspace): CloudSyncResult {
        var pushed = 0
        var pulled = 0
        repeat(MAX_ROUNDS) { round ->
            val outcome = authorized { token ->
                val peer = api.peer(token)
                val remote = peer.manifest()
                val snapshot = local.snapshot()
                val received = pull(peer, snapshot, remote)
                // 拉取没有写入本地时复用刚才的快照，省掉一次全库解析与摘要计算。
                val result = push(peer, if (received == 0) snapshot else local.snapshot(), remote)
                RoundTransfer(received, result)
            }
            pushed += outcome.pushed
            pulled += outcome.pulled
            if (!outcome.conflicted) return CloudSyncResult(round + 1, pushed, pulled)
        }
        throw SyncPeerException(strings.get(R.string.cloud_sync_not_converged))
    }

    /**
     * 基础版兜底同步：不依赖版本向量判断差异，逐会话按“只要任一端仍有内容就保留”的规则合并，
     * 先恢复本地缺失内容再推送云端，最多 [MAX_ROUNDS] 轮，尽量把内容同步到两端。
     */
    private suspend fun basicSync(local: CloudWorkspace): CloudSyncResult {
        var pushed = 0
        var pulled = 0
        repeat(MAX_ROUNDS) { round ->
            val transfer = authorized { token ->
                val peer = api.peer(token)
                val remote = peer.manifest()
                val snapshot = local.snapshot()
                val plan = basicPlan(snapshot, remote, peer)
                if (plan.received.isNotEmpty()) local.receive(snapshot, plan.received)
                val outcomes = if (plan.items.isEmpty()) emptyList() else peer.commitAll(plan.items)
                var roundPushed = 0
                var conflicted = false
                for (outcome in outcomes) {
                    when (outcome) {
                        is SyncCommitOutcome.Applied -> roundPushed += 1
                        is SyncCommitOutcome.Conflict -> conflicted = true
                        is SyncCommitOutcome.Failed ->
                            throw SyncPeerException(strings.get(R.string.cloud_commit_rejected, outcome.message))
                    }
                }
                BasicTransfer(plan.received.size, roundPushed, conflicted)
            }
            pushed += transfer.pushed
            pulled += transfer.pulled
            if (!transfer.conflicted) return CloudSyncResult(round + 1, pushed, pulled)
        }
        throw SyncPeerException(strings.get(R.string.cloud_sync_not_converged))
    }

    private suspend fun basicPlan(snapshot: LibrarySnapshot, remote: SyncManifest, peer: SyncPeer): BasicPlan {
        val localById = snapshot.manifest.conversations.associateBy { it.id }
        val remoteById = remote.conversations.associateBy { it.id }
        val ids = (localById.keys + remoteById.keys).sorted()
        val fetchIds = ids.filter { id ->
            val server = remoteById[id] ?: return@filter false
            if (server.digest == null) return@filter false
            val local = localById[id] ?: return@filter true
            local.digest != server.digest
        }
        val fetched = if (fetchIds.isEmpty()) emptyMap() else peer.fetchNotes(fetchIds)
        val received = mutableListOf<ConversationRevision>()
        val items = mutableListOf<SyncCommitItem>()
        for (id in ids) {
            val localEntry = localById[id]
            val serverEntry = remoteById[id]
            val localNote = if (localEntry?.digest != null) snapshot.notes[id] else null
            val serverNote = serverEntry?.let { entry ->
                entry.digest?.let {
                    checkNotNull(fetched[id]) { strings.get(R.string.cloud_missing_conversation) }
                }
            }
            when {
                // 两端都没有内容：保持现状，删除不传播。
                localNote == null && serverNote == null -> Unit
                // 云端已删除或不存在而本地有内容：保留本地内容并上传。
                serverNote == null -> items += SyncCommitItem(serverEntry, checkNotNull(localEntry), localNote)
                // 本地已删除或不存在而云端有内容：恢复云端内容到本地，绝不传播删除。
                localNote == null -> received += ConversationRevision(checkNotNull(serverEntry), serverNote)
                // 两端摘要一致：无需传输。
                localEntry!!.digest == serverEntry.digest -> Unit
                // 两端内容不同：并集合并后同时写入本地与云端。
                else -> {
                    val merged = mergeDivergent(
                        ConversationRevision(localEntry, localNote),
                        ConversationRevision(serverEntry, serverNote),
                    )
                    received += merged
                    items += SyncCommitItem(serverEntry, merged.entry, merged.conversation)
                }
            }
        }
        return BasicPlan(received, items)
    }

    private data class BasicPlan(val received: List<ConversationRevision>, val items: List<SyncCommitItem>)

    private data class BasicTransfer(val pulled: Int, val pushed: Int, val conflicted: Boolean)

    private suspend fun pull(peer: SyncPeer, snapshot: LibrarySnapshot, remote: SyncManifest): Int {
        val planned = mutableListOf<ConversationRevision>()
        val differencesList = differences(snapshot.manifest, remote)
        // 一次批量拉取本轮需要的全部会话，避免逐会话往返。
        val fetchIds = differencesList.filter { it.needsRemoteConversation }.mapNotNull { it.remote?.id }.distinct()
        val fetched = if (fetchIds.isEmpty()) emptyMap() else peer.fetchNotes(fetchIds)
        for (difference in differencesList) {
            if (difference.decision == Difference.Keep) continue
            val entry = difference.remote ?: continue
            val local = difference.local
            val incoming = if (difference.decision == Difference.Accept || difference.decision == Difference.ResolveConflict) {
                val note = if (entry.digest == null) null else checkNotNull(fetched[entry.id]) {
                    strings.get(R.string.cloud_missing_conversation)
                }
                ConversationRevision(entry, note)
            } else {
                ConversationRevision(entry, snapshot.notes[entry.id].takeIf { entry.digest != null })
            }
            when (difference.decision) {
                Difference.Accept -> planned += incoming
                Difference.MergeVersions -> planned += incoming.copy(
                    entry = entry.copy(
                        versions = mergeVersions(checkNotNull(local).versions, entry.versions),
                        author = minOf(local.author, entry.author),
                    ),
                )
                Difference.ResolveConflict -> planned += resolveConflict(snapshot.revision(checkNotNull(local)), incoming)
                Difference.Keep -> Unit
            }
        }
        if (planned.isEmpty()) return 0
        // 一次性提交全部会话：避免每个会话都触发一次全库 split 与缓存重建。
        checkNotNull(workspace).receive(snapshot, planned)
        return planned.size
    }

    private suspend fun push(peer: SyncPeer, snapshot: LibrarySnapshot, remote: SyncManifest): PushTransfer {
        val remoteById = remote.conversations.associateBy { it.id }
        val items = snapshot.manifest.conversations.mapNotNull { entry ->
            val server = remoteById[entry.id]
            if (server?.digest == entry.digest) return@mapNotNull null
            // 服务端从未见过的本地墓碑无需上传。
            if (entry.digest == null && server == null) return@mapNotNull null
            SyncCommitItem(server, entry, snapshot.notes[entry.id])
        }
        if (items.isEmpty()) return PushTransfer(0, conflicted = false)
        // 一次性批量提交：由通道按条目数/体积分块，最后统一处理冲突。
        val outcomes = peer.commitAll(items)
        var pushed = 0
        var conflicted = false
        for (outcome in outcomes) {
            when (outcome) {
                is SyncCommitOutcome.Applied -> pushed += 1
                is SyncCommitOutcome.Conflict -> conflicted = true
                is SyncCommitOutcome.Failed ->
                    throw SyncPeerException(strings.get(R.string.cloud_commit_rejected, outcome.message))
            }
        }
        return PushTransfer(pushed, conflicted)
    }

    private suspend fun <T> authorized(block: suspend (String) -> T): T {
        val tokens = identity.tokens() ?: return block(reauthenticate().accessToken)
        return try {
            block(tokens.accessToken)
        } catch (error: Exception) {
            if (!error.isExpiredAccessToken()) throw error
            val refreshed = try {
                refreshedAccessToken(tokens.accessToken)
            } catch (_: SyncAuthException) {
                // 刷新令牌也失效时不再要求用户手动登录，直接用本机身份重新挑战签名。
                reauthenticate()
            }
            try {
                block(refreshed.accessToken)
            } catch (retry: Exception) {
                if (!retry.isExpiredAccessToken()) throw retry
                identity.clearTokens()
                block(reauthenticate().accessToken)
            }
        }
    }

    /** 本机身份仍在时用挑战签名重新登录；手动退出登录后由调度器的标记阻止。 */
    private suspend fun reauthenticate(): CloudTokens = refreshMutex.withLock {
        identity.tokens()?.let { return@withLock it }
        if (!identity.hasIdentity) throw SyncAuthException("尚未登录")
        if (autoLoginBlocked()) throw SyncAuthException("登录已失效，请重新登录")
        logIn()
        checkNotNull(identity.tokens()) { strings.get(R.string.cloud_login_no_token) }
    }

    /** 访问令牌失效在测试假实现中表现为 [SyncAuthException]，真实 HTTP 则是任意 401。 */
    private fun Throwable.isExpiredAccessToken(): Boolean = when (this) {
        is SyncAuthException -> true
        // 服务端对过期、已吊销或未知的访问令牌都返回 401（code 可能是 token_expired 或 unauthorized），
        // 统一走刷新或重新登录，避免把可恢复的会话问题当成立即失败。
        is CloudApiException -> status == 401
        else -> false
    }

    private suspend fun refreshedAccessToken(failedAccessToken: String): CloudTokens = refreshMutex.withLock {
        identity.tokens()?.takeIf { it.accessToken != failedAccessToken }?.let { return@withLock it }
        val current = identity.tokens() ?: throw SyncAuthException("尚未登录")
        val signature = identity.sign("chat-notebook-refresh-v1:${current.refreshToken}")
        val response = try {
            api.refresh(current.refreshToken, signature)
        } catch (error: CloudApiException) {
            if (error.status == 401) {
                identity.clearTokens()
                throw SyncAuthException("登录已失效，请重新登录")
            }
            throw error
        }
        CloudTokens(response.accessToken, response.refreshToken).also(identity::saveTokens)
    }

    private data class PushTransfer(val pushed: Int, val conflicted: Boolean)

    private data class RoundTransfer(val pulled: Int, val outcome: PushTransfer) {
        val pushed: Int get() = outcome.pushed
        val conflicted: Boolean get() = outcome.conflicted
    }

    private companion object {
        const val MAX_ROUNDS = 5

        /**
         * 调度与设置页会各自创建 [CloudSyncManager]，刷新令牌必须跨实例串行，
         * 否则并发刷新会让服务端判定令牌重放并吊销整个会话族。
         */
        val refreshMutex = Mutex()
    }
}