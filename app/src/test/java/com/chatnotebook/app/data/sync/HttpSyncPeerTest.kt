package com.chatnotebook.app.data.sync

import com.chatnotebook.app.data.MessageRecord
import com.chatnotebook.app.data.RecordPayload
import com.chatnotebook.app.data.SessionFileCodec
import com.chatnotebook.app.data.SessionRecord
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HttpSyncPeerTest {
    private lateinit var server: MockWebServer
    private lateinit var peer: HttpSyncPeer
    private val session = SessionRecord("conv", "旅行", 1, 4)
    private val conversation = SessionFileCodec().split(
        RecordPayload(
            sessions = listOf(session),
            messages = listOf(MessageRecord("first", session.id, "user", "原文", "现文", createdAt = 2)),
        ),
    ).getValue(session.id).toSyncConversation { error("no attachments") }
    private val digest = conversation.digest()
    private val baseDigest = "a".repeat(64)
    private val remoteDigest = "b".repeat(64)

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        peer = HttpSyncPeer(OkHttpClient(), server.url("/").toString(), { "token" })
    }

    @After fun tearDown() = server.shutdown()

    @Test fun manifestReadsRemoteAndRejectsProtocolDrift() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"protocol":4,"conversations":[]}"""))
        assertEquals(4, peer.manifest().protocol)
        val first = server.takeRequest()
        assertEquals("/v1/sync/manifest", first.path)
        assertEquals("Bearer token", first.getHeader("authorization"))

        server.enqueue(MockResponse().setBody("""{"protocol":3,"conversations":[]}"""))
        val error = runCatching { peer.manifest() }.exceptionOrNull()
        assertTrue(error is SyncRemoteException)
    }

    @Test fun commitCreateSendsCanonicalBodyAndPrecondition() = runBlocking {
        server.enqueue(MockResponse().setBody(entryJson(digest = digest, version = 1)))
        val entry = entry(digest, 1)

        val result = peer.commit(null, entry, conversation)

        assertEquals(digest, result.digest)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/v1/sync/notes/conv", request.path)
        assertEquals("*", request.getHeader("if-none-match"))
        assertEquals(digest, request.getHeader("x-sync-digest"))
        assertEquals("""{"device":1}""", request.getHeader("x-sync-versions"))
        assertEquals("device", request.getHeader("x-sync-author"))
        assertEquals(syncJson.encodeToString(conversation.canonical()), request.body.readUtf8())
    }

    @Test fun commitUpdateUsesBaseDigest() = runBlocking {
        server.enqueue(MockResponse().setBody(entryJson(digest = digest, version = 2)))
        peer.commit(entry(baseDigest, 1), entry(digest, 2), conversation)
        assertEquals(baseDigest, server.takeRequest().getHeader("if-match"))
    }

    @Test fun deleteSendsTombstoneWithBaseDigest() = runBlocking {
        server.enqueue(MockResponse().setBody(entryJson(digest = null, version = 2)))
        val tombstone = entry(null, 2)

        val result = peer.commit(entry(digest, 1), tombstone, null)

        assertNull(result.digest)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals(digest, request.getHeader("if-match"))
        assertEquals("""{"device":2}""", request.getHeader("x-sync-versions"))
    }

    @Test fun noteReturnsNullForMissingConversation() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"code":"note_not_found","message":"无"}"""))
        assertNull(peer.note("conv"))
    }

    @Test fun mapsAuthConflictAndRateLimitErrors() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":"token_invalid","message":"无"}"""))
        assertThrows(SyncAuthException::class.java) { runBlocking { peer.manifest() } }

        server.enqueue(
            MockResponse().setResponseCode(409)
                .setBody("""{"code":"conflict","message":"冲突","entry":${entryObject(digest = remoteDigest, version = 3)}}"""),
        )
        val conflict = assertThrows(SyncConflictException::class.java) {
            runBlocking { peer.commit(entry(baseDigest, 1), entry(digest, 2), conversation) }
        }
        assertEquals(remoteDigest, conflict.entry?.digest)

        server.enqueue(
            MockResponse().setResponseCode(429).setHeader("retry-after", "3")
                .setBody("""{"code":"rate_limited","message":"稍后"}"""),
        )
        val limited = assertThrows(SyncRateLimitException::class.java) { runBlocking { peer.manifest() } }
        assertEquals(3_000, limited.retryAfterMillis)
    }

    private fun entry(digest: String?, version: Long) = SyncManifestEntry(
        id = session.id,
        digest = digest,
        versions = mapOf("device" to version),
        author = "device",
    )

    private fun entryObject(digest: String?, version: Long) =
        """{"id":"conv","digest":${digest?.let { "\"$it\"" } ?: "null"},""" +
            """"versions":{"device":$version},"author":"device"}"""

    private fun entryJson(digest: String?, version: Long) = """{"entry":${entryObject(digest, version)}}"""
}