package com.chatnotebook.app.data.sync

import com.chatnotebook.app.data.EditRecord
import com.chatnotebook.app.data.MessageMergeRecord
import com.chatnotebook.app.data.QuoteRecord
import com.chatnotebook.app.data.REMINDER_CANCELLED
import com.chatnotebook.app.data.REMINDER_FIRED
import com.chatnotebook.app.data.ReminderRecord
import com.chatnotebook.app.data.SessionDocumentRecord
import kotlinx.serialization.encodeToString

internal data class ConversationRevision(val entry: SyncManifestEntry, val conversation: SyncConversation?) {
    init {
        require(conversation == null || conversation.id == entry.id) { "同步对话标识不一致" }
        require(conversation?.digest() == entry.digest) { "同步对话摘要不一致" }
    }
}

/**
 * 冲突解法：一端已删除对话时删除优先，不再保留编辑副本；
 * 两端都有内容时按并集合并为一个对话。
 */
internal fun resolveConflict(first: ConversationRevision, second: ConversationRevision): ConversationRevision {
    require(first.entry.id == second.entry.id && first.entry.digest != second.entry.digest)
    require(compareVersions(first.entry.versions, second.entry.versions) == VersionOrder.Concurrent)

    val firstNote = first.conversation
    val secondNote = second.conversation
    if (firstNote == null || secondNote == null) return resolveDeleteConflict(first, second)

    val merged = mergeConversations(firstNote, secondNote)
    val joined = mergeVersions(first.entry.versions, second.entry.versions)
    val entry = SyncManifestEntry(
        merged.id,
        merged.digest(),
        joined,
        minOf(first.entry.author, second.entry.author),
    )
    return ConversationRevision(entry, merged)
}

/** 并集合并：两端各自计算必须得到同一结果，因此所有规则都与入参顺序无关。 */
private fun mergeConversations(first: SyncConversation, second: SyncConversation): SyncConversation {
    val (primary, secondary) = if (preferredFirst(first, second)) first to second else second to first
    return SyncConversation(
        id = primary.id,
        title = primary.title,
        createdAt = minOf(first.createdAt, second.createdAt),
        updatedAt = maxOf(first.updatedAt, second.updatedAt),
        messages = mergeUnion(primary.messages, secondary.messages, SyncMessage::id, ::mergedMessage),
        editHistory = mergeUnion(
            primary.editHistory,
            secondary.editHistory,
            { Triple(it.messageId, it.fromVersion, it.toVersion) },
            ::newerEdit,
        ),
        quotes = mergeUnion(primary.quotes, secondary.quotes, QuoteRecord::messageId) { mine, _ -> mine },
        reactions = mergeUnion(primary.reactions, secondary.reactions, { it.messageId to it.emoji }) { mine, _ -> mine },
        mergeRelations = mergeUnion(
            primary.mergeRelations,
            secondary.mergeRelations,
            { syncJson.encodeToString(it) },
        ) { mine, _ -> mine },
        messageMerges = mergeUnion(primary.messageMerges, secondary.messageMerges, MessageMergeRecord::messageId) { mine, _ -> mine },
        document = newerDocument(primary.document, secondary.document),
        reminders = mergeUnion(primary.reminders, secondary.reminders, ReminderRecord::id, ::newerReminder),
    ).canonical()
}

/** “首选会话”用于没有独立时间戳的字段：更新时间较新者，相同时比较内容摘要。 */
private fun preferredFirst(first: SyncConversation, second: SyncConversation): Boolean = when {
    first.updatedAt != second.updatedAt -> first.updatedAt > second.updatedAt
    else -> first.digest() <= second.digest()
}

private fun <T, K> mergeUnion(primary: List<T>, secondary: List<T>, key: (T) -> K, prefer: (T, T) -> T): List<T> {
    val merged = LinkedHashMap<K, T>()
    for (item in secondary) merged[key(item)] = item
    for (item in primary) {
        val existing = merged[key(item)]
        merged[key(item)] = if (existing == null) item else prefer(item, existing)
    }
    return merged.values.toList()
}

/**
 * 消息合并以删除为准：任一端已删除的消息不会被另一端的旧副本恢复，
 * 也不再比较设备时间，避免时间较快的设备把已删消息并集回来。
 */
private fun mergedMessage(mine: SyncMessage, other: SyncMessage): SyncMessage =
    if (mine.isDeleted != other.isDeleted) {
        if (mine.isDeleted) mine else other
    } else newerMessage(mine, other)

private fun newerMessage(mine: SyncMessage, other: SyncMessage): SyncMessage = when {
    mine.updatedAt != other.updatedAt -> if (mine.updatedAt > other.updatedAt) mine else other
    mine.contentVersion != other.contentVersion -> if (mine.contentVersion > other.contentVersion) mine else other
    syncJson.encodeToString(mine) >= syncJson.encodeToString(other) -> mine
    else -> other
}

private fun newerEdit(mine: EditRecord, other: EditRecord): EditRecord = when {
    mine.editedAt != other.editedAt -> if (mine.editedAt > other.editedAt) mine else other
    syncJson.encodeToString(mine) >= syncJson.encodeToString(other) -> mine
    else -> other
}

private fun newerReminder(mine: ReminderRecord, other: ReminderRecord): ReminderRecord {
    val mineTerminal = mine.status == REMINDER_FIRED || mine.status == REMINDER_CANCELLED
    val otherTerminal = other.status == REMINDER_FIRED || other.status == REMINDER_CANCELLED
    return when {
        mine.updatedAt != other.updatedAt -> if (mine.updatedAt > other.updatedAt) mine else other
        mineTerminal != otherTerminal -> if (mineTerminal) mine else other
        syncJson.encodeToString(mine) >= syncJson.encodeToString(other) -> mine
        else -> other
    }
}

private fun newerDocument(first: SessionDocumentRecord?, second: SessionDocumentRecord?): SessionDocumentRecord? = when {
    first == null -> second
    second == null -> first
    first.generatedAt != second.generatedAt -> if (first.generatedAt > second.generatedAt) first else second
    syncJson.encodeToString(first) >= syncJson.encodeToString(second) -> first
    else -> second
}

/** 删除优先：一端已删除对话时，直接同步墓碑，不把对端内容另存为副本。 */
private fun resolveDeleteConflict(first: ConversationRevision, second: ConversationRevision): ConversationRevision {
    val tombstone = if (first.conversation == null) first else second
    val joined = mergeVersions(first.entry.versions, second.entry.versions)
    val author = minOf(first.entry.author, second.entry.author)
    return ConversationRevision(tombstone.entry.copy(versions = joined, author = author), null)
}