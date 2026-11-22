package com.studyplanner.app.phone

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign

/**
 * Spots the "twist twice" gesture in gyroscope readings: the wrist turned quickly one way, back, and one way again,
 * like Motorola's quick-capture gesture.
 *
 * Each turn is a burst of rotation about the phone's long axis (gyroscope y) faster than [thresholdRadS], with that
 * axis clearly leading the other two, so a shake or a chop (which tips the phone end over end) doesn't count. Turns
 * must alternate in direction, and [TURNS_NEEDED] of them must fall within [WINDOW_NS]. Walking, turning round, or
 * picking the phone up never turns the wrist that fast back and forth.
 */
class TwistDetector(private val thresholdRadS: Float = DEFAULT_THRESHOLD) {

    private val turns = ArrayDeque<Long>()
    private var lastDirection = 0f
    private var quietUntil = 0L

    /** Feeds one gyroscope reading (rad/s) taken at [timestampNs]. Returns true once per twist gesture. */
    fun onSample(timestampNs: Long, x: Float, y: Float, z: Float): Boolean {
        if (timestampNs < quietUntil) return false
        while (turns.isNotEmpty() && timestampNs - turns.first() > WINDOW_NS) turns.removeFirst()
        if (turns.isEmpty()) lastDirection = 0f

        val leads = abs(y) >= DOMINANCE * max(abs(x), abs(z))
        if (abs(y) < thresholdRadS || !leads) return false
        val direction = sign(y)
        if (direction == lastDirection) return false // still the same turn
        turns.addLast(timestampNs)
        lastDirection = direction
        if (turns.size < TURNS_NEEDED) return false
        reset()
        quietUntil = timestampNs + COOLDOWN_NS
        return true
    }

    fun reset() {
        turns.clear()
        lastDirection = 0f
    }

    companion object {
        /** About 290 degrees a second: a deliberate flick of the wrist. */
        const val DEFAULT_THRESHOLD = 5f
        /** The long axis must turn this many times faster than either other axis. */
        const val DOMINANCE = 1.5f
        /** Out, back, out. */
        const val TURNS_NEEDED = 3
        const val WINDOW_NS = 1_200_000_000L
        /** After a twist, a rest so the end of the same gesture can't start another. */
        const val COOLDOWN_NS = 2_000_000_000L
    }
}
