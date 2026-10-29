package com.studyplanner.app.news

import org.junit.Assert.assertEquals
import org.junit.Test

class NewsPrefsTest {
    private val all = NewsTopic.entries.toSet()

    @Test fun nothingSavedMeansEverythingIsOn() {
        assertEquals(all, NewsPrefs.parse(null))
        assertEquals(all, NewsPrefs.parse(emptySet()))
    }

    @Test fun savedTopicsAreReadAndUnknownNamesIgnored() {
        assertEquals(setOf(NewsTopic.Tech, NewsTopic.Jobs), NewsPrefs.parse(setOf("Tech", "Jobs", "Sport")))
        assertEquals(all, NewsPrefs.parse(setOf("Sport"))) // nothing recognisable: fall back to everything
    }

    @Test fun briefQuotaIsUnchangedWhenAllTopicsAreOn() {
        assertEquals(NewsRanker.BRIEF_QUOTA, NewsRanker.briefQuota(all))
    }

    @Test fun briefKeepsItsLengthWhenTopicsAreOff() {
        val total = NewsRanker.BRIEF_QUOTA.values.sum()
        val techAndJobs = NewsRanker.briefQuota(setOf(NewsTopic.Tech, NewsTopic.Jobs))
        assertEquals(setOf(NewsTopic.Tech, NewsTopic.Jobs), techAndJobs.keys)
        assertEquals(total, techAndJobs.values.sum())
        assertEquals(true, techAndJobs.getValue(NewsTopic.Tech) > techAndJobs.getValue(NewsTopic.Jobs))
        assertEquals(total, NewsRanker.briefQuota(setOf(NewsTopic.Science)).getValue(NewsTopic.Science))
        assertEquals(emptyMap<NewsTopic, Int>(), NewsRanker.briefQuota(emptySet()))
    }
}
