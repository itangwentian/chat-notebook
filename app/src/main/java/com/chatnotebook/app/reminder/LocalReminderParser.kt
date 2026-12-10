package com.chatnotebook.app.reminder

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 本地解析得到的提醒时间与原文片段。 */
data class DetectedReminder(val triggerAt: Long, val phrase: String)

/**
 * 从消息文本中识别常见中文、英文与日文日程表达。纯本地规则，不访问网络。
 */
object LocalReminderParser {
    const val MAX_DELAY_MS = 365L * 24 * 60 * 60 * 1_000
    private const val PERIOD_PATTERN = "凌晨|早上|上午|中午|下午|傍晚|晚上"
    private val RELATIVE = Regex("""(\d{1,4}|[零一二两三四五六七八九十]{1,3})\s*(分钟|分|小时|钟头|天)\s*后""")
    private val RELATIVE_DAY = Regex("""大后天|后天|明天|明日|今天|今日""")
    private val WEEKDAY = Regex("""(?:周|星期|礼拜)([一二三四五六日天1-7])""")
    private val MONTH_DAY = Regex("""(?:(\d{4})年)?(\d{1,2})月(\d{1,2})(?:日|号)""")
    private val COLON_TIME = Regex("""($PERIOD_PATTERN)?\s*(\d{1,2}):(\d{2})(?!\d)""")
    private val POINT_TIME = Regex(
        """($PERIOD_PATTERN)?\s*(\d{1,2}|[零一二两三四五六七八九十]{1,3})\s*点\s*(?:(半)|(\d{1,2})\s*分?)?""",
    )

    private val EN_RELATIVE = Regex(
        """\bin\s+(\d{1,4})\s*(minutes?|mins?|hours?|hrs?|days?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val JA_RELATIVE = Regex("""(\d{1,4})\s*(分|時間|日)\s*後""")
    private val EN_RELATIVE_DAY = Regex(
        """\b(day after tomorrow|tomorrow|tonight|today)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val JA_RELATIVE_DAY = Regex("""明後日|明日|あした|あす|今日|今夜""")
    private val EN_WEEKDAY = Regex(
        """\b(next\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val JA_WEEKDAY = Regex("""(来週)?\s*(月|火|水|木|金|土|日)曜(?:日)?""")
    private val EN_CLOCK = Regex(
        """\b(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val EN_AT_CLOCK = Regex("""\bat\s+(\d{1,2}):(\d{2})\b""", RegexOption.IGNORE_CASE)
    private val EN_SPECIAL_TIME = Regex("""\b(noon|midnight)\b""", RegexOption.IGNORE_CASE)
    private val JA_CLOCK = Regex("""(午前|午後|深夜)?\s*(\d{1,2})\s*時\s*(?:半|(\d{1,2})\s*分)?""")
    private val JA_COLON = Regex("""(午前|午後)?\s*(\d{1,2}):(\d{2})""")

    fun detect(
        content: String,
        sentAt: Long,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): DetectedReminder? {
        if (content.isBlank()) return null
        val text = normalize(content)
        parseRelative(text, sentAt, now, zone)?.let { return it }

        val rule = findDate(text)
        val foundTime = findTime(text)
        val time = foundTime?.value ?: rule?.fallbackTime ?: return null
        val sentDate = instantDate(sentAt, zone)
        val date = if (rule == null) {
            val today = LocalDateTime.of(sentDate, time).atZone(zone).toInstant().toEpochMilli()
            if (today > now) sentDate else sentDate.plusDays(1)
        } else {
            resolveDate(rule, time, sentDate, now, zone) ?: return null
        }
        val triggerAt = LocalDateTime.of(date, time)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
        if (!inRange(triggerAt, now)) return null

        val ranges = listOfNotNull(rule?.range, foundTime?.range)
        val phraseStart = ranges.minOf { it.first }
        val phraseEnd = ranges.maxOf { it.last }
        return DetectedReminder(triggerAt, text.substring(phraseStart, phraseEnd + 1).trim())
    }

    private fun parseRelative(text: String, sentAt: Long, now: Long, zone: ZoneId): DetectedReminder? {
        val candidates = listOfNotNull(
            relativeResult(RELATIVE.find(text), sentAt, now, zone) { match ->
                parseCount(match.groupValues[1])?.let { count ->
                    val unit = match.groupValues[2]
                    when (unit) {
                        "分钟", "分" -> count * 60_000L
                        "小时", "钟头" -> count * 60L * 60_000L
                        else -> -1L
                    } to count
                }
            },
            relativeResult(EN_RELATIVE.find(text), sentAt, now, zone) { match ->
                match.groupValues[1].toIntOrNull()?.let { count ->
                    val unit = match.groupValues[2].lowercase()
                    when {
                        unit.startsWith("min") -> count * 60_000L to count
                        unit.startsWith("h") -> count * 60L * 60_000L to count
                        else -> -1L to count
                    }
                }
            },
            relativeResult(JA_RELATIVE.find(text), sentAt, now, zone) { match ->
                match.groupValues[1].toIntOrNull()?.let { count ->
                    when (match.groupValues[2]) {
                        "分" -> count * 60_000L to count
                        "時間" -> count * 60L * 60_000L to count
                        else -> -1L to count
                    }
                }
            },
        ).minByOrNull { it.phraseStart } ?: return null
        return candidates.reminder
    }

    private data class PhraseReminder(val phraseStart: Int, val reminder: DetectedReminder)

    private inline fun relativeResult(
        match: MatchResult?,
        sentAt: Long,
        now: Long,
        zone: ZoneId,
        amount: (MatchResult) -> Pair<Long, Int>?,
    ): PhraseReminder? {
        match ?: return null
        val (unitMillis, count) = amount(match) ?: return null
        if (count <= 0) return null
        val triggerAt = if (unitMillis >= 0) {
            sentAt + unitMillis
        } else {
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(sentAt), zone)
                .plusDays(count.toLong())
                .toInstant()
                .toEpochMilli()
        }
        if (!inRange(triggerAt, now)) return null
        return PhraseReminder(match.range.first, DetectedReminder(triggerAt, match.value.trim()))
    }

    private fun findTime(text: String): TimeMatch? {
        val colon = COLON_TIME.find(text)?.let { match ->
            val hour = match.groupValues[2].toIntOrNull() ?: return@let null
            val minute = match.groupValues[3].toIntOrNull() ?: return@let null
            val normalizedHour = normalizeHour(hour, match.groupValues[1]) ?: return@let null
            if (minute !in 0..59) return@let null
            TimeMatch(LocalTime.of(normalizedHour, minute), match.range)
        }
        val point = POINT_TIME.find(text)?.let { match ->
            val hour = parseCount(match.groupValues[2]) ?: return@let null
            val normalizedHour = normalizeHour(hour, match.groupValues[1]) ?: return@let null
            val minute = when {
                match.groupValues[3] == "半" -> 30
                match.groupValues[4].isNotEmpty() -> match.groupValues[4].toIntOrNull() ?: return@let null
                else -> 0
            }
            if (minute !in 0..59) return@let null
            TimeMatch(LocalTime.of(normalizedHour, minute), match.range)
        }
        val englishClock = EN_CLOCK.find(text)?.let { match ->
            var hour = match.groupValues[1].toIntOrNull() ?: return@let null
            val minute = match.groupValues[2].ifEmpty { "0" }.toIntOrNull() ?: return@let null
            if (hour !in 1..12 || minute !in 0..59) return@let null
            val pm = match.groupValues[3].lowercase().replace(".", "").startsWith("p")
            hour = when {
                pm && hour < 12 -> hour + 12
                !pm && hour == 12 -> 0
                else -> hour
            }
            TimeMatch(LocalTime.of(hour, minute), match.range)
        }
        val englishAtClock = EN_AT_CLOCK.find(text)?.let { match ->
            val hour = match.groupValues[1].toIntOrNull() ?: return@let null
            val minute = match.groupValues[2].toIntOrNull() ?: return@let null
            if (hour !in 0..23 || minute !in 0..59) return@let null
            TimeMatch(LocalTime.of(hour, minute), match.range)
        }
        val englishSpecial = EN_SPECIAL_TIME.find(text)?.let { match ->
            val time = if (match.groupValues[1].lowercase() == "noon") LocalTime.NOON else LocalTime.MIDNIGHT
            TimeMatch(time, match.range)
        }
        val japaneseClock = JA_CLOCK.find(text)?.let { match ->
            val hour = match.groupValues[2].toIntOrNull() ?: return@let null
            val normalizedHour = normalizeJapaneseHour(hour, match.groupValues[1]) ?: return@let null
            val minute = when {
                match.value.contains("半") -> 30
                match.groupValues[3].isNotEmpty() -> match.groupValues[3].toIntOrNull() ?: return@let null
                else -> 0
            }
            if (minute !in 0..59) return@let null
            TimeMatch(LocalTime.of(normalizedHour, minute), match.range)
        }
        val japaneseColon = JA_COLON.find(text)?.let { match ->
            val hour = match.groupValues[2].toIntOrNull() ?: return@let null
            val normalizedHour = normalizeJapaneseHour(hour, match.groupValues[1]) ?: return@let null
            val minute = match.groupValues[3].toIntOrNull() ?: return@let null
            if (minute !in 0..59) return@let null
            TimeMatch(LocalTime.of(normalizedHour, minute), match.range)
        }
        return listOfNotNull(colon, point, englishClock, englishAtClock, englishSpecial, japaneseClock, japaneseColon)
            .minByOrNull { it.range.first }
    }

    private fun findDate(text: String): DateRule? {
        val relative = listOfNotNull(
            RELATIVE_DAY.find(text)?.let { match ->
                val days = when (match.value) {
                    "大后天" -> 3L
                    "后天" -> 2L
                    "明天", "明日" -> 1L
                    else -> 0L
                }
                RelativeDayRule(days, match.range)
            },
            EN_RELATIVE_DAY.find(text)?.let { match ->
                val value = match.groupValues[1].lowercase()
                val days = when (value) {
                    "day after tomorrow" -> 2L
                    "tomorrow" -> 1L
                    else -> 0L
                }
                val fallback = if (value == "tonight") LocalTime.of(20, 0) else null
                RelativeDayRule(days, match.range, fallback)
            },
            JA_RELATIVE_DAY.find(text)?.let { match ->
                val days = when (match.value) {
                    "明後日" -> 2L
                    "明日", "あした", "あす" -> 1L
                    else -> 0L
                }
                val fallback = if (match.value == "今夜") LocalTime.of(20, 0) else null
                RelativeDayRule(days, match.range, fallback)
            },
        ).minByOrNull { it.range.first }
        val weekday = WEEKDAY.find(text)?.let { match ->
            val target = weekdayValue(match.groupValues[1]) ?: return@let null
            WeekdayRule(target, match.range)
        }
        val englishWeekday = EN_WEEKDAY.find(text)?.let { match ->
            val target = englishWeekday(match.groupValues[2]) ?: return@let null
            WeekdayRule(target, match.range, strictAfterToday = match.groupValues[1].isNotBlank())
        }
        val japaneseWeekday = JA_WEEKDAY.find(text)?.let { match ->
            val target = weekdayValue(match.groupValues[2]) ?: return@let null
            WeekdayRule(target, match.range, strictAfterToday = match.groupValues[1].isNotEmpty())
        }
        val monthDay = MONTH_DAY.find(text)?.let { match ->
            val month = match.groupValues[2].toIntOrNull() ?: return@let null
            val day = match.groupValues[3].toIntOrNull() ?: return@let null
            if (month !in 1..12 || day !in 1..31) return@let null
            MonthDayRule(
                year = match.groupValues[1].toIntOrNull(),
                month = month,
                day = day,
                range = match.range,
            )
        }
        return listOfNotNull(relative, weekday, englishWeekday, japaneseWeekday, monthDay)
            .minByOrNull { it.range.first }
    }

    private fun resolveDate(
        rule: DateRule,
        time: LocalTime,
        sentDate: LocalDate,
        now: Long,
        zone: ZoneId,
    ): LocalDate? = when (rule) {
        is RelativeDayRule -> sentDate.plusDays(rule.days)
        is WeekdayRule -> {
            val base = if (rule.strictAfterToday) {
                // “next Monday / 来週月曜日”按下一周计算：先到下周周一，再加星期偏移。
                val nextMonday = sentDate.plusDays((8 - sentDate.dayOfWeek.value).toLong())
                nextMonday.plusDays((rule.dayOfWeek - 1).toLong())
            } else {
                val ahead = (rule.dayOfWeek - sentDate.dayOfWeek.value + 7) % 7
                sentDate.plusDays(ahead.toLong())
            }
            if (LocalDateTime.of(base, time).atZone(zone).toInstant().toEpochMilli() > now) {
                base
            } else {
                base.plusWeeks(1)
            }
        }
        is MonthDayRule -> {
            val year = rule.year ?: sentDate.year
            val base = try {
                LocalDate.of(year, rule.month, rule.day)
            } catch (_: DateTimeException) {
                return null
            }
            if (LocalDateTime.of(base, time).atZone(zone).toInstant().toEpochMilli() > now) {
                base
            } else if (rule.year == null) {
                base.plusYears(1)
            } else {
                null
            }
        }
    }

    private fun inRange(triggerAt: Long, now: Long): Boolean =
        triggerAt > now && triggerAt - now <= MAX_DELAY_MS

    private fun normalizeHour(hour: Int, period: String): Int? {
        if (period.isEmpty()) return hour.takeIf { it in 0..23 }
        if (hour !in 0..12) return null
        return when (period) {
            "凌晨" -> if (hour == 12) 0 else hour
            "早上", "上午" -> hour
            "中午" -> if (hour in 1..10) hour + 12 else hour
            else -> if (hour in 1..11) hour + 12 else hour
        }
    }

    private fun normalizeJapaneseHour(hour: Int, period: String): Int? = when (period) {
        "" -> hour.takeIf { it in 0..23 }
        "午前" -> if (hour in 0..12) if (hour == 12) 0 else hour else null
        "午後" -> if (hour in 0..12) if (hour == 0) 12 else hour + if (hour < 12) 12 else 0 else null
        "深夜" -> if (hour in 0..12) if (hour == 12) 0 else hour else null
        else -> null
    }

    private fun englishWeekday(value: String): Int? = when (value.lowercase()) {
        "monday" -> 1
        "tuesday" -> 2
        "wednesday" -> 3
        "thursday" -> 4
        "friday" -> 5
        "saturday" -> 6
        "sunday" -> 7
        else -> null
    }

    private fun weekdayValue(value: String): Int? = when (value) {
        "一", "月" -> 1
        "二", "火" -> 2
        "三", "水" -> 3
        "四", "木" -> 4
        "五", "金" -> 5
        "六", "土" -> 6
        "日", "天", "7" -> 7
        "1" -> 1
        "2" -> 2
        "3" -> 3
        "4" -> 4
        "5" -> 5
        "6" -> 6
        else -> null
    }

    private fun parseCount(token: String): Int? {
        if (token.isEmpty()) return null
        if (token.all { it.isDigit() }) return token.toIntOrNull()
        if (token.length == 1) return chineseDigit(token[0])
        val index = token.indexOf('十')
        if (index < 0) return null
        val tens = if (index == 0) 1 else chineseDigit(token[0]) ?: return null
        val ones = if (index == token.lastIndex) 0 else {
            if (token.length != index + 2) return null
            chineseDigit(token[index + 1]) ?: return null
        }
        return tens * 10 + ones
    }

    private fun chineseDigit(char: Char): Int? = when (char) {
        '零' -> 0
        '一' -> 1
        '二', '两' -> 2
        '三' -> 3
        '四' -> 4
        '五' -> 5
        '六' -> 6
        '七' -> 7
        '八' -> 8
        '九' -> 9
        else -> null
    }

    private fun instantDate(epochMillis: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()

    private fun normalize(text: String): String = buildString(text.length) {
        for (char in text) {
            when {
                char in '０'..'９' -> append('0' + (char - '０'))
                char == '：' -> append(':')
                char == '　' -> append(' ')
                else -> append(char)
            }
        }
    }

    private data class TimeMatch(val value: LocalTime, val range: IntRange)

    private sealed interface DateRule {
        val range: IntRange
        val fallbackTime: LocalTime? get() = null
    }

    private data class RelativeDayRule(
        val days: Long,
        override val range: IntRange,
        override val fallbackTime: LocalTime? = null,
    ) : DateRule

    private data class WeekdayRule(
        val dayOfWeek: Int,
        override val range: IntRange,
        val strictAfterToday: Boolean = false,
    ) : DateRule
    private data class MonthDayRule(
        val year: Int?,
        val month: Int,
        val day: Int,
        override val range: IntRange,
    ) : DateRule
}