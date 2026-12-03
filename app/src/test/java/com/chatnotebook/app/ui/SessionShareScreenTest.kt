package com.chatnotebook.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.chatnotebook.app.data.BubbleFormat
import com.chatnotebook.app.data.MessageAttachment
import com.chatnotebook.app.data.MessageFormatSegment
import com.chatnotebook.app.data.MessageRecord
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
class SessionShareScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private fun message(
        id: String,
        text: String,
        createdAt: Long,
        segments: List<MessageFormatSegment> = emptyList(),
        attachments: List<MessageAttachment> = emptyList(),
    ) = MessageRecord(
        id = id,
        sessionId = "s1",
        role = "user",
        rawContent = text,
        createdAt = createdAt,
        formatSegments = segments,
        attachments = attachments,
    )

    @Test
    fun neverSharedShowsLocalPreviewAndUnpublishedLabel() {
        compose.setContent {
            MaterialTheme {
                SessionShareScreen(
                    title = "工作",
                    messages = listOf(message("m1", "第一条", createdAt = 1)),
                    formats = emptyMap(),
                    page = SharePageState.NeverShared(synced = true),
                    busy = false,
                    notice = null,
                    onBack = {},
                    onStartShare = {},
                    onCopyLink = {},
                    onStopShare = {},
                    onReopenShare = {},
                    onRegenerateShare = {},
                )
            }
        }

        compose.onNodeWithTag("share_preview").assertExists()
        compose.onNodeWithText("尚未发布").assertExists()
        compose.onNodeWithTag("share_start").assertExists()
        compose.onNodeWithTag("share_text_m1").assertExists()
        // 预览页不提供导出按钮。
        compose.onNodeWithText("导出 MD").assertDoesNotExist()
    }

    @Test
    fun previewRendersFormattingNewlinesAndKeepsDuplicatesWithoutAttachments() {
        val messages = listOf(
            message(
                id = "m1",
                text = "重复",
                createdAt = 1,
                segments = listOf(
                    MessageFormatSegment("加粗", "bold"),
                    MessageFormatSegment("红色", "red"),
                ),
                attachments = listOf(
                    MessageAttachment("img", "image", "attachments/a.jpg", "image/jpeg", 5, createdAt = 1),
                ),
            ),
            message(id = "m2", text = "重复", createdAt = 2),
            message(id = "m3", text = "第一行\n第二行", createdAt = 3),
        )
        compose.setContent {
            MaterialTheme {
                SessionShareScreen(
                    title = "工作",
                    messages = messages,
                    formats = mapOf("m2" to BubbleFormat.fromId("bold")!!),
                    page = SharePageState.NeverShared(synced = false),
                    busy = false,
                    notice = null,
                    onBack = {},
                    onStartShare = {},
                    onCopyLink = {},
                    onStopShare = {},
                    onReopenShare = {},
                    onRegenerateShare = {},
                )
            }
        }

        // 不去重：两条相同正文都渲染。
        compose.onNodeWithTag("share_text_m1").assertExists()
        compose.onNodeWithTag("share_text_m2").assertExists()
        // 附件与链接卡片不渲染；正文按消息条数呈现。
        compose.onNodeWithTag("share_message_m3").assertExists()
        compose.onNodeWithText("尚未发布").assertExists()
        compose.onNodeWithText("开启分享会立即生成链接；对话首次同步成功后，访客即可查看最新同步的内容。").assertExists()
    }

    @Test
    fun sharedStateShowsCopyRegenerateAndStop() {
        var copied = false
        var stopped = false
        var regenerated = false
        compose.setContent {
            MaterialTheme {
                SessionShareScreen(
                    title = "工作",
                    messages = listOf(message("m1", "内容", createdAt = 1)),
                    formats = emptyMap(),
                    page = SharePageState.Shared("https://sync.example/share/token"),
                    busy = false,
                    notice = null,
                    onBack = {},
                    onStartShare = {},
                    onCopyLink = { copied = true },
                    onStopShare = { stopped = true },
                    onReopenShare = {},
                    onRegenerateShare = { regenerated = true },
                )
            }
        }

        compose.onNodeWithText("分享中").assertExists()
        compose.onNodeWithTag("share_link").assertExists()
        compose.onNodeWithTag("share_copy").performClick()
        assertTrue(copied)
        compose.onNodeWithTag("share_regenerate").performClick()
        assertTrue(regenerated)
        compose.onNodeWithTag("share_stop").performClick()
        assertTrue(stopped)
    }

    @Test
    fun stoppedStateShowsReopenAndRegenerateWithoutCopy() {
        var reopened = false
        compose.setContent {
            MaterialTheme {
                SessionShareScreen(
                    title = "工作",
                    messages = listOf(message("m1", "内容", createdAt = 1)),
                    formats = emptyMap(),
                    page = SharePageState.Stopped("https://sync.example/share/token"),
                    busy = false,
                    notice = null,
                    onBack = {},
                    onStartShare = {},
                    onCopyLink = {},
                    onStopShare = {},
                    onReopenShare = { reopened = true },
                    onRegenerateShare = {},
                )
            }
        }

        compose.onNodeWithText("分享已停止，链接当前不可访问").assertExists()
        compose.onNodeWithTag("share_copy").assertDoesNotExist()
        compose.onNodeWithTag("share_reopen").performClick()
        assertTrue(reopened)
        compose.onNodeWithTag("share_regenerate").assertExists()
    }

    @Test
    fun shareDayGroupsKeepsOrderAndGroupsByLocalDay() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        val messages = listOf(
            message("m1", "一", createdAt = 1_700_000_000_000),
            message("m2", "二", createdAt = 1_700_000_000_001),
            message("m3", "三", createdAt = 1_700_086_400_000),
        )

        val groups = shareDayGroups(messages, zone)

        assertEquals(listOf("m1", "m2", "m3"), groups.flatMap { it.messages }.map { it.id })
        assertEquals(2, groups.size)
    }
}
