package com.chatnotebook.app.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LanIdentityTest {
    @Test fun certificateFingerprintEqualsAccountId() {
        val pair = CloudCrypto.generateKeyPair()
        val accountId = CloudCrypto.accountId(pair.public)

        assertEquals(accountId, LanIdentity.fromCloud(pair, accountId).fingerprint)
    }

    @Test fun sameCloudIdentityYieldsSameFingerprint() {
        val pair = CloudCrypto.generateKeyPair()
        val accountId = CloudCrypto.accountId(pair.public)

        assertEquals(
            LanIdentity.fromCloud(pair, accountId).fingerprint,
            LanIdentity.fromCloud(pair, accountId).fingerprint,
        )
    }

    @Test fun differentCloudIdentitiesYieldDifferentFingerprints() {
        val firstPair = CloudCrypto.generateKeyPair()
        val secondPair = CloudCrypto.generateKeyPair()

        assertNotEquals(
            LanIdentity.fromCloud(firstPair, CloudCrypto.accountId(firstPair.public)).fingerprint,
            LanIdentity.fromCloud(secondPair, CloudCrypto.accountId(secondPair.public)).fingerprint,
        )
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsCertificateThatDoesNotMatchAccount() {
        val pair = CloudCrypto.generateKeyPair()
        val otherAccount = CloudCrypto.accountId(CloudCrypto.generateKeyPair().public)

        LanIdentity.fromCloud(pair, otherAccount)
    }
}