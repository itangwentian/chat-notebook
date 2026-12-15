package com.chatnotebook.app.reminder

import com.chatnotebook.app.data.ReminderPreview
import java.time.Instant
import java.time.ZoneId

/** 锁屏展示窗口长度：未来 3 小时。固定取舍，不提供设置项。 */
const val LOCK_SCREEN_WINDOW_MS = 3 * 60 * 60 * 1000L

/** 零点后延迟 3 秒唤醒，避开系统时间正好停在零点时的重复触发。 */
internal const val LOCK_SCREEN_MIDNIGHT_DELAY_MS = 3_000L

/** 唤醒时间不晚于该间隔时向后顺延，避免闹钟落在过去立即重复触发。 */
internal const val LOCK_SCREEN_MIN_SYNC_DELAY_MS = 1_000L

/** 当前本地日期的零点。 */
internal fun dayStartOf(now: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

/** 次日零点；按 `LocalDate` 逐日推进，夏令时 23/25 小时的一天也正确。 */
internal fun nextDayStartOf(now: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1)
        .atStartOfDay(zone).toInstant().toEpochMilli()

/** 展示窗口上界：`max(次日零点, 当前时间 + 3 小时)`。 */
internal fun windowUpperBound(now: Long, zone: ZoneId): Long =
    maxOf(nextDayStartOf(now, zone), now + LOCK_SCREEN_WINDOW_MS)

/**
 * 窗口内待触发提醒：`now < triggerAt <= max(次日零点, now + 3h)`。
 * 当天较晚的提醒不受 3 小时限制，次日凌晨的提醒在 23:55 也能进入窗口。
 */
fun windowPendingReminders(
    reminders: List<ReminderPreview>,
    now: Long,
    zone: ZoneId,
): List<ReminderPreview> {
    val upper = windowUpperBound(now, zone)
    return reminders
        .filter { it.triggerAt > now && it.triggerAt <= upper }
        .sortedWith(compareBy({ it.triggerAt }, { it.id }))
}

/** 触发时间是否属于次日；用于决定是否加“明日”标识。 */
fun isNextDay(triggerAt: Long, now: Long, zone: ZoneId): Boolean =
    triggerAt >= nextDayStartOf(now, zone)

/**
 * 轮换的下一条：按 [ordered] 的顺序取当前提醒的下一条，末尾回到第一条；
 * 当前提醒不在列表里（或没有当前提醒）时取第一条。
 */
fun nextReminderId(ordered: List<ReminderPreview>, currentId: String?): String? {
    if (ordered.isEmpty()) return null
    val index = ordered.indexOfFirst { it.id == currentId }
    return if (index < 0) ordered.first().id else ordered[(index + 1) % ordered.size].id
}

/**
 * 当前展示的提醒失效后的替换：取触发时间晚于 [afterTriggerAt] 的第一条，
 * 没有更晚的则回到第一条；窗口为空时返回 null。
 */
fun replacementReminderId(ordered: List<ReminderPreview>, afterTriggerAt: Long?): String? {
    if (ordered.isEmpty()) return null
    if (afterTriggerAt == null) return ordered.first().id
    return (ordered.firstOrNull { it.triggerAt > afterTriggerAt } ?: ordered.first()).id
}

/**
 * 下一次需要重新评估窗口的时刻，取以下两者中较早的一个：
 * - 窗口非空时的下一次本地零点 + 3 秒，用于去掉“明日”标识并重算窗口；
 * - 窗口外最早一条提醒的 `triggerAt - 3h`，即它进入窗口的时刻。
 * 两者都不存在时返回 null；结果不晚于 `now + 1s` 时回落到 `now + 1s`。
 */
fun nextSyncAt(reminders: List<ReminderPreview>, now: Long, zone: ZoneId): Long? {
    val upper = windowUpperBound(now, zone)
    val window = windowPendingReminders(reminders, now, zone)
    var candidate: Long? = null
    if (window.isNotEmpty()) candidate = nextDayStartOf(now, zone) + LOCK_SCREEN_MIDNIGHT_DELAY_MS
    val outside = reminders.filter { it.triggerAt > upper }.minOfOrNull { it.triggerAt }
    if (outside != null) {
        val enter = outside - LOCK_SCREEN_WINDOW_MS
        candidate = candidate?.let { minOf(it, enter) } ?: enter
    }
    val result = candidate ?: return null
    return maxOf(result, now + LOCK_SCREEN_MIN_SYNC_DELAY_MS)
}

/** 锁屏展示计划：是否展示，以及下一次需要重新评估的时间。 */
data class LockScreenPlan(val show: Boolean, val nextSyncAt: Long?)

/**
 * 由偏好开关、隐私同意、通知可用性与记录目录共同决定展示计划。
 * [reminders] 为 null 表示记录目录不可用，此时不展示也不安排唤醒。
 */
fun lockScreenPlan(
    reminders: List<ReminderPreview>?,
    blocked: Boolean,
    now: Long,
    zone: ZoneId,
): LockScreenPlan {
    if (blocked || reminders == null) return LockScreenPlan(show = false, nextSyncAt = null)
    val window = windowPendingReminders(reminders, now, zone)
    return LockScreenPlan(show = window.isNotEmpty(), nextSyncAt = nextSyncAt(reminders, now, zone))
}
