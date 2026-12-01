package com.chatnotebook.app.data.sync

import android.net.Uri
import com.chatnotebook.app.data.AttachmentStore
import com.chatnotebook.app.data.attachmentRelativePath
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncAttachmentsTest {
    private val store = object : AttachmentStore {
        override fun write(name: String, bytes: ByteArray): String = error("云端同步不应写入附件")
        override fun read(name: String): ByteArray = throw IOException("文件不存在")
        override fun exists(name: String): Boolean = false
        override fun delete(name: String) = Unit
        override fun uri(name: String): Uri? = null
    }

    @Test fun missingAttachmentUsesPlaceholderWithoutBytes() {
        val content = AttachmentContent("a".repeat(64), 12)
        val attachments = SyncAttachments(store, File("build/tmp/cloud-sync"))

        val prepared = attachments.placeholders(listOf(attachment("a1", content)), emptyMap())

        assertEquals(attachmentRelativePath("cloud-missing-${content.sha256}"), prepared.paths.getValue(content))
        assertEquals(setOf(content), prepared.missing)
    }

    @Test fun verifiedLocalAttachmentIsReused() {
        val data = "hello".toByteArray()
        val content = AttachmentContent(sha256(data), data.size.toLong())
        val verifiedStore = object : AttachmentStore {
            override fun write(name: String, bytes: ByteArray): String = error("不应写入")
            override fun read(name: String): ByteArray = data
            override fun exists(name: String): Boolean = true
            override fun delete(name: String) = Unit
            override fun uri(name: String): Uri? = null
        }
        val attachments = SyncAttachments(verifiedStore, File("build/tmp/cloud-sync"))

        val prepared = attachments.placeholders(
            listOf(attachment("a1", content)),
            mapOf(content to attachmentRelativePath("existing.png")),
        )

        assertEquals(attachmentRelativePath("existing.png"), prepared.paths.getValue(content))
        assertTrue(prepared.missing.isEmpty())
    }

    @Test fun receivedFileAttachmentKeepsOriginalExtension() = kotlinx.coroutines.runBlocking {
        val data = "ebook-content".toByteArray()
        val content = AttachmentContent(sha256(data), data.size.toLong())
        val written = mutableListOf<String>()
        val captureStore = object : AttachmentStore {
            override fun write(name: String, bytes: ByteArray): String {
                written += name
                return name
            }
            override fun read(name: String): ByteArray = data
            override fun exists(name: String): Boolean = false
            override fun delete(name: String) = Unit
            override fun uri(name: String): Uri? = null
        }
        val attachments = SyncAttachments(
            captureStore,
            File("build/tmp/cloud-sync-" + System.nanoTime()),
        )
        val file = SyncAttachment(
            id = "a1",
            kind = "file",
            mimeType = "application/octet-stream",
            durationMs = 0,
            createdAt = 1,
            content = content,
            fileName = "三体.azw3",
        )

        attachments.prepare(listOf(file), emptyMap()) { data.inputStream() }

        assertTrue(written.single().endsWith(".azw3"))
    }

    private fun attachment(id: String, content: AttachmentContent) = SyncAttachment(
        id = id,
        kind = "image",
        mimeType = "image/png",
        durationMs = 0,
        createdAt = 1,
        content = content,
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}