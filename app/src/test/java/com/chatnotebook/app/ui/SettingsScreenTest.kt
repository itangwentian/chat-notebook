package com.chatnotebook.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.chatnotebook.app.data.sync.LanPeerView
import com.chatnotebook.app.data.sync.LanSyncStatus
import com.chatnotebook.app.update.AppUpdate
import com.chatnotebook.app.update.UpdateCheck
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class SettingsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    /** 更新面板会把兜底检查结果写回全局状态，用例之间必须隔离。 */
    @Before
    fun resetUpdateCheck() {
        UpdateCheck.reset()
    }

    @Test
    fun lanSyncSettingsShowStatusAndActions() {
        val sync = mutableStateOf(LanSyncStatus(identityReady = true, discoveryReady = true))
        var refreshed = false
        compose.setContent {
            MaterialTheme {
                SettingsScreen(syncContent = {
                    LanSyncSection(
                        sync.value,
                        onRefresh = { refreshed = true },
                        onPause = { sync.value = sync.value.copy(paused = it) },
                    )
                })
            }
        }
        compose.onNodeWithText("局域网同步").assertIsDisplayed()

        compose.runOnIdle {
            sync.value = sync.value.copy(
                peers = listOf(LanPeerView("1".repeat(64), "另一台设备")),
                lastSuccessAt = 123456789,
                message = "目录写入失败",
            )
        }
        compose.onNodeWithText("已连接 1 台设备").assertIsDisplayed()
        compose.onNodeWithText("立即同步").performClick()
        assertTrue(refreshed)
        compose.onNodeWithText("暂停同步").performScrollTo().performClick()
        compose.onNodeWithText("同步已暂停").assertIsDisplayed()
        compose.onNodeWithText("继续同步").performScrollTo().performClick()

        compose.runOnIdle {
            sync.value = sync.value.copy(lastSuccessAt = null, message = "记录目录已切换")
        }
        compose.onNodeWithTag("lan_status").assertTextContains("记录目录已切换")
    }

    @Test
    fun lanSyncSettingsAskForCloudIdentity() {
        compose.setContent {
            MaterialTheme {
                SettingsScreen(syncContent = {
                    LanSyncSection(
                        LanSyncStatus(),
                        onRefresh = {},
                        onPause = {},
                    )
                })
            }
        }

        compose.onNodeWithText("需先创建或导入云端身份").assertIsDisplayed()
    }

    @Test
    fun storageSectionOffersDirectoryChange() {
        var pickedDirectory = false
        compose.setContent {
            MaterialTheme {
                SettingsScreen(storageContent = {
                    StorageSection { pickedDirectory = true }
                })
            }
        }

        compose.onNodeWithText("记录目录").assertIsDisplayed()
        compose.onNodeWithText("更换记录目录").performScrollTo().performClick()
        assertTrue(pickedDirectory)
    }

    @Test
    fun lockScreenSectionTogglesAndSitsAboveAbout() {
        val enabled = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                SettingsScreen(lockScreenContent = {
                    LockScreenSection(enabled.value) { enabled.value = it }
                })
            }
        }

        compose.onNodeWithText("锁屏提醒").assertIsDisplayed()
        compose.onNodeWithText("在锁屏上展示今天与未来 3 小时内的提醒。").assertIsDisplayed()
        compose.onNodeWithTag("lockscreen_switch").performClick()
        compose.runOnIdle { assertTrue(!enabled.value) }

        val lockTop = compose.onNodeWithTag("lockscreen_section").getUnclippedBoundsInRoot().top
        val aboutTop = compose.onNodeWithTag("about_section").getUnclippedBoundsInRoot().top
        assertTrue("锁屏提醒应位于关于分区之前", lockTop < aboutTop)
    }

    @Test
    fun settingsNoLongerExposeServiceConfiguration() {
        compose.setContent {
            MaterialTheme { SettingsScreen() }
        }

        compose.onNodeWithText("服务设置").assertDoesNotExist()
        compose.onNodeWithText("凭据").assertDoesNotExist()
        compose.onNodeWithText("新增服务").assertDoesNotExist()
        compose.onNodeWithTag("about_section").assertExists()
    }

    @Test
    fun updateEntryStaysHiddenWithoutReachableNewerRelease() {
        compose.setContent {
            MaterialTheme { SettingsScreen(updateContent = { UpdatePanel(checker = { null }) }) }
        }

        compose.onNodeWithTag("update_section").assertDoesNotExist()
        compose.onNodeWithText("点击更新").assertDoesNotExist()
    }

    @Test
    fun updateEntryShowsLatestVersionWhenAvailable() {
        compose.setContent {
            MaterialTheme {
                SettingsScreen(
                    cloudContent = {
                        Text("云端同步", modifier = Modifier.testTag("cloud_probe"))
                    },
                    updateContent = {
                        UpdatePanel(checker = { AppUpdate("1.1.6", "https://example.com/app.apk", 1024) })
                    },
                )
            }
        }

        compose.onNodeWithText("发现新版本 1.1.6").assertIsDisplayed()
        compose.onNodeWithTag("update_install").assertIsDisplayed()
        compose.onNodeWithText("点击更新").assertIsDisplayed()
        // 有可更新版本时，更新内容需置顶展示在其它设置内容之前。
        val updateTop = compose.onNodeWithTag("update_section").getUnclippedBoundsInRoot().top
        val cloudTop = compose.onNodeWithTag("cloud_probe").getUnclippedBoundsInRoot().top
        assertTrue("更新内容应位于设置页最上方", updateTop < cloudTop)
    }
}