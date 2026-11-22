package com.studyplanner.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DurationFormatTest {
    @Test fun clipLengthsRoundToTheNearestMinute() {
        assertEquals("3 min", formatDuration(179_000)) // a 2 min 59 s class clip used to read "2 min"
        assertEquals("1 min", formatDuration(10_000)) // anything with length reads at least a minute
        assertEquals("1 min", formatDuration(89_000))
        assertEquals("2 min", formatDuration(91_000))
        assertEquals("0 min", formatDuration(0))
        assertEquals("1 h", formatDuration(3_599_000))
        assertEquals("1 h 5 min", formatDuration(65 * 60_000L))
    }
}
