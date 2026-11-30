package com.chatnotebook.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.chatnotebook.app.data.sync.LanPeerView
import com.chatnotebook.app.data.sync.LanSyncStatus
import com.chatnotebook.app.update.AppUpdate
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
class SettingsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun lanSyncSettingsShowPeersStatusAndLastSuccess() {
        val sync = mutableStateOf(LanSyncStatus(identityReady = true, discoveryReady = true))
        var refreshed = false
        var pickedDirectory = false
        compose.setContent {
            MaterialTheme {
                SettingsScreen(syncContent = {
                    LanSyncSection(
                        sync.value,
                        onRefresh = { refreshed = true },
                        onPause = { sync.value = sync.value.copy(paused = it) },
                        onPickDirectory = { pickedDirectory = true },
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
        compose.onNodeWithText("自己的设备 · 另一台设备").assertIsDisplayed()
        compose.onNodeWithText("立即同步").performClick()
        assertTrue(refreshed)
        compose.onNodeWithText("更换记录目录").performScrollTo().performClick()
        assertTrue(pickedDirectory)
        compose.onNodeWithTag("lan_status").assertExists()
        compose.onNodeWithTag("lan_last_success").assertExists()
        compose.onNodeWithText("暂停同步").performScrollTo().performClick()
        compose.onNodeWithText("继续同步").performScrollTo().performClick()

        compose.runOnIdle {
            sync.value = sync.value.copy(lastSuccessAt = null, message = "记录目录已切换")
        }
        compose.onNodeWithText("自己的设备 · 另一台设备").assertExists()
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
                        onPickDirectory = {},
                    )
                })
            }
        }

        compose.onNodeWithText("需先创建或导入云端身份").assertIsDisplayed()
    }

    @Test
    fun duplicatePeerNamesGetDeviceIdSuffix() {
        val first = LanPeerView("1".repeat(64), "Pixel 6")
        val second = LanPeerView("2".repeat(64), "Pixel 6")
        val peers = listOf(first, second)

        assertEquals("Pixel 6 · 1111", first.displayName(peers))
        assertEquals("Pixel 6 · 2222", second.displayName(peers))
        assertEquals("Pixel 6", LanPeerView("3".repeat(64), "Pixel 6").displayName(listOf(first)))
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
                    updateContent = {
                        UpdatePanel(checker = { AppUpdate("1.1.6", "https://example.com/app.apk", 1024) })
                    },
                )
            }
        }

        compose.onNodeWithText("发现新版本 1.1.6").assertIsDisplayed()
        compose.onNodeWithTag("update_install").assertIsDisplayed()
        compose.onNodeWithText("点击更新").assertIsDisplayed()
    }
}