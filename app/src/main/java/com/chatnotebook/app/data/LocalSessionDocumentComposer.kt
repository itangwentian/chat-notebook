package com.chatnotebook.app.data

import com.chatnotebook.app.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class LocalDocument(val content: String, val messageCount: Int)

/** 整理文档的本地化标签；默认值保留中文以兼容纯数据测试。 */
data class DocumentLabels(
    val defaultTitle: String = "对话整理",
    val messageCountFormat: String = "共 %1\$d 条消息",
    val timeRangeFormat: String = "%1\$s 至 %2\$s",
    val dayPattern: String = "yyyy年M月d日",
    val timePattern: String = "HH:mm",
    val transcriptTimePattern: String = "yyyy-MM-dd HH:mm",
    val assistantLabel: String = "助手",
    val systemLabel: String = "系统",
    val roleSeparator: String = "：",
)

/**
 * Builds a document without any model: display order, grouped by day, and
 * whitespace-normalized duplicates keep the occurrence that appears later in the display order.
 */
class LocalSessionDocumentComposer(
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val labels: DocumentLabels = DocumentLabels(),
    private val locale: Locale = Locale.CHINA,
) {
    private val dayFormat = DateTimeFormatter.ofPattern(labels.dayPattern, locale)
    private val timeFormat = DateTimeFormatter.ofPattern(labels.timePattern, locale)

    fun compose(
        title: String,
        messages: List<MessageRecord>,
        formats: Map<String, BubbleFormat> = emptyMap(),
        messageOrder: List<String> = emptyList(),
    ): LocalDocument {
        val kept = keepDocumentMessages(messages, messageOrder, zoneId)
        if (kept.isEmpty()) throw UserMessageException(R.string.organize_no_messages)

        val start = kept.first().createdAt.toZoned()
        val end = kept.last().createdAt.toZoned()
        val content = buildString {
            appendLine("# ${title.ifBlank { labels.defaultTitle }}")
            appendLine()
            append("> " + String.format(locale, labels.messageCountFormat, kept.size))
            if (start.toLocalDate() == end.toLocalDate()) {
                append(" · ${dayFormat.format(start)} ${timeFormat.format(start)}-${timeFormat.format(end)}")
            } else {
                append(
                    " · " + String.format(
                        locale,
                        labels.timeRangeFormat,
                        "${dayFormat.format(start)} ${timeFormat.format(start)}",
                        "${dayFormat.format(end)} ${timeFormat.format(end)}",
                    ),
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
