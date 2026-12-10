package com.chatnotebook.app.data.sync

import com.chatnotebook.app.data.AndroidAppStrings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.PublicKey
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class CloudSyncManagerTest {
    private lateinit var server: MemoryServer
    private val strings = AndroidAppStrings(RuntimeEnvironment.getApplication())

    @Before fun setUp() {
        server = MemoryServer()
    }

    @Test fun logInRegistersSignsAndStoresTokens() = runBlocking {
        val store = device("login")
        store.create()
        val manager = CloudSyncManager(FakeWorkspace("device-a"), store, server, "device-a", "手机A", strings)

        assertEquals(store.accountId, manager.logIn().accountId)

        assertNotNull(store.tokens())
        assertEquals(1, server.registerCount)
        assertEquals(1, server.loginCount)
        assertTrue(server.lastSignatureVerified)
    }

    @Test fun twoDevicesImportingSameMnemonicConverge() = runBlocking {
        val first = device("first")
        val created = first.create()
        val second = device("second")
        assertEquals(created.identity, second.importMnemonic(created.words.joinToString(" ")))

        val workspaceA = FakeWorkspace("device-a")
        val workspaceB = FakeWorkspace("device-b")
        val managerA = CloudSyncManager(workspaceA, first, server, "device-a", "手机A", strings)
        val managerB = CloudSyncManager(workspaceB, second, server, "device-b", "手机B", strings)
        managerA.logIn()
        managerB.logIn()

        workspaceA.edit(conversation("conv", "first"))
        managerA.sync()
        managerB.sync()
        assertEquals(workspaceA.entries, workspaceB.entries)
        assertTrue(workspaceB.notes.getValue("conv").messages.any { it.rawContent == "first" })

        workspaceA.edit(conversation("conv", "first", "from-a"))
        workspaceB.edit(conversation("conv", "first", "from-b"))
        managerA.sync()
        managerB.sync()
        managerA.sync()

        assertEquals(workspaceA.entries, workspaceB.entries)
        val messages = workspaceA.notes.getValue("conv").messages.map { it.rawContent }.toSet()
        assertTrue(messages.containsAll(setOf("first", "from-a", "from-b")))
        assertEquals(server.notes.getValue("conv").first.digest, workspaceA.entries.getValue("conv").digest)
    }

    @Test fun deletedConversationConvergesAsTombstone() = runBlocking {
        val store = device("delete")
        store.create()
        val workspace = FakeWorkspace("device-a")
        val manager = CloudSyncManager(workspace, store, server, "device-a", "手机A", strings)
        manager.logIn()

        workspace.edit(conversation("conv", "hello"))
        manager.sync()
        workspace.delete("conv")
        manager.sync()

        assertEquals(1, server.notes.size)
        assertEquals(null, server.notes.getValue("conv").first.digest)
        assertEquals(null, workspace.entries.getValue("conv").digest)
    }

    @Test fun manifestFailureRestoresContentInsteadOfPropagatingDelete() = runBlocking {
        val store = device("basic-delete")
        store.create()
        val workspace = FakeWorkspace("device-a")
        val manager = CloudSyncManager(workspace, store, server, "device-a", "手机A", strings)
        manager.logIn()

        workspace.edit(conversation("conv", "keep-me"))
        manager.sync()
        workspace.delete("conv")
        server.manifestFailures = 1
        manager.sync()

        // 常规同步异常后回退基础版，删除不再传播，内容优先保留。
        assertEquals("keep-me", workspace.notes.getValue("conv").messages.single().rawContent)
        assertEquals(workspace.entries.getValue("conv").digest, server.notes.getValue("conv").first.digest)
    }

    @Test fun manifestFailureFallsBackToBasicUnionMerge() = runBlocking {
        val store = device("basic-merge")
        store.create()
        val workspace = FakeWorkspace("device-a")
        val manager = CloudSyncManager(workspace, store, server, "device-a", "手机A", strings)
        manager.logIn()

        workspace.edit(conversation("conv", "shared"))
        manager.sync()

        // 模拟另一台设备已写入不同内容，本机没有它的版本向量。
        workspace.edit(conversation("conv", "shared", "local"))
        val remoteNote = conversation("conv", "shared", "remote")
        server.notes["conv"] = SyncManifestEntry("conv", remoteNote.digest(), mapOf("device-b" to 1L), "device-b") to remoteNote
        server.manifestFailures = 1
        manager.sync()

        val localContents = workspace.notes.getValue("conv").messages.map { it.rawContent }.toSet()
        assertTrue(localContents.containsAll(setOf("shared", "local", "remote")))
        val remoteContents = requireNotNull(server.notes.getValue("conv").second).messages.map { it.rawContent }.toSet()
        assertEquals(localContents, remoteContents)
    }

    @Test fun expiredAccessTokenIsRefreshedAndRetried() = runBlocking {
        val store = device("refresh")
        store.create()
        val manager = CloudSyncManager(FakeWorkspace("device-a"), store, server, "device-a", "手机A", strings)
        manager.logIn()
        val originalAccess = requireNotNull(store.tokens()).accessToken
        server.expireAccessToken(originalAccess)

        manager.sync()

        assertEquals(1, server.refreshCount)
        assertTrue(requireNotNull(store.tokens()).accessToken != originalAccess)
    }

    @Test fun missingSessionLogsInAutomatically() = runBlocking {
        val store = device("auto-login")
        store.create()
        val manager = CloudSyncManager(FakeWorkspace("device-a"), store, server, "device-a", "手机A", strings)
        manager.logIn()
        store.clearTokens()

        manager.sync()

        assertEquals(2, server.loginCount)
        assertNotNull(store.tokens())
    }

    @Test fun revokedAccessTokenIsRecoveredByRefresh() = runBlocking {
        val store = device("revoked-access")
        store.create()
        val manager = CloudSyncManager(FakeWorkspace("device-a"), store, server, "device-a", "手机A", strings)
        manager.logIn()
        val originalAccess = requireNotNull(store.tokens()).accessToken
        server.revokeAccessToken(originalAccess)

        manager.sync()

        assertEquals(1, server.refreshCount)
        assertTrue(requireNotNull(store.tokens()).accessToken != originalAccess)
    }

    @Test fun rejectedRefreshLogsInAgain() = runBlocking {
        val store = device("rejected-refresh")
        store.create()
        val manager = CloudSyncManager(FakeWorkspace("device-a"), store, server, "device-a", "手机A", strings)
        manager.logIn()
        val originalAccess = requireNotNull(store.tokens()).accessToken
        server.expireAccessToken(originalAccess)
        server.invalidateRefreshTokens()

        manager.sync()

        assertEquals(2, server.loginCount)
        assertEquals(1, server.refreshCount)
        assertNotNull(store.tokens())
    }

    @Test fun manualLogOutSuppressesAutomaticLogin() = runBlocking {
        val store = device("manual-logout")
        store.create()
        val manager = CloudSyncManager(
            FakeWorkspace("device-a"),
            store,
            server,
            "device-a",
            "手机A",
            strings,
            autoLoginBlocked = { true },
        )
        store.clearTokens()

        assertThrows(SyncAuthException::class.java) { runBlocking { manager.sync() } }
        assertNull(store.tokens())
    }

    @Test fun fetchSyncedMessagesFiltersDeletedAndSortsByTime() = runBlocking {
        val store = device("share-fetch")
        store.create()
        val manager = CloudSyncManager(FakeWorkspace("device-a"), store, server, "device-a", "手机A", strings)
        // 已保存身份但未登录时自动登录；云端还没有该会话，返回 null。
        assertNull(manager.fetchSyncedMessages("conv"))
        assertEquals(1, server.loginCount)

        val remote = conversation("conv", "first").copy(
            messages = listOf(
                conversation("conv", "first").messages.single().copy(createdAt = 3),
                conversation("conv", "second").messages.single().copy(createdAt = 1, isDeleted = true),
                conversation("conv", "third").messages.single().copy(createdAt = 2),
            ),
        )
        server.notes["conv"] = SyncManifestEntry("conv", remote.digest(), mapOf("device-a" to 1L), "device-a") to remote

        val fetched = requireNotNull(manager.fetchSyncedMessages("conv"))

        assertEquals(listOf("third", "first"), fetched.messages.map { it.rawContent })
    }

    private fun device(name: String) = CloudIdentityStore(
        RuntimeEnvironment.getApplication(),
        AesSecretBox(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()),
        "cloud_identity_$name",
    )

    private fun conversation(id: String, vararg contents: String): SyncConversation {
        val messages = contents.mapIndexed { index, content ->
            SyncMessage(
                id = "$id-message-$index-$content",
                role = "user",
                rawContent = content,
                currentContent = content,
                contentVersion = 1,
                createdAt = index + 1L,
                updatedAt = index + 1L,
                isDeleted = false,
                formatSegments = emptyList(),
                attachments = emptyList(),
            )
        }
        return SyncConversation(
            id = id,
            title = "标题",
            createdAt = 1,
            updatedAt = contents.size.toLong() + 1,
            messages = messages,
            editHistory = emptyList(),
            quotes = emptyList(),
            reactions = emptyList(),
            mergeRelations = emptyList(),
            messageMerges = emptyList(),
            document = null,
        )
    }

    /** 只用内存映射模拟记录目录，合并仍走生产代码的 differences / resolveConflict。 */
    private class FakeWorkspace(private val device: String) : CloudWorkspace {
        val entries = linkedMapOf<String, SyncManifestEntry>()
        val notes = mutableMapOf<String, SyncConversation>()

        fun edit(conversation: SyncConversation) {
            entries[conversation.id] = localRevision(
                entries[conversation.id],
                conversation.id,
                conversation.digest(),
                device,
            )
            notes[conversation.id] = conversation
        }

        fun delete(id: String) {
            entries[id] = localRevision(entries[id], id, null, device)
            notes.remove(id)
        }

        override suspend fun startTracking(device: String) = Unit

        override suspend fun snapshot() = LibrarySnapshot(
            SyncDirectoryState(
                localDevice = device,
                generation = 1,
                sessionFiles = emptyMap(),
                settingsFile = null,
                revisions = entries.mapValues {
                    DirectoryRevision(it.value.digest == null, it.value.versions, it.value.author)
                },
            ),
            SyncManifest(conversations = entries.values.toList()),
            notes.toMap(),
            emptyMap(),
        )

        override suspend fun receive(
            snapshot: LibrarySnapshot,
            changes: Collection<ConversationRevision>,
        ): Map<AttachmentContent, String> {
            for (change in changes) {
                entries[change.entry.id] = change.entry
                if (change.conversation == null) notes.remove(change.entry.id) else notes[change.entry.id] = change.conversation
            }
            return emptyMap()
        }
    }

    private class MemoryServer : CloudApi {
        private val keys = mutableMapOf<String, PublicKey>()
        private val challenges = mutableMapOf<String, Pair<String, String>>()
        private val accessTokens = mutableMapOf<String, String>()
        private val refreshTokens = mutableMapOf<String, String>()
        private val expired = mutableSetOf<String>()
        private val revoked = mutableSetOf<String>()
        val notes = mutableMapOf<String, Pair<SyncManifestEntry, SyncConversation?>>()
        private var sequence = 0
        var registerCount = 0
        var loginCount = 0
        var refreshCount = 0
        var lastSignatureVerified = false
        /** 让接下来若干次清单读取失败，用于验证基础版兜底同步。 */
        var manifestFailures = 0

        override suspend fun register(publicKey: String, deviceName: String): RegisterResponse {
            registerCount++
            val decoded = CloudCrypto.decodePublicKey(publicKey)
            val accountId = CloudCrypto.accountId(decoded)
            keys[accountId] = decoded
            return RegisterResponse(accountId, true)
        }

        override suspend fun challenge(accountId: String, purpose: String): ChallengeResponse {
            sequence++
            val id = "challenge-$sequence"
            challenges[id] = accountId to "nonce-$sequence"
            return ChallengeResponse(id, "nonce-$sequence", 0)
        }

        override suspend fun login(challengeId: String, signature: String, deviceName: String): TokenResponse {
            loginCount++
            val (accountId, nonce) = challenges.remove(challengeId)
                ?: throw CloudApiException(401, "challenge_unknown", "挑战不存在")
            val key = keys[accountId] ?: throw CloudApiException(401, "challenge_unknown", "账户不存在")
            lastSignatureVerified = CloudCrypto.verify(key, "chat-notebook-auth-v1:$challengeId:$nonce", signature)
            if (!lastSignatureVerified) throw CloudApiException(401, "signature_invalid", "签名无效")
            sequence++
            val access = "access-$sequence"
            val refresh = "refresh-$sequence"
            accessTokens[access] = accountId
            refreshTokens[refresh] = accountId
            return TokenResponse(access, refresh, 900, accountId, "session-$sequence")
        }

        override suspend fun refresh(refreshToken: String, signature: String): TokenResponse {
            refreshCount++
            val accountId = refreshTokens[refreshToken]
                ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            if (!CloudCrypto.verify(
                    keys.getValue(accountId),
                    "chat-notebook-refresh-v1:$refreshToken",
                    signature,
                )
            ) {
                throw CloudApiException(401, "signature_invalid", "签名无效")
            }
            refreshTokens.remove(refreshToken)
            sequence++
            val access = "access-$sequence"
            val refresh = "refresh-$sequence"
            accessTokens[access] = accountId
            refreshTokens[refresh] = accountId
            return TokenResponse(access, refresh, 900, accountId, "session-$sequence")
        }

        override suspend fun account(accessToken: String): CloudAccountInfo {
            val accountId = accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            return CloudAccountInfo(
                accountId = accountId.take(8) + "…",
                createdAt = 0,
                usageBytes = notes.size.toLong(),
                quotas = CloudQuotas(
                    accountBytes = 1_000_000,
                    conversationBytes = 100_000,
                    conversations = 100,
                    manifestBytes = 10_000,
                ),
                activeSessions = 1,
            )
        }

        override suspend fun sessions(accessToken: String): List<CloudSessionSummary> {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            return emptyList()
        }

        override suspend fun revokeSession(accessToken: String, sessionId: String) {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
        }

        override suspend fun heartbeat(accessToken: String, deviceId: String, name: String?) {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
        }

        override suspend fun devices(accessToken: String): List<CloudDeviceSummary> {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            return emptyList()
        }

        override suspend fun removeDevice(accessToken: String, deviceId: String) {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
        }

        override suspend fun logout(accessToken: String) {
            accessTokens.remove(accessToken)
        }

        override suspend fun deleteAccount(accessToken: String, challengeId: String, signature: String) {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            notes.clear()
        }

        // 分享链接状态，键为 sessionId；value 为 (token, enabled)。
        val shareLinks = mutableMapOf<String, Pair<String, Boolean>>()

        override suspend fun shareStatus(accessToken: String, sessionId: String): ShareLinkStatus {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            val link = shareLinks[sessionId]
            return ShareLinkStatus(
                token = link?.first,
                url = link?.first?.let { "https://sync.example/share/$it" },
                enabled = link?.second ?: false,
                sessionSynced = notes[sessionId]?.second != null,
            )
        }

        override suspend fun shareLinks(accessToken: String): List<ShareSummary> {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            return shareLinks.map { (sessionId, link) -> ShareSummary(sessionId, link.second) }
        }

        override suspend fun createShareLink(accessToken: String, sessionId: String): ShareLinkStatus {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            if (sessionId in shareLinks) throw CloudApiException(409, "share_exists", "该对话已有分享链接")
            shareLinks[sessionId] = "token-$sessionId" to true
            return shareStatus(accessToken, sessionId)
        }

        override suspend fun setShareEnabled(accessToken: String, sessionId: String, enabled: Boolean): ShareLinkStatus {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            val link = shareLinks[sessionId] ?: throw CloudApiException(404, "not_found", "该对话尚未分享")
            shareLinks[sessionId] = link.first to enabled
            return shareStatus(accessToken, sessionId)
        }

        override suspend fun regenerateShareLink(accessToken: String, sessionId: String): ShareLinkStatus {
            accessTokens[accessToken] ?: throw CloudApiException(401, "token_invalid", "令牌无效")
            val link = shareLinks[sessionId] ?: throw CloudApiException(404, "not_found", "该对话尚未分享")
            shareLinks[sessionId] = "token-$sessionId-${++sequence}" to link.second
            return shareStatus(accessToken, sessionId)
        }

        override fun peer(accessToken: String): SyncPeer {
            if (accessToken in revoked) {
                // 真实服务端对已吊销或未知令牌返回 unauthorized。
                throw CloudApiException(401, "unauthorized", "缺少或无效的访问令牌")
            }
            if (accessToken in expired || accessToken !in accessTokens) {
                throw CloudApiException(401, "token_expired", "访问令牌已过期")
            }
            return MemoryPeer(this)
        }

        fun expireAccessToken(token: String) {
            expired += token
        }

        fun revokeAccessToken(token: String) {
            accessTokens.remove(token)
            revoked += token
        }

        fun invalidateRefreshTokens() {
            refreshTokens.clear()
        }

        companion object {
            fun commit(
                notes: MutableMap<String, Pair<SyncManifestEntry, SyncConversation?>>,
                base: SyncManifestEntry?,
                entry: SyncManifestEntry,
                conversation: SyncConversation?,
            ): SyncManifestEntry {
                val current = notes[entry.id]
                if (base == null) {
                    if (current != null) throw SyncConflictException(current.first)
                } else if (current?.first?.digest != base.digest) {
                    throw SyncConflictException(current?.first)
                }
                notes[entry.id] = entry to conversation
                return entry
            }
        }
    }

    private class MemoryPeer(private val server: MemoryServer) : SyncPeer {
        override suspend fun manifest(): SyncManifest {
            if (server.manifestFailures > 0) {
                server.manifestFailures--
                throw SyncPeerException("模拟清单读取失败")
            }
            return SyncManifest(conversations = server.notes.values.map { it.first })
        }

        override suspend fun note(id: String): SyncConversation? = server.notes[id]?.second

        override suspend fun commit(
            base: SyncManifestEntry?,
            entry: SyncManifestEntry,
            conversation: SyncConversation?,
        ): SyncManifestEntry = MemoryServer.commit(server.notes, base, entry, conversation)
    }
}