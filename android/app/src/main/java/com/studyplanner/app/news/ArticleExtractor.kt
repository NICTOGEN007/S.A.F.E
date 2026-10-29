package com.studyplanner.app.news

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** One piece of an article, in reading order. */
sealed interface ArticleBlock {
    val text: String

    data class Heading(override val text: String) : ArticleBlock
    data class Paragraph(override val text: String) : ArticleBlock
    data class Quote(override val text: String) : ArticleBlock
    data class Bullet(override val text: String) : ArticleBlock
}

/** An article boiled down to its words: no scripts, ads, menus or comments. */
data class Article(val title: String, val byline: String?, val blocks: List<ArticleBlock>) {
    val wordCount: Int get() = blocks.sumOf { b -> b.text.split(' ').count { it.isNotEmpty() } }

    /** Reading time at about 220 words a minute, never under a minute. */
    val minutes: Int get() = maxOf(1, (wordCount + 219) / 220)
}

/**
 * Pulls the readable text out of a news page. It finds the block of the page that holds the most paragraph text
 * (preferring an `<article>` or schema.org `articleBody`), then keeps its headings, paragraphs, quotes and bullets.
 * It gives up (returns null) when there is too little text to be an article, e.g. a paywall or a page built by
 * JavaScript, so the caller can fall back to the browser.
 */
object ArticleExtractor {
    private const val MIN_WORDS = 60
    private const val MIN_PARAGRAPH_CHARS = 25
    private const val MAX_BLOCKS = 400

    /** Things that are never article text, whatever they are called. */
    private val NOISE = "script,style,noscript,template,iframe,svg,form,button,nav,aside,footer,header,figure,figcaption," +
        "[role=navigation],[role=complementary],[role=banner],[aria-hidden=true],[hidden]"

    /**
     * Things that look like widgets by their class or id. A guess from a name can be wrong (CNBC and Wired put
     * "paywall" in the class of the whole story), so one that holds most of the page's text is kept: it is a wrapper.
     */
    private val WIDGETS =
        "[class*=comment],[class*=related],[class*=newsletter],[class*=share],[class*=social],[class*=promo]," +
            "[class*=advert],[class*=-ad-],[class*=sponsor],[class*=subscribe],[class*=paywall],[class*=recommend]," +
            "[id*=comment],[id*=related],[id*=newsletter],[id*=share],[id*=advert]"
    private const val WRAPPER_SHARE = 0.4

    private val BOILERPLATE = Regex(
        "^(advertisement|ad|sponsored|share|share this|share this article|follow us|read more|read also|also read|" +
            "related|related stories|related articles|subscribe|sign up|sign up for.*|newsletter|click here.*|" +
            "listen to this article|copy link|link copied|comments?|more from.*|recommended.*)[:.!]?$",
        RegexOption.IGNORE_CASE,
    )
    private val SPACES = Regex("\\s+")
    private val SENTENCE_END = Regex("(?<=[.!?\u201d\"])\\s+(?=[A-Z\u201c\"])")
    private val DATE_ONWARDS = Regex("""\b(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\.? \d{1,2},? \d{4}.*""", RegexOption.IGNORE_CASE)
    private val BY_PREFIX = Regex("^by\\s+", RegexOption.IGNORE_CASE)

    /** Where the article ends and the page's furniture begins: everything from one of these on is dropped. */
    private val END_HEADING = Regex(
        "^(related.*|details|share.*|comments?|more (stories|from|news).*|you may also like|recommended.*|tags?|topics?|" +
            "read next|up next|latest (news|stories)|trending)$",
        RegexOption.IGNORE_CASE,
    )
    private val END_PARAGRAPH = Regex("^(copyright|©|all rights reserved).*", RegexOption.IGNORE_CASE)

    fun extract(html: String, baseUrl: String = ""): Article? {
        val doc = runCatching { Jsoup.parse(html, baseUrl) }.getOrNull() ?: return null
        val title = titleOf(doc)
        val byline = bylineOf(doc)
        // Read the structured copy before the scripts that hold it are stripped.
        val structured = structuredBody(doc)?.let { Article(title, byline, it) }?.takeIf { it.wordCount >= MIN_WORDS }
        val fromPage = fromMarkup(doc, title)?.let { Article(title, byline, it) }

        // A page built by scripts has little or no text in its markup but often carries the whole story as data; a
        // paywalled page shows the markup's teaser. Take whichever has clearly more.
        return when {
            fromPage == null -> structured
            structured != null && structured.wordCount > fromPage.wordCount * 3 / 2 -> structured
            else -> fromPage
        }
    }

    /** The address of the page's AMP copy, which is plain server-built HTML even when the main page is not. */
    fun ampLink(html: String, baseUrl: String): String? {
        val doc = runCatching { Jsoup.parse(html, baseUrl) }.getOrNull() ?: return null
        val link = doc.selectFirst("link[rel=amphtml]")?.absUrl("href").orEmpty()
        return link.takeIf { it.startsWith("https://") }
    }

    private fun fromMarkup(doc: Document, title: String): List<ArticleBlock>? {
        doc.select(NOISE).remove()
        val total = textLength(doc.body())
        val widgets = doc.select(WIDGETS).filter { total == 0 || textLength(it) < total * WRAPPER_SHARE }
        widgets.forEach { it.remove() }

        val root = bestContainer(doc) ?: return null
        val blocks = blocksOf(root, title)
        return blocks.takeIf { wordsIn(it) >= MIN_WORDS }
    }

