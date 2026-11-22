package com.studyplanner.app.phone

/** How hard the phone must be shaken, as the total acceleration (gravity included, m/s²) that counts as a jolt. */
enum class ShakeSensitivity(val label: String, val threshold: Float) {
    Gentle("Gentle", 13f),
    Normal("Normal", 15f),
    Firm("Firm", 18f);

    companion object {
        val DEFAULT = Normal

        fun parse(name: String?): ShakeSensitivity = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/**
 * Spots a deliberate shake (a Motorola-style "chop chop" counts too) in accelerometer samples. Pure logic with no
 * Android in it, so it can be unit-tested.
 *
 * A sample jolts when the total acceleration is well above gravity. A shake is a stretch of at least [MIN_WINDOW_NS]
 * of the last [MAX_WINDOW_NS] in which three quarters of the samples jolt. A knock, a step or a bump in a bag gives
 * one or two jolts, not a quarter of a second of them. After a shake the detector rests for [COOLDOWN_NS], so one long
 * shake switches the light once rather than flickering it.
 */
class ShakeDetector(sensitivity: ShakeSensitivity) {

    private class Sample(val timeNs: Long, val jolt: Boolean)

    private val thresholdSq = sensitivity.threshold * sensitivity.threshold
    private val window = ArrayDeque<Sample>()
    private var jolts = 0
    private var restUntilNs = Long.MIN_VALUE

    /** Feeds one accelerometer reading. Returns true exactly when a shake has just been completed. */
    fun onSample(timeNs: Long, x: Float, y: Float, z: Float): Boolean {
        if (timeNs < restUntilNs) return false
        val jolt = x * x + y * y + z * z > thresholdSq
        window.addLast(Sample(timeNs, jolt))
        if (jolt) jolts++
        while (timeNs - window.first().timeNs > MAX_WINDOW_NS) {
            if (window.removeFirst().jolt) jolts--
        }
        val span = timeNs - window.first().timeNs
        if (window.size >= MIN_SAMPLES && span >= MIN_WINDOW_NS && jolts * 4 >= window.size * 3) {
            reset()
            restUntilNs = timeNs + COOLDOWN_NS
            return true
        }
        return false
    }

    /** Forgets what it has seen, e.g. while the phone is in a pocket or the sensor was paused. */
    fun reset() {
        window.clear()
        jolts = 0
    }

    companion object {
        const val MIN_WINDOW_NS = 250_000_000L
        const val MAX_WINDOW_NS = 500_000_000L
        const val COOLDOWN_NS = 1_200_000_000L
        const val MIN_SAMPLES = 4
    }
}
