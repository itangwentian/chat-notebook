package com.chatnotebook.app.data

import java.io.IOException

internal class SessionAttachmentCleanupException(
    val failures: Map<String, Exception>,
    message: String = "对话已删除，${failures.size} 个附件清理失败",
) : IOException(message) {
    init {
        failures.values.forEach(::addSuppressed)
    }
}

internal fun unusedSessionAttachmentPaths(
    deletedMessages: List<MessageRecord>,
    remainingRecords: RecordPayload,
): Set<String> {
    val remainingPaths = referencedAttachmentPaths(remainingRecords)
    return deletedMessages.asSequence()
        .flatMap { it.attachments.asSequence() }
        .map { it.relativePath }
        .filterNot { it in remainingPaths }
        .toSet()
}

/**
 * 仍被未删除对话中未删除消息引用的附件相对路径。
 * 已软删除的消息不再显示为气泡，因此不再计为引用。
 */
internal fun referencedAttachmentPaths(records: RecordPayload): Set<String> {
    val activeSessionIds = records.sessions.asSequence()
        .filterNot { it.isDeleted }
        .map { it.id }
        .toSet()
    return records.messages.asSequence()
        .filter { !it.isDeleted && it.sessionId in activeSessionIds }
        .flatMap { it.attachments.asSequence() }
        .map { it.relativePath }
        .toSet()
}
