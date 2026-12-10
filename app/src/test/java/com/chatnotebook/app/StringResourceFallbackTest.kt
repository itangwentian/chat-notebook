package com.chatnotebook.app

import com.chatnotebook.app.data.AndroidAppStrings
import com.chatnotebook.app.data.LocalizationLanguage
import com.chatnotebook.app.data.LocalizedFormats
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 验证资源系统按系统语言选择资源，未支持语言回退英文。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class StringResourceFallbackTest {

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `chinese locale uses chinese resources`() {
        val context = RuntimeEnvironment.getApplication()
        assertEquals("设置", context.getString(R.string.settings))
        assertEquals("聊天笔记", context.getString(R.string.app_name))
    }

    @Test
    @Config(qualifiers = "ja-rJP")
    fun `japanese locale uses japanese resources`() {
        val context = RuntimeEnvironment.getApplication()
        assertEquals("設定", context.getString(R.string.settings))
        assertEquals("チャットノート", context.getString(R.string.app_name))
    }

    @Test
    @Config(qualifiers = "fr-rFR")
    fun `unsupported locale falls back to english resources`() {
        val context = RuntimeEnvironment.getApplication()
        assertEquals("Settings", context.getString(R.string.settings))
        assertEquals("Chat Notes", context.getString(R.string.app_name))
        assertEquals(Locale.FRENCH.language, context.resources.configuration.locales[0].language)
        assertEquals(LocalizationLanguage.English, LocalizedFormats.languageOf(Locale.FRENCH))
    }

    /** 无参取格式模板时返回原文，避免 String.format 缺参崩溃导致目录初始化失败。 */
    @Test
    @Config(qualifiers = "en")
    fun `format template is returned verbatim without arguments`() {
        val context = RuntimeEnvironment.getApplication()
        val strings = AndroidAppStrings(context)
        assertEquals("%1\$s: %2\$s", strings.get(R.string.merged_assistant_segment))
        assertEquals("%1\$d messages", strings.get(R.string.document_message_count))
        assertEquals("3 messages", strings.get(R.string.document_message_count, 3))
    }
}