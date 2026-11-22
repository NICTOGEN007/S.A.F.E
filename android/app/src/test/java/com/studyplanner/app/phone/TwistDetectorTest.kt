package com.studyplanner.app.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class TwistDetectorTest {

    private val stepNs = 20_000_000L // 50 readings a second, like SENSOR_DELAY_GAME

    /** Feeds readings from [rates] (x, y, z in rad/s) starting at [startNs]; returns how many twists were reported. */
    private fun TwistDetector.feed(startNs: Long, rates: List<Triple<Float, Float, Float>>): Int =
        rates.withIndex().count { (i, r) -> onSample(startNs + i * stepNs, r.first, r.second, r.third) }

    /** [turns] flicks about the long axis, alternating direction, each [turnMs] long with [gapMs] of stillness after. */
    private fun twists(turns: Int, speed: Float = 8f, turnMs: Int = 140, gapMs: Int = 60, otherAxes: Float = 1f) =
        (0 until turns).flatMap { t ->
            val sign = if (t % 2 == 0) 1f else -1f
            List(turnMs / 20) { Triple(otherAxes, sign * speed, otherAxes) } + List(gapMs / 20) { Triple(0f, 0f, 0f) }
        }

    private fun still(ms: Int) = List(ms / 20) { Triple(0.02f, -0.01f, 0.03f) }

    @Test fun lyingStillNeverFires() {
        assertEquals(0, TwistDetector().feed(0, still(10_000)))
    }

    @Test fun twistingTwiceFiresOnce() {
        // Out, back, out, back: the fourth turn falls in the rest after the gesture and doesn't fire again.
        assertEquals(1, TwistDetector().feed(0, twists(4)))
    }

    @Test fun oneTwistAndBackIsNotEnough() {
        assertEquals(0, TwistDetector().feed(0, twists(2) + still(2_000)))
    }

    @Test fun slowTurnsDoNotCount() {
        // Turning the phone over to look at it: well under the threshold.
        assertEquals(0, TwistDetector().feed(0, twists(6, speed = 3f)))
    }

    @Test fun turnsTooFarApartDoNotAddUp() {
        assertEquals(0, TwistDetector().feed(0, twists(4, gapMs = 700)))
    }

    @Test fun aShakeOrChopTurningOtherAxesDoesNotCount() {
        // Fast rotation about y, but the phone is tumbling even faster about x and z.
        assertEquals(0, TwistDetector().feed(0, twists(6, speed = 8f, otherAxes = 9f)))
    }

    @Test fun turningTheSameWayRepeatedlyDoesNotCount() {
        val sameWay = (0 until 5).flatMap { List(7) { Triple(0f, 8f, 0f) } + List(3) { Triple(0f, 0f, 0f) } }
        assertEquals(0, TwistDetector().feed(0, sameWay))
    }

    @Test fun aSecondGestureAfterTheRestFiresAgain() {
        val d = TwistDetector()
        val first = twists(3)
        assertEquals(1, d.feed(0, first))
        val later = first.size * stepNs + TwistDetector.COOLDOWN_NS
        assertEquals(1, d.feed(later, twists(3)))
    }
}
