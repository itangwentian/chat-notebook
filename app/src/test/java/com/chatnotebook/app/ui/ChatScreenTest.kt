package com.chatnotebook.app.ui

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextRange
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import com.chatnotebook.app.data.EditRecord
import com.chatnotebook.app.data.LinkCardRecord
import com.chatnotebook.app.data.MessageAttachment
import com.chatnotebook.app.data.MessageRecord
import com.chatnotebook.app.data.QuoteRecord
import com.chatnotebook.app.data.ReminderPreview
import com.chatnotebook.app.data.ReminderRecord
import com.chatnotebook.app.data.SessionDocumentRecord
import com.chatnotebook.app.data.SessionRecord
import com.chatnotebook.app.reminder.LocalReminderSuggestion
import com.chatnotebook.app.share.SharedContent
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class ChatScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val state = ChatUiState(
        directoryReady = true,
        sessions = listOf(SessionRecord("s1", "工作", 1, 1)),
        activeSessionId = "s1",
        activeTitle = "工作",
        messages = listOf(
            MessageRecord("m1", "s1", "user", "今天要买牛奶", createdAt = 1_700_000_000_000),
        ),
    )

    @Test
    fun chatStartsWithoutKeyboardFocusAndEnablesAttachmentEntries() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("chat_input").assertIsNotFocused()
        compose.onNodeWithTag("voice_button").assertIsEnabled()
        compose.onNodeWithTag("image_button").assertIsEnabled()
        compose.onNodeWithTag("send_button").assertDoesNotExist()
        compose.onNodeWithTag("composer").assertIsDisplayed()
    }

    @Test
    fun openingChatLandsAtBottomImmediatelyForTallLastBubble() {
        val longText = (1..120).joinToString("\n") { "第 $it 行" }
        val tall = state.copy(
            messages = listOf(
                MessageRecord("m1", "s1", "user", "今天要买牛奶", createdAt = 1_700_000_000_000),
                MessageRecord("m2", "s1", "assistant", longText, createdAt = 1_700_000_100_000),
            ),
        )
        // 手动推进时钟：若打开时依赖逐段滚动动画，少量帧内不可能已经贴底。
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme { ChatScreen(tall, ChatActions()) }
        }
        compose.mainClock.advanceTimeBy(64)

        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val bubble = compose.onNodeWithTag("message_m2").getUnclippedBoundsInRoot()
        assertTrue("超高气泡应直接贴底，顶部已移出视口", bubble.top < root.top)
        assertTrue("超高气泡底部应完整显示在视口内", bubble.bottom < root.bottom)
    }

    @Test
    fun composerWarnsWhenActiveSessionIsShared() {
        compose.setContent {
            MaterialTheme { ChatScreen(state.copy(sharedSessionIds = setOf("s1")), ChatActions()) }
        }

        compose.onNodeWithText("当前对话内容共享中，注意保护个人隐私！").assertIsDisplayed()
        compose.onNodeWithText("记录此刻的想法…").assertDoesNotExist()
    }

    @Test
    fun composerKeepsDefaultHintWhenActiveSessionIsNotShared() {
        compose.setContent {
            MaterialTheme { ChatScreen(state.copy(sharedSessionIds = setOf("s2")), ChatActions()) }
        }

        compose.onNodeWithText("记录此刻的想法…").assertIsDisplayed()
    }

    @Test
    fun renamingFocusesTitleAsSoonAsDialogOpens() {
        val renaming = mutableStateOf<SessionRecord?>(null)
        compose.setContent {
            MaterialTheme { ChatScreen(state.copy(renaming = renaming.value), ChatActions()) }
        }

        compose.runOnIdle { renaming.value = state.sessions.single() }

        compose.onNodeWithTag("rename_input").assertIsFocused()
    }

    @Test
    fun typingReplacesVoicePlaceholderWithSendButton() {
        val input = mutableStateOf("")
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(input = input.value),
                    ChatActions(onInputChange = { input.value = it }),
                )
            }
        }

        compose.onNodeWithTag("chat_input").performTextInput("记录一件事")
        compose.onNodeWithTag("voice_button").assertDoesNotExist()
        compose.onNodeWithTag("send_button").assertIsDisplayed()
        compose.onNodeWithTag("image_button").assertIsEnabled()
    }

    @Test
    fun quotedBubbleOpensFullContentAndJumpsToOriginal() {
        var jumped: String? = null
        val quoting = state.copy(
            messages = listOf(
                MessageRecord("m1", "s1", "user", "今天要买牛奶", createdAt = 1_700_000_000_000),
                MessageRecord("m2", "s1", "user", "记得带购物袋", createdAt = 1_700_000_100_000),
            ),
            quotes = mapOf("m2" to QuoteRecord("m2", "m1", "今天要买牛奶")),
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(quoting, ChatActions(onGoToQuotedMessage = { jumped = it }))
            }
        }

        compose.onNodeWithTag("quote_m2").performClick()
        compose.onNodeWithTag("quote_full_m2").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.onNodeWithTag("quote_full_m2").assertDoesNotExist()

        compose.onNodeWithTag("quote_m2").performTouchInput { longClick() }
        compose.onNodeWithTag("quote_go_original").performClick()

        assertEquals("m1", jumped)
    }

    @Test
    fun draftAttachmentsRenderAndCanBeRemoved() {
        val image = MessageAttachment("img1", "image", "attachments/img1.jpg", "image/jpeg", 3, 0, 1)
        val audio = MessageAttachment("aud1", "audio", "attachments/aud1.m4a", "audio/mp4", 3, 5_000, 1)
        var removed: MessageAttachment? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(draftAttachments = listOf(image, audio)),
                    ChatActions(onRemoveDraftAttachment = { removed = it }),
                )
            }
        }

        compose.onNodeWithTag("draft_attachments").assertIsDisplayed()
        compose.onNodeWithTag("draft_attachment_img1").assertIsDisplayed()
        compose.onNodeWithTag("draft_attachment_aud1").assertIsDisplayed()
        compose.onNodeWithTag("voice_attach_button").assertIsDisplayed()
        compose.onNodeWithTag("send_button").assertIsEnabled()

        compose.onNodeWithTag("remove_draft_aud1").performClick()
        assertEquals(audio, removed)
    }

    @Test
    fun copyingMessageWithAttachmentsOnlyCopiesText() {
        val image = MessageAttachment("img1", "image", "attachments/img1.jpg", "image/jpeg", 3, 0, 1)
        val withImage = state.messages.single().copy(attachments = listOf(image))
        compose.setContent {
            MaterialTheme {
                ChatScreen(state.copy(messages = listOf(withImage)), ChatActions())
            }
        }

        compose.onNodeWithText("今天要买牛奶").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_copy").performClick()

        val clipboard = RuntimeEnvironment.getApplication()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("今天要买牛奶", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun messageMenuForwardOpensForwardPickerForThatMessage() {
        var forwarded: MessageRecord? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(state, ChatActions(onForwardMessage = { forwarded = it }))
            }
        }

        compose.onNodeWithText("今天要买牛奶").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_forward").performClick()

        assertEquals("m1", forwarded?.id)
    }

    @Test
    fun historyVersionsCopyTheirContentAndNotify() {
        val history = listOf(
            EditRecord("m1", 1, 2, "第一版", "第二版", 1_700_000_001_000),
            EditRecord("m1", 2, 3, "第二版", "第三版", 1_700_000_002_000),
        )
        compose.setContent {
            MaterialTheme { ChatScreen(state.copy(history = history), ChatActions()) }
        }
        val clipboard = RuntimeEnvironment.getApplication()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        compose.onNodeWithText("原始内容：第一版").performClick()
        assertEquals("第一版", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals("已复制", ShadowToast.getTextOfLatestToast())

        compose.onNodeWithText("版本 2：第二版").performClick()
        assertEquals("第二版", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals("已复制", ShadowToast.getTextOfLatestToast())

        compose.onNodeWithText("版本 3：第三版").performClick()
        assertEquals("第三版", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun linkCardWithExplanationShowsBothTextAndCard() {
        val card = LinkCardRecord("https://example.com/post", "示例文章", "example.com", "这是文章简介")
        val message = state.messages.single().copy(
            rawContent = "看这个 https://example.com/post",
            currentContent = "看这个 https://example.com/post",
            linkCard = card,
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(state.copy(messages = listOf(message)), ChatActions())
            }
        }

        compose.onNodeWithText("看这个 https://example.com/post").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("link_card_m1").assertIsDisplayed()
        compose.onNodeWithText("示例文章").assertIsDisplayed()
        compose.onNodeWithText("这是文章简介").assertIsDisplayed()
    }

    @Test
    fun linkCardRendersAndCopiesUrlWithoutEdit() {
        val card = LinkCardRecord("https://example.com/post", "示例文章", "example.com", "这是文章简介")
        val message = state.messages.single().copy(rawContent = card.url, linkCard = card)
        val notices = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(messages = listOf(message)),
                    ChatActions(onShowNotice = { notices += it }),
                )
            }
        }

        compose.onNodeWithTag("link_card_m1").assertIsDisplayed()
        compose.onNodeWithText("示例文章").assertIsDisplayed()
        compose.onNodeWithText("这是文章简介").assertIsDisplayed()
        compose.onNodeWithText("example.com").assertIsDisplayed()
        compose.onNodeWithText(card.url).assertIsDisplayed()

        compose.onNodeWithTag("link_card_m1").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_edit").assertDoesNotExist()
        compose.onNodeWithTag("menu_copy").performClick()

        val clipboard = RuntimeEnvironment.getApplication()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(card.url, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(listOf("已复制"), notices)
    }

    @Test
    fun linkCardClickInMultiSelectSelectsMessage() {
        val card = LinkCardRecord("https://example.com/post", "示例文章", "example.com")
        val message = state.messages.single().copy(rawContent = card.url, linkCard = card)
        var clickedId: String? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(messages = listOf(message), multiSelect = true),
                    ChatActions(onMessageClick = { clickedId = it }),
                )
            }
        }

        compose.onNodeWithTag("link_card_m1").performClick()
        assertEquals("m1", clickedId)
    }

    @Test
    fun multiSelectDisablesImagePreviewAndAudioPlayback() {
        val image = MessageAttachment("img1", "image", "attachments/img1.jpg", "image/jpeg", 3, 0, 1)
        val audio = MessageAttachment("aud1", "audio", "attachments/aud1.m4a", "audio/mp4", 3, 5_000, 1)
        val withAttachments = state.messages.single().copy(attachments = listOf(image, audio))
        var clickedId: String? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(messages = listOf(withAttachments), multiSelect = true),
                    ChatActions(onMessageClick = { clickedId = it }),
                )
            }
        }

        compose.onNodeWithTag("message_image_img1").performClick()
        assertEquals("m1", clickedId)
        compose.onNodeWithTag("attachment_preview").assertDoesNotExist()

        compose.onNodeWithTag("play_audio_aud1").performClick()
        assertEquals("m1", clickedId)
        compose.onNodeWithText("▶").assertIsDisplayed()
        compose.onNodeWithTag("attachment_preview").assertDoesNotExist()
    }

    @Test
    fun imagePreviewShowsSaveAndShareIcons() {
        val image = MessageAttachment("img1", "image", "attachments/img1.jpg", "image/jpeg", 3, 0, 1)
        val withImage = state.messages.single().copy(attachments = listOf(image))
        val file = File(RuntimeEnvironment.getApplication().cacheDir, "preview-image.png")
        val bitmap = android.graphics.Bitmap.createBitmap(16, 12, android.graphics.Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        var saved: MessageAttachment? = null
        var shared: MessageAttachment? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(messages = listOf(withImage)),
                    ChatActions(
                        attachmentUri = { Uri.fromFile(file) },
                        saveImage = { attachment, _ -> saved = attachment },
                        shareImage = { attachment, _ -> shared = attachment },
                    ),
                )
            }
        }

        compose.onNodeWithTag("message_image_img1").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("attachment_preview").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("preview_save").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("preview_share").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("preview_save").performClick()
        compose.onNodeWithTag("preview_share").performClick()
        assertEquals(image, saved)
        assertEquals(image, shared)
        compose.onNodeWithTag("preview_close").performClick()
        compose.onNodeWithTag("preview_save").assertDoesNotExist()
    }

    @Test
    fun imagePreviewDisablesActionsWhenImageUnavailable() {
        val image = MessageAttachment("img1", "image", "attachments/missing.jpg", "image/jpeg", 3, 0, 1)
        val withImage = state.messages.single().copy(attachments = listOf(image))
        compose.setContent {
            MaterialTheme {
                ChatScreen(state.copy(messages = listOf(withImage)), ChatActions())
            }
        }

        compose.onNodeWithTag("message_image_img1").performClick()
        compose.onNodeWithTag("attachment_unavailable").assertIsDisplayed()
        compose.onNodeWithTag("preview_save").assertIsNotEnabled()
        compose.onNodeWithTag("preview_share").assertIsNotEnabled()
    }

    @Test
    fun fileAttachmentTapOpensOtherAppsAndLongPressOpensMessageMenu() {
        val file = MessageAttachment(
            "file1",
            "file",
            "attachments/file1.pdf",
            "application/pdf",
            5,
            0,
            1,
            "年度报告.pdf",
        )
        val withFile = state.messages.single().copy(attachments = listOf(file))
        var openedOther: MessageAttachment? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(messages = listOf(withFile)),
                    ChatActions(openAttachmentWithOtherApp = { openedOther = it }),
                )
            }
        }

        compose.onNodeWithText("年度报告.pdf").assertIsDisplayed()
        compose.onNodeWithText("PDF 文件").assertIsDisplayed()

        compose.onNodeWithTag("message_file_file1").performClick()
        assertEquals(file, openedOther)

        compose.onNodeWithTag("message_file_file1").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_copy").assertIsDisplayed()
    }

    @Test
    fun menuOpensDrawerWithSettingsNewChatAndHistory() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("open_drawer").performClick()

        compose.onNodeWithTag("settings_entry").assertIsDisplayed()
        compose.onNodeWithTag("new_chat").assertIsDisplayed()
        compose.onNodeWithText("历史对话").assertIsDisplayed()
        compose.onNodeWithTag("session_s1").assertIsDisplayed()
        compose.onNodeWithTag("start_merge").assertDoesNotExist()
    }

    @Test
    fun drawerMarksSettingsWhenUpdateIsAvailable() {
        compose.setContent {
            MaterialTheme {
                ChatScreen(state, ChatActions(), updateAvailableVersion = "9.9.9")
            }
        }

        compose.onNodeWithTag("open_drawer").performClick()

        compose.onNodeWithTag("settings_entry").assertIsDisplayed()
        compose.onNodeWithTag("update_badge", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("有新版本").assertIsDisplayed()
    }

    @Test
    fun drawerKeepsSettingsDefaultWithoutUpdate() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("open_drawer").performClick()

        compose.onNodeWithTag("update_badge", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("settings_entry").assertIsDisplayed()
    }

    @Test
    fun drawerBadgeAppearsWhenUpdateArrivesWhileOpen() {
        val version = mutableStateOf<String?>(null)
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions(), updateAvailableVersion = version.value) }
        }
        compose.onNodeWithTag("open_drawer").performClick()
        compose.onNodeWithTag("update_badge", useUnmergedTree = true).assertDoesNotExist()

        // 模拟后台检查或设置页兜底检查稍后写回新版本。
        compose.runOnIdle { version.value = "9.9.9" }

        compose.onNodeWithTag("update_badge", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("有新版本").assertIsDisplayed()
    }

    @Test
    fun drawerSortButtonTogglesWithoutText() {
        var toggled = false
        compose.setContent {
            MaterialTheme {
                ChatScreen(state, ChatActions(onToggleSessionSort = { toggled = true }))
            }
        }

        compose.onNodeWithTag("open_drawer").performClick()
        compose.onNodeWithTag("session_sort").assertIsDisplayed()
        compose.onNodeWithTag("session_sort").performClick()

        assertTrue(toggled)
    }

    @Test
    fun drawerShowsLinkIconForSharedSession() {
        compose.setContent {
            MaterialTheme { ChatScreen(state.copy(sharedSessionIds = setOf("s1")), ChatActions()) }
        }

        compose.onNodeWithTag("open_drawer").performClick()

        compose.onNodeWithTag("shared_session_s1", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun drawerHidesLinkIconForUnsharedSession() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("open_drawer").performClick()

        compose.onNodeWithTag("shared_session_s1", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun multiSelectShowsForwardAction() {
        var forwardRequested = false
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(multiSelect = true, selectedMessages = setOf("m1")),
                    ChatActions(onRequestForwardMessages = { forwardRequested = true }),
                )
            }
        }

        compose.onNodeWithTag("forward_selected").assertIsDisplayed()
        compose.onNodeWithTag("forward_selected").performClick()
        assertTrue(forwardRequested)
    }

    @Test
    fun forwardPickerTargetsExcludeCurrentSession() {
        val other = SessionRecord("s2", "另一个对话", 2, 2)
        var forwardedTo: String? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(
                        sessions = state.sessions + other,
                        multiSelect = true,
                        selectedMessages = setOf("m1"),
                        forwardPickerVisible = true,
                    ),
                    ChatActions(onConfirmForwardMessages = { forwardedTo = it }),
                )
            }
        }

        compose.onNodeWithTag("forward_target_s1").assertDoesNotExist()
        compose.onNodeWithTag("forward_target_s2").performClick()
        assertEquals("s2", forwardedTo)
    }

    @Test
    fun forwardPickerOffersExternalSharingWithOnlyOneSession() {
        val destination = ComponentName("test.receiver", "test.receiver.ShareActivity")
        val resolver = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        resolver.addResolveInfoForIntent(
            Intent(Intent.ACTION_SEND).setType("text/plain"),
            ResolveInfo().apply {
                isDefault = true
                nonLocalizedLabel = "测试接收应用"
                activityInfo = ActivityInfo().apply {
                    packageName = destination.packageName
                    name = destination.className
                    exported = true
                    applicationInfo = ApplicationInfo().apply { packageName = destination.packageName }
                }
            },
        )
        val other = SessionRecord("s2", "另一个对话", 2, 2)
        val chat = mutableStateOf(
            state.copy(multiSelect = true, selectedMessages = setOf("m1"), forwardPickerVisible = true),
        )
        var requested: ComponentName? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    chat.value,
                    ChatActions(onShareForwardMessages = { requested = it }),
                )
            }
        }

        val appTag = "forward_app_${destination.flattenToShortString()}"
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(appTag)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(appTag).assertIsDisplayed()
        compose.onNodeWithText("暂无其他对话").assertIsDisplayed()

        compose.runOnIdle { chat.value = chat.value.copy(sessions = state.sessions + other) }
        compose.onNodeWithTag("forward_target_s2").assertIsDisplayed()
        compose.onNodeWithTag(appTag).performClick()
        assertEquals(destination, requested)
    }

    @Test
    fun forwardSheetShowsWhenNoExternalAppCanReceiveContent() {
        val resolver = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        resolver.setResolveInfosForIntent(Intent(Intent.ACTION_SEND).setType("text/plain"), emptyList())
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(multiSelect = true, selectedMessages = setOf("m1"), forwardPickerVisible = true),
                    ChatActions(),
                )
            }
        }

        val empty = androidx.compose.ui.test.hasText("没有可接收当前内容的应用")
        compose.waitUntil(5_000) { compose.onAllNodes(empty).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("没有可接收当前内容的应用").assertIsDisplayed()
    }

    @Test
    fun messageMultiSelectOffersCopyDeleteAndMergeWithConfirmation() {
        val second = MessageRecord("m2", "s1", "user", "第二条", createdAt = 1_700_000_000_001)
        val current = mutableStateOf(state.copy(messages = state.messages + second))
        var merged = false
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    current.value,
                    ChatActions(
                        onStartMultiSelect = { message ->
                            current.value = current.value.copy(multiSelect = true, selectedMessages = setOf(message.id))
                        },
                        onMessageClick = { id ->
                            val selected = current.value.selectedMessages
                            current.value = current.value.copy(selectedMessages = if (id in selected) selected - id else selected + id)
                        },
                        onRequestMergeMessages = {
                            current.value = current.value.copy(pendingMergeMessages = current.value.selectedMessages)
                        },
                        onCancelMergeMessages = { current.value = current.value.copy(pendingMergeMessages = null) },
                        onConfirmMergeMessages = { merged = true },
                    ),
                )
            }
        }
        compose.onNodeWithTag("message_m1").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_multi").performClick()
        compose.onNodeWithTag("copy_selected").assertIsDisplayed()
        compose.onNodeWithTag("delete_selected").assertIsDisplayed()
        compose.onNodeWithTag("merge_selected").assertIsNotEnabled()
        compose.onNodeWithTag("message_m2").performClick()
        compose.onNodeWithTag("merge_selected").assertIsEnabled().performClick()
        compose.onNodeWithText("合并 2 条消息").assertIsDisplayed()
        compose.onNodeWithTag("confirm_merge_messages").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        assertEquals(false, merged)
        compose.onNodeWithTag("merge_selected").performClick()
        compose.onNodeWithTag("confirm_merge_messages").performClick()
        assertEquals(true, merged)
    }

    @Test
    fun tappingMessageTogglesItsTime() {
        val revealed: MutableState<String?> = mutableStateOf(null)
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state = state.copy(revealedMessageId = revealed.value),
                    actions = ChatActions(
                        onMessageClick = { id ->
                            revealed.value = if (revealed.value == id) null else id
                        },
                    ),
                )
            }
        }

        compose.onNodeWithTag("message_m1").performClick()
        compose.onNodeWithTag("time_m1").assertExists()

        compose.onNodeWithTag("message_m1").performClick()
        compose.onNodeWithTag("time_m1").assertDoesNotExist()
    }

    @Test
    fun derivedResultIsNotShownBesideOriginalMessage() {
        compose.setContent {
            MaterialTheme {
                ChatScreen(state, ChatActions())
            }
        }

        compose.onNodeWithTag("message_m1").assertIsDisplayed()
        compose.onNodeWithTag("ai_result_m1").assertDoesNotExist()
        compose.onNodeWithText("历史结果").assertDoesNotExist()
    }

    @Test
    fun drawerExportAndUnreadResultActionsAreSeparate() {
        var opened: String? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(unreadOrganizationSessions = setOf("s1")),
                    ChatActions(onOpenOrganizationResults = { opened = it }),
                )
            }
        }
        compose.onNodeWithTag("open_drawer").performClick()
        compose.onNodeWithTag("session_s1").performTouchInput { longClick() }
        compose.onNodeWithTag("organize_s1").assertDoesNotExist()
        compose.onNodeWithTag("view_organization_s1").assertDoesNotExist()
        compose.onNodeWithTag("export_session_s1").performClick()
        assertEquals("s1", opened)
        compose.onNodeWithTag("export_session_s1").assertDoesNotExist()

        // 未读圆点独立于长按菜单，重新打开抽屉后仍可直接查看。
        compose.onNodeWithTag("open_drawer").performClick()
        compose.onNodeWithTag("organization_unread_s1").performClick()
        assertEquals("s1", opened)
    }

    @Test
    fun drawerHidesDeleteForLastSession() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("open_drawer").performClick()
        compose.onNodeWithTag("session_s1").performTouchInput { longClick() }

        compose.onNodeWithTag("delete_session_s1").assertDoesNotExist()
    }

    @Test
    fun drawerDeleteAvailableWhenMultipleSessions() {
        var requested: String? = null
        val twoSessions = state.copy(
            sessions = state.sessions + SessionRecord("s2", "生活", createdAt = 2, updatedAt = 2),
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(twoSessions, ChatActions(onRequestDelete = { requested = it.id }))
            }
        }

        compose.onNodeWithTag("open_drawer").performClick()
        compose.onNodeWithTag("session_s1").performTouchInput { longClick() }
        compose.onNodeWithTag("delete_session_s1").performClick()

        assertEquals("s1", requested)
    }

    @Test
    fun drawerShareEntrySitsBetweenDeleteAndExportAndAlwaysExists() {
        var shared: String? = null
        val twoSessions = state.copy(
            sessions = state.sessions + SessionRecord("s2", "生活", createdAt = 2, updatedAt = 2),
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(twoSessions, ChatActions(onOpenSharePreview = { shared = it }))
            }
        }
        compose.onNodeWithTag("open_drawer").performClick()
        compose.onNodeWithTag("session_s1").performTouchInput { longClick() }

        // 顺序：删除 → 分享 → 导出（按菜单项在屏幕上的纵向位置比较）。
        val deleteTop = compose.onNodeWithTag("delete_session_s1").fetchSemanticsNode().boundsInRoot.top
        val shareTop = compose.onNodeWithTag("share_session_s1").fetchSemanticsNode().boundsInRoot.top
        val exportTop = compose.onNodeWithTag("export_session_s1").fetchSemanticsNode().boundsInRoot.top
        assertTrue(shareTop > deleteTop)
        assertTrue(shareTop < exportTop)

        compose.onNodeWithTag("share_session_s1").performClick()
        assertEquals("s1", shared)
    }

    @Test
    fun drawerShareEntryExistsForSingleSession() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }
        compose.onNodeWithTag("open_drawer").performClick()
        compose.onNodeWithTag("session_s1").performTouchInput { longClick() }

        // 只有一个对话时没有删除项，但分享入口始终存在。
        compose.onNodeWithTag("delete_session_s1").assertDoesNotExist()
        compose.onNodeWithTag("share_session_s1").assertExists()
    }

    @Test
    fun organizationResultsRenderDocumentAndExports() {
        var exported: DocumentExportFormat? = null
        val document = SessionDocumentRecord(
            sessionId = "s1",
            content = "# 工作\n\n10:00 确认需求。",
            messageCount = 3,
            generatedAt = 1_700_000_000_000,
            modelSnapshot = "mock",
            isMock = true,
        )
        compose.setContent {
            MaterialTheme {
                OrganizationResultsScreen(
                    state.copy(resultSessionId = "s1", resultDocument = document),
                    onBack = {},
                    onRegenerate = {},
                    onExport = { exported = it },
                )
            }
        }
        compose.onNodeWithTag("organization_results").assertIsDisplayed()
        compose.onNodeWithTag("organization_document").assertIsDisplayed()
        compose.onNodeWithText("历史结果").assertIsDisplayed()
        compose.onNodeWithTag("export_md").performClick()
        assertEquals(DocumentExportFormat.Markdown, exported)
        compose.onNodeWithTag("export_pdf").assertIsDisplayed()
        compose.onNodeWithTag("export_png").assertIsDisplayed()
    }

    @Test
    fun organizationResultsShowImagesInlineForLocalDocument() {
        val time = 1_700_000_000_000L
        val stamp = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
            .format(java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.systemDefault()))
        val image = File(RuntimeEnvironment.getApplication().cacheDir, "document-image.png")
        val bitmap = android.graphics.Bitmap.createBitmap(16, 12, android.graphics.Bitmap.Config.ARGB_8888)
        image.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val attachment = MessageAttachment(
            id = "a1",
            kind = "image",
            relativePath = "document-image.png",
            mimeType = "image/png",
            sizeBytes = image.length(),
            createdAt = time,
        )
        val message = MessageRecord(
            id = "m1",
            sessionId = "s1",
            role = "user",
            rawContent = "看这张图",
            createdAt = time,
            attachments = listOf(attachment),
        )
        val document = SessionDocumentRecord(
            sessionId = "s1",
            content = "# 工作\n\n『$stamp』看这张图",
            messageCount = 1,
            generatedAt = time,
            modelSnapshot = "本地整理",
        )
        compose.setContent {
            MaterialTheme {
                OrganizationResultsScreen(
                    state.copy(
                        resultSessionId = "s1",
                        resultDocument = document,
                        resultMessages = listOf(message),
                    ),
                    onBack = {},
                    onRegenerate = {},
                    onExport = {},
                    actions = ChatActions(attachmentUri = { Uri.fromFile(image) }),
                )
            }
        }
        compose.onNodeWithTag("organization_document").assertIsDisplayed()
        compose.onNodeWithTag("document_image_a1").assertIsDisplayed()
        // 只有本地整理时不再展示模型/来源标记。
        compose.onAllNodesWithText("本地整理").assertCountEquals(0)
    }

    @Test
    fun failedOrganizationShowsErrorAndRegenerateOnResultsScreen() {        var regenerated = false
        compose.setContent {
            MaterialTheme {
                OrganizationResultsScreen(
                    state.copy(
                        resultSessionId = "s1",
                        organizationErrors = mapOf("s1" to "断网"),
                    ),
                    onBack = {},
                    onRegenerate = { regenerated = true },
                    onExport = {},
                )
            }
        }
        compose.onNodeWithTag("organization_empty").assertIsDisplayed()
        compose.onNodeWithText("断网").assertIsDisplayed()
        compose.onNodeWithTag("regenerate_organization").performClick()
        assertTrue(regenerated)
    }

    @Test
    fun userMessageMenuOffersEditAndCopiesCurrentText() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("message_m1").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_edit").assertIsDisplayed()
        compose.onNodeWithTag("menu_copy").performClick()

        val clipboard = RuntimeEnvironment.getApplication()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("今天要买牛奶", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun editingMessageFromMenuFocusesComposerWithCurrentText() {
        val chat = mutableStateOf(state)
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    chat.value,
                    ChatActions(onRequestEdit = { message ->
                        chat.value = chat.value.copy(editing = message, input = message.currentContent)
                    }),
                )
            }
        }

        compose.onNodeWithTag("message_m1").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_edit").performClick()

        compose.onNodeWithTag("chat_input").assertIsFocused()
        assertEquals(state.messages.single().currentContent, chat.value.input)
        compose.onNodeWithTag("chat_input").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.TextSelectionRange,
                TextRange(state.messages.single().currentContent.length),
            ),
        )
    }

    @Test
    fun quotingMessageFromMenuFocusesComposer() {
        val chat = mutableStateOf(state)
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    chat.value,
                    ChatActions(onRequestQuote = { message ->
                        chat.value = chat.value.copy(quoteTarget = message)
                    }),
                )
            }
        }

        compose.onNodeWithTag("message_m1").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_quote").performClick()

        compose.onNodeWithTag("chat_input").assertIsFocused()
        assertEquals(state.messages.single().id, chat.value.quoteTarget?.id)
    }

    @Test
    fun assistantMessageMenuHidesEdit() {
        val assistant = MessageRecord("m2", "s1", "assistant", "助手回复", createdAt = 1)
        compose.setContent {
            MaterialTheme {
                ChatScreen(state.copy(messages = state.messages + assistant), ChatActions())
            }
        }

        compose.onNodeWithTag("message_m2").performTouchInput { longClick() }

        compose.onNodeWithTag("menu_copy").assertIsDisplayed()
        compose.onNodeWithTag("menu_edit").assertDoesNotExist()
    }

    @Test
    fun swipingFromLeftEdgeOpensDrawer() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onRoot().performTouchInput {
            swipeRight(startX = 0f, endX = width * 0.9f)
        }

        compose.onNodeWithTag("new_chat").assertIsDisplayed()
    }

    @Test
    fun swipingAssistantBubbleRightFromLeftEdgeOpensDrawer() {
        val assistant = MessageRecord("m2", "s1", "assistant", "助手回复", createdAt = 2)
        compose.setContent {
            MaterialTheme {
                ChatScreen(state.copy(messages = state.messages + assistant), ChatActions())
            }
        }

        compose.onNodeWithTag("message_m2").performTouchInput {
            swipeRight(startX = 0f, endX = width * 2f)
        }

        compose.onNodeWithTag("new_chat").assertIsDisplayed()
    }

    @Test
    fun appendedMessageScrollsIntoViewEvenWhenReadingOlderMessages() {
        val messages = (1..30).map { index ->
            MessageRecord("m$index", "s1", "user", "消息$index", createdAt = index.toLong())
        }
        val chat = mutableStateOf(state.copy(messages = messages))
        compose.setContent {
            MaterialTheme { ChatScreen(chat.value, ChatActions()) }
        }
        compose.waitForIdle()
        repeat(6) {
            compose.onNodeWithTag("chat_messages").performTouchInput { swipeDown() }
            compose.waitForIdle()
        }

        val appended = MessageRecord("m31", "s1", "user", "新同步的消息", createdAt = 31)
        chat.value = chat.value.copy(messages = messages + appended)
        compose.waitForIdle()

        compose.onNodeWithText("新同步的消息").assertIsDisplayed()
    }

    @Test
    fun editingOlderMessageKeepsScrollPosition() {
        val messages = (1..30).map { index ->
            MessageRecord("m$index", "s1", "user", "消息$index", createdAt = index.toLong())
        }
        val chat = mutableStateOf(state.copy(messages = messages))
        compose.setContent {
            MaterialTheme { ChatScreen(chat.value, ChatActions()) }
        }
        compose.waitForIdle()
        repeat(6) {
            compose.onNodeWithTag("chat_messages").performTouchInput { swipeDown() }
            compose.waitForIdle()
        }

        val edited = messages.map {
            if (it.id == "m1") it.copy(currentContent = "改写后的消息") else it
        }
        chat.value = chat.value.copy(messages = edited)
        compose.waitForIdle()

        compose.onNodeWithText("改写后的消息").assertIsDisplayed()
    }

    @Test
    fun messageMenuOffersReminderEntry() {
        var messageTarget: MessageRecord? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state,
                    ChatActions(onRequestMessageReminder = { messageTarget = it }),
                )
            }
        }

        compose.onNodeWithTag("message_m1").performTouchInput { longClick() }
        compose.onNodeWithTag("menu_reminder").performClick()
        compose.runOnIdle { assertEquals("m1", messageTarget?.id) }
    }

    @Test
    fun reminderDialogShowsPendingTargetsAndDelegatesActions() {
        val pending = ReminderRecord(
            id = "r1",
            sessionId = "s1",
            messageId = "m1",
            triggerAt = System.currentTimeMillis() + 3_600_000,
            createdAt = 1,
            updatedAt = 1,
        )
        var cancelled: String? = null
        var confirmed: Long? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(
                        reminders = listOf(pending),
                        reminderTarget = ReminderTarget("s1", "工作", "m1", "今天要买牛奶"),
                    ),
                    ChatActions(
                        onCancelReminder = { cancelled = it },
                        onConfirmReminder = { confirmed = it },
                    ),
                )
            }
        }

        compose.onNodeWithText("提醒消息：今天要买牛奶").assertIsDisplayed()
        compose.onNodeWithText("待触发提醒").assertIsDisplayed()
        compose.onNodeWithText("取消提醒").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("r1", cancelled) }

        compose.onNodeWithTag("reminder_preset_hour").performScrollTo().performClick()
        compose.onNodeWithTag("reminder_confirm").performScrollTo().performClick()
        compose.runOnIdle {
            assertNotNull(confirmed)
            assertTrue(confirmed!! > System.currentTimeMillis() + 3_000_000)
        }
    }

    @Test
    fun reminderDialogOnlyListsRemindersOfTargetMessage() {
        val now = System.currentTimeMillis()
        val own = ReminderRecord(
            id = "r1",
            sessionId = "s1",
            messageId = "m1",
            triggerAt = now + 3_600_000,
            createdAt = 1,
            updatedAt = 1,
        )
        val other = ReminderRecord(
            id = "r2",
            sessionId = "s1",
            messageId = "m2",
            triggerAt = now + 7_200_000,
            createdAt = 1,
            updatedAt = 1,
        )
        var cancelled: String? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(
                        reminders = listOf(own, other),
                        reminderTarget = ReminderTarget("s1", "工作", "m1", "今天要买牛奶"),
                    ),
                    ChatActions(onCancelReminder = { cancelled = it }),
                )
            }
        }

        compose.onNodeWithText("待触发提醒").assertIsDisplayed()
        compose.onAllNodesWithText("取消提醒").assertCountEquals(1)
        compose.onNodeWithText("取消提醒").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("r1", cancelled) }
    }

    @Test
    fun reminderDialogPrefillsAssistSuggestedTime() {
        val zone = java.time.ZoneId.systemDefault()
        val suggestedLocal = java.time.LocalDateTime.now(zone)
            .plusDays(2).withHour(14).withMinute(30).withSecond(0).withNano(0)
        val suggested = suggestedLocal.atZone(zone).toInstant().toEpochMilli()
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(
                        reminderTarget = ReminderTarget(
                            sessionId = "s1",
                            sessionTitle = "工作",
                            messageId = "m1",
                            messagePreview = "今天要买牛奶",
                            suggestedAt = suggested,
                        ),
                    ),
                    ChatActions(),
                )
            }
        }

        compose.onNodeWithTag("reminder_time_button").assertIsDisplayed()
        compose.onNodeWithText("14:30").assertIsDisplayed()
        compose.onNodeWithText(
            "提醒时间：${com.chatnotebook.app.data.LocalizedFormats.formatDateTime(suggestedLocal.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), ZoneId.systemDefault())}",
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun reminderDialogHidesExpiredScheduledReminders() {
        val future = ReminderRecord(
            id = "r1",
            sessionId = "s1",
            messageId = "m1",
            triggerAt = System.currentTimeMillis() + 3_600_000,
            createdAt = 1,
            updatedAt = 1,
        )
        val expired = ReminderRecord(
            id = "r2",
            sessionId = "s1",
            messageId = "m1",
            triggerAt = System.currentTimeMillis() - 60_000,
            createdAt = 1,
            updatedAt = 1,
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(
                        reminders = listOf(future, expired),
                        reminderTarget = ReminderTarget("s1", "工作", "m1", "今天要买牛奶"),
                    ),
                    ChatActions(),
                )
            }
        }

        compose.onAllNodesWithText("取消提醒").assertCountEquals(1)
    }

    @Test
    fun reminderDialogHidesPendingSectionWhenOnlyExpiredRemain() {
        val expired = ReminderRecord(
            id = "r1",
            sessionId = "s1",
            messageId = "m1",
            triggerAt = System.currentTimeMillis() - 60_000,
            createdAt = 1,
            updatedAt = 1,
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(
                        reminders = listOf(expired),
                        reminderTarget = ReminderTarget("s1", "工作", "m1", "今天要买牛奶"),
                    ),
                    ChatActions(),
                )
            }
        }

        compose.onNodeWithText("待触发提醒").assertDoesNotExist()
        compose.onNodeWithText("取消提醒").assertDoesNotExist()
    }

    @Test
    fun reminderTimeDialogOffersHourAndMinuteWheels() {
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(
                        reminderTarget = ReminderTarget("s1", "工作", "m1", "今天要买牛奶"),
                    ),
                    ChatActions(),
                )
            }
        }

        compose.onNodeWithTag("reminder_time_button").performScrollTo().performClick()

        compose.onNodeWithTag("reminder_hour_wheel").assertIsDisplayed()
        compose.onNodeWithTag("reminder_minute_wheel").assertIsDisplayed()
    }

    @Test
    fun suggestionBubbleShowsReminderAndTriggersActions() {
        var applied: String? = null
        var ignored: String? = null
        val suggestion = LocalReminderSuggestion(
            messageId = "m1",
            contentVersion = 1,
            triggerAt = System.currentTimeMillis() + 3_600_000,
            phrase = "今天下午三点",
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(reminderSuggestions = mapOf("m1" to suggestion)),
                    ChatActions(
                        onOpenSuggestedReminder = { applied = it },
                        onDismissReminderSuggestion = { ignored = it },
                    ),
                )
            }
        }

        compose.onNodeWithText("提醒建议").assertIsDisplayed()
        compose.onNodeWithText("「今天下午三点」").assertIsDisplayed()
        compose.onNodeWithText("创建日程").assertIsDisplayed()
        compose.onNodeWithTag("suggestion_apply_reminder").performClick()
        compose.onNodeWithTag("suggestion_ignore_reminder").performClick()
        compose.runOnIdle {
            assertEquals("m1", applied)
            assertEquals("m1", ignored)
        }
    }

    @Test
    fun suggestionBubbleIsHiddenWithoutReminder() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("suggestion_m1").assertDoesNotExist()
    }

    @Test
    fun suggestionBubbleIsHiddenAfterVersionChange() {
        val stale = LocalReminderSuggestion(
            messageId = "m1",
            contentVersion = 2,
            triggerAt = System.currentTimeMillis() + 3_600_000,
            phrase = "今天下午三点",
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(state.copy(reminderSuggestions = mapOf("m1" to stale)), ChatActions())
            }
        }

        compose.onNodeWithTag("suggestion_m1").assertDoesNotExist()
    }

    @Test
    fun restoringDirectoryShowsLoadingInsteadOfPickerOrEmptyText() {
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(
                        directoryReady = false,
                        restoringDirectory = true,
                        messages = emptyList(),
                    ),
                    ChatActions(),
                )
            }
        }

        compose.onNodeWithTag("pick_directory").assertDoesNotExist()
        compose.onNodeWithTag("restoring_directory").assertIsDisplayed()
        compose.onNodeWithText("选择记录目录后，即可开始记录。").assertDoesNotExist()
    }

    @Test
    fun alarmButtonIsShownOnlyWhenRemindersExistAndOpensList() {
        var opened = 0
        val preview = ReminderPreview(
            id = "r1",
            sessionId = "s1",
            messageId = "m1",
            triggerAt = System.currentTimeMillis() + 600_000,
            text = "今天要买牛奶",
            sessionTitle = "工作",
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(scheduledReminders = listOf(preview)),
                    ChatActions(onOpenReminderList = { opened++ }),
                )
            }
        }

        compose.onNodeWithTag("reminder_list_button").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun alarmButtonIsHiddenWithoutReminders() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("reminder_list_button").assertDoesNotExist()
    }

    @Test
    fun reminderListSupportsQuickCancelAndOpen() {
        val preview = ReminderPreview(
            id = "r1",
            sessionId = "s1",
            messageId = "m1",
            triggerAt = System.currentTimeMillis() + 600_000,
            text = "提醒内容示例",
            sessionTitle = "工作",
        )
        var cancelled: String? = null
        var opened: String? = null
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(scheduledReminders = listOf(preview), reminderListVisible = true),
                    ChatActions(
                        onCancelReminder = { cancelled = it },
                        onOpenReminder = { opened = it },
                    ),
                )
            }
        }

        compose.onNodeWithText("全部提醒").assertIsDisplayed()
        compose.onNodeWithText("提醒内容示例").assertIsDisplayed()
        compose.onNodeWithTag("reminder_preview_cancel_r1").performClick()
        compose.onNodeWithTag("reminder_preview_r1").performClick()
        compose.runOnIdle {
            assertEquals("r1", cancelled)
            assertEquals("r1", opened)
        }
    }

    @Test
    fun rawLinksInBubbleTextAreClickableAndTrimTrailingPunctuation() {
        val opened = mutableListOf<String>()
        val rich = linkified(
            AnnotatedString("参考 https://example.com/a。后续 https://example.com/b"),
            Color.Blue,
            enabled = true,
        ) { opened += it }

        val links = rich.getLinkAnnotations(0, rich.length)
        assertEquals(
            listOf("https://example.com/a", "https://example.com/b"),
            links.map { (it.item as LinkAnnotation.Url).url },
        )
        val first = links.first().item as LinkAnnotation.Url
        first.linkInteractionListener?.onClick(first)
        assertEquals(listOf("https://example.com/a"), opened)
    }

    @Test
    fun linksAreNotClickableWhileSelectingMessages() {
        val rich = linkified(AnnotatedString("https://example.com/a"), Color.Blue, enabled = false) {}
        assertTrue(rich.getLinkAnnotations(0, rich.length).isEmpty())
    }

    @Test
    fun loneLinkInTextOnlyMatchesBubblesThatAreASingleLink() {
        assertEquals(
            "https://117-55-225-216.sslip.io:9443/",
            SharedContent.loneLinkInText("https://117-55-225-216.sslip.io:9443/"),
        )
        assertEquals("https://example.com/a", SharedContent.loneLinkInText("  https://example.com/a。 "))
        assertNull(SharedContent.loneLinkInText("请看 https://example.com/a"))
        assertNull(SharedContent.loneLinkInText("https://example.com/a 还有文字"))
        assertNull(SharedContent.loneLinkInText("https://"))
        assertNull(SharedContent.loneLinkInText("没有链接"))
    }

    @Test
    fun swipingBubbleLeftRevealsDragHandleAndRightSwipeCollapses() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("message_m1").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("drag_handle_m1").assertExists()

        compose.onNodeWithTag("message_m1").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.onNodeWithTag("drag_handle_m1").assertDoesNotExist()
    }

    @Test
    fun clickingBubbleCollapsesDragHandle() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("message_m1").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("drag_handle_m1").assertExists()

        compose.onNodeWithTag("message_m1").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("drag_handle_m1").assertDoesNotExist()
    }

    @Test
    fun draggingHandleReordersToTargetAndCollapses() {
        var reordered: Pair<String, String>? = null
        val twoMessages = state.copy(
            messages = listOf(
                MessageRecord("m1", "s1", "user", "第一条", createdAt = 1_700_000_000_000),
                MessageRecord("m2", "s1", "user", "第二条", createdAt = 1_700_000_100_000),
            ),
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    twoMessages,
                    ChatActions(onReorderMessage = { from, to -> reordered = from to to }),
                )
            }
        }

        compose.onNodeWithTag("message_m1").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("drag_handle_m1").performTouchInput {
            down(center)
            moveBy(Offset(0f, 400f))
            up()
        }
        compose.waitForIdle()

        assertEquals("m1" to "m2", reordered)
        compose.onNodeWithTag("drag_handle_m1").assertDoesNotExist()
    }

    @Test
    fun dateHeadersStayGroupedByDayRegardlessOfInputOrder() {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        fun atStart(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val ordered = state.copy(
            messages = listOf(
                MessageRecord("today1", "s1", "user", "今天第一条", createdAt = atStart(today)),
                MessageRecord("yesterday", "s1", "user", "昨天的消息", createdAt = atStart(today.minusDays(1))),
                MessageRecord("today2", "s1", "user", "今天第二条", createdAt = atStart(today)),
            ),
        )
        compose.setContent {
            MaterialTheme { ChatScreen(ordered, ChatActions()) }
        }

        compose.onAllNodesWithText("今天").assertCountEquals(1)
        compose.onAllNodesWithText("昨天").assertCountEquals(1)
        val yesterdayHeader = compose.onAllNodesWithText("昨天").fetchSemanticsNodes().single()
        val todayHeader = compose.onAllNodesWithText("今天").fetchSemanticsNodes().single()
        val firstToday = compose.onNodeWithText("今天第一条").fetchSemanticsNode()
        val secondToday = compose.onNodeWithText("今天第二条").fetchSemanticsNode()
        assertTrue(yesterdayHeader.boundsInRoot.top < todayHeader.boundsInRoot.top)
        assertTrue(todayHeader.boundsInRoot.top < firstToday.boundsInRoot.top)
        assertTrue(firstToday.boundsInRoot.top < secondToday.boundsInRoot.top)
    }

    @Test
    fun draggingBubbleCannotCrossDayBoundary() {
        var reordered: Pair<String, String>? = null
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        fun atStart(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val twoDays = state.copy(
            messages = listOf(
                MessageRecord("today", "s1", "user", "今天的消息", createdAt = atStart(today)),
                MessageRecord(
                    "yesterday",
                    "s1",
                    "user",
                    "昨天的消息",
                    createdAt = atStart(today.minusDays(1)),
                ),
            ),
        )
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    twoDays,
                    ChatActions(onReorderMessage = { from, to -> reordered = from to to }),
                )
            }
        }

        compose.onNodeWithTag("message_today").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("drag_handle_today").performTouchInput {
            down(center)
            moveBy(Offset(0f, -300f))
            up()
        }
        compose.waitForIdle()

        assertNull(reordered)
    }

    @Test
    fun multiSelectDisablesSwipeAndDragHandle() {
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    state.copy(multiSelect = true, selectedMessages = setOf("m1")),
                    ChatActions(),
                )
            }
        }

        compose.onNodeWithTag("message_m1").performTouchInput { swipeLeft() }
        compose.waitForIdle()

        compose.onNodeWithTag("drag_handle_m1").assertDoesNotExist()
        compose.onNodeWithText("已选择 1 条").assertIsDisplayed()
    }

    @Test
    fun swipingOutsideBubbleButInsideRowDoesNotRevealDragHandle() {
        compose.setContent {
            MaterialTheme { ChatScreen(state, ChatActions()) }
        }

        compose.onNodeWithTag("message_row_m1").performTouchInput {
            swipe(start = Offset(60f, centerY), end = Offset(2f, centerY))
        }
        compose.waitForIdle()

        compose.onNodeWithTag("drag_handle_m1").assertDoesNotExist()
    }

    @Test
    fun swipingOnImageInsideBubbleRevealsDragHandle() {
        val image = MessageAttachment("img1", "image", "attachments/img1.jpg", "image/jpeg", 3, 0, 1)
        val withImage = state.messages.single().copy(attachments = listOf(image))
        compose.setContent {
            MaterialTheme {
                ChatScreen(state.copy(messages = listOf(withImage)), ChatActions())
            }
        }

        compose.onNodeWithTag("message_image_img1").performTouchInput { swipeLeft() }
        compose.waitForIdle()

        compose.onNodeWithTag("drag_handle_m1").assertExists()
    }
}