    private fun wordsIn(blocks: List<ArticleBlock>) = blocks.sumOf { b -> b.text.split(' ').count { it.isNotEmpty() } }

    /** The `articleBody` that most news sites publish as schema.org JSON-LD for search engines, as paragraphs. */
    private fun structuredBody(doc: Document): List<ArticleBlock>? {
        for (script in doc.select("script[type=application/ld+json]")) {
            val body = runCatching { findBody(JSONTokener(script.data()).nextValue()) }.getOrNull() ?: continue
            val paragraphs = paragraphsOf(body)
            if (paragraphs.isNotEmpty()) return paragraphs.map { ArticleBlock.Paragraph(it) }
        }
        return null
    }

    private fun findBody(node: Any?): String? = when (node) {
        is JSONObject -> node.optString("articleBody").takeIf { it.length > 200 }
            ?: node.keys().asSequence().firstNotNullOfOrNull { findBody(node.opt(it)) }
        is JSONArray -> (0 until node.length()).firstNotNullOfOrNull { findBody(node.opt(it)) }
        else -> null
    }

    /** Splits on line breaks; a body that arrives as one block is cut into paragraphs of about three sentences. */
    private fun paragraphsOf(body: String): List<String> {
        val text = Jsoup.parse(body).wholeText()
        val lines = text.split('\n').map(::clean).filter { it.length >= MIN_PARAGRAPH_CHARS }
        if (lines.size > 1) return lines.distinct()
        val sentences = clean(text).split(SENTENCE_END).filter { it.isNotBlank() }
        return sentences.chunked(3).map { it.joinToString(" ") }.filter { it.length >= MIN_PARAGRAPH_CHARS }
    }

    private fun titleOf(doc: Document): String {
        val og = doc.select("meta[property=og:title]").attr("content")
        val h1 = doc.selectFirst("h1")?.text().orEmpty()
        return clean(og.ifEmpty { h1 }.ifEmpty { doc.title() })
    }

    private fun bylineOf(doc: Document): String? {
        val meta = doc.select("meta[name=author],meta[property=article:author]").firstOrNull { it.attr("content").isNotBlank() }
        val text = meta?.attr("content")
            ?: doc.selectFirst("[rel=author],[itemprop=author],[class*=byline],[class*=author]")?.text()
        // Some sites put a profile URL in the author meta, or the date and a show name in the byline's box; neither is a name.
        return text?.let(::clean)
            ?.replace(DATE_ONWARDS, "")?.replace(BY_PREFIX, "")?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 60 && !it.startsWith("http") }
    }

    /** The element holding the most paragraph text. A semantic `<article>` wins over a div that merely scores higher. */
    private fun bestContainer(doc: Document): Element? {
        val semantic = doc.select("[itemprop=articleBody],article").maxByOrNull { textLength(it) }
        if (semantic != null && textLength(semantic) >= MIN_WORDS * 5) return semantic

        val scores = HashMap<Element, Int>()
        for (p in doc.select("p")) {
            val len = p.text().length
            if (len < MIN_PARAGRAPH_CHARS) continue
            // Credit the paragraph's parent fully and its grandparent half, so a wrapper of several sections can win.
            p.parent()?.let { scores.merge(it, len, Int::plus) }
            p.parent()?.parent()?.let { scores.merge(it, len / 2, Int::plus) }
        }
        return scores.maxByOrNull { it.value }?.key ?: semantic
    }

    private fun textLength(e: Element) = e.select("p").sumOf { it.text().length }

    private fun blocksOf(root: Element, title: String): List<ArticleBlock> {
        val out = ArrayList<ArticleBlock>()
        val seen = HashSet<String>()

        fun add(block: ArticleBlock) {
            val t = block.text
            // Pages repeat lines (pull quotes, mobile and desktop copies); the first one is enough.
            if (out.size < MAX_BLOCKS && seen.add(t)) out.add(block)
        }

        for (e in root.select("h2,h3,h4,p,blockquote,li")) {
            val text = clean(e.text())
            // The article is over once the page turns to related links or legal small print.
            if (END_PARAGRAPH.matches(text) || (e.tagName().startsWith("h") && END_HEADING.matches(text))) break
            when (e.tagName()) {
                "h2", "h3", "h4" -> if (text.isNotEmpty() && text != title && text.length <= 140) add(ArticleBlock.Heading(text))
                "p" -> if (isText(text) && e.parent()?.tagName() != "blockquote") add(ArticleBlock.Paragraph(text))
                "blockquote" -> if (isText(text)) add(ArticleBlock.Quote(text))
                // A list item that is only a link is a menu entry; a real bullet is a sentence.
                "li" -> if (isText(text) && text.length >= 40 && !text.startsWith("Embed") && e.parents().none { it.tagName() == "nav" }) add(ArticleBlock.Bullet(text))
            }
        }
        // A heading with nothing after it (the page's trailing "Related") is dropped.
        while (out.lastOrNull() is ArticleBlock.Heading) out.removeAt(out.lastIndex)
        return out
    }

    private fun isText(s: String) = s.length >= MIN_PARAGRAPH_CHARS && !BOILERPLATE.matches(s)

    private fun clean(s: String) = s.replace(' ', ' ').replace(SPACES, " ").trim()
}
