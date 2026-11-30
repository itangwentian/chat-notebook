package com.chatnotebook.app.data.sync

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class CloudIdentityStoreTest {
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var secretKey: SecretKey

    @Before fun setUp() {
        prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("cloud_sync_identity", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        secretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }

    private fun store() = CloudIdentityStore(RuntimeEnvironment.getApplication(), AesSecretBox(secretKey))

    @Test fun createdIdentitySignsAndKeepsPrivateKeySealed() {
        val store = store()
        val identity = store.create()

        assertEquals(identity.accountId, store.accountId)
        assertEquals(identity.publicKey, store.publicKey)
        assertTrue(store.hasIdentity)

        val publicKey = CloudCrypto.decodePublicKey(identity.publicKey)
        val signature = store.sign("chat-notebook-auth-v1:challenge:nonce")
        assertTrue(CloudCrypto.verify(publicKey, "chat-notebook-auth-v1:challenge:nonce", signature))

        val stored = requireNotNull(prefs.getString("private_key", null))
        assertFalse(stored.contains(storePrivateKey(store)))
        assertThrows(Exception::class.java) { CloudCrypto.decodePrivateKey(stored) }
    }

    @Test fun tokensRoundTripEncryptedAndClearKeepsIdentity() {
        val store = store()
        store.create()
        store.saveTokens(CloudTokens("access-token", "refresh-token"))

        assertEquals(CloudTokens("access-token", "refresh-token"), store.tokens())
        assertFalse(prefs.getString("access_token", null).orEmpty().contains("access-token"))
        assertFalse(prefs.getString("refresh_token", null).orEmpty().contains("refresh-token"))

        store.clearTokens()
        assertNull(store.tokens())
        assertTrue(store.hasIdentity)
    }

    @Test fun recoveryFileRestoresSameIdentityAndDropsTokens() {
        val store = store()
        val original = store.create()
        store.saveTokens(CloudTokens("access-token", "refresh-token"))
        val file = store.exportRecovery(PASSWORD)

        assertEquals(original.accountId, file.accountId)
        assertFalse(file.ciphertext.contains("PRIVATE"))

        store.clearIdentity()
        val restored = store.importRecovery(file, PASSWORD)

        assertEquals(original, restored)
        assertNull(store.tokens())
        assertTrue(CloudCrypto.verify(CloudCrypto.decodePublicKey(restored.publicKey), "probe", store.sign("probe")))
    }

    @Test fun wrongPasswordIsRejectedAndIdentitySurvives() {
        val store = store()
        val original = store.create()
        val file = store.exportRecovery(PASSWORD)

        assertThrows(Exception::class.java) { store.importRecovery(file, "wrong password!!".toCharArray()) }

        assertEquals(original.accountId, store.accountId)
        assertTrue(CloudCrypto.verify(CloudCrypto.decodePublicKey(original.publicKey), "probe", store.sign("probe")))
    }

    @Test fun clearIdentityRemovesKeysAndTokens() {
        val store = store()
        store.create()
        store.saveTokens(CloudTokens("access-token", "refresh-token"))

        store.clearIdentity()

        assertFalse(store.hasIdentity)
        assertNull(store.accountId)
        assertNull(store.publicKey)
        assertNull(store.tokens())
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun tokenSealedForOtherAccountIsIgnored() {
        val store = store()
        store.create()
        store.saveTokens(CloudTokens("access-token", "refresh-token"))
        prefs.edit().putString("account_id", "0".repeat(64)).commit()

        assertNull(store.tokens())
        assertNotNull(prefs.getString("access_token", null))
    }

    private fun storePrivateKey(store: CloudIdentityStore): String {
        val sealed = requireNotNull(prefs.getString("private_key", null))
        val bytes = AesSecretBox(secretKey).open(sealed, "cloud-identity:${store.accountId}")
        return String(bytes, Charsets.UTF_8)
    }

    private companion object {
        val PASSWORD = "correct horse battery".toCharArray()
    }
}