package com.chatnotebook.app.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 支持的界面语言；其他语言统一回退英文。 */
enum class LocalizationLanguage(val tag: String) {
    Chinese("zh"),
    English("en"),
    Japanese("ja"),
}

/**
 * 按当前 [Locale] 提供日期、时间与「今天/昨天」等格式。
 *
 * 仅用于没有 `Context` 的数据层与跨语言测试；Compose 界面优先使用字符串资源。
 * 时间统一使用 `HH:mm`。
 */
object LocalizedFormats {

    fun languageOf(locale: Locale = Locale.getDefault()): LocalizationLanguage =
        when (locale.language.lowercase(Locale.ROOT)) {
            "zh" -> LocalizationLanguage.Chinese
            "ja" -> LocalizationLanguage.Japanese
            else -> LocalizationLanguage.English
        }

    fun dayPattern(locale: Locale = Locale.getDefault()): String =
        when (languageOf(locale)) {
            LocalizationLanguage.Chinese, LocalizationLanguage.Japanese -> "yyyy年M月d日"
            LocalizationLanguage.English -> "MMM d, yyyy"
        }

    fun shortDatePattern(locale: Locale = Locale.getDefault()): String =
        when (languageOf(locale)) {
            LocalizationLanguage.Chinese, LocalizationLanguage.Japanese -> "M月d日"
            LocalizationLanguage.English -> "MMM d"
        }

    fun dateTimePattern(locale: Locale = Locale.getDefault()): String =
        when (languageOf(locale)) {
            LocalizationLanguage.Chinese, LocalizationLanguage.Japanese -> "yyyy年M月d日 HH:mm"
            LocalizationLanguage.English -> "MMM d, yyyy HH:mm"
        }

    fun todayLabel(locale: Locale = Locale.getDefault()): String =
        when (languageOf(locale)) {
            LocalizationLanguage.Chinese -> "今天"
            LocalizationLanguage.Japanese -> "今日"
            LocalizationLanguage.English -> "Today"
        }

    fun yesterdayLabel(locale: Locale = Locale.getDefault()): String =
        when (languageOf(locale)) {
            LocalizationLanguage.Chinese -> "昨天"
            LocalizationLanguage.Japanese -> "昨日"
            LocalizationLanguage.English -> "Yesterday"
        }

    /** 与界面一致：今天/昨天使用标签，其余日期按语言格式输出。 */
    fun dayLabel(
        date: LocalDate,
        today: LocalDate,
        locale: Locale = Locale.getDefault(),
    ): String = when (date) {
        today -> todayLabel(locale)
        today.minusDays(1) -> yesterdayLabel(locale)
        else -> DateTimeFormatter.ofPattern(dayPattern(locale), formatterLocale(locale)).format(date)
    }

    fun formatDay(epochMillis: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String =
        formatter(dayPattern(locale), locale).withZone(zone).format(Instant.ofEpochMilli(epochMillis))

    fun formatShortDate(epochMillis: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String =
        formatter(shortDatePattern(locale), locale).withZone(zone).format(Instant.ofEpochMilli(epochMillis))

    fun formatDateTime(epochMillis: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String =
        formatter(dateTimePattern(locale), locale).withZone(zone).format(Instant.ofEpochMilli(epochMillis))

    /** 时间固定 `HH:mm`，不随语言变化。 */
    fun formatTime(epochMillis: Long, zone: ZoneId): String =
        DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(Instant.ofEpochMilli(epochMillis))

    private fun formatter(pattern: String, locale: Locale): DateTimeFormatter =
        DateTimeFormatter.ofPattern(pattern, formatterLocale(locale))

    private fun formatterLocale(locale: Locale): Locale = Locale.forLanguageTag(languageOf(locale).tag)
}