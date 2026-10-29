package com.studyplanner.app.news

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

    private val NOISE = "script,style,noscript,template,iframe,svg,form,button,nav,aside,footer,header,figure,figcaption," +
        "[role=navigation],[role=complementary],[role=banner],[aria-hidden=true],[hidden]," +
        "[class*=comment],[class*=related],[class*=newsletter],[class*=share],[class*=social],[class*=promo]," +
        "[class*=advert],[class*=-ad-],[class*=sponsor],[class*=subscribe],[class*=paywall],[class*=recommend]," +
        "[id*=comment],[id*=related],[id*=newsletter],[id*=share],[id*=advert]"

    private val BOILERPLATE = Regex(
        "^(advertisement|ad|sponsored|share|share this|share this article|follow us|read more|read also|also read|" +
            "related|related stories|related articles|subscribe|sign up|sign up for.*|newsletter|click here.*|" +
            "listen to this article|copy link|link copied|comments?|more from.*|recommended.*)[:.!]?$",
        RegexOption.IGNORE_CASE,
    )
    private val SPACES = Regex("\\s+")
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
        doc.select(NOISE).remove()

        val root = bestContainer(doc) ?: return null
        val blocks = blocksOf(root, title)
        if (blocks.sumOf { b -> b.text.split(' ').count { it.isNotEmpty() } } < MIN_WORDS) return null
        return Article(title, byline, blocks)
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
