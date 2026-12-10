package com.chatnotebook.app

import android.content.Context
import com.chatnotebook.app.data.LocalizedFormats
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 代表性界面在四种系统语言下的文案与日期格式。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class CrossLanguageUiTest {

    @Test fun chineseSurfacesUseChineseResources() {
        val context = context()
        assertEquals("聊天笔记", context.getString(R.string.app_name))
        assertEquals("设置", context.getString(R.string.settings))
        assertEquals("整理结果", context.getString(R.string.organization_result_title))
        assertEquals("标题 · 分享预览", context.getString(R.string.share_preview_title, "标题"))
        assertTrue(context.getString(R.string.empty_chat).contains("记录目录"))
        assertEquals("2023年11月15日", day(context, Locale.SIMPLIFIED_CHINESE))
    }

    @Test @Config(qualifiers = "en-rUS")
    fun englishSurfacesUseEnglishResources() {
        val context = context()
        assertEquals("Chat Notes", context.getString(R.string.app_name))
        assertEquals("Settings", context.getString(R.string.settings))
        assertEquals("Organized result", context.getString(R.string.organization_result_title))
        assertEquals("Title · Share preview", context.getString(R.string.share_preview_title, "Title"))
        assertFalse(context.getString(R.string.empty_chat).any { it.code in 0x4E00..0x9FFF })
        assertEquals("Nov 15, 2023", day(context, Locale.US))
        assertEquals("Nov 15, 2023", day(context, Locale.FRANCE))
    }

    @Test @Config(qualifiers = "ja-rJP")
    fun japaneseSurfacesUseJapaneseResources() {
        val context = context()
        assertEquals("チャットノート", context.getString(R.string.app_name))
        assertEquals("設定", context.getString(R.string.settings))
        assertEquals("整理結果", context.getString(R.string.organization_result_title))
        assertEquals("タイトル · 共有プレビュー", context.getString(R.string.share_preview_title, "タイトル"))
        assertFalse(context.getString(R.string.empty_chat).contains("记录目录"))
        assertEquals("2023年11月15日", day(context, Locale.JAPANESE))
    }

    @Test @Config(qualifiers = "fr-rFR")
    fun unsupportedLanguageFallsBackToEnglish() {
        val context = context()
        assertEquals("Chat Notes", context.getString(R.string.app_name))
        assertEquals("Settings", context.getString(R.string.settings))
        assertEquals("Organized result", context.getString(R.string.organization_result_title))
        assertEquals("Title · Share preview", context.getString(R.string.share_preview_title, "Title"))
        assertEquals("Nov 15, 2023", day(context, Locale.FRANCE))
    }

    private fun day(context: Context, locale: Locale): String =
        LocalizedFormats.formatDay(1_700_000_000_000L, ZoneId.of("Asia/Shanghai"), locale)

    private fun context(): Context = RuntimeEnvironment.getApplication()
}
