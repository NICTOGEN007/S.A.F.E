package com.studyplanner.app.news

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsRepositoryTest {
    private val now = 1_800_000_000_000L

    private fun ranked(title: String, topic: NewsTopic, score: Double, coverage: Int = 1) =
        RankedStory(RawStory(title, "https://example.com/${title.hashCode()}", "Wire", now - 3_600_000, topic, 1.0), coverage, score)

    @Test fun rowsAreRankedPerTopicAndBriefIsFlagged() {
        val world = (0 until 7).map { ranked("World story $it", NewsTopic.World, 10.0 - it) }
        val tech = (0 until 2).map { ranked("Tech story $it", NewsTopic.Tech, 9.0 - it) }
        val items = NewsRepository.buildItems(world + tech)

        val w = items.filter { it.topic == "World" }
        assertEquals((0 until 7).toList(), w.map { it.rank })
        assertEquals(5, w.count { it.inBrief }) // the brief takes 5 world stories
        assertEquals(listOf(true, true, true, true, true, false, false), w.map { it.inBrief })
        assertEquals(2, items.count { it.topic == "Tech" && it.inBrief })
        assertEquals(9, items.size)
    }

    @Test fun idsAreStableAndUnique() {
        val items = NewsRepository.buildItems((0 until 5).map { ranked("Story $it", NewsTopic.World, 5.0 - it) })
        assertEquals(items.size, items.map { it.id }.toSet().size)
        assertEquals(NewsRepository.idFor("https://example.com/a"), NewsRepository.idFor("https://example.com/a"))
        assertTrue(NewsRepository.idFor("https://example.com/a") != NewsRepository.idFor("https://example.com/b"))
    }

    @Test fun nothingRankedGivesNoRows() {
        assertTrue(NewsRepository.buildItems(emptyList()).isEmpty())
    }

    @Test fun switchedOffTopicsAreLeftOutAndTheBriefStaysFull() {
        val world = (0 until 8).map { ranked("World story $it", NewsTopic.World, 10.0 - it) }
        val tech = (0 until 8).map { ranked("Tech story $it", NewsTopic.Tech, 9.0 - it) }
        val items = NewsRepository.buildItems(world + tech, setOf(NewsTopic.Tech))
        assertEquals(setOf("Tech"), items.map { it.topic }.toSet())
        assertEquals(8, items.size)
        assertEquals(8, items.count { it.inBrief }) // all of the topic's stories fit; the brief is not left short by the others being off
    }
}
