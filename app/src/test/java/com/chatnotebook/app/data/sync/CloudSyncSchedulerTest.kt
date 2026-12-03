package com.chatnotebook.app.data.sync

import java.io.IOException
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncSchedulerTest {
    @Test fun authFailuresRequireUserAction() {
        assertTrue(cloudFailure(SyncAuthException()).fatal)
        assertTrue(cloudFailure(CloudApiException(401, "token_invalid", "令牌无效")).fatal)
        assertTrue(cloudFailure(CloudApiException(403, "account_disabled", "账户已停用")).fatal)
    }

    @Test fun incompatibleDataRequiresAppUpgrade() {
        val protocol = cloudFailure(SyncRemoteException(426, "protocol_mismatch", "版本不一致"))
        assertTrue(protocol.fatal)
        assertTrue(protocol.upgradeRequired)
        assertEquals(SYNC_UPGRADE_REQUIRED_MESSAGE, protocol.message)

        // 旧服务端缺少字段导致反序列化失败，同样视为格式不兼容。
        assertTrue(cloudFailure(SerializationException("缺少字段")).upgradeRequired)
        assertTrue(cloudFailure(SyncRemoteException(400, "invalid_payload", "字段不正确")).upgradeRequired)

        // 普通业务参数错误仍按可重试失败处理。
        assertFalse(cloudFailure(CloudApiException(400, "invalid_payload", "参数错误")).upgradeRequired)
    }

    @Test fun transientFailuresKeepRetryingWithReason() {
        val rateLimited = cloudFailure(SyncRateLimitException(7_000))
        assertFalse(rateLimited.fatal)
        assertTrue(rateLimited.message.contains("7 秒"))

        assertFalse(cloudFailure(IOException("offline")).fatal)
        assertEquals("网络不可用，等待恢复后重试", cloudFailure(IOException("offline")).message)
        assertFalse(cloudFailure(SyncConflictException(null)).fatal)
        assertFalse(cloudFailure(CloudApiException(503, "unavailable", "维护中")).fatal)
    }

    @Test fun backoffGrowsAndCapsAtFifteenMinutes() {
        assertEquals(30_000L, cloudBackoffMillis(1))
        assertEquals(60_000L, cloudBackoffMillis(2))
        assertEquals(120_000L, cloudBackoffMillis(3))
        assertEquals(900_000L, cloudBackoffMillis(10))
        assertTrue(cloudBackoffMillis(6) <= 900_000L)
    }
}