package com.studyplanner.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordConfigTest {

    @Test fun roundTripsThroughJson() {
        val config = WakeWordConfig(enabled = true, accessKey = "abc==", keyword = "COMPUTER", customWord = true, sensitivity = 0.8f)
        assertEquals(config, WakeWordConfig.fromJson(config.toJson()))
    }

    @Test fun defaultsAreOffAndSafe() {
        val config = WakeWordConfig.fromJson("{}")
        assertFalse(config.enabled)
        assertFalse(config.hasKey)
        assertEquals(WakeWordConfig.DEFAULT_KEYWORD, config.keyword)
        assertEquals(WakeWordConfig.DEFAULT_SENSITIVITY, config.sensitivity, 0f)
    }

    @Test fun unknownKeywordFallsBackToDefault() {
        assertEquals(WakeWordConfig.DEFAULT_KEYWORD, WakeWordConfig.fromJson("""{"keyword":"NOPE"}""").keyword)
    }

    @Test fun sensitivityIsClamped() {
        assertEquals(1f, WakeWordConfig.fromJson("""{"sensitivity":7}""").sensitivity, 0f)
        assertEquals(0f, WakeWordConfig.fromJson("""{"sensitivity":-2}""").sensitivity, 0f)
    }

    @Test fun builtInWordsMatchPorcupinesNames() {
        // These are passed to Porcupine.BuiltInKeyword.valueOf, so a typo would crash the service at start.
        val porcupine = setOf(
            "ALEXA", "AMERICANO", "BLUEBERRY", "BUMBLEBEE", "COMPUTER", "GRAPEFRUIT", "GRASSHOPPER",
            "HEY_GOOGLE", "HEY_SIRI", "JARVIS", "OK_GOOGLE", "PICOVOICE", "PORCUPINE", "TERMINATOR",
        )
        assertEquals(porcupine, WakeWordConfig.BUILT_IN.toSet())
        assertTrue(WakeWordConfig.DEFAULT_KEYWORD in WakeWordConfig.BUILT_IN)
    }
}
