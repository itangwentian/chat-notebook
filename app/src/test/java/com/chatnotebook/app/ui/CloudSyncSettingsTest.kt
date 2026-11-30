package com.chatnotebook.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.chatnotebook.app.data.sync.CloudAccountInfo
import com.chatnotebook.app.data.sync.CloudDeviceSummary
import com.chatnotebook.app.data.sync.CloudQuotas
import com.chatnotebook.app.data.sync.CloudSessionSummary
import com.chatnotebook.app.data.sync.CloudSyncPhase
import com.chatnotebook.app.data.sync.CloudSyncStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class CloudSyncSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private class Recorder {
        var accepted = false
        var created = false
        var imported: Pair<String, String>? = null
        var exported: String? = null
        var dismissed = false
        var loggedIn = false
        var loggedOut = false
        var forgotten = false
        var toggled = false
        var synced = false
        var refreshed = false
        var revoked: List<String>? = null
        var removed: String? = null
        var deleted = false
    }

    private fun show(state: CloudPanelState, recorder: Recorder) {
        compose.setContent {
            val current = remember { mutableStateOf(state) }
            MaterialTheme {
                CloudSyncSection(
                    state = current.value,
                    onAcceptNotice = {
                        recorder.accepted = true
                        current.value = current.value.copy(noticeAccepted = true)
                    },
                    onCreateIdentity = { recorder.created = true },
                    onImportIdentity = { text, password -> recorder.imported = text to password },
                    onExportRecovery = { recorder.exported = it },
                    onDismissRecovery = { recorder.dismissed = true },
                    onLogIn = { recorder.loggedIn = true },
                    onLogOut = { recorder.loggedOut = true },
                    onForgetIdentity = { recorder.forgotten = true },
                    onTogglePause = { recorder.toggled = true },
                    onSyncNow = { recorder.synced = true },
                    onRefreshAccount = { recorder.refreshed = true },
                    onRevokeSessions = { recorder.revoked = it },
                    onRemoveDevice = { recorder.removed = it },
                    onDeleteAccount = { recorder.deleted = true },
                )
            }
        }
    }

    @Test
    fun noticeMustBeAcceptedBeforeAnyIdentityWork() {
        val recorder = Recorder()
        show(CloudPanelState(noticeAccepted = false), recorder)

        compose.onNodeWithText("云端同步").assertIsDisplayed()
        compose.onNodeWithText("只同步文字，不上传图片与语音", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_create_identity").assertDoesNotExist()
        compose.onNodeWithTag("cloud_accept_notice").performClick()
        assertTrue(recorder.accepted)
        compose.onNodeWithTag("cloud_create_identity").assertIsDisplayed()
    }

    @Test
    fun noIdentityOffersCreateAndImport() {
        val recorder = Recorder()
        show(CloudPanelState(noticeAccepted = true, hasIdentity = false), recorder)

        compose.onNodeWithTag("cloud_import_identity").performClick()
        compose.onNodeWithText("导入会替换本机当前身份", substring = true).assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()

        compose.onNodeWithTag("cloud_create_identity").performClick()
        compose.onNodeWithText("私钥只保存在本机", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_create").performClick()
        assertTrue(recorder.created)
    }

    @Test
    fun exportRequiresLongMatchingPassword() {
        val recorder = Recorder()
        show(CloudPanelState(noticeAccepted = true, hasIdentity = true, loggedIn = false), recorder)

        compose.onNodeWithTag("cloud_export_recovery").performClick()
        compose.onNodeWithText("口令强度提示", substring = true).assertIsDisplayed()

        compose.onNodeWithTag("cloud_export_password").performTextReplacement("short")
        compose.onNodeWithText("口令至少 12 个字符", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_export").assertIsNotEnabled()

        compose.onNodeWithTag("cloud_export_password").performTextReplacement("correct-horse-battery")
        compose.onNodeWithTag("cloud_export_password_confirm").performTextReplacement("different-passphrase")
        compose.onNodeWithText("两次输入的口令不一致").assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_export").assertIsNotEnabled()

        compose.onNodeWithTag("cloud_export_password_confirm").performTextReplacement("correct-horse-battery")
        compose.onNodeWithTag("cloud_confirm_export").assertIsEnabled().performClick()
        assertEquals("correct-horse-battery", recorder.exported)
    }

    @Test
    fun loggedInShowsAccountUsageSessionsAndActions() {
        val recorder = Recorder()
        val account = CloudAccountInfo(
            accountId = "abcdef12…34567890",
            createdAt = 0,
            usageBytes = 1024,
            quotas = CloudQuotas(accountBytes = 1024L * 1024L, conversationBytes = 1024L * 512L, conversations = 20, manifestBytes = 65_536),
            activeSessions = 2,
        )
        val sessions = listOf(
            CloudSessionSummary("s1", "这台手机", "android", 0, 1_700_000_000_000, current = true),
            CloudSessionSummary("s2", "平板", "android", 0, 1_700_000_100_000),
        )
        show(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                loggedIn = true,
                accountId = "abcdef1234567890abcdef1234567890",
                status = CloudSyncStatus(phase = CloudSyncPhase.Idle, message = "已同步"),
                account = account,
                sessions = sessions,
            ),
            recorder,
        )

        compose.onNodeWithText("账户 abcdef12…34567890").assertIsDisplayed()
        compose.onNodeWithText("云端用量 1.0 KB / 1.0 MB").assertIsDisplayed()
        compose.onNodeWithText("这台手机（当前设备）").assertIsDisplayed()
        compose.onNodeWithText("平板").assertIsDisplayed()

        compose.onNodeWithTag("cloud_sync_now").performClick()
        compose.onNodeWithTag("cloud_pause").performClick()
        compose.onNodeWithTag("cloud_refresh").performClick()
        assertTrue(recorder.synced)
        assertTrue(recorder.toggled)
        assertTrue(recorder.refreshed)

        compose.onNodeWithText("退出该设备").performClick()
        compose.onNodeWithTag("cloud_confirm_revoke").performClick()
        assertEquals(listOf("s2"), recorder.revoked)

        compose.onNodeWithTag("cloud_logout").performClick()
        compose.onNodeWithText("本机笔记与云端身份保留", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_logout").performClick()
        assertTrue(recorder.loggedOut)

        compose.onNodeWithTag("cloud_delete_account").performClick()
        compose.onNodeWithText("此操作不可撤销", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_delete").performClick()
        assertTrue(recorder.deleted)
    }

    @Test
    fun duplicateLoginsOfSameDeviceCollapseIntoOneRow() {
        val recorder = Recorder()
        val account = CloudAccountInfo(
            accountId = "a",
            createdAt = 0,
            usageBytes = 0,
            quotas = CloudQuotas(accountBytes = 1024L, conversationBytes = 1024L, conversations = 20, manifestBytes = 65_536),
            activeSessions = 4,
        )
        val sessions = listOf(
            CloudSessionSummary("s1", "这台手机", "android", 0, 1_700_000_300_000, current = true),
            CloudSessionSummary("s2", "这台手机", "android", 0, 1_700_000_200_000),
            CloudSessionSummary("s3", "这台手机", "android", 0, 1_700_000_100_000),
            CloudSessionSummary("s4", "平板", "android", 0, 1_700_000_000_000),
        )
        show(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                loggedIn = true,
                accountId = "a",
                account = account,
                sessions = sessions,
            ),
            recorder,
        )

        compose.onNodeWithText("活跃设备 2 台").assertIsDisplayed()
        compose.onNodeWithText("这台手机（当前设备）").assertIsDisplayed()
        compose.onNodeWithText("平板").assertIsDisplayed()

        compose.onNodeWithText("清理旧登录").performClick()
        compose.onNodeWithText("保留当前登录", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_revoke").performClick()
        assertEquals(listOf("s2", "s3"), recorder.revoked)
    }

    @Test
    fun deviceRegistryShowsOnlineStateAndRemovesDevice() {
        val recorder = Recorder()
        val account = CloudAccountInfo(
            accountId = "a",
            createdAt = 0,
            usageBytes = 0,
            quotas = CloudQuotas(accountBytes = 1024L, conversationBytes = 1024L, conversations = 20, manifestBytes = 65_536),
            activeSessions = 2,
        )
        val devices = listOf(
            CloudDeviceSummary("d-current", "这台手机", "android", 0, 1_700_000_100_000, online = true, current = true),
            CloudDeviceSummary("d-tablet", "平板", "android", 0, 1_700_000_000_000, online = false),
        )
        show(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                loggedIn = true,
                accountId = "a",
                account = account,
                devices = devices,
            ),
            recorder,
        )

        compose.onNodeWithText("活跃设备 1 / 2 台").assertIsDisplayed()
        compose.onNodeWithText("这台手机（当前设备）").assertIsDisplayed()
        compose.onNodeWithText("在线 · 最近活跃", substring = true).assertIsDisplayed()
        compose.onNodeWithText("离线 · 最近活跃", substring = true).assertIsDisplayed()

        compose.onNodeWithText("移除设备").performClick()
        compose.onNodeWithTag("cloud_confirm_remove_device").performClick()
        assertEquals("d-tablet", recorder.removed)
    }

    @Test
    fun loggedOutStateCanLoginExportOrForgetIdentity() {
        val recorder = Recorder()
        show(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                loggedIn = false,
                accountId = "abcdef1234567890abcdef1234567890",
            ),
            recorder,
        )

        compose.onNodeWithText("账户 abcdef12…34567890").assertIsDisplayed()
        compose.onNodeWithTag("cloud_login").performClick()
        assertTrue(recorder.loggedIn)

        compose.onNodeWithTag("cloud_forget_identity").performClick()
        compose.onNodeWithText("将永久失去该云端账户的访问权", substring = true).assertIsDisplayed()
        compose.onNodeWithText("本机笔记与附件不受影响", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_forget").performClick()
        assertTrue(recorder.forgotten)
    }
}