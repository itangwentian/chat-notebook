package com.chatnotebook.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionMessageOrderTest {
    private fun message(id: String, createdAt: Long) = MessageRecord(
        id = id,
        sessionId = "s1",
        role = "user",
        rawContent = id,
        createdAt = createdAt,
        updatedAt = createdAt,
        processingStatus = "done",
    )

    @Test
    fun emptyOrderFallsBackToCreatedAtThenId() {
        val messages = listOf(
            message("b", 2),
            message("a", 2),
            message("c", 1),
        )
        assertEquals(listOf("c", "a", "b"), SessionMessageOrder.ordered(messages, emptyList()).map { it.id })
    }

    @Test
    fun orderOverridesTimeAndKeepsUnknownMessagesAppended() {
        val messages = listOf(
            message("a", 1),
            message("b", 2),
            message("c", 3),
            message("d", 4),
        )
        val ordered = SessionMessageOrder.ordered(messages, listOf("c", "a"))
        assertEquals(listOf("c", "a", "b", "d"), ordered.map { it.id })
    }

    @Test
    fun duplicateAndMissingIdsAreIgnored() {
        val messages = listOf(message("a", 1), message("b", 2))
        val ordered = SessionMessageOrder.ordered(
            messages,
            listOf("a", "a", "missing", "b"),
        )
        assertEquals(listOf("a", "b"), ordered.map { it.id })
    }

    @Test
    fun moveDownPlacesAfterTarget() {
        val messages = listOf(message("a", 1), message("b", 2), message("c", 3), message("d", 4))
        val moved = SessionMessageOrder.moved(messages, emptyList(), "a", "c")
        assertEquals(listOf("b", "c", "a", "d"), moved)
    }

    @Test
    fun moveUpPlacesBeforeTarget() {
        val messages = listOf(message("a", 1), message("b", 2), message("c", 3), message("d", 4))
        val moved = SessionMessageOrder.moved(messages, emptyList(), "d", "b")
        assertEquals(listOf("a", "d", "b", "c"), moved)
    }

    @Test fun crossDayOrderIsNormalizedByLocalDate() {
        val day = 86_400_000L
        val messages = listOf(
            message("today-b", day * 2 + 2),
            message("yesterday", day),
            message("today-a", day * 2 + 1),
        )

        // 即使顺序把今天的消息排到昨天之前，展示仍按日期分组，组内再应用顺序。
        val ordered = SessionMessageOrder.ordered(
            messages,
            listOf("today-b", "yesterday", "today-a"),
        )

        assertEquals(listOf("yesterday", "today-b", "today-a"), ordered.map { it.id })
    }

    @Test fun movingAcrossDaysReturnsNull() {
        val day = 86_400_000L
        val messages = listOf(
            message("today", day * 2 + 1),
            message("yesterday", day),
        )

        assertNull(SessionMessageOrder.moved(messages, emptyList(), "today", "yesterday"))
        assertNull(SessionMessageOrder.moved(messages, emptyList(), "yesterday", "today"))
    }

    @Test
    fun invalidMoveReturnsNull() {
        val messages = listOf(message("a", 1), message("b", 2))
        assertNull(SessionMessageOrder.moved(messages, emptyList(), "a", "a"))
        assertNull(SessionMessageOrder.moved(messages, emptyList(), "missing", "b"))
        assertNull(SessionMessageOrder.moved(messages, emptyList(), "a", "missing"))
    }
}