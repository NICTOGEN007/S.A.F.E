package com.studyplanner.app.ai

import com.studyplanner.app.ai.NameMatcher.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NameMatcherTest {

    private val apps = listOf("WhatsApp", "Chrome", "Chrome Beta", "Camera", "Google Maps", "Spotify")
    private val people = listOf("Ahmed Khan", "Ahmed Ali", "Sara", "Mom", "Dr. O'Brien")

    @Test fun exactNameWinsOverLongerOnes() {
        assertEquals(Result.One(1), NameMatcher.find("chrome", apps))
    }

    @Test fun toleratesHowSpeechSplitsNames() {
        assertEquals(Result.One(0), NameMatcher.find("what's app", apps))
        assertEquals(Result.One(4), NameMatcher.find("maps", apps))
        assertEquals(Result.One(4), NameMatcher.find("o'brien", people))
    }

    @Test fun toleratesSmallMishearings() {
        assertEquals(Result.One(5), NameMatcher.find("spotifi", apps))
        assertEquals(Result.One(2), NameMatcher.find("sarah", people))
    }

    @Test fun sharedFirstNameIsAmbiguousNotGuessed() {
        val r = NameMatcher.find("ahmed", people)
        assertTrue(r is Result.Many)
        assertEquals(listOf(0, 1), (r as Result.Many).indexes)
        assertEquals(Result.One(1), NameMatcher.find("ahmed ali", people))
    }

    @Test fun unrelatedNamesDontMatch() {
        assertEquals(Result.None, NameMatcher.find("netflix", apps))
        assertEquals(Result.None, NameMatcher.find("", apps))
        assertEquals(Result.None, NameMatcher.find("zed", emptyList()))
    }
}
