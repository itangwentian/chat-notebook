package com.chatnotebook.app.reminder

import com.chatnotebook.app.data.ReminderPreview
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderLockScreenLogicTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun at(text: String, target: ZoneId = zone): Long =
        LocalDateTime.parse(text).atZone(target).toInstant().toEpochMilli()

    private fun preview(id: String, triggerAt: Long) =
        ReminderPreview(id, "s-$id", null, triggerAt, "内容 $id", "会话 $id")

    @Test
    fun keepsLaterRemindersTodayBeyondThreeHours() {
        val now = at("2026-12-15T09:00")
        val reminder = preview("a", at("2026-12-15T20:00"))

        assertEquals(listOf("a"), windowPendingReminders(listOf(reminder), now, zone).map { it.id })
    }

    @Test
    fun showsNextDayReminderJustBeforeMidnight() {
        val now = at("2026-12-15T23:55")
        val reminder = preview("a", at("2026-12-16T00:01"))

        assertEquals(listOf("a"), windowPendingReminders(listOf(reminder), now, zone).map { it.id })
        assertTrue(isNextDay(reminder.triggerAt, now, zone))
    }

    @Test
    fun hidesNextDayMorningUntilItEntersWindow() {
        val reminder = preview("a", at("2026-12-16T09:00"))
        val evening = at("2026-12-15T20:00")
        val earlyMorning = at("2026-12-16T06:00")

        assertTrue(windowPendingReminders(listOf(reminder), evening, zone).isEmpty())
        assertEquals(listOf("a"), windowPendingReminders(listOf(reminder), earlyMorning, zone).map { it.id })
        assertFalse(isNextDay(reminder.triggerAt, earlyMorning, zone))
    }

    @Test
    fun threeHourBoundaryIsInclusive() {
        val now = at("2026-12-15T23:00")
        val inside = preview("inside", now + LOCK_SCREEN_WINDOW_MS)
        val outside = preview("outside", now + LOCK_SCREEN_WINDOW_MS + 1)

        assertEquals(
            listOf("inside"),
            windowPendingReminders(listOf(inside, outside), now, zone).map { it.id },
        )
    }

    @Test
    fun excludesRemindersAlreadyDue() {
        val now = at("2026-12-15T12:00")
        val past = preview("past", now - 1)
        val nowReminder = preview("now", now)

        assertTrue(windowPendingReminders(listOf(past, nowReminder), now, zone).isEmpty())
    }

    @Test
    fun midnightReminderBelongsToNewDay() {
        val midnight = at("2026-12-16T00:00")
        val beforeMidnight = at("2026-12-15T23:59:59")
        val afterMidnight = midnight + 1

        assertTrue(isNextDay(midnight, beforeMidnight, zone))
        assertFalse(isNextDay(midnight, afterMidnight, zone))
        assertEquals(
            listOf("a"),
            windowPendingReminders(listOf(preview("a", midnight)), beforeMidnight, zone).map { it.id },
        )
        // 零点过后它归入新的一天，到点即失效，不再出现在窗口中。
        assertTrue(windowPendingReminders(listOf(preview("a", midnight)), afterMidnight, zone).isEmpty())
    }

    @Test
    fun shortDaylightSavingDayStillScreensWholeLocalDay() {
        val newYork = ZoneId.of("America/New_York")
        val now = at("2026-03-08T00:10", newYork)
        val reminder = preview("a", at("2026-03-08T23:00", newYork))

        assertEquals(
            Duration.ofHours(23).toMillis(),
            nextDayStartOf(now, newYork) - dayStartOf(now, newYork),
        )
        assertEquals(listOf("a"), windowPendingReminders(listOf(reminder), now, newYork).map { it.id })
    }

    @Test
    fun longDaylightSavingDayStillScreensWholeLocalDay() {
        val newYork = ZoneId.of("America/New_York")
        val now = at("2026-11-01T00:10", newYork)
        val reminder = preview("a", at("2026-11-01T23:00", newYork))

        assertEquals(
            Duration.ofHours(25).toMillis(),
            nextDayStartOf(now, newYork) - dayStartOf(now, newYork),
        )
        assertEquals(listOf("a"), windowPendingReminders(listOf(reminder), now, newYork).map { it.id })
    }

    @Test
    fun rotationWrapsAndFallsBackToFirst() {
        val ordered = listOf(
            preview("a", at("2026-12-15T10:00")),
            preview("b", at("2026-12-15T11:00")),
            preview("c", at("2026-12-15T12:00")),
        )

        assertEquals("b", nextReminderId(ordered, "a"))
        assertEquals("c", nextReminderId(ordered, "b"))
        assertEquals("a", nextReminderId(ordered, "c"))
        assertEquals("a", nextReminderId(ordered, "missing"))
        assertEquals("a", nextReminderId(ordered, null))
        assertNull(nextReminderId(emptyList(), "a"))
    }

    @Test
    fun replacementPrefersLaterReminderThenFallsBackToFirst() {
        val ordered = listOf(
            preview("a", at("2026-12-15T10:00")),
            preview("b", at("2026-12-15T11:00")),
            preview("c", at("2026-12-15T12:00")),
        )

        assertEquals("b", replacementReminderId(ordered, at("2026-12-15T10:00")))
        assertEquals("a", replacementReminderId(ordered, at("2026-12-15T12:00")))
        assertEquals("a", replacementReminderId(ordered, null))
        assertNull(replacementReminderId(emptyList(), null))
    }

    @Test
    fun nextSyncUsesWindowEntryWhenWindowIsEmpty() {
        val now = at("2026-12-15T20:00")
        val reminder = preview("a", at("2026-12-16T09:00"))

        assertEquals(at("2026-12-16T06:00"), nextSyncAt(listOf(reminder), now, zone))
    }

    @Test
    fun nextSyncUsesNextMidnightWhenWindowIsNotEmpty() {
        val now = at("2026-12-15T09:00")
        val reminder = preview("a", at("2026-12-15T20:00"))

        assertEquals(
            at("2026-12-16T00:00") + LOCK_SCREEN_MIDNIGHT_DELAY_MS,
            nextSyncAt(listOf(reminder), now, zone),
        )
    }

    @Test
    fun nextSyncTakesEarlierOfMidnightAndWindowEntry() {
        val now = at("2026-12-15T20:00")
        val reminders = listOf(
            preview("today", at("2026-12-15T21:00")),
            preview("tomorrow", at("2026-12-16T09:00")),
        )

        assertEquals(
            at("2026-12-16T00:00") + LOCK_SCREEN_MIDNIGHT_DELAY_MS,
            nextSyncAt(reminders, now, zone),
        )
    }

    @Test
    fun nextSyncIsNullWithoutFutureReminders() {
        val now = at("2026-12-15T20:00")

        assertNull(nextSyncAt(emptyList(), now, zone))
        assertNull(nextSyncAt(listOf(preview("past", now - 1)), now, zone))
    }

    @Test
    fun nextSyncIsAlwaysInTheFuture() {
        val cases = listOf(
            at("2026-12-15T20:00") to listOf(preview("a", at("2026-12-16T09:00"))),
            at("2026-12-15T09:00") to listOf(preview("a", at("2026-12-15T20:00"))),
            at("2026-12-15T23:59:59") to listOf(preview("a", at("2026-12-16T00:00"))),
        )

        cases.forEach { (now, reminders) ->
            val result = nextSyncAt(reminders, now, zone)
            assertTrue(result != null && result > now)
        }
    }

    @Test
    fun planHandlesBlockedMissingDirectoryAndEmptyWindow() {
        val now = at("2026-12-15T20:00")
        val reminders = listOf(preview("a", at("2026-12-16T09:00")))

        assertEquals(LockScreenPlan(false, null), lockScreenPlan(reminders, blocked = true, now = now, zone = zone))
        assertEquals(LockScreenPlan(false, null), lockScreenPlan(null, blocked = false, now = now, zone = zone))
        assertEquals(
            LockScreenPlan(show = false, nextSyncAt = at("2026-12-16T06:00")),
            lockScreenPlan(reminders, blocked = false, now = now, zone = zone),
        )
        assertEquals(
            LockScreenPlan(show = true, nextSyncAt = at("2026-12-16T00:00") + LOCK_SCREEN_MIDNIGHT_DELAY_MS),
            lockScreenPlan(
                listOf(preview("b", at("2026-12-15T21:00"))),
                blocked = false,
                now = now,
                zone = zone,
            ),
        )
    }

    @Test
    fun timezoneChangeRescreensReminders() {
        // 同一时刻：上海为 23:00，伦敦为 15:00；提醒在 22:00Z，即上海次日 06:00。
        val now = at("2026-12-15T15:00", ZoneId.of("UTC"))
        val reminder = preview("a", at("2026-12-15T22:00", ZoneId.of("UTC")))

        assertTrue(windowPendingReminders(listOf(reminder), now, ZoneId.of("Asia/Shanghai")).isEmpty())
        assertEquals(
            listOf("a"),
            windowPendingReminders(listOf(reminder), now, ZoneId.of("UTC")).map { it.id },
        )
    }
}
