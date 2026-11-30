package com.chatnotebook.app.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException

class CloudCryptoTest {
    private val keyPair = CloudCrypto.generateKeyPair()
    private val password = "correct horse battery".toCharArray()

    @Test fun accountIdIsSha256OfSpkiHex() {
        val accountId = CloudCrypto.accountId(keyPair.public)
        assertEquals(64, accountId.length)
        assertTrue(accountId.all { it in "0123456789abcdef" })
        assertEquals(accountId, CloudCrypto.accountId(CloudCrypto.decodePublicKey(CloudCrypto.publicKeyEncoded(keyPair.public))))
    }

    @Test fun signatureVerifiesOnlyForOriginalMessage() {
        val signature = CloudCrypto.sign(keyPair.private, "chat-notebook-auth-v1:abc:nonce")
        assertTrue(CloudCrypto.verify(keyPair.public, "chat-notebook-auth-v1:abc:nonce", signature))
        assertFalse(CloudCrypto.verify(keyPair.public, "chat-notebook-auth-v1:abc:other", signature))
    }

    @Test fun recoveryFileRoundTripsAndRejectsWrongPassword() {
        val file = CloudCrypto.seal(keyPair.private, keyPair.public, password, iterations = 2_000)
        assertEquals(CloudCrypto.accountId(keyPair.public), file.accountId)
        assertFalse(file.ciphertext.contains("PRIVATE"))

        val restored = CloudCrypto.open(file, password)
        assertEquals(CloudCrypto.publicKeyEncoded(keyPair.public), CloudCrypto.publicKeyEncoded(restored.public))
        assertTrue(CloudCrypto.verify(restored.public, "probe", CloudCrypto.sign(restored.private, "probe")))

        assertThrows(GeneralSecurityException::class.java) {
            CloudCrypto.open(file, "wrong password!!".toCharArray())
        }
    }

    @Test fun recoveryFileRejectsTamperedAccountId() {
        val file = CloudCrypto.seal(keyPair.private, keyPair.public, password, iterations = 2_000)
        val tampered = file.copy(accountId = "0".repeat(64))
        assertThrows(IllegalArgumentException::class.java) { CloudCrypto.open(tampered, password) }
    }

    @Test fun qrContentIsBase64UrlRecoveryFile() {
        val file = CloudCrypto.seal(keyPair.private, keyPair.public, password, iterations = 2_000)
        val text = CloudCrypto.encodeQr(file)
        assertFalse(text.contains("{"))
        assertEquals(file, CloudCrypto.decodeQr(text))
    }

    @Test fun shortPasswordIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            CloudCrypto.seal(keyPair.private, keyPair.public, "short".toCharArray())
        }
    }
}