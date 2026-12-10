package com.chatnotebook.app.data

import java.io.File
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** 分享预览页与访客页共用同一日期分组格式，使用两端共享的样例校验。 */
class GuestPageDateParityTest {

    @Serializable
    private data class Fixture(
        val epochMillis: Long,
        val zone: String,
        val zh: String,
        val en: String,
        val ja: String,
    )

    @Test fun previewDayLabelsMatchGuestPageFixture() {
        val fixture = File("../server/test/fixtures/guest-date-formats.json")
        val sample = Json.decodeFromString<Fixture>(fixture.readText())
        val zone = ZoneId.of(sample.zone)

        assertEquals(
            sample.zh,
            LocalizedFormats.formatDay(sample.epochMillis, zone, Locale.SIMPLIFIED_CHINESE),
        )
        assertEquals(
            sample.en,
            LocalizedFormats.formatDay(sample.epochMillis, zone, Locale.US),
        )
        assertEquals(
            sample.ja,
            LocalizedFormats.formatDay(sample.epochMillis, zone, Locale.JAPANESE),
        )
    }
}
