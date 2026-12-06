package com.chatnotebook.app.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class LocalDocument(val content: String, val messageCount: Int)

/**
 * Builds a document without any model: display order, grouped by day, and
 * whitespace-normalized duplicates keep the occurrence that appears later in the display order.
 */
class LocalSessionDocumentComposer(
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    private val dayFormat = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

    fun compose(
        title: String,
        messages: List<MessageRecord>,
        formats: Map<String, BubbleFormat> = emptyMap(),
        messageOrder: List<String> = emptyList(),
    ): LocalDocument {
        val kept = keepDocumentMessages(messages, messageOrder, zoneId)
        require(kept.isNotEmpty()) { "暂无可整理的消息" }

        val start = kept.first().createdAt.toZoned()
        val end = kept.last().createdAt.toZoned()
        val content = buildString {
            appendLine("# ${title.ifBlank { "对话整理" }}")
            appendLine()
            append("> 共 ${kept.size} 条消息")
            if (start.toLocalDate() == end.toLocalDate()) {
                append(" · ${dayFormat.format(start)} ${timeFormat.format(start)}-${timeFormat.format(end)}")
            } else {
                append(
                    " · ${dayFormat.format(start)} ${timeFormat.format(start)} 至 " +
                        "${dayFormat.format(end)} ${timeFormat.format(end)}",
                )
            }
            appendLine()
            appendLine()
            var currentDay: LocalDate? = null
            kept.forEach { message ->
                val time = message.createdAt.toZoned()
                if (time.toLocalDate() != currentDay) {
                    currentDay = time.toLocalDate()
                    appendLine("## ${dayFormat.format(time)}")
                    appendLine()
                }
                appendLine("『${timeFormat.format(time)}』${message.toMarkdown(formats)}")
                appendLine()
            }
        }
        return LocalDocument(content.trimEnd() + "\n", kept.size)
    }

    private fun Long.toZoned() = Instant.ofEpochMilli(this).atZone(zoneId)
}

/** Messages a local document keeps: not deleted, non-blank, deduplicated keeping the later display occurrence. */
internal fun keepDocumentMessages(
    messages: List<MessageRecord>,
    messageOrder: List<String> = emptyList(),
    zone: ZoneId = ZoneId.systemDefault(),
): List<MessageRecord> {
    val ordered = SessionMessageOrder.ordered(messages, messageOrder, zone)
        .filter { !it.isDeleted && it.currentContent.isNotBlank() }
    val lastIndex = HashMap<String, Int>(ordered.size)
    ordered.forEachIndexed { index, message ->
        lastIndex[message.normalizedDocumentContent()] = index
    }
    return ordered.filterIndexed { index, message ->
        lastIndex[message.normalizedDocumentContent()] == index
    }
}

private fun MessageRecord.normalizedDocumentContent(): String =
    currentContent.trim().replace(WHITESPACE, " ")

private val WHITESPACE = Regex("\\s+")
