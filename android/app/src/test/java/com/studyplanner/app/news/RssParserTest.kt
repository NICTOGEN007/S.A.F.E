package com.studyplanner.app.news

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RssParserTest {
    private val feed = NewsFeed("Test Wire", "https://example.com/feed", NewsTopic.World, 1.1)
    private fun parse(xml: String, f: NewsFeed = feed) = RssParser.parse(xml.trimIndent().toByteArray(), f)
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun rss2ReadsTitleLinkAndDate() {
        val s = parse(
            """
            <rss version="2.0"><channel><title>Wire</title>
              <item><title>Talks resume in Geneva</title><link>https://example.com/a</link>
                <pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate></item>
            </channel></rss>
            """,
        ).single()
        assertEquals("Talks resume in Geneva", s.title)
        assertEquals("https://example.com/a", s.link)
        assertEquals("Test Wire", s.source)
        assertEquals(NewsTopic.World, s.topic)
        assertEquals(ms("2026-10-29T08:00:00Z"), s.publishedAt)
    }

    @Test fun cdataAndMarkupInTitleAreCleaned() {
        val s = parse(
            """
            <rss><channel><item><title><![CDATA[<b>Chip</b> makers   cut output]]></title>
              <link>https://example.com/b</link><pubDate>Thu, 29 Oct 2026 08:00:00 +0100</pubDate></item></channel></rss>
            """,
        ).single()
        assertEquals("Chip makers cut output", s.title)
        assertEquals(ms("2026-10-29T07:00:00Z"), s.publishedAt)
    }

    @Test fun atomUsesHrefAndPrefersTheAlternateLink() {
        val s = parse(
            """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry><title>Rocket reaches orbit</title>
                <link rel="replies" href="https://example.com/comments"/>
                <link rel="alternate" href="https://example.com/rocket"/>
                <updated>2026-10-29T06:30:00Z</updated></entry>
            </feed>
            """,
        ).single()
        assertEquals("https://example.com/rocket", s.link)
        assertEquals(ms("2026-10-29T06:30:00Z"), s.publishedAt)
    }

    @Test fun rdfUsesDcDate() {
        val s = parse(
            """
            <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns="http://purl.org/rss/1.0/" xmlns:dc="http://purl.org/dc/elements/1.1/">
              <item><title>Summit ends</title><link>https://example.com/c</link><dc:date>2026-10-29T05:00:00Z</dc:date></item>
            </rdf:RDF>
            """,
        ).single()
        assertEquals(ms("2026-10-29T05:00:00Z"), s.publishedAt)
    }

    @Test fun hackerNewsPointsAreRead() {
        val s = parse(
            """
            <rss><channel><item><title>Show HN: a thing</title><link>https://example.com/d</link>
              <pubDate>Thu, 29 Oct 2026 08:00:00 +0000</pubDate>
              <description><![CDATA[<p>Points: 412</p><p># Comments: 90</p>]]></description></item></channel></rss>
            """,
        ).single()
        assertEquals(412, s.points)
    }

    @Test fun googleNewsSplitsTheOutletOffTheHeadline() {
        val gn = NewsFeed("Google News", "https://news.google.com/rss/search?q=x", NewsTopic.Jobs, 0.7)
        val s = parse(
            """
            <rss><channel><item><title>Retailer announces 2,000 layoffs - Reuters</title>
              <link>https://news.google.com/rss/articles/abc</link>
              <pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate><source url="https://www.reuters.com">Reuters</source></item></channel></rss>
            """,
            gn,
        ).single()
        assertEquals("Retailer announces 2,000 layoffs", s.title)
        assertEquals("Reuters", s.source)
    }

    @Test fun zoneNamesAndDateOnlyValuesAreUnderstood() {
        val list = parse(
            """
            <rss><channel>
              <item><title>Zone name</title><link>https://example.com/h</link><pubDate>Tue, 27 Oct 2026 23:02:38 EDT</pubDate></item>
              <item><title>Date only</title><link>https://example.com/i</link><dc:date>2026-10-28</dc:date></item>
            </channel></rss>
            """,
        )
        assertEquals(listOf("Zone name", "Date only"), list.map { it.title })
        assertEquals(ms("2026-10-28T03:02:38Z"), list[0].publishedAt)
        assertEquals(ms("2026-10-28T12:00:00Z"), list[1].publishedAt)
    }

    @Test fun itemsWithoutALinkOrDateAreSkipped() {
        val list = parse(
            """
            <rss><channel>
              <item><title>No link</title><pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate></item>
              <item><title>No date</title><link>https://example.com/e</link></item>
              <item><title>Fine</title><link>https://example.com/f</link><pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate></item>
            </channel></rss>
            """,
        )
        assertEquals(listOf("Fine"), list.map { it.title })
    }

    @Test fun garbageAndEntityDeclarationsGiveNothing() {
        assertTrue(parse("<html><body>blocked</body>").isEmpty())
        assertTrue(RssParser.parse("not xml at all".toByteArray(), feed).isEmpty())
        assertTrue(
            parse(
                """
                <?xml version="1.0"?><!DOCTYPE r [<!ENTITY a "aaaa">]>
                <rss><channel><item><title>&a;</title><link>https://example.com/g</link>
                <pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate></item></channel></rss>
                """,
            ).isEmpty(),
        )
    }
}
