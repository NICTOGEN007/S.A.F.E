package com.studyplanner.app.news

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsRankerTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L

    private fun story(
        title: String,
        source: String = "Wire A",
        hoursAgo: Double = 2.0,
        topic: NewsTopic = NewsTopic.World,
        weight: Double = 1.0,
        points: Int = 0,
    ) = RawStory(title, "https://example.com/${title.hashCode()}", source, now - (hoursAgo * hour).toLong(), topic, weight, points)

    @Test fun sameStoryFromTwoOutletsBecomesOneWithCoverageTwo() {
        val r = NewsRanker.rank(
            listOf(
                story("Ceasefire talks resume in Geneva after collapse", "BBC News"),
                story("Geneva ceasefire talks resume after collapse", "Al Jazeera"),
            ),
            now,
        )
        assertEquals(1, r.size)
        assertEquals(2, r[0].coverage)
    }

    @Test fun twoFeedsFromTheSameOutletCountOnce() {
        val r = NewsRanker.rank(
            listOf(
                story("Ceasefire talks resume in Geneva after collapse", "The Guardian"),
                story("Geneva ceasefire talks resume after collapse", "The Guardian"),
            ),
            now,
        )
        assertEquals(1, r.size)
        assertEquals(1, r[0].coverage)
    }

    @Test fun widelyReportedBeatsSingleSourceEvenIfOlder() {
        val r = NewsRanker.rank(
            listOf(
                story("Central bank raises interest rates unexpectedly", "BBC News", hoursAgo = 10.0),
                story("Central bank unexpectedly raises interest rates", "The New York Times", hoursAgo = 9.0),
                story("Central bank raises rates, surprising markets, interest", "NPR", hoursAgo = 9.5),
                story("Mayor opens new bicycle lane downtown", "NPR", hoursAgo = 0.5),
            ),
            now,
        )
        assertEquals(3, r[0].coverage)
    }

    @Test fun unrelatedStoriesStaySeparate() {
        val r = NewsRanker.rank(
            listOf(story("Volcano erupts near Naples", "BBC News"), story("Chipmaker unveils faster processor", "BBC News")),
            now,
        )
        assertEquals(2, r.size)
    }

    @Test fun representativeIsTheMostTrustedOutlet() {
        val r = NewsRanker.rank(
            listOf(
                story("Ceasefire talks resume in Geneva after collapse", "Small Blog", weight = 0.6),
                story("Geneva ceasefire talks resume after collapse", "BBC News", weight = 1.2),
            ),
            now,
        )
        assertEquals("BBC News", r.single().story.source)
    }

    @Test fun storiesOlderThanTwoDaysAreDropped() {
        val r = NewsRanker.rank(listOf(story("Old news about a flood", hoursAgo = 50.0), story("Fresh news about a flood", hoursAgo = 1.0)), now)
        assertEquals(listOf("Fresh news about a flood"), r.map { it.story.title })
    }

    @Test fun fluffRanksBelowNews() {
        val r = NewsRanker.rank(
            listOf(
                story("Best laptop deals this week", "The Verge", topic = NewsTopic.Tech, hoursAgo = 1.0),
                story("Regulators sue chipmaker over export breach", "The Verge", topic = NewsTopic.Tech, hoursAgo = 3.0),
            ),
            now,
        )
        assertEquals("Regulators sue chipmaker over export breach", r[0].story.title)
    }

    @Test fun hackerNewsPointsLiftAStory() {
        val r = NewsRanker.rank(
            listOf(
                story("Compiler bug found in popular toolchain", "Hacker News", topic = NewsTopic.Tech, hoursAgo = 4.0, points = 900),
                story("Phone maker adds a camera feature", "Wired", topic = NewsTopic.Tech, hoursAgo = 4.0),
            ),
            now,
        )
        assertEquals("Hacker News", r[0].story.source)
    }

    @Test fun jobsStoryAboutLayoffsBeatsGenericCareerAdvice() {
        val r = NewsRanker.rank(
            listOf(
                story("Five ways to ask for a raise", "CNBC", topic = NewsTopic.Jobs, hoursAgo = 1.0),
                story("Software firm lays off 3,000 as AI cuts demand", "TechCrunch", topic = NewsTopic.Jobs, hoursAgo = 6.0),
            ),
            now,
        )
        assertEquals("TechCrunch", r[0].story.source)
    }

    @Test fun briefTakesEachTopicsBestFewAndLeadsWithTheHighestScore() {
        val world = listOf(
            "Ceasefire talks resume in Geneva", "Volcano erupts near Naples", "Election commission certifies runoff result",
            "Floods displace thousands across river delta", "Parliament passes sweeping budget reform", "Port strike halts container shipping",
            "Earthquake damages historic bridge", "Envoys meet over border dispute",
        )
        val tech = listOf(
            "Chipmaker unveils faster processor", "Regulators sue cloud provider over outage", "Open source database changes its licence",
            "Messaging app adds encrypted backups", "Researchers find flaw in router firmware", "Startup demos humanoid warehouse robot",
            "Browser maker ships tracking protection", "Satellite internet reaches new regions",
        )
        val science = listOf("Telescope spots distant galaxy cluster", "Trial shows vaccine halves infections", "Probe samples asteroid dust", "Glacier retreat accelerates in survey")
        val stories = world.mapIndexed { i, t -> story(t, "BBC News", hoursAgo = 1.0 + i) } +
            tech.mapIndexed { i, t -> story(t, "Ars Technica", topic = NewsTopic.Tech, hoursAgo = 1.0 + i) } +
            science.mapIndexed { i, t -> story(t, "Nature", topic = NewsTopic.Science, hoursAgo = 1.0 + i) }
        val byTopic = NewsRanker.byTopic(NewsRanker.rank(stories, now))
        val brief = NewsRanker.brief(byTopic)
        assertEquals(5, brief.count { it.story.topic == NewsTopic.World })
        assertEquals(4, brief.count { it.story.topic == NewsTopic.Tech })
        assertEquals(2, brief.count { it.story.topic == NewsTopic.Science })
        assertEquals(0, brief.count { it.story.topic == NewsTopic.Jobs })
        assertTrue(brief.zipWithNext().all { (a, b) -> a.score >= b.score })
        assertEquals(8, byTopic.getValue(NewsTopic.World).size) // topic tabs keep more than the brief does
    }

    @Test fun pressReleaseWiresAreNeverShown() {
        val r = NewsRanker.rank(
            listOf(
                story("CompTIA appoints new chief product officer for AI-era workforce", "PR Newswire", topic = NewsTopic.Jobs),
                story("Retailer cuts 2,000 jobs as AI takes over support", "Reuters", topic = NewsTopic.Jobs, weight = 0.7),
            ),
            now,
        )
        assertEquals(listOf("Reuters"), r.map { it.story.source })
    }

    @Test fun aiLinkedJobsStoryOutranksAnOrdinaryLayoff() {
        val r = NewsRanker.rank(
            listOf(
                story("Salt mine announces layoffs after shutdown", "Local News", topic = NewsTopic.Jobs, weight = 0.7),
                story("Bank to cut thousands of roles as AI automates back office", "Bloomberg", topic = NewsTopic.Jobs, weight = 0.7),
            ),
            now,
        )
        assertEquals("Bloomberg", r[0].story.source)
    }

    @Test fun emptyInputGivesEmptyBrief() {
        assertTrue(NewsRanker.brief(NewsRanker.byTopic(NewsRanker.rank(emptyList(), now))).isEmpty())
        assertFalse(NewsRanker.byTopic(emptyList()).isEmpty()) // every topic is present, just empty
    }
}
