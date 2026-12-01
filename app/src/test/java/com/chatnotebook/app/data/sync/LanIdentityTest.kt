package com.chatnotebook.app.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LanIdentityTest {
    private fun randomKeyPair() = CloudCrypto.keyPairFromEntropy(CloudCrypto.randomEntropy())

    @Test fun certificateFingerprintEqualsAccountId() {
        val pair = randomKeyPair()
        val accountId = CloudCrypto.accountId(pair.public)

        assertEquals(accountId, LanIdentity.fromCloud(pair, accountId).fingerprint)
    }

    @Test fun sameCloudIdentityYieldsSameFingerprint() {
        val pair = randomKeyPair()
        val accountId = CloudCrypto.accountId(pair.public)

        assertEquals(
            LanIdentity.fromCloud(pair, accountId).fingerprint,
            LanIdentity.fromCloud(pair, accountId).fingerprint,
        )
    }

    @Test fun differentCloudIdentitiesYieldDifferentFingerprints() {
        val firstPair = randomKeyPair()
        val secondPair = randomKeyPair()

        assertNotEquals(
            LanIdentity.fromCloud(firstPair, CloudCrypto.accountId(firstPair.public)).fingerprint,
            LanIdentity.fromCloud(secondPair, CloudCrypto.accountId(secondPair.public)).fingerprint,
        )
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsCertificateThatDoesNotMatchAccount() {
        val pair = randomKeyPair()
        val otherAccount = CloudCrypto.accountId(randomKeyPair().public)

        LanIdentity.fromCloud(pair, otherAccount)
    }
}