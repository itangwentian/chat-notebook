package com.chatnotebook.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 验证法律文档标题与正文按系统语言选择，未支持语言回退英文。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class LegalDocumentLocalizationTest {

    private fun title(document: LegalDocument): String =
        RuntimeEnvironment.getApplication().getString(document.titleRes)

    private fun content(document: LegalDocument): String =
        RuntimeEnvironment.getApplication().resources.openRawResource(document.contentRes)
            .bufferedReader()
            .use { it.readText() }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `chinese uses chinese legal documents`() {
        assertEquals("隐私政策", title(LegalDocument.PrivacyPolicy))
        assertEquals("用户协议", title(LegalDocument.UserAgreement))
        assertTrue(content(LegalDocument.PrivacyPolicy).startsWith("聊天笔记 隐私政策"))
        assertTrue(content(LegalDocument.UserAgreement).startsWith("聊天笔记 用户协议"))
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `english uses english legal documents`() {
        assertEquals("Privacy Policy", title(LegalDocument.PrivacyPolicy))
        assertEquals("User Agreement", title(LegalDocument.UserAgreement))
        assertTrue(content(LegalDocument.PrivacyPolicy).startsWith("Chat Notes Privacy Policy"))
        assertTrue(content(LegalDocument.UserAgreement).startsWith("Chat Notes User Agreement"))
    }

    @Test
    @Config(qualifiers = "ja-rJP")
    fun `japanese uses japanese legal documents`() {
        assertEquals("プライバシーポリシー", title(LegalDocument.PrivacyPolicy))
        assertEquals("利用規約", title(LegalDocument.UserAgreement))
        assertTrue(content(LegalDocument.PrivacyPolicy).startsWith("チャットノート プライバシーポリシー"))
        assertTrue(content(LegalDocument.UserAgreement).startsWith("チャットノート 利用規約"))
    }

    @Test
    @Config(qualifiers = "fr-rFR")
    fun `unsupported language falls back to english legal documents`() {
        assertEquals("Privacy Policy", title(LegalDocument.PrivacyPolicy))
        assertTrue(content(LegalDocument.PrivacyPolicy).startsWith("Chat Notes Privacy Policy"))
    }
}