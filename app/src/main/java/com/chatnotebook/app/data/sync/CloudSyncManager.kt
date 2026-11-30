package com.chatnotebook.app.data.sync

import com.chatnotebook.app.data.RecordRepository
import java.io.IOException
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
) {
    private val refreshMutex = Mutex()

    fun hasSession(): Boolean = identity.tokens() != null

    suspend fun logIn(): CloudIdentity = withContext(Dispatchers.IO) {
        val accountId = checkNotNull(identity.accountId) { "尚未创建云端身份" }
        val publicKey = checkNotNull(identity.publicKey) { "尚未创建云端身份" }
        check(api.register(publicKey, deviceName).accountId == accountId) { "服务端返回的账户标识不一致" }

        val challenge = api.challenge(accountId)
        val signature = identity.sign("chat-notebook-auth-v1:${challenge.challengeId}:${challenge.nonce}")
        val tokens = api.login(challenge.challengeId, signature, deviceName)
        check(tokens.accountId == accountId) { "服务端返回的账户标识不一致" }
        identity.saveTokens(CloudTokens(tokens.accessToken, tokens.refreshToken))
        CloudIdentity(accountId, publicKey)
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

    suspend fun sessions(): List<CloudSessionSummary> = authorized { token -> api.sessions(token) }

    suspend fun revokeSession(sessionId: String) {
        authorized { token -> api.revokeSession(token, sessionId) }
    }

    /** 用新的删除账户挑战签名后删除云端数据，成功后清除本机身份。 */
    suspend fun deleteAccount(): Unit = withContext(Dispatchers.IO) {
        val accountId = checkNotNull(identity.accountId) { "尚未创建云端身份" }
        val challenge = api.challenge(accountId, purpose = "delete_account")
        val signature = identity.sign("chat-notebook-delete-account-v1:${challenge.challengeId}:${challenge.nonce}")
        authorized { token -> api.deleteAccount(token, challenge.challengeId, signature) }
        identity.clearIdentity()
    }

    suspend fun sync(): CloudSyncResult = withContext(Dispatchers.IO) {
        val local = checkNotNull(workspace) { "记录目录未就绪" }
        local.startTracking(device)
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
            if (!outcome.conflicted) return@withContext CloudSyncResult(round + 1, pushed, pulled)
        }
        throw SyncPeerException("云端同步未收敛，请稍后重试")
    }

    private suspend fun pull(peer: SyncPeer, snapshot: LibrarySnapshot, remote: SyncManifest): Int {
        val planned = mutableListOf<ConversationRevision>()
        for (difference in differences(snapshot.manifest, remote)) {
            if (difference.decision == Difference.Keep) continue
            val entry = difference.remote ?: continue
            val local = difference.local
            val incoming = if (difference.decision == Difference.Accept || difference.decision == Difference.ResolveConflict) {
                val note = if (entry.digest == null) null else checkNotNull(peer.note(entry.id)) { "服务端缺少会话内容" }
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
                Difference.ResolveConflict -> {
                    val resolution = resolveConflict(snapshot.revision(checkNotNull(local)), incoming)
                    planned += resolution.primary
                    resolution.copy?.let { planned += it }
                }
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
        var pushed = 0
        for (entry in snapshot.manifest.conversations) {
            val server = remoteById[entry.id]
            if (server?.digest == entry.digest) continue
            // 服务端从未见过的本地墓碑无需上传。
            if (entry.digest == null && server == null) continue
            try {
                peer.commit(server, entry, snapshot.notes[entry.id])
                pushed++
            } catch (error: SyncConflictException) {
                return PushTransfer(pushed, conflicted = true)
            }
        }
        return PushTransfer(pushed, conflicted = false)
    }

    private suspend fun <T> authorized(block: suspend (String) -> T): T {
        val tokens = identity.tokens() ?: throw SyncAuthException("尚未登录")
        return try {
            block(tokens.accessToken)
        } catch (error: SyncAuthException) {
            block(refreshedAccessToken(tokens.accessToken).accessToken)
        }
    }

    private suspend fun refreshedAccessToken(failedAccessToken: String): CloudTokens = refreshMutex.withLock {
        identity.tokens()?.takeIf { it.accessToken != failedAccessToken }?.let { return@withLock it }
        val current = identity.tokens() ?: throw SyncAuthException("尚未登录")
        val signature = identity.sign("chat-notebook-refresh-v1:${current.refreshToken}")
        val response = try {
            api.refresh(current.refreshToken, signature)
        } catch (error: CloudApiException) {
            if (error.status == 401) identity.clearTokens()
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
    }
}