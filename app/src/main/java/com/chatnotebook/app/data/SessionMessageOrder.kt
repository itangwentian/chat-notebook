package com.chatnotebook.app.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 会话级消息展示顺序的唯一计算入口。
 *
 * 消息始终按本地日期分组展示，日期之间保持时间先后；[messageOrder] 只决定同一天内消息的相对顺序。
 * 未出现在顺序中（或顺序里含无效、重复 ID）的消息在同一天内按 `(createdAt, id)` 追加到末尾。
 */
object SessionMessageOrder {
    fun ordered(
        messages: List<MessageRecord>,
        messageOrder: List<String>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<MessageRecord> {
        if (messages.isEmpty()) return messages
        val byDay = LinkedHashMap<LocalDate, MutableList<MessageRecord>>()
        messages.forEach { message ->
            byDay.getOrPut(dayOf(message.createdAt, zone)) { mutableListOf() } += message
        }
        if (byDay.size == 1) return orderWithinDay(messages, messageOrder)
        val result = ArrayList<MessageRecord>(messages.size)
        byDay.keys.sorted().forEach { day ->
            result += orderWithinDay(byDay.getValue(day), messageOrder)
        }
        return result
    }

    /**
     * 把 [messageId] 移动到 [targetMessageId] 所在位置，返回移动后的完整顺序。
     *
     * 只允许同一天内的消息互相调整；跨日期时返回 null，调用方应放弃提交。
     * 向下移动时落在目标消息之后，向上移动时落在目标消息之前。
     */
    fun moved(
        messages: List<MessageRecord>,
        messageOrder: List<String>,
        messageId: String,
        targetMessageId: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<String>? {
        val byId = messages.associateBy { it.id }
        val dragged = byId[messageId] ?: return null
        val target = byId[targetMessageId] ?: return null
        if (dayOf(dragged.createdAt, zone) != dayOf(target.createdAt, zone)) return null
        val current = ordered(messages, messageOrder, zone).map { it.id }
        val from = current.indexOf(messageId)
        val targetIndex = current.indexOf(targetMessageId)
        if (from < 0 || targetIndex < 0 || from == targetIndex) return null
        val result = current.toMutableList()
        result.removeAt(from)
        // 移除后目标项的位置：向下移动时目标左移一位，插入下标仍为 targetIndex 即落在其后；
        // 向上移动时目标位置不变，插入 targetIndex 即落在其前。
        result.add(targetIndex.coerceIn(0, result.size), messageId)
        return result
    }

    private fun orderWithinDay(
        dayMessages: List<MessageRecord>,
        messageOrder: List<String>,
    ): List<MessageRecord> {
        if (messageOrder.isEmpty()) {
            return dayMessages.sortedWith(compareBy({ it.createdAt }, { it.id }))
        }
        val byId = dayMessages.associateBy { it.id }
        val ordered = ArrayList<MessageRecord>(dayMessages.size)
        val placed = HashSet<String>(dayMessages.size)
        messageOrder.forEach { id ->
            val message = byId[id] ?: return@forEach
            if (placed.add(id)) ordered += message
        }
        dayMessages.asSequence()
            .filter { it.id !in placed }
            .sortedWith(compareBy({ it.createdAt }, { it.id }))
            .forEach { ordered += it }
        return ordered
    }

    private fun dayOf(epochMillis: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
}