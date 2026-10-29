package com.studyplanner.app.news

import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NewsFetcherTest {
    private val good = NewsFeed("Good Wire", "https://good.example/feed", NewsTopic.World)
    private val broken = NewsFeed("Broken Wire", "https://broken.example/feed", NewsTopic.Tech)
    private val portal = NewsFeed("Portal", "https://portal.example/feed", NewsTopic.Science)

    private val quiet: (NewsFeed, Throwable) -> Unit = { _, _ -> }

    private val xml = """
        <rss><channel>
          <item><title>One</title><link>https://good.example/1</link><pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate></item>
          <item><title>Two</title><link>https://good.example/2</link><pubDate>Thu, 29 Oct 2026 07:00:00 GMT</pubDate></item>
        </channel></rss>
    """.trimIndent().toByteArray()

    @Test fun oneFailingFeedDoesNotSpoilTheRest() = runBlocking {
        val r = NewsFetcher.fetchAll(listOf(good, broken), { f -> if (f === broken) error("HTTP 503") else xml }, quiet)
        assertEquals(2, r.stories.size)
        assertEquals(1, r.feedsOk)
        assertEquals(2, r.feedsTotal)
    }

    @Test fun aFeedThatReturnsNonFeedContentCountsAsFailed() = runBlocking {
        val r = NewsFetcher.fetchAll(listOf(good, portal), { f -> if (f === portal) "<html>Sign in to Wi-Fi</html>".toByteArray() else xml }, quiet)
        assertEquals(1, r.feedsOk)
    }

    @Test fun everyFeedFailingGivesNothingAndZeroOk() = runBlocking {
        val r = NewsFetcher.fetchAll(listOf(good, broken), { error("offline") }, quiet)
        assertEquals(0, r.stories.size)
        assertEquals(0, r.feedsOk)
    }

    @Test fun oversizedResponseIsRefused() {
        assertThrows(IllegalStateException::class.java) {
            NewsFetcher.readCapped(ByteArrayInputStream(ByteArray(2000)), 1000)
        }
        assertEquals(1000, NewsFetcher.readCapped(ByteArrayInputStream(ByteArray(1000)), 1000).size)
    }
}
