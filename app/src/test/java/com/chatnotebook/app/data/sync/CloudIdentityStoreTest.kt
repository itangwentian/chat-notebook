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

    @Test fun createdIdentitySignsAndShowsTwelveWordMnemonic() {
        val store = store()
        val created = store.create()
        val identity = created.identity

        assertEquals(12, created.words.size)
        assertEquals(identity.accountId, store.accountId)
        assertEquals(identity.publicKey, store.publicKey)
        assertTrue(store.hasIdentity)
        assertTrue(store.hasMnemonic)
        assertEquals(created.words, store.viewMnemonic())

        val publicKey = CloudCrypto.decodePublicKey(identity.publicKey)
        val signature = store.sign("chat-notebook-auth-v1:challenge:nonce")
        assertTrue(CloudCrypto.verify(publicKey, "chat-notebook-auth-v1:challenge:nonce", signature))

        val stored = requireNotNull(prefs.getString("private_key", null))
        assertFalse(stored.contains(storePrivateKey(store)))
        assertThrows(Exception::class.java) { CloudCrypto.decodePrivateKey(stored) }
        assertFalse(prefs.getString("mnemonic_entropy", null).orEmpty().contains("abandon"))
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

    @Test fun mnemonicRestoresSameIdentityAndDropsTokens() {
        val store = store()
        val created = store.create()
        store.saveTokens(CloudTokens("access-token", "refresh-token"))
        val phrase = created.words.joinToString(" ")

        store.clearIdentity()
        val restored = store.importMnemonic(phrase)

        assertEquals(created.identity, restored)
        assertEquals(created.words, store.viewMnemonic())
        assertNull(store.tokens())
        assertTrue(CloudCrypto.verify(CloudCrypto.decodePublicKey(restored.publicKey), "probe", store.sign("probe")))
    }

    @Test fun mnemonicImportReplacesExistingIdentityAndTokens() {
        val first = store()
        val original = first.create().identity
        first.saveTokens(CloudTokens("access-token", "refresh-token"))

        val secondWords = Bip39.from(RuntimeEnvironment.getApplication()).encode(ByteArray(16) { 9.toByte() })
        val replaced = first.importMnemonic(secondWords.joinToString(" "))

        assertTrue(original.accountId != replaced.accountId)
        assertEquals(replaced.accountId, first.accountId)
        assertNull(first.tokens())
    }

    @Test fun invalidMnemonicIsRejectedAndIdentitySurvives() {
        val store = store()
        val created = store.create()

        assertThrows(IllegalArgumentException::class.java) {
            store.importMnemonic("abandon abandon abandon")
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.importMnemonic(
                "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon",
            )
        }

        assertEquals(created.identity.accountId, store.accountId)
        assertTrue(CloudCrypto.verify(CloudCrypto.decodePublicKey(created.identity.publicKey), "probe", store.sign("probe")))
    }

    @Test fun legacyIdentityHasNoMnemonicButStillSigns() {
        val store = store()
        val created = store.create()
        prefs.edit().remove("mnemonic_entropy").commit()

        assertTrue(store.hasIdentity)
        assertFalse(store.hasMnemonic)
        assertNull(store.viewMnemonic())
        assertTrue(
            CloudCrypto.verify(CloudCrypto.decodePublicKey(created.identity.publicKey), "probe", store.sign("probe")),
        )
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
        assertNull(store.viewMnemonic())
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
}
