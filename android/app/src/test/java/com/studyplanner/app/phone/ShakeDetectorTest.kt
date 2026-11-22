package com.studyplanner.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShakeDetectorTest {

    private val g = 9.81f
    private val stepNs = 20_000_000L // 50 readings a second, like SENSOR_DELAY_GAME

    /** Feeds [count] readings starting at [startNs]; returns the times at which a shake was reported. */
    private fun ShakeDetector.feed(startNs: Long, count: Int, reading: (Int) -> Float): List<Long> =
        (0 until count).mapNotNull { i ->
            val t = startNs + i * stepNs
            // Put the whole reading on one axis: only its size matters.
            if (onSample(t, 0f, reading(i), 0f)) t else null
        }

    @Test fun lyingStillNeverFires() {
        val d = ShakeDetector(ShakeSensitivity.Gentle)
        assertEquals(emptyList<Long>(), d.feed(0, 500) { g })
    }

    @Test fun aSingleKnockDoesNotFire() {
        val d = ShakeDetector(ShakeSensitivity.Gentle)
        // Two readings of a hard knock among a second of stillness.
        assertEquals(emptyList<Long>(), d.feed(0, 50) { i -> if (i == 20 || i == 21) 40f else g })
    }

    @Test fun footstepsDoNotFire() {
        val d = ShakeDetector(ShakeSensitivity.Normal)
        // A short hard jolt every 350 ms, like running with the phone in hand.
        assertEquals(emptyList<Long>(), d.feed(0, 500) { i -> if (i % 18 < 3) 25f else g })
    }

    @Test fun aBriskShakeFiresOnce() {
        val d = ShakeDetector(ShakeSensitivity.Normal)
        // Half a second of hard shaking with the odd reading through gravity as the phone turns round.
        val fired = d.feed(0, 25) { i -> if (i % 5 == 4) g else 22f }
        assertEquals(1, fired.size)
        // It needs at least a quarter second of shaking.
        assertTrue(fired.single() >= ShakeDetector.MIN_WINDOW_NS)
    }

    @Test fun oneLongShakeDoesNotFlickerTheLight() {
        val d = ShakeDetector(ShakeSensitivity.Normal)
        // A full second of shaking is still one shake, thanks to the rest after it.
        assertEquals(1, d.feed(0, 50) { 22f }.size)
    }

    @Test fun aSecondShakeAfterTheRestFiresAgain() {
        val d = ShakeDetector(ShakeSensitivity.Normal)
        assertEquals(1, d.feed(0, 25) { 22f }.size)
        val later = 25 * stepNs + ShakeDetector.COOLDOWN_NS
        assertEquals(1, d.feed(later, 25) { 22f }.size)
    }

    @Test fun sensitivitySetsHowHardTheShakeMustBe() {
        val medium = { _: Int -> 14f } // above Gentle's threshold, below Normal's and Firm's
        assertEquals(1, ShakeDetector(ShakeSensitivity.Gentle).feed(0, 25, medium).size)
        assertEquals(0, ShakeDetector(ShakeSensitivity.Normal).feed(0, 25, medium).size)
        assertEquals(0, ShakeDetector(ShakeSensitivity.Firm).feed(0, 25) { 17f }.size)
        assertEquals(1, ShakeDetector(ShakeSensitivity.Firm).feed(0, 25) { 20f }.size)
    }

    @Test fun resetForgetsAHalfFinishedShake() {
        val d = ShakeDetector(ShakeSensitivity.Normal)
        assertEquals(0, d.feed(0, 10) { 22f }.size) // 180 ms: not long enough yet
        d.reset()
        assertEquals(0, d.feed(10 * stepNs, 5) { 22f }.size) // would have completed it without the reset
    }

    @Test fun autoOffDefaultsToOneMinuteAndReadsBackSavedChoices() {
        assertEquals(ShakeAutoOff.Minute, ShakeAutoOff.DEFAULT)
        assertEquals(60, ShakeAutoOff.DEFAULT.seconds)
        assertEquals(ShakeAutoOff.FiveMinutes, ShakeAutoOff.parse("FiveMinutes"))
        assertEquals(0, ShakeAutoOff.parse("Never").seconds) // never turns off by itself
        assertEquals(ShakeAutoOff.DEFAULT, ShakeAutoOff.parse(null)) // older settings without the option
        assertEquals(ShakeAutoOff.DEFAULT, ShakeAutoOff.parse("TenHours"))
    }

    @Test fun savedSensitivityIsReadBackAndUnknownNamesFallBack() {
        assertEquals(ShakeSensitivity.Firm, ShakeSensitivity.parse("Firm"))
        assertEquals(ShakeSensitivity.DEFAULT, ShakeSensitivity.parse(null))
        assertEquals(ShakeSensitivity.DEFAULT, ShakeSensitivity.parse("Wobbly"))
        assertFalse(ShakeSensitivity.DEFAULT == ShakeSensitivity.Gentle) // gentle shakes are opt-in
    }
}
