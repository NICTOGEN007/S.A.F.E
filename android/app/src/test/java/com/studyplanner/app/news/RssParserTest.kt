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

    @Test fun descriptionIsKeptAsPlainText() {
        val s = parse(
            """
            <rss><channel><item><title>Rocket reaches orbit</title><link>https://example.com/r</link>
              <pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate>
              <description><![CDATA[<p>The <b>first</b> stage landed &amp; was recovered.</p><img src="x.png"/>  <a href="https://example.com/more">Read more</a>]]></description></item></channel></rss>
            """,
        ).single()
        assertEquals("The first stage landed & was recovered. Read more", s.snippet)
    }

    @Test fun escapedMarkupInDescriptionIsStrippedToo() {
        val s = parse(
            """
            <rss><channel><item><title>Markets rally</title><link>https://example.com/m</link>
              <pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate>
              <description>&lt;p&gt;Shares &lt;em&gt;rose&lt;/em&gt; on Thursday.&lt;/p&gt;</description></item></channel></rss>
            """,
        ).single()
        assertEquals("Shares rose on Thursday.", s.snippet)
    }

    @Test fun atomSummaryIsUsed() {
        val s = parse(
            """
            <feed xmlns="http://www.w3.org/2005/Atom"><entry><title>Chip plant opens</title>
              <link rel="alternate" href="https://example.com/c"/><updated>2026-10-29T06:30:00Z</updated>
              <summary type="html">&lt;p&gt;A new plant opens in Ohio.&lt;/p&gt;</summary></entry></feed>
            """,
        ).single()
        assertEquals("A new plant opens in Ohio.", s.snippet)
    }

    @Test fun missingOrRepeatedDescriptionGivesNoSnippet() {
        val none = parse(
            """<rss><channel><item><title>A</title><link>https://example.com/a</link><pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate></item></channel></rss>""",
        ).single()
        assertEquals("", none.snippet)
        val same = parse(
            """<rss><channel><item><title>Same words</title><link>https://example.com/b</link><pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate><description>same words</description></item></channel></rss>""",
        ).single()
        assertEquals("", same.snippet)
    }

    @Test fun longDescriptionIsCutAtAWordWithAnEllipsis() {
        val long = "word ".repeat(200)
        val s = parse(
            """<rss><channel><item><title>T</title><link>https://example.com/t</link><pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate><description>$long</description></item></channel></rss>""",
        ).single()
        assertTrue(s.snippet.length <= RssParser.SNIPPET_MAX + 1)
        assertTrue(s.snippet.endsWith("word…"))
    }

    @Test fun feedsWhoseDescriptionIsNotADescriptionGiveNone() {
        val hn = NewsFeed("Hacker News", "https://hnrss.org/frontpage", NewsTopic.Tech, 0.7)
        val s = parse(
            """<rss><channel><item><title>Show HN: A thing</title><link>https://example.com/h</link><pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate>
               <description>&lt;p&gt;Article URL: https://example.com&lt;/p&gt;&lt;p&gt;Points: 321&lt;/p&gt;</description></item></channel></rss>""",
            hn,
        ).single()
        assertEquals("", s.snippet)
        assertEquals(321, s.points)
        val gn = NewsFeed("Google News", "https://news.google.com/rss", NewsTopic.World)
        val g = parse(
            """<rss><channel><item><title>Headline - Outlet</title><link>https://news.google.com/x</link><pubDate>Thu, 29 Oct 2026 08:00:00 GMT</pubDate>
               <description>&lt;ol&gt;&lt;li&gt;Headline&lt;/li&gt;&lt;/ol&gt;</description></item></channel></rss>""",
            gn,
        ).single()
        assertEquals("", g.snippet)
    }
}
