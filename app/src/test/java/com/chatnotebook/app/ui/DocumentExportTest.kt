package com.chatnotebook.app.ui

import android.graphics.Bitmap
import android.net.Uri
import com.chatnotebook.app.data.AndroidAppStrings
import com.chatnotebook.app.data.DocumentBlock
import com.chatnotebook.app.data.MessageAttachment
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class DocumentExportTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val attachment = MessageAttachment(
        id = "a1",
        kind = "image",
        relativePath = "attachments/a1.png",
        mimeType = "image/png",
        sizeBytes = 10,
        createdAt = 0,
    )

    @Test fun defaultFileNameSanitizesTitleAndUsesFormatExtension() {
        assertEquals(
            "工作_2026_计划-19700101-0800.md",
            DocumentExporter.defaultFileName("工作/2026:计划", DocumentExportFormat.Markdown, 0L),
        )
        assertEquals(
            "整理结果-19700101-0800.pdf",
            DocumentExporter.defaultFileName("   ", DocumentExportFormat.Pdf, 0L),
        )
        assertEquals(
            "对话-19700101-0800.png",
            DocumentExporter.defaultFileName("对话", DocumentExportFormat.Png, 0L),
        )
    }

    @Test fun markdownExportEmbedsImagesAsDataUri() = runBlocking {
        val source = imageFile()
        val target = folder.newFile("out.md")
        val blocks = listOf(
            DocumentBlock.Text("# 工作"),
            DocumentBlock.Images("m1", listOf(attachment)),
            DocumentBlock.Text("『06:13』看这张图"),
        )

        val result = DocumentExporter.export(
            context(),
            Uri.fromFile(target),
            DocumentExportFormat.Markdown,
            content = "# 工作\n\n『06:13』看这张图",
            blocks = blocks,
            attachmentUri = { Uri.fromFile(source) },
        )

        assertTrue(result.isSuccess)
        val text = target.readText()
        assertTrue(text.contains("![图片](data:image/"))
        assertTrue(text.indexOf("# 工作") < text.indexOf("![图片]"))
        assertTrue(text.indexOf("![图片]") < text.indexOf("『06:13』看这张图"))
    }

    @Test fun markdownExportWithoutImagesKeepsContent() = runBlocking {
        val target = folder.newFile("plain.md")

        val result = DocumentExporter.export(
            context(),
            Uri.fromFile(target),
            DocumentExportFormat.Markdown,
            content = "# 工作\n\n『06:13』看文字",
        )

        assertTrue(result.isSuccess)
        assertEquals("# 工作\n\n『06:13』看文字", target.readText())
    }

    @Test @Config(qualifiers = "en-rUS")
    fun englishExportUsesLocalizedLabelsFileNameAndImageAlt() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val strings = AndroidAppStrings(app)
        assertEquals("Export MD", strings.get(DocumentExportFormat.Markdown.labelRes))
        assertEquals("Export PNG", strings.get(DocumentExportFormat.Png.labelRes))
        assertEquals(
            "Chat digest-19700101-0800.md",
            DocumentExporter.defaultFileName(
                "   ",
                DocumentExportFormat.Markdown,
                0L,
                fallbackTitle = strings.get(com.chatnotebook.app.R.string.document_default_title),
            ),
        )

        val source = imageFile()
        val target = folder.newFile("english.md")
        val result = DocumentExporter.export(
            context(),
            Uri.fromFile(target),
            DocumentExportFormat.Markdown,
            content = "# Work",
            blocks = listOf(
                DocumentBlock.Text("# Work"),
                DocumentBlock.Images("m1", listOf(attachment)),
            ),
            attachmentUri = { Uri.fromFile(source) },
        )

        assertTrue(result.isSuccess)
        val text = target.readText()
        assertTrue(text, text.contains("![Image](data:image/"))
        assertTrue(text, text.none { it.code in 0x4E00..0x9FFF })
    }

    @Test @Config(qualifiers = "ja-rJP")
    fun japaneseExportUsesLocalizedLabelsAndImageAlt() = runBlocking {
        val strings = AndroidAppStrings(RuntimeEnvironment.getApplication())
        assertEquals("MD を書き出し", strings.get(DocumentExportFormat.Markdown.labelRes))
        assertEquals("PNG を書き出し", strings.get(DocumentExportFormat.Png.labelRes))

        val source = imageFile()
        val target = folder.newFile("japanese.md")
        val result = DocumentExporter.export(
            context(),
            Uri.fromFile(target),
            DocumentExportFormat.Markdown,
            content = "# 仕事",
            blocks = listOf(
                DocumentBlock.Text("# 仕事"),
                DocumentBlock.Images("m1", listOf(attachment)),
            ),
            attachmentUri = { Uri.fromFile(source) },
        )

        assertTrue(result.isSuccess)
        assertTrue(target.readText().contains("![画像](data:image/"))
    }

    @Test fun pngExportWithImageProducesPng() = runBlocking {
        val source = imageFile()
        val target = folder.newFile("out.png")

        val result = DocumentExporter.export(
            context(),
            Uri.fromFile(target),
            DocumentExportFormat.Png,
            content = "# 工作\n\n『06:13』看这张图",
            blocks = listOf(
                DocumentBlock.Text("# 工作"),
                DocumentBlock.Images("m1", listOf(attachment)),
                DocumentBlock.Text("『06:13』看这张图"),
            ),
            attachmentUri = { Uri.fromFile(source) },
        )

        assertTrue(result.isSuccess)
        val bytes = target.readBytes()
        assertTrue(bytes.size > 0)
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals('P'.code.toByte(), bytes[1])
        assertEquals('N'.code.toByte(), bytes[2])
        assertEquals('G'.code.toByte(), bytes[3])
    }

    @Test fun pngExportShrinksImagesToFitLongContent() = runBlocking {
        val source = imageFile(400, 300)
        val target = folder.newFile("long.png")
        val images = List(50) { index ->
            attachment.copy(id = "a$index", relativePath = "attachments/a$index.png")
        }

        val result = DocumentExporter.export(
            context(),
            Uri.fromFile(target),
            DocumentExportFormat.Png,
            content = "# 工作",
            blocks = listOf(DocumentBlock.Images("m1", images)),
            attachmentUri = { Uri.fromFile(source) },
        )

        assertTrue(result.exceptionOrNull()?.message, result.isSuccess)
        val bytes = target.readBytes()
        assertTrue(bytes.size > 0)
        assertEquals(0x89.toByte(), bytes[0])
    }

    private fun context() = RuntimeEnvironment.getApplication()

    private fun imageFile(width: Int = 16, height: Int = 12): File {
        val file = folder.newFile("source-${width}x$height-${System.nanoTime()}.png")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }
}
