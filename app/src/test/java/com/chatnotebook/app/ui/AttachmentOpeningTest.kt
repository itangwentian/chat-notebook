package com.chatnotebook.app.ui

import com.chatnotebook.app.data.MessageAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AttachmentOpeningTest {
    private fun fileAttachment(
        relativePath: String,
        fileName: String,
        mimeType: String = "application/octet-stream",
    ) = MessageAttachment(
        id = "a1",
        kind = "file",
        relativePath = relativePath,
        mimeType = mimeType,
        sizeBytes = 1,
        createdAt = 1,
        fileName = fileName,
    )

    @Test
    fun openNameKeepsOriginalExtensionWhenStorageIsBin() {
        val attachment = fileAttachment("attachments/hash.bin", "三体.azw3")

        assertEquals("三体.azw3", openFileName(attachment))
        assertEquals("*/*", openMimeType(attachment.mimeType, "azw3"))
    }

    @Test
    fun openNameAppendsStoredExtensionWhenDisplayNameHasNone() {
        val attachment = fileAttachment("attachments/hash.bin", "三体")

        assertEquals("三体.bin", openFileName(attachment))
    }

    @Test
    fun openMimeTypeKeepsSpecificRecordedType() {
        assertEquals("image/png", openMimeType("image/png", "bin"))
    }

    @Test
    fun openNameSanitizesPathSeparators() {
        val attachment = fileAttachment("attachments/hash.bin", "../坏/名字.azw3")

        val name = openFileName(attachment)

        assertFalse(name.contains('/'))
        assertFalse(name.startsWith('.'))
        assertEquals(true, name.endsWith(".azw3"))
    }
}
