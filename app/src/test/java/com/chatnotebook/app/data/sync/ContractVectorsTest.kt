package com.chatnotebook.app.data.sync

import java.io.File
import com.chatnotebook.app.data.LinkCardRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 跨端契约样例：与服务端 `server/test/contract.test.ts` 读取同一份 JSON，
 * 校验客户端规范 JSON 字节、SHA-256 摘要与版本向量样例。
 */
class ContractVectorsTest {
    private val fixture = locateFixture()

    @Test
    fun sampleProtocolMatchesClient() {
        assumeTrue("未找到跨端契约样例：${fixture.path}", fixture.isFile)
        val root = Json.parseToJsonElement(fixture.readText()).jsonObject
        assertEquals(LAN_SYNC_VERSION, root.getValue("protocol").jsonPrimitive.content.toInt())
    }

    @Test
    fun canonicalJsonAndDigestMatchSharedVectors() {
        assumeTrue("未找到跨端契约样例：${fixture.path}", fixture.isFile)
        val samples = Json.parseToJsonElement(fixture.readText()).jsonObject
            .getValue("conversations").jsonArray
        for (sample in samples) {
            val entry = sample.jsonObject
            val id = entry.getValue("id").jsonPrimitive.content
            val canonicalJson = entry.getValue("canonicalJson").jsonPrimitive.content
            val expectedDigest = entry.getValue("sha256").jsonPrimitive.content
            val author = entry.getValue("author").jsonPrimitive.content
            val versions = entry.getValue("versions").jsonObject
                .mapValues { it.value.jsonPrimitive.long }

            val conversation = conversationFor(id).canonical()
            assertEquals("规范 JSON 不一致：$id", canonicalJson, syncJson.encodeToString(SyncConversation.serializer(), conversation))
            assertEquals("摘要不一致：$id", expectedDigest, conversation.digest())
            assertEquals("摘要不一致：$id", expectedDigest, sha256(canonicalJson.toByteArray(Charsets.UTF_8)))
            assertEquals("版本向量不一致：$id", SyncManifestEntry(id, expectedDigest, versions, author).versions, versions)
        }
    }

    @Test
    fun tombstoneVectorMatchesManifestEntryRules() {
        assumeTrue("未找到跨端契约样例：${fixture.path}", fixture.isFile)
        val tombstone = Json.parseToJsonElement(fixture.readText()).jsonObject
            .getValue("tombstone").jsonObject
        val id = tombstone.getValue("id").jsonPrimitive.content
        val author = tombstone.getValue("author").jsonPrimitive.content
        val versions = tombstone.getValue("versions").jsonObject
            .mapValues { it.value.jsonPrimitive.long }

        val entry = SyncManifestEntry(id, null, versions, author)
        assertEquals(null, entry.digest)
        assertEquals(author, entry.author)
        assertEquals(versions, entry.versions)
    }

    private fun conversationFor(id: String): SyncConversation = when (id) {
        "contract-sample" -> SyncConversation(
            id = "contract-sample",
            title = "契约样例",
            createdAt = 1_700_000_000_000,
            updatedAt = 1_700_000_001_000,
            messages = listOf(
                SyncMessage(
                    id = "msg-1",
                    role = "user",
                    rawContent = "hello",
                    currentContent = "hello",
                    contentVersion = 1,
                    createdAt = 1_700_000_000_000,
                    updatedAt = 1_700_000_000_000,
                    isDeleted = false,
                    formatSegments = emptyList(),
                    attachments = emptyList(),
                ),
            ),
            editHistory = emptyList(),
            quotes = emptyList(),
            reactions = emptyList(),
            mergeRelations = emptyList(),
            messageMerges = emptyList(),
            document = null,
        )

        "contract-attachment" -> SyncConversation(
            id = "contract-attachment",
            title = "附件元数据",
            createdAt = 1_700_000_000_000,
            updatedAt = 1_700_000_002_000,
            messages = listOf(
                SyncMessage(
                    id = "msg-1",
                    role = "user",
                    rawContent = "file",
                    currentContent = "file",
                    contentVersion = 2,
                    createdAt = 1_700_000_000_000,
                    updatedAt = 1_700_000_002_000,
                    isDeleted = false,
                    formatSegments = emptyList(),
                    attachments = listOf(
                        SyncAttachment(
                            id = "att-1",
                            kind = "file",
                            mimeType = "application/pdf",
                            durationMs = 0,
                            createdAt = 1_700_000_000_000,
                            content = AttachmentContent("0".repeat(64), 1024),
                            fileName = "spec.pdf",
                        ),
                    ),
                ),
            ),
            editHistory = emptyList(),
            quotes = emptyList(),
            reactions = emptyList(),
            mergeRelations = emptyList(),
            messageMerges = emptyList(),
            document = null,
        )

        "contract-link-card" -> SyncConversation(
            id = "contract-link-card",
            title = "链接卡片",
            createdAt = 1_700_000_000_000,
            updatedAt = 1_700_000_003_000,
            messages = listOf(
                SyncMessage(
                    id = "msg-1",
                    role = "user",
                    rawContent = "https://example.com/article",
                    currentContent = "https://example.com/article",
                    contentVersion = 1,
                    createdAt = 1_700_000_000_000,
                    updatedAt = 1_700_000_000_000,
                    isDeleted = false,
                    formatSegments = emptyList(),
                    attachments = emptyList(),
                    linkCard = LinkCardRecord(
                        url = "https://example.com/article",
                        title = "示例文章",
                        siteName = "example.com",
                        description = "一篇用于契约测试的文章",
                    ),
                ),
            ),
            editHistory = emptyList(),
            quotes = emptyList(),
            reactions = emptyList(),
            mergeRelations = emptyList(),
            messageMerges = emptyList(),
            document = null,
        )

        "contract-order" -> SyncConversation(
            id = "contract-order",
            title = "手动顺序",
            createdAt = 1_700_000_000_000,
            updatedAt = 1_700_000_004_000,
            messages = listOf(
                SyncMessage(
                    id = "msg-1",
                    role = "user",
                    rawContent = "first",
                    currentContent = "first",
                    contentVersion = 1,
                    createdAt = 1_700_000_000_000,
                    updatedAt = 1_700_000_000_000,
                    isDeleted = false,
                    formatSegments = emptyList(),
                    attachments = emptyList(),
                ),
                SyncMessage(
                    id = "msg-2",
                    role = "user",
                    rawContent = "second",
                    currentContent = "second",
                    contentVersion = 1,
                    createdAt = 1_700_000_001_000,
                    updatedAt = 1_700_000_001_000,
                    isDeleted = false,
                    formatSegments = emptyList(),
                    attachments = emptyList(),
                ),
            ),
            editHistory = emptyList(),
            quotes = emptyList(),
            reactions = emptyList(),
            mergeRelations = emptyList(),
            messageMerges = emptyList(),
            document = null,
            messageOrder = listOf("msg-2", "msg-1"),
        )

        else -> error("未知契约样例：$id")
    }

    private companion object {
        fun locateFixture(): File {
            System.getProperty("contract.vectors")?.let { return File(it) }
            val candidates = listOf(
                File("../server/test/fixtures/contract-vectors.json"),
                File("../../server/test/fixtures/contract-vectors.json"),
                File("server/test/fixtures/contract-vectors.json"),
            )
            return candidates.firstOrNull { it.isFile } ?: candidates.first()
        }
    }
}