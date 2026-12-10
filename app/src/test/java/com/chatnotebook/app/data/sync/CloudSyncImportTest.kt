package com.chatnotebook.app.data.sync

import android.content.Context
import com.chatnotebook.app.data.AndroidAppStrings
import java.io.IOException
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class CloudSyncImportTest {
    @Test fun importingMnemonicLogsInAutomatically() = runBlocking {
        val target = store("import-login")
        val created = store("import-source").create()
        val scheduler = scheduler(target, StubApi(created.identity.accountId, failLogin = false))
        try {
            val result = scheduler.importAndLogin(created.words.joinToString(" "))

            assertEquals(created.identity, result.identity)
            assertNull(result.loginError)
            assertNotNull(target.tokens())
            assertEquals(created.words, target.viewMnemonic())
        } finally {
            scheduler.close()
        }
    }

    @Test fun loginFailureKeepsRestoredIdentity() = runBlocking {
        val target = store("import-fail")
        val created = store("import-fail-source").create()
        val scheduler = scheduler(target, StubApi(created.identity.accountId, failLogin = true))
        try {
            val result = scheduler.importAndLogin(created.words.joinToString(" "))

            assertEquals(created.identity, result.identity)
            assertTrue(result.loginError is IOException)
            assertTrue(target.hasIdentity)
            assertNull(target.tokens())
            assertEquals(created.words, target.viewMnemonic())
        } finally {
            scheduler.close()
        }
    }

    private fun scheduler(store: CloudIdentityStore, api: CloudApi) = CloudSyncScheduler(
        RuntimeEnvironment.getApplication(),
        Mutex(),
        store,
        api,
        "device-a",
        "手机A",
        AndroidAppStrings(RuntimeEnvironment.getApplication()),
    )

    private fun store(name: String) = CloudIdentityStore(
        RuntimeEnvironment.getApplication(),
        AesSecretBox(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()),
        name,
    )

    private class StubApi(private val accountId: String, private val failLogin: Boolean) : CloudApi {
        override suspend fun register(publicKey: String, deviceName: String) = RegisterResponse(accountId, true)

        override suspend fun challenge(accountId: String, purpose: String) =
            ChallengeResponse("challenge", "nonce", 0)

        override suspend fun login(challengeId: String, signature: String, deviceName: String): TokenResponse {
            if (failLogin) throw IOException("offline")
            return TokenResponse("access", "refresh", 900, accountId, "session")
        }

        override suspend fun refresh(refreshToken: String, signature: String): TokenResponse = error("unused")

        override suspend fun account(accessToken: String): CloudAccountInfo = error("unused")

        override suspend fun sessions(accessToken: String): List<CloudSessionSummary> = error("unused")

        override suspend fun revokeSession(accessToken: String, sessionId: String) = error("unused")

        override suspend fun heartbeat(accessToken: String, deviceId: String, name: String?) = Unit

        override suspend fun devices(accessToken: String): List<CloudDeviceSummary> = error("unused")

        override suspend fun removeDevice(accessToken: String, deviceId: String) = error("unused")

        override suspend fun logout(accessToken: String) = error("unused")

        override suspend fun deleteAccount(accessToken: String, challengeId: String, signature: String) =
            error("unused")

        override suspend fun shareStatus(accessToken: String, sessionId: String): ShareLinkStatus = error("unused")

        override suspend fun shareLinks(accessToken: String): List<ShareSummary> = error("unused")

        override suspend fun createShareLink(accessToken: String, sessionId: String): ShareLinkStatus = error("unused")

        override suspend fun setShareEnabled(accessToken: String, sessionId: String, enabled: Boolean): ShareLinkStatus =
            error("unused")

        override suspend fun regenerateShareLink(accessToken: String, sessionId: String): ShareLinkStatus =
            error("unused")

        override fun peer(accessToken: String): SyncPeer = error("unused")
    }
}
