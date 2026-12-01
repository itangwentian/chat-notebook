package com.chatnotebook.app.data

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SharedFileTypeTest {
    @Test
    fun genericMimeKeepsOriginalEbookExtension() {
        val type = sharedFileType("三体.azw3", GENERIC_MIME)

        assertEquals("azw3", type.extension)
    }

    @Test
    fun missingMimeUsesDisplayExtension() {
        assertEquals("azw3", sharedFileType("三体.azw3", null).extension)
    }

    @Test
    fun upperCaseExtensionIsNormalized() {
        assertEquals("epub", sharedFileType("书.EPUB", GENERIC_MIME).extension)
    }

    @Test
    fun displayNameWithoutExtensionFallsBackToBin() {
        val type = sharedFileType("没有扩展名", GENERIC_MIME)

        assertEquals("bin", type.extension)
        assertEquals(GENERIC_MIME, type.mimeType)
    }
}
