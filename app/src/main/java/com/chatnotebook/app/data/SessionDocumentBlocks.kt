package com.chatnotebook.app.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One renderable piece of an organized document: Markdown text or a message's images. */
sealed interface DocumentBlock {
    data class Text(val markdown: String) : DocumentBlock

    data class Images(val messageId: String, val attachments: List<MessageAttachment>) : DocumentBlock
}

/** 本地整理文档的模型标记；界面不再展示这个占位符。 */
internal const val LOCAL_ORGANIZE_SNAPSHOT = "本地整理"

/**
 * Splits a stored document into text and image blocks without touching the stored text.
 * Local documents bind images to `『HH:mm』` anchors; model documents collect images at the end.
 */
object SessionDocumentBlocks {
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
    private val paragraphBreak = Regex("\n\\s*\n")
    private val newAnchor = Regex("""^『(\d{1,2}:\d{2})』""")
    private val oldAnchor = Regex("""^\*\*(\d{1,2}:\d{2})(?: · [^*]+)?\*\*$""")

    fun build(
        document: SessionDocumentRecord,
        messages: List<MessageRecord>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        messageOrder: List<String> = emptyList(),
    ): List<DocumentBlock> {
        val kept = keepDocumentMessages(messages, messageOrder, zoneId)
        if (document.modelSnapshot != LOCAL_ORGANIZE_SNAPSHOT) {
            return aiBlocks(document.content, kept)
        }
        val byTime = kept.groupBy { timeFormat.format(Instant.ofEpochMilli(it.createdAt).atZone(zoneId)) }
        val consumed = mutableMapOf<String, Int>()
        val blocks = mutableListOf<DocumentBlock>()
        // 旧版本地文档在标题后带「> 本地整理 · 共 N 条消息」横幅，展示时跳过。
        document.content.split(paragraphBreak)
            .filter { it.isNotBlank() }
            .let { paragraphs ->
                val bannerIndex = paragraphs.take(2).indexOfFirst { it.trimStart().startsWith("> 本地整理") }
                if (bannerIndex >= 0) paragraphs.filterIndexed { index, _ -> index != bannerIndex } else paragraphs
            }
            .forEach { paragraph ->
                blocks += DocumentBlock.Text(paragraph)
                val time = anchorTime(paragraph) ?: return@forEach
                val index = consumed[time] ?: 0
                val message = byTime[time]?.getOrNull(index) ?: return@forEach
                consumed[time] = index + 1
                val images = message.imageAttachments()
                if (images.isNotEmpty()) blocks += DocumentBlock.Images(message.id, images)
            }
        return blocks
    }

    internal fun anchorTime(paragraph: String): String? {
        val trimmed = paragraph.trim()
        return (newAnchor.find(trimmed) ?: oldAnchor.find(trimmed))?.groupValues?.get(1)
    }

    private fun aiBlocks(content: String, kept: List<MessageRecord>): List<DocumentBlock> {
        val blocks = mutableListOf<DocumentBlock>()
        val text = content.split(paragraphBreak).filter { it.isNotBlank() }
        text.forEach { blocks += DocumentBlock.Text(it) }
        kept.forEach { message ->
            val images = message.imageAttachments()
            if (images.isNotEmpty()) blocks += DocumentBlock.Images(message.id, images)
        }
        return blocks
    }
}

internal fun MessageRecord.imageAttachments(): List<MessageAttachment> =
    attachments.filter { it.kind == "image" }
