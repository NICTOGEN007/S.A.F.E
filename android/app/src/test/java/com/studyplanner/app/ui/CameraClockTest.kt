package com.studyplanner.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraClockTest {
    private fun s(seconds: Long) = seconds * 1_000_000_000L

    @Test fun recordingClockReadsLikeACamerasTimer() {
        assertEquals("0:00", clock(0))
        assertEquals("0:07", clock(s(7) + 900_000_000)) // whole seconds only
        assertEquals("12:45", clock(s(12 * 60 + 45)))
        assertEquals("1:02:03", clock(s(3600 + 2 * 60 + 3)))
    }
}
