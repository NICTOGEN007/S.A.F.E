package com.studyplanner.app.news

import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/** Reads RSS 2.0, RSS 1.0 (RDF) and Atom into [RawStory]s. Anything it can't make sense of is skipped. */
object RssParser {
    private val POINTS = Regex("""Points:\s*(\d+)""")
    private val TAGS = Regex("<[^>]*>")
    private val SPACES = Regex("\\s+")

    fun parse(xml: ByteArray, feed: NewsFeed): List<RawStory> {
        // A feed has no business declaring entities; refusing them closes off entity-expansion tricks.
        val head = String(xml, 0, minOf(xml.size, 4096), Charsets.UTF_8)
        if (head.contains("<!ENTITY")) return emptyList()
        val doc = runCatching {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(xml))
        }.getOrNull() ?: return emptyList()

        val nodes = doc.getElementsByTagName("item").takeIf { it.length > 0 } ?: doc.getElementsByTagName("entry")
        val out = ArrayList<RawStory>(nodes.length)
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as? Element ?: continue
            story(e, feed)?.let(out::add)
        }
        return out
    }

    private fun story(e: Element, feed: NewsFeed): RawStory? {
        var title = clean(text(e, "title"))
        val link = link(e)
        if (title.isEmpty() || !link.startsWith("http")) return null
        var source = feed.name
        // Google News: "Headline - Outlet", with the outlet repeated in <source>.
        if (feed.name == "Google News") {
            val outlet = clean(text(e, "source"))
            val cut = title.lastIndexOf(" - ")
            if (cut > 0) {
                if (outlet.isEmpty()) source = title.substring(cut + 3).trim()
                title = title.substring(0, cut).trim()
            }
            if (outlet.isNotEmpty()) source = outlet
        }
        val whenText = text(e, "pubDate").ifEmpty { text(e, "dc:date") }.ifEmpty { text(e, "published") }.ifEmpty { text(e, "updated") }
        val at = date(whenText) ?: return null
        val points = POINTS.find(text(e, "description"))?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return RawStory(title, link, source, at, feed.topic, feed.weight, points)
    }

    private fun link(e: Element): String {
        // Atom puts the address in href; RSS puts it in the element's text.
        val links = e.getElementsByTagName("link")
        var fallback = ""
        for (i in 0 until links.length) {
            val l = links.item(i) as? Element ?: continue
            if (l.parentNode !== e) continue
            val href = l.getAttribute("href")
            if (href.isNotEmpty()) {
                val rel = l.getAttribute("rel")
                if (rel.isEmpty() || rel == "alternate") return href.trim()
                if (fallback.isEmpty()) fallback = href.trim()
            } else {
                val t = l.textContent.trim()
                if (t.isNotEmpty()) return t
            }
        }
        return fallback
    }

    /** Text of the first direct child called [tag] (so a nested element of the same name isn't picked up). */
    private fun text(e: Element, tag: String): String {
        var n: Node? = e.firstChild
        while (n != null) {
            if (n is Element && n.tagName == tag) return n.textContent.orEmpty().trim()
            n = n.nextSibling
        }
        return ""
    }

    private fun clean(s: String) = s.replace(TAGS, " ").replace(SPACES, " ").trim()

    // "Tue, 27 Oct 2026 23:02:38 EDT": RFC 1123 only allows GMT or a numeric offset, so zone names need their own pattern.
    private val ZONE_NAME = DateTimeFormatter.ofPattern("[EEE, ]d MMM yyyy HH:mm[:ss] z", Locale.ENGLISH)

    private fun date(s: String): Long? {
        if (s.isBlank()) return null
        val t = s.trim()
        return runCatching { ZonedDateTime.parse(t, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(t).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.parse(t).toEpochMilli() }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(t, ZONE_NAME).toInstant().toEpochMilli() }.getOrNull()
            // A date with no time (Nature): call it midday UTC so it lands on the right day almost everywhere.
            ?: runCatching { LocalDate.parse(t).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }
}
