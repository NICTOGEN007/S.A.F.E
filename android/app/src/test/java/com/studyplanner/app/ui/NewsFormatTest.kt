package com.studyplanner.app.ui

import com.studyplanner.app.data.NewsItem
import org.junit.Assert.assertEquals
import org.junit.Test

class NewsFormatTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L

    @Test fun agoTextSteps() {
        assertEquals("just now", agoText(now - 20_000, now))
        assertEquals("12 min ago", agoText(now - 12 * min, now))
        assertEquals("3 h ago", agoText(now - 3 * 60 * min - 5 * min, now))
        assertEquals("Yesterday", agoText(now - 30 * 60 * min, now))
        assertEquals("4 days ago", agoText(now - 4 * 24 * 60 * min - 60 * min, now))
        assertEquals("just now", agoText(now + 5 * min, now)) // a clock a little ahead never shows a negative age
    }

    private fun item(id: String, score: Double, inBrief: Boolean, coverage: Int = 1) =
        NewsItem(id, "World", "Title $id", "BBC News", "https://example.com/$id", now - 3 * 60 * min, score, coverage, inBrief, 0)

    @Test fun briefIsOnlyFlaggedStoriesBiggestFirst() {
        val brief = briefOf(listOf(item("a", 3.0, true), item("b", 9.0, true), item("c", 20.0, false)))
        assertEquals(listOf("b", "a"), brief.map { it.id })
    }

    @Test fun metaShowsOutletCountOnlyWhenSeveralReportedIt() {
        assertEquals("BBC News · 3 h ago", storyMeta(item("a", 1.0, true, coverage = 1), now))
        assertEquals("BBC News · 3 h ago · 5 outlets", storyMeta(item("a", 1.0, true, coverage = 5), now))
    }
}
