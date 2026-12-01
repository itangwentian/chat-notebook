package com.chatnotebook.app.data.sync

import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudCryptoTest {
    private val keyPair = CloudCrypto.keyPairFromEntropy(ByteArray(16) { 1.toByte() })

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

    @Test fun sameEntropyAlwaysDerivesSameIdentity() {
        val entropy = ByteArray(16) { (it * 7).toByte() }
        val first = CloudCrypto.keyPairFromEntropy(entropy)
        val second = CloudCrypto.keyPairFromEntropy(entropy)

        assertEquals(CloudCrypto.publicKeyEncoded(first.public), CloudCrypto.publicKeyEncoded(second.public))
        assertEquals(CloudCrypto.privateKeyEncoded(first.private), CloudCrypto.privateKeyEncoded(second.private))
        assertEquals(CloudCrypto.accountId(first.public), CloudCrypto.accountId(second.public))
    }

    @Test fun derivedPublicKeyMatchesJcaScalarMultiplication() {
        repeat(6) { round ->
            val entropy = CloudCrypto.randomEntropy()
            val pair = CloudCrypto.keyPairFromEntropy(entropy)
            val scalar = (pair.private as ECPrivateKey).s
            val point = (pair.public as ECPublicKey).w
            assertEquals("round $round", point, Secp256r1.publicPoint(scalar))
        }
    }

    @Test fun rejectsInvalidEntropy() {
        assertThrows(IllegalArgumentException::class.java) {
            CloudCrypto.keyPairFromEntropy(ByteArray(15) { 1 })
        }
        assertThrows(IllegalArgumentException::class.java) {
            CloudCrypto.keyPairFromEntropy(ByteArray(16))
        }
    }
}
