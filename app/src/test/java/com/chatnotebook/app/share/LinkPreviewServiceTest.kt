package com.chatnotebook.app.share

import com.chatnotebook.app.data.LinkCardRecord
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkPreviewServiceTest {
    private val card = LinkCardRecord("https://example.com/a", "示例", "example.com")

    @Test
    fun httpSuccessSkipsFallback() = runTest {
        val http = RecordingFetcher(card)
        val fallback = RecordingFetcher(card)

        val result = LinkPreviewService(http, fallback).fetch(card.url)

        assertEquals(card, result)
        assertEquals(listOf(card.url), http.urls)
        assertEquals(0, fallback.urls.size)
    }

    @Test
    fun fallbackRunsWhenHttpFindsNothing() = runTest {
        val http = RecordingFetcher(null)
        val fallback = RecordingFetcher(card)

        val result = LinkPreviewService(http, fallback).fetch(card.url)

        assertEquals(card, result)
        assertEquals(1, http.urls.size)
        assertEquals(listOf(card.url), fallback.urls)
    }

    @Test
    fun missingFallbackReturnsNull() = runTest {
        assertNull(LinkPreviewService(RecordingFetcher(null), null).fetch(card.url))
    }

    @Test
    fun bothFetchersFailingReturnsNull() = runTest {
        val service = LinkPreviewService(RecordingFetcher(null), RecordingFetcher(null))

        assertNull(service.fetch(card.url))
    }

    private class RecordingFetcher(private val result: LinkCardRecord?) : LinkPreviewFetcher {
        val urls = mutableListOf<String>()

        override suspend fun fetch(url: String): LinkCardRecord? {
            urls += url
            return result
        }
    }
}
