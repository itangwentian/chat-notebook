package com.chatnotebook.app.ui

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.chatnotebook.app.data.AndroidAppStrings
import com.chatnotebook.app.data.sync.Bip39
import com.chatnotebook.app.data.sync.CloudAccountInfo
import com.chatnotebook.app.data.sync.CloudDeviceSummary
import com.chatnotebook.app.data.sync.CloudQuotas
import com.chatnotebook.app.data.sync.CloudSessionSummary
import com.chatnotebook.app.data.sync.CloudSyncPhase
import com.chatnotebook.app.data.sync.CloudSyncStatus
import com.chatnotebook.app.security.DeviceAuthGate
import com.chatnotebook.app.security.DeviceAuthResult
import com.chatnotebook.app.security.requestMnemonic
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class CloudSyncSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private val bip39 = Bip39.from(RuntimeEnvironment.getApplication())

    private class Recorder {
        var accepted = false
        var created = false
        var imported: String? = null
        var viewedMnemonic = false
        var dismissedMnemonic = false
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
                    onImportIdentity = { recorder.imported = it },
                    inspectMnemonic = bip39::validate,
                    onViewMnemonic = { recorder.viewedMnemonic = true },
                    onDismissMnemonic = { recorder.dismissedMnemonic = true },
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

    private class FakeGate(private val result: DeviceAuthResult) : DeviceAuthGate {
        var calls = 0

        override suspend fun authenticate(activity: Activity?): DeviceAuthResult {
            calls += 1
            return result
        }
    }

    private fun showGated(
        state: CloudPanelState,
        gate: DeviceAuthGate,
        load: () -> List<String>?,
        recorder: Recorder,
    ) {
        compose.setContent {
            val current = remember { mutableStateOf(state) }
            val scope = rememberCoroutineScope()
            MaterialTheme {
                CloudSyncSection(
                    state = current.value,
                    onAcceptNotice = { current.value = current.value.copy(noticeAccepted = true) },
                    onCreateIdentity = {},
                    onImportIdentity = {},
                    inspectMnemonic = bip39::validate,
                    onViewMnemonic = {
                        scope.launch {
                            val access = requestMnemonic(
                                gate,
                                null,
                                current.value.hasMnemonic,
                                AndroidAppStrings(RuntimeEnvironment.getApplication()),
                                load,
                            )
                            access.message?.let { current.value = current.value.copy(message = it) }
                            access.words?.let { current.value = current.value.copy(mnemonic = it) }
                        }
                    },
                    onDismissMnemonic = {
                        recorder.dismissedMnemonic = true
                        current.value = current.value.copy(mnemonic = null)
                    },
                    onLogIn = {},
                    onLogOut = {},
                    onForgetIdentity = {},
                    onTogglePause = {},
                    onSyncNow = {},
                    onRefreshAccount = {},
                    onRevokeSessions = {},
                    onRemoveDevice = {},
                    onDeleteAccount = {},
                )
            }
        }
    }

    @Test
    fun mnemonicIsNotRevealedWhenSystemAuthenticationIsCancelled() {
        val recorder = Recorder()
        val gate = FakeGate(DeviceAuthResult.Cancelled)
        var loads = 0
        showGated(
            CloudPanelState(noticeAccepted = true, hasIdentity = true, hasMnemonic = true, accountId = "a"),
            gate,
            { loads += 1; List(12) { "word${it + 1}" } },
            recorder,
        )

        compose.onNodeWithTag("cloud_view_mnemonic").performClick()
        compose.waitForIdle()

        assertEquals(1, gate.calls)
        assertEquals(0, loads)
        compose.onNodeWithTag("mnemonic_word_1").assertDoesNotExist()
    }

    @Test
    fun mnemonicIsRevealedAfterAuthenticationAndDismissalClearsIt() {
        val recorder = Recorder()
        val gate = FakeGate(DeviceAuthResult.Success)
        var loads = 0
        val words = List(12) { "word${it + 1}" }
        showGated(
            CloudPanelState(noticeAccepted = true, hasIdentity = true, hasMnemonic = true, accountId = "a"),
            gate,
            { loads += 1; words },
            recorder,
        )

        compose.onNodeWithTag("cloud_view_mnemonic").performClick()
        compose.waitForIdle()
        assertEquals(1, loads)
        compose.onNodeWithTag("mnemonic_word_1").assertTextContains("1. word1")

        compose.onNodeWithTag("mnemonic_confirmed").performClick()
        compose.onNodeWithTag("mnemonic_done").performClick()
        compose.onNodeWithTag("mnemonic_word_1").assertDoesNotExist()

        compose.onNodeWithTag("cloud_view_mnemonic").performClick()
        compose.waitForIdle()
        assertEquals(2, gate.calls)
    }

    @Test
    fun unavailableSystemAuthenticationShowsActionableMessage() {
        val recorder = Recorder()
        val gate = FakeGate(DeviceAuthResult.Unavailable("请先在系统设置中设置锁屏密码、图案或指纹"))
        var loads = 0
        showGated(
            CloudPanelState(noticeAccepted = true, hasIdentity = true, hasMnemonic = true, accountId = "a"),
            gate,
            { loads += 1; List(12) { "word${it + 1}" } },
            recorder,
        )

        compose.onNodeWithTag("cloud_view_mnemonic").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("cloud_message")
            .assertTextContains("请先在系统设置中设置锁屏密码、图案或指纹", substring = true)
        compose.onNodeWithTag("mnemonic_word_1").assertDoesNotExist()
        assertEquals(0, loads)
    }

    @Test
    fun legacyIdentityDoesNotAskForSystemAuthentication() {
        val recorder = Recorder()
        val gate = FakeGate(DeviceAuthResult.Success)
        var loads = 0
        showGated(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                hasMnemonic = false,
                accountId = "a",
            ),
            gate,
            { loads += 1; List(12) { "word${it + 1}" } },
            recorder,
        )

        compose.onNodeWithTag("cloud_view_mnemonic").assertIsNotEnabled()

        assertEquals(0, gate.calls)
        assertEquals(0, loads)
        compose.onNodeWithTag("mnemonic_word_1").assertDoesNotExist()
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
        compose.onNodeWithText("12 个英文助记词", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_create").performClick()
        assertTrue(recorder.created)
    }

    @Test
    fun importValidatesMnemonicBeforeEnabling() {
        val recorder = Recorder()
        show(CloudPanelState(noticeAccepted = true, hasIdentity = false), recorder)

        compose.onNodeWithTag("cloud_import_identity").performClick()
        compose.onNodeWithTag("cloud_mnemonic_text").performTextReplacement("abandon abandon")
        compose.onNodeWithText("已识别 2/12 个单词").assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_import").assertIsNotEnabled()

        compose.onNodeWithTag("cloud_mnemonic_text")
            .performTextReplacement("abandon ".repeat(12).trim())
        compose.onNodeWithText("助记词校验位不正确", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_import").assertIsNotEnabled()

        val valid = "abandon ".repeat(11) + "about"
        compose.onNodeWithTag("cloud_mnemonic_text").performTextReplacement(valid)
        compose.onNodeWithTag("cloud_confirm_import").assertIsEnabled().performClick()
        assertEquals(valid, recorder.imported)
    }

    @Test
    fun mnemonicDialogRequiresConfirmationAndShowsOrder() {
        val recorder = Recorder()
        val words = List(12) { "word${it + 1}" }
        show(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                hasMnemonic = true,
                mnemonic = words,
            ),
            recorder,
        )

        compose.onNodeWithText("抄写助记词").assertIsDisplayed()
        compose.onNodeWithTag("mnemonic_word_1").assertTextContains("1. word1")
        compose.onNodeWithTag("mnemonic_word_12").assertTextContains("12. word12")
        compose.onNodeWithTag("mnemonic_done").assertIsNotEnabled()

        compose.onNodeWithTag("mnemonic_confirmed").performClick()
        compose.onNodeWithTag("mnemonic_done").assertIsEnabled().performClick()
        assertTrue(recorder.dismissedMnemonic)
    }

    @Test
    fun legacyIdentityExplainsMnemonicIsUnavailable() {
        val recorder = Recorder()
        show(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                hasMnemonic = false,
                loggedIn = false,
                accountId = "abcdef1234567890abcdef1234567890",
            ),
            recorder,
        )

        compose.onNodeWithText("当前身份创建于助记词功能之前", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_view_mnemonic").assertIsNotEnabled()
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
            CloudSessionSummary(
                id = "s1",
                deviceName = "这台手机",
                platform = "android",
                createdAt = 0,
                lastActiveAt = 1_700_000_000_000,
                current = true,
            ),
            CloudSessionSummary(
                id = "s2",
                deviceName = "平板",
                platform = "android",
                createdAt = 0,
                lastActiveAt = 1_700_000_100_000,
            ),
        )
        show(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                hasMnemonic = true,
                loggedIn = true,
                accountId = "abcdef1234567890abcdef1234567890",
                status = CloudSyncStatus(phase = CloudSyncPhase.Idle, message = "已同步"),
                account = account,
                sessions = sessions,
            ),
            recorder,
        )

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
            CloudSessionSummary(
                id = "s1",
                deviceName = "这台手机",
                platform = "android",
                createdAt = 0,
                lastActiveAt = 1_700_000_300_000,
                current = true,
            ),
            CloudSessionSummary(
                id = "s2",
                deviceName = "这台手机",
                platform = "android",
                createdAt = 0,
                lastActiveAt = 1_700_000_200_000,
            ),
            CloudSessionSummary(
                id = "s3",
                deviceName = "这台手机",
                platform = "android",
                createdAt = 0,
                lastActiveAt = 1_700_000_100_000,
            ),
            CloudSessionSummary(
                id = "s4",
                deviceName = "平板",
                platform = "android",
                createdAt = 0,
                lastActiveAt = 1_700_000_000_000,
            ),
        )
        show(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                hasMnemonic = true,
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
                hasMnemonic = true,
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
    fun loggedOutStateCanLoginViewMnemonicOrForgetIdentity() {
        val recorder = Recorder()
        show(
            CloudPanelState(
                noticeAccepted = true,
                hasIdentity = true,
                hasMnemonic = true,
                loggedIn = false,
                accountId = "abcdef1234567890abcdef1234567890",
            ),
            recorder,
        )

        compose.onNodeWithTag("cloud_login").performClick()
        assertTrue(recorder.loggedIn)

        compose.onNodeWithTag("cloud_view_mnemonic").performClick()
        assertTrue(recorder.viewedMnemonic)

        compose.onNodeWithTag("cloud_forget_identity").performClick()
        compose.onNodeWithText("将永久失去该云端账户的访问权", substring = true).assertIsDisplayed()
        compose.onNodeWithText("本机笔记与附件不受影响", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("cloud_confirm_forget").performClick()
        assertTrue(recorder.forgotten)
    }
}
