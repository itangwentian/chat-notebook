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
    // 并发编辑之外，版本向量相同但摘要不同也会走到这里，同样按并集合并收口。
    val order = compareVersions(first.entry.versions, second.entry.versions)
    require(order == VersionOrder.Concurrent || order == VersionOrder.Equal)

    if (first.conversation == null || second.conversation == null) return resolveDeleteConflict(first, second)
    return mergeDivergent(first, second)
}

/**
 * 基础版恢复合并：两端都有内容时按并集合并，供常规同步异常时的兜底使用。
 * 与 [resolveConflict] 不同，这里不要求两端版本向量存在并发或相同关系，
 * 只要任一端仍有内容就保留并合并，避免回退同步丢失数据。
 */
internal fun mergeDivergent(first: ConversationRevision, second: ConversationRevision): ConversationRevision {
    require(first.entry.id == second.entry.id)
    val firstNote = checkNotNull(first.conversation) { "基础版合并要求两端都有会话内容" }
    val secondNote = checkNotNull(second.conversation) { "基础版合并要求两端都有会话内容" }
    val merged = mergeConversations(firstNote, secondNote)
    var joined = mergeVersions(first.entry.versions, second.entry.versions)
    // 版本向量相同却内容不同时，合并结果必须推进一个版本：
    // 否则服务端认为没有新的修订而拒绝写入，导致反复冲突、同步始终不收敛。
    if (compareVersions(first.entry.versions, second.entry.versions) == VersionOrder.Equal) {
        joined = advanceVersion(joined)
    }
    val entry = SyncManifestEntry(
        merged.id,
        merged.digest(),
        joined,
        minOf(first.entry.author, second.entry.author),
    )
    return ConversationRevision(entry, merged)
}

/** 服务端投影写入使用的伪作者；推进版本时应避开它。 */
private const val PROJECTION_AUTHOR = ":server-projection"

/** 在版本向量相同时确定性地推进一个普通版本号，使两端各自计算得到同一结果。 */
private fun advanceVersion(versions: Map<String, Long>): Map<String, Long> {
    val key = versions.keys.filter { it != PROJECTION_AUTHOR }.minOrNull() ?: return versions
    return versions + (key to (versions.getValue(key) + 1))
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
        // 手动顺序跟随更新时间较新的会话；新并入且未列出的消息由展示顺序函数按时间追加。
        messageOrder = primary.messageOrder,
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
private fun mergedMessage(mine: SyncMessage, other: SyncMessage): SyncMessage {
    if (mine.isDeleted == other.isDeleted) return newerMessage(mine, other)
    val deleted = if (mine.isDeleted) mine else other
    val alive = if (mine.isDeleted) other else mine
    // 同步时已删除消息只带墓碑；合并仍以删除为准，但保留未删除一方的正文与附件。
    return if (deleted.rawContent.isEmpty() && deleted.currentContent.isEmpty()) {
        deleted.copy(
            rawContent = alive.rawContent,
            currentContent = alive.currentContent,
            formatSegments = alive.formatSegments,
            attachments = alive.attachments,
            linkCard = alive.linkCard,
        )
    } else {
        deleted
    }
}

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