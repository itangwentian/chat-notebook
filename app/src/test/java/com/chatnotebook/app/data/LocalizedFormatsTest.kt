package com.chatnotebook.app.data

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalizedFormatsTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val instant = LocalDateTime.of(2026, 12, 10, 9, 5).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `chinese uses chinese day pattern and labels`() {
        val locale = Locale.SIMPLIFIED_CHINESE
        assertEquals(LocalizationLanguage.Chinese, LocalizedFormats.languageOf(locale))
        assertEquals("2026年12月10日", LocalizedFormats.formatDay(instant, zone, locale))
        assertEquals("今天", LocalizedFormats.todayLabel(locale))
        assertEquals("昨天", LocalizedFormats.yesterdayLabel(locale))
    }

    @Test
    fun `english uses english day pattern and labels`() {
        val locale = Locale.US
        assertEquals(LocalizationLanguage.English, LocalizedFormats.languageOf(locale))
        assertEquals("Dec 10, 2026", LocalizedFormats.formatDay(instant, zone, locale))
        assertEquals("Today", LocalizedFormats.todayLabel(locale))
        assertEquals("Yesterday", LocalizedFormats.yesterdayLabel(locale))
    }

    @Test
    fun `japanese uses japanese day pattern and labels`() {
        val locale = Locale.JAPANESE
        assertEquals(LocalizationLanguage.Japanese, LocalizedFormats.languageOf(locale))
        assertEquals("2026年12月10日", LocalizedFormats.formatDay(instant, zone, locale))
        assertEquals("今日", LocalizedFormats.todayLabel(locale))
        assertEquals("昨日", LocalizedFormats.yesterdayLabel(locale))
    }

    @Test
    fun `unsupported language falls back to english`() {
        val locale = Locale.FRENCH
        assertEquals(LocalizationLanguage.English, LocalizedFormats.languageOf(locale))
        assertEquals("Dec 10, 2026", LocalizedFormats.formatDay(instant, zone, locale))
        assertEquals("Today", LocalizedFormats.todayLabel(locale))
    }

    @Test
    fun `time stays HH mm in every language`() {
        assertEquals("09:05", LocalizedFormats.formatTime(instant, zone))
    }

    @Test
    fun `day label prefers today and yesterday names`() {
        val today = LocalDate.of(2026, 12, 10)
        assertEquals("今天", LocalizedFormats.dayLabel(today, today, Locale.SIMPLIFIED_CHINESE))
        assertEquals(
            "昨天",
            LocalizedFormats.dayLabel(today.minusDays(1), today, Locale.SIMPLIFIED_CHINESE),
        )
        assertEquals("Today", LocalizedFormats.dayLabel(today, today, Locale.US))
        assertEquals("Yesterday", LocalizedFormats.dayLabel(today.minusDays(1), today, Locale.US))
        assertEquals("今日", LocalizedFormats.dayLabel(today, today, Locale.JAPANESE))
        assertEquals("昨日", LocalizedFormats.dayLabel(today.minusDays(1), today, Locale.JAPANESE))
        assertEquals("Dec 8, 2026", LocalizedFormats.dayLabel(today.minusDays(2), today, Locale.US))
    }
}