package com.chatnotebook.app.share

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class SharedContentTest {
    @Test fun linkInTextExtractsFirstWebLink() {
        assertEquals("https://example.com/a", SharedContent.linkInText("  https://example.com/a "))
        assertEquals("http://example.com", SharedContent.linkInText("详见 http://example.com"))
        assertEquals("https://example.com/a", SharedContent.linkInText("看这个 https://example.com/a，不错"))
        assertEquals("https://example.com/a", SharedContent.linkInText("https://example.com/a。"))
        assertEquals("https://example.com/a", SharedContent.linkInText("https://example.com/a 复制此链接"))
        assertEquals("https://example.com/a", SharedContent.linkInText("https://example.com/a https://example.com/b"))
        assertNull(SharedContent.linkInText("ftp://example.com/a"))
        assertNull(SharedContent.linkInText("普通文字"))
    }

    @Test fun loneLinkInTextMatchesOnlySingleLinkText() {
        assertEquals(
            "https://117-55-225-216.sslip.io:9443/",
            SharedContent.loneLinkInText("https://117-55-225-216.sslip.io:9443/"),
        )
        assertEquals("https://example.com/a", SharedContent.loneLinkInText("  https://example.com/a。 "))
        assertNull(SharedContent.loneLinkInText("请看 https://example.com/a"))
        assertNull(SharedContent.loneLinkInText("https://example.com/a 还有文字"))
        assertNull(SharedContent.loneLinkInText("https://"))
        assertNull(SharedContent.loneLinkInText("没有链接"))
    }

    @Test fun imageLinksAreDetectedByExtension() {
        assertTrue(SharedContent.isImageLink("https://example.com/a.JPG"))
        assertTrue(SharedContent.isImageLink("https://example.com/pic.webp?w=800"))
        assertFalse(SharedContent.isImageLink("https://117-55-225-216.sslip.io:9443/"))
        assertFalse(SharedContent.isImageLink("https://example.com/article"))
    }

    @Test fun parsesSendText() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, " 分享的文字 ")
        }
        val payload = SharedContent.parse(intent)!!
        assertEquals("分享的文字", payload.text)
        assertEquals(emptyList<Uri>(), payload.uris)
    }

    @Test fun parsesSingleImageStream() {
        val uri = Uri.parse("content://media/1")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
        }
        assertEquals(listOf(uri), SharedContent.parse(intent)!!.uris)
    }

    @Test fun parsesMultipleImageStreams() {
        val uris = listOf(Uri.parse("content://media/1"), Uri.parse("content://media/2"))
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        assertEquals(uris, SharedContent.parse(intent)!!.uris)
    }

    @Test fun parsesSingleFileStream() {
        val uri = Uri.parse("content://files/report")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
        }
        assertEquals(listOf(uri), SharedContent.parse(intent)!!.uris)
    }

    @Test fun emptyShareIsRejected() {
        val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain" }
        assertNull(SharedContent.parse(intent))
        assertNull(SharedContent.parse(Intent(Intent.ACTION_VIEW)))
    }

    @Test fun supportedTypesMatchManifestFilters() {
        assertTrue(SharedContent.isSupportedType(Intent(Intent.ACTION_SEND).apply { type = "text/plain" }))
        assertTrue(SharedContent.isSupportedType(Intent(Intent.ACTION_SEND).apply { type = "image/png" }))
        assertTrue(
            SharedContent.isSupportedType(
                Intent(Intent.ACTION_SEND).apply { type = "application/pdf" },
            ),
        )
        assertFalse(SharedContent.isSupportedType(Intent(Intent.ACTION_VIEW).apply { type = "audio/mpeg" }))
    }
}