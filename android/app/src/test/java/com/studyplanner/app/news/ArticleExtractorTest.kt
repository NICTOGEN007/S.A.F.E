package com.studyplanner.app.news

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleExtractorTest {
    private val sentence = "Negotiators from both sides met on Thursday and agreed to continue talks next week after a long session. "
    private var counter = 0

    /** A paragraph of [n] sentences, different from every other one so de-duplication leaves it alone. */
    private fun para(n: Int = 4) = "<p>" + (1..n).joinToString(" ") { "$sentence(note ${counter++})".trim() } + "</p>"

    private fun page(body: String, head: String = "") =
        """<html><head><title>Fallback title</title>$head</head><body>$body</body></html>"""

    @Test fun keepsArticleTextAndDropsMenusScriptsAndAds() {
        val html = page(
            """
            <nav><ul><li><a href="/a">Home page of the site</a></li></ul></nav>
            <script>var x = "tracking tracking tracking tracking tracking tracking tracking tracking";</script>
            <article><h1>Talks resume</h1>${para()}<h2>What happens next</h2>${para()}
              <div class="advert-slot"><p>${sentence}advert</p></div>
              <aside><p>${sentence}aside</p></aside>${para()}</article>
            <footer><p>${sentence}footer</p></footer>
            """,
        )
        val a = ArticleExtractor.extract(html)!!
        assertEquals(3, a.blocks.count { it is ArticleBlock.Paragraph })
        assertEquals(listOf("What happens next"), a.blocks.filterIsInstance<ArticleBlock.Heading>().map { it.text })
        assertTrue(a.blocks.none { it.text.contains("tracking") || it.text.endsWith("advert") || it.text.endsWith("aside") || it.text.endsWith("footer") })
    }

    @Test fun titleAndBylineComeFromMetaTags() {
        val html = page(
            "<article>${para()}${para()}</article>",
            """<meta property="og:title" content="Talks resume in Geneva"><meta name="author" content="Jo Reporter">""",
        )
        val a = ArticleExtractor.extract(html)!!
        assertEquals("Talks resume in Geneva", a.title)
        assertEquals("Jo Reporter", a.byline)
    }

    @Test fun bylineDropsByPrefixAndTrailingDate() {
        val html = page("""<article><p class="byline">By Alex Stone October 26, 2026</p>${para()}${para()}</article>""")
        assertEquals("Alex Stone", ArticleExtractor.extract(html)!!.byline)
        val dateFirst = page("""<article><p class="byline">October 28, 20265:46 PM ET Heard on All Things Considered</p>${para()}${para()}</article>""")
        assertNull(ArticleExtractor.extract(dateFirst)!!.byline)
    }

    @Test fun relatedLinksAndLegalSmallPrintEndTheArticle() {
        val html = page(
            """<article>${para()}${para()}<h2>Related Terms</h2><ul><li>Office of International and Interagency Relations (OIIR)</li></ul>
               <p>Copyright © 2026 Example. All rights reserved. Visit our website terms of use.</p>${para()}</article>""",
        )
        val blocks = ArticleExtractor.extract(html)!!.blocks
        assertEquals(2, blocks.size)
        assertTrue(blocks.all { it is ArticleBlock.Paragraph })
    }

    @Test fun embeddedPlayerCodeIsNotABullet() {
        val html = page("""<article><ul><li>Embed &lt;iframe src="https://example.com/player" width="100%" height="290"&gt;&lt;/iframe&gt;</li></ul>${para()}${para()}</article>""")
        assertTrue(ArticleExtractor.extract(html)!!.blocks.none { it is ArticleBlock.Bullet })
    }

    @Test fun anAuthorUrlIsNotAByline() {
        val html = page("<article>${para()}${para()}</article>", """<meta name="author" content="https://example.com/jo">""")
        assertNull(ArticleExtractor.extract(html)!!.byline)
    }

    @Test fun findsTheBodyInPlainDivsWhenThereIsNoArticleTag() {
        val html = page(
            """<div id="menu"><p>Short menu text here for the site.</p></div>
               <div id="story">${para()}${para()}${para()}</div>""",
        )
        val a = ArticleExtractor.extract(html)!!
        assertEquals(3, a.blocks.size)
    }

    @Test fun quotesAndBulletsAreKept() {
        val html = page(
            """<article>${para()}<blockquote><p>"We will keep talking until there is a deal on the table," she said.</p></blockquote>
               <ul><li>The talks resume on Monday at the usual venue in the city.</li><li>Short</li></ul>${para()}</article>""",
        )
        val a = ArticleExtractor.extract(html)!!
        assertEquals(1, a.blocks.count { it is ArticleBlock.Quote })
        assertEquals(1, a.blocks.count { it is ArticleBlock.Bullet })
        assertEquals(2, a.blocks.count { it is ArticleBlock.Paragraph }) // the quote's <p> is not repeated as a paragraph
    }

    @Test fun repeatedLinesAppearOnce() {
        val same = para()
        val html = page("<article>$same$same${para()}${para()}</article>")
        assertEquals(3, ArticleExtractor.extract(html)!!.blocks.size)
    }

    @Test fun boilerplateLinesAreSkipped() {
        val html = page("<article>${para()}<p>Advertisement</p><p>Sign up for our newsletter</p>${para(4)}</article>")
        assertTrue(ArticleExtractor.extract(html)!!.blocks.none { it.text.startsWith("Advertisement") || it.text.startsWith("Sign up") })
    }

    @Test fun aTrailingHeadingWithNothingUnderItIsDropped() {
        val html = page("<article>${para()}${para(4)}<h2>Related coverage</h2></article>")
        assertTrue(ArticleExtractor.extract(html)!!.blocks.last() is ArticleBlock.Paragraph)
    }

    @Test fun tooLittleTextMeansNoArticle() {
        assertNull(ArticleExtractor.extract(page("<article><p>Subscribe to keep reading this story today.</p></article>")))
        assertNull(ArticleExtractor.extract(page("<div id=root></div><script>app()</script>")))
        assertNull(ArticleExtractor.extract(""))
    }

    // --- pages that hide the text behind scripts or misleading class names ---

    @Test fun aWrapperNamedPaywallIsKeptBecauseItHoldsTheStory() {
        val html = page("""<div class="article-paywall-wrapper">${para()}${para()}${para()}</div>
            <div class="share-bar"><p>${sentence}share</p></div>""")
        val a = ArticleExtractor.extract(html)!!
        assertEquals(3, a.blocks.size)
        assertTrue(a.blocks.none { it.text.endsWith("share") })
    }

    private fun ld(body: String) = """<script type="application/ld+json">{"@context":"https://schema.org","@graph":[{"@type":"NewsArticle","headline":"H","articleBody":"$body"}]}</script>"""
    private val scriptsOnly = """<div id="root"></div><script>render()</script>"""

    @Test fun structuredArticleBodyFillsInWhenThePageHasNoText() {
        val body = (1..4).joinToString("\\n\\n") { "Paragraph $it. ${sentence.repeat(2).trim()}" }
        val a = ArticleExtractor.extract(page(scriptsOnly, ld(body)))!!
        assertEquals(4, a.blocks.size)
        assertTrue(a.blocks.first().text.startsWith("Paragraph 1."))
    }

    @Test fun aStructuredBodyWithNoLineBreaksIsCutIntoParagraphs() {
        val body = (1..9).joinToString(" ") { "Sentence number $it says that the talks went on for hours." }
        val a = ArticleExtractor.extract(page(scriptsOnly, ld(body.repeat(2))))!!
        assertTrue(a.blocks.size >= 3)
        assertTrue(a.blocks.all { it.text.length < 400 })
    }

    @Test fun theLongerOfMarkupAndStructuredBodyWins() {
        val teaser = "<article>${para(2)}</article>"
        val full = (1..6).joinToString("\\n") { "Full paragraph $it. ${sentence.repeat(3).trim()}" }
        assertTrue(ArticleExtractor.extract(page(teaser, ld(full)))!!.wordCount > 200)
        // When the markup already has the story, the page's own text is used.
        val markup = "<article>${para()}${para()}${para()}</article>"
        val a = ArticleExtractor.extract(page(markup, ld("Short summary. ".repeat(20))))!!
        assertTrue(a.blocks.none { it.text.startsWith("Short summary") })
    }

    @Test fun findsTheAmpCopyAndResolvesItAgainstThePage() {
        val html = page("", """<link rel="amphtml" href="/amp/story.html">""")
        assertEquals("https://example.com/amp/story.html", ArticleExtractor.ampLink(html, "https://example.com/story"))
        assertNull(ArticleExtractor.ampLink(page("", """<link rel="amphtml" href="http://example.com/amp">"""), "https://example.com/story"))
        assertNull(ArticleExtractor.ampLink(page(""), "https://example.com/story"))
    }

    @Test fun readingTimeIsAtLeastOneMinute() {
        val a = ArticleExtractor.extract(page("<article>${para()}${para(4)}</article>"))!!
        assertTrue(a.wordCount > 60)
        assertTrue(a.minutes >= 1)
    }

    // --- ArticleRepository ---

    private val goodPage = page("<article>${para()}${para()}</article>")

    @Test fun repositoryReturnsAndCachesAnArticle() = runBlocking {
        var calls = 0
        val get: suspend (String) -> String = { calls++; goodPage }
        val link = "https://example.com/cache-me"
        assertNotNull((ArticleRepository.load(link, get) as ArticleResult.Loaded).article)
        assertNotNull((ArticleRepository.load(link, get) as ArticleResult.Loaded).article)
        assertEquals(1, calls)
    }

    @Test fun repositoryNeverFetchesPlainHttp() = runBlocking {
        var calls = 0
        val r = ArticleRepository.load("http://example.com/a") { calls++; goodPage }
        assertEquals(ArticleResult.Unreadable, r)
        assertEquals(0, calls)
    }

    @Test fun googleNewsRedirectsAreNotFetched() = runBlocking {
        var calls = 0
        val r = ArticleRepository.load("https://news.google.com/rss/articles/abc") { calls++; goodPage }
        assertEquals(ArticleResult.Unreadable, r)
        assertEquals(0, calls)
    }

    @Test fun aSiteThatRefusesIsUnreadableNotOffline() = runBlocking {
        assertEquals(ArticleResult.Unreadable, ArticleRepository.load("https://example.com/403") { throw SiteRefused(403) })
        assertEquals(ArticleResult.Offline, ArticleRepository.load("https://example.com/500") { throw java.io.IOException("HTTP 503") })
    }

    @Test fun aScriptPageFallsBackToItsAmpCopyOnTheSameSite() = runBlocking {
        val shell = page("""<div id="root"></div>""", """<link rel="amphtml" href="https://example.com/amp/s">""")
        val fetched = mutableListOf<String>()
        val r = ArticleRepository.load("https://example.com/s") { fetched += it; if (it.contains("/amp/")) goodPage else shell }
        assertTrue(r is ArticleResult.Loaded)
        assertEquals(listOf("https://example.com/s", "https://example.com/amp/s"), fetched)
    }

    @Test fun anAmpCopyOnAnotherSiteIsNotFetched() = runBlocking {
        val shell = page("""<div id="root"></div>""", """<link rel="amphtml" href="https://cdn.other.net/amp/s">""")
        val fetched = mutableListOf<String>()
        val r = ArticleRepository.load("https://example.com/s2") { fetched += it; shell }
        assertEquals(ArticleResult.Unreadable, r)
        assertEquals(1, fetched.size)
        assertTrue(ArticleRepository.sameSite("https://www.example.com/a", "https://example.com/b"))
    }

    @Test fun networkFailureIsOfflineAndEmptyPageIsUnreadable() = runBlocking {
        assertEquals(ArticleResult.Offline, ArticleRepository.load("https://example.com/down") { error("boom") })
        assertEquals(ArticleResult.Unreadable, ArticleRepository.load("https://example.com/wall") { page("<p>Log in</p>") })
    }
}
