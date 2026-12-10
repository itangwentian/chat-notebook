package com.chatnotebook.app.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Builds the chronological transcript and turns it into one stored document. */
class SessionDocumentService(
    private val now: () -> Long = System::currentTimeMillis,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val labels: DocumentLabels = DocumentLabels(),
    private val locale: Locale = Locale.CHINA,
) {
    private val timeFormat = DateTimeFormatter.ofPattern(labels.transcriptTimePattern, locale)

    fun transcript(
        messages: List<MessageRecord>,
        formats: Map<String, BubbleFormat> = emptyMap(),
        messageOrder: List<String> = emptyList(),
    ): String = SessionMessageOrder.ordered(messages, messageOrder, zoneId)
        .mapNotNull { message ->
            val content = message.toMarkdown(formats).trim()
            if (content.isEmpty()) return@mapNotNull null
            val time = timeFormat.format(Instant.ofEpochMilli(message.createdAt).atZone(zoneId))
            "[$time] ${rolePrefix(message.role)}$content"
        }
        .joinToString("\n")

    fun generateLocal(
        session: SessionRecord,
        messages: List<MessageRecord>,
        formats: Map<String, BubbleFormat> = emptyMap(),
    ): SessionDocumentRecord {
        val local = LocalSessionDocumentComposer(zoneId, labels, locale)
            .compose(session.title, messages, formats, session.messageOrder)
        return SessionDocumentRecord(
            sessionId = session.id,
            content = local.content,
            messageCount = local.messageCount,
            generatedAt = now(),
            modelSnapshot = LOCAL_ORGANIZE_SNAPSHOT,
        )
    }

    /** User messages carry no role prefix; only assistant and system keep one. */
    private fun rolePrefix(role: String): String = when (role) {
        "assistant" -> labels.assistantLabel + labels.roleSeparator
        "system" -> labels.systemLabel + labels.roleSeparator
        else -> ""
    }
}
