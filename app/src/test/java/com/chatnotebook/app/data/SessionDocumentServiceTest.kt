package com.chatnotebook.app.data

import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionDocumentServiceTest {
    private val service = SessionDocumentService(
        now = { 99L },
        zoneId = ZoneId.of("Asia/Shanghai"),
    )

    @Test fun localDocumentUsesEnglishLabelsAndDates() {
        val labels = DocumentLabels(
            defaultTitle = "Chat digest",
            messageCountFormat = "%1\$d messages",
            timeRangeFormat = "%1\$s – %2\$s",
            dayPattern = "MMM d, yyyy",
            assistantLabel = "Assistant",
            systemLabel = "System",
            roleSeparator = ": ",
        )
        val english = SessionDocumentService(
            now = { 99L },
            zoneId = ZoneId.of("Asia/Shanghai"),
            labels = labels,
            locale = Locale.US,
        )
        val dayOne = 1_700_000_000_000
        val dayTwo = dayOne + 24 * 60 * 60 * 1000
        val messages = listOf(
            MessageRecord("m1", "s", "user", "First", createdAt = dayOne),
            MessageRecord("m2", "s", "assistant", "Reply", createdAt = dayTwo),
        )

        val document = english.generateLocal(SessionRecord("s", "Work", 1, 1), messages)

        assertTrue(document.content, document.content.startsWith("# Work"))
        assertTrue(
            document.content,
            document.content.contains("> 2 messages · Nov 15, 2023 06:13 – Nov 16, 2023 06:13"),
        )
        assertTrue(document.content, document.content.contains("## Nov 15, 2023"))
        assertTrue(document.content, document.content.contains("## Nov 16, 2023"))
        assertTrue(
            english.transcript(messages),
            english.transcript(messages).contains("[2023-11-16 06:13] Assistant: Reply"),
        )
        assertFalse(document.content, document.content.any { it.code in 0x4E00..0x9FFF })
    }

    @Test fun localDocumentUsesJapaneseLabelsAndDates() {
        val labels = DocumentLabels(
            defaultTitle = "会話の整理",
            messageCountFormat = "%1\$d 件のメッセージ",
            timeRangeFormat = "%1\$s 〜 %2\$s",
            dayPattern = "yyyy年M月d日",
            assistantLabel = "アシスタント",
            systemLabel = "システム",
            roleSeparator = "：",
        )
        val japanese = SessionDocumentService(
            now = { 99L },
            zoneId = ZoneId.of("Asia/Shanghai"),
            labels = labels,
            locale = Locale.JAPANESE,
        )
        val dayOne = 1_700_000_000_000
        val dayTwo = dayOne + 24 * 60 * 60 * 1000
        val messages = listOf(
            MessageRecord("m1", "s", "user", "最初", createdAt = dayOne),
            MessageRecord("m2", "s", "assistant", "返信", createdAt = dayTwo),
        )

        val document = japanese.generateLocal(SessionRecord("s", "仕事", 1, 1), messages)

        assertTrue(document.content, document.content.contains("> 2 件のメッセージ · 2023年11月15日 06:13 〜 2023年11月16日 06:13"))
        assertTrue(
            japanese.transcript(messages),
            japanese.transcript(messages).contains("[2023-11-16 06:13] アシスタント：返信"),
        )
        assertFalse(document.content, document.content.contains("助手"))
        assertFalse(document.content, document.content.contains("共 2 条消息"))
    }

    @Test fun transcriptIsChronologicalWithRolesAndSkipsDeleted() {
        val messages = listOf(
            MessageRecord("m2", "s", "assistant", "答复", createdAt = 1_700_000_060_000),
            MessageRecord("m1", "s", "user", "提问", createdAt = 1_700_000_000_000),
            MessageRecord("m3", "s", "user", "已删除", createdAt = 1_700_000_030_000, isDeleted = true),
        )

        assertEquals(
            "[2023-11-15 06:13] 提问\n[2023-11-15 06:14] 助手：答复",
            service.transcript(messages.filter { !it.isDeleted }),
        )
    }

    @Test fun transcriptKeepsBubbleFormatsAndHidesUserLabel() {
        val messages = listOf(
            MessageRecord("m1", "s", "user", "重点", createdAt = 1_700_000_000_000),
            MessageRecord("m2", "s", "assistant", "补充", createdAt = 1_700_000_060_000),
            MessageRecord("m3", "s", "user", "叠加", createdAt = 1_700_000_120_000),
        )
        val formats = mapOf(
            "m1" to BubbleFormat(styles = setOf(BubbleTextStyle.Bold), color = BubbleColor.Red),
            "m2" to BubbleFormat(styles = setOf(BubbleTextStyle.Italic)),
            "m3" to BubbleFormat(styles = setOf(BubbleTextStyle.Bold, BubbleTextStyle.StrikeThrough)),
        )

        val transcript = service.transcript(messages, formats)

        assertTrue(transcript.contains("<span style=\"color:#C62828\">**重点**</span>"))
        assertTrue(transcript.contains("*补充*"))
        assertTrue(transcript.contains("~~**叠加**~~"))
        assertTrue(!transcript.contains("用户"))
    }

    @Test fun localDocumentKeepsLatestDuplicateInChronologicalOrder() {
        val messages = listOf(
            MessageRecord("m1", "s", "user", "重复内容", createdAt = 1_700_000_000_000),
            MessageRecord("m2", "s", "user", "唯一内容", createdAt = 1_700_000_030_000),
            MessageRecord("m3", "s", "assistant", " 重复内容 ", createdAt = 1_700_000_060_000),
        )

        val document = service.generateLocal(SessionRecord("s", "工作", 1, 1), messages)

        assertEquals(2, document.messageCount)
        assertEquals("本地整理", document.modelSnapshot)
        assertTrue(document.content.contains("## 2023年11月15日"))
        assertTrue(document.content.contains("『06:14』重复内容"))
        assertTrue(document.content.contains("『06:13』唯一内容"))
        assertTrue(!document.content.contains("用户"))
        assertTrue(!document.content.contains("助手"))
        assertEquals(1, Regex("重复内容").findAll(document.content).count())
    }

    @Test fun localDocumentGroupsDaysAndKeepsTimePrefixOnFirstLineOnly() {
        val dayOne = 1_700_000_000_000 // 2023-11-15 06:13 Asia/Shanghai
        val dayTwo = dayOne + 24 * 60 * 60 * 1000
        val messages = listOf(
            MessageRecord("m1", "s", "user", "第一行\n第二行", createdAt = dayOne),
            MessageRecord("m2", "s", "assistant", "跨天答复", createdAt = dayTwo),
        )

        val document = service.generateLocal(SessionRecord("s", "工作", 1, 1), messages)

        assertEquals(
            """
            # 工作

            > 共 2 条消息 · 2023年11月15日 06:13 至 2023年11月16日 06:13

            ## 2023年11月15日

            『06:13』第一行
            第二行

            ## 2023年11月16日

            『06:13』跨天答复
            """.trimIndent() + "\n",
            document.content,
        )
        assertTrue(!document.content.contains("助手"))
        assertTrue(!document.content.contains("用户"))
    }

    @Test fun localDocumentKeepsBubbleFormatsAsMarkdown() {
        val messages = listOf(
            MessageRecord("m1", "s", "user", "重点", createdAt = 1_700_000_000_000),
            MessageRecord("m2", "s", "assistant", "补充", createdAt = 1_700_000_030_000),
            MessageRecord(
                "m3",
                "s",
                "user",
                "合并内容",
                createdAt = 1_700_000_060_000,
                formatSegments = listOf(
                    MessageFormatSegment("第一段", "bold+red"),
                    MessageFormatSegment("第二段", "italic"),
                ),
            ),
        )
        val formats = mapOf(
            "m1" to BubbleFormat(styles = setOf(BubbleTextStyle.Bold), color = BubbleColor.Red),
            "m2" to BubbleFormat(styles = setOf(BubbleTextStyle.Italic)),
        )

        val document = service.generateLocal(SessionRecord("s", "工作", 1, 1), messages, formats)

        assertTrue(document.content.contains("<span style=\"color:#C62828\">**重点**</span>"))
        assertTrue(document.content.contains("*补充*"))
        assertTrue(document.content.contains("<span style=\"color:#C62828\">**第一段**</span>"))
        assertTrue(document.content.contains("*第二段*"))
        assertTrue(!document.content.contains("用户"))
    }

    @Test fun transcriptFollowsManualOrder() {
        val messages = listOf(
            MessageRecord("m1", "s", "user", "提问", createdAt = 1_700_000_000_000),
            MessageRecord("m2", "s", "assistant", "答复", createdAt = 1_700_000_060_000),
        )

        val transcript = service.transcript(messages, messageOrder = listOf("m2", "m1"))

        assertTrue(transcript.indexOf("答复") < transcript.indexOf("提问"))
    }

    @Test fun localDocumentFollowsManualOrderAndDeduplicatesLaterOccurrence() {
        val messages = listOf(
            MessageRecord("m1", "s", "user", "第一条", createdAt = 1_700_000_000_000),
            MessageRecord("m2", "s", "user", "重复内容", createdAt = 1_700_000_030_000),
            MessageRecord("m3", "s", "user", "重复内容", createdAt = 1_700_000_060_000),
        )
        val session = SessionRecord("s", "工作", 1, 1, messageOrder = listOf("m3", "m1", "m2"))

        val document = service.generateLocal(session, messages)

        assertTrue(
            document.content.indexOf("『06:14』重复内容") < document.content.indexOf("『06:13』第一条"),
        )
        assertEquals(1, Regex("重复内容").findAll(document.content).count())
        assertEquals(2, document.messageCount)
    }

    }
