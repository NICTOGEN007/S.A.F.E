package com.studyplanner.app.ai

/**
 * Decides when you've finished talking, from the loudness of each short slice of microphone audio.
 * It learns the room's background level from the first moments, treats a few louder slices in a row as
 * speech, and calls it done after a pause. Pure arithmetic, so it's tested without a microphone.
 */
class Endpointer(
    private val sliceMs: Int,
    private val calibrationMs: Int = 300,
    private val minLevel: Int = 450,
    private val needLoudSlices: Int = 3,
    private val pauseMs: Int = 1300,
    private val giveUpMs: Int = 7000,
    private val maxMs: Int = 30_000,
) {
    enum class Verdict { Listening, Finished, NothingSaid, TooLong }

    private var elapsed = 0
    private var floor = Int.MAX_VALUE
    private var loudRun = 0
    private var quietFor = 0

    /** True once enough loud slices in a row have been heard. */
    var heardSpeech = false
        private set

    /** The level that counts as speech, for showing on screen. */
    val threshold: Int get() = maxOf(minLevel, if (floor == Int.MAX_VALUE) 0 else floor * 3)

    fun feed(level: Int): Verdict {
        elapsed += sliceMs
        if (elapsed <= calibrationMs) {
            floor = minOf(floor, level)
            return Verdict.Listening
        }
        if (level > threshold) {
            loudRun++
            quietFor = 0
            if (loudRun >= needLoudSlices) heardSpeech = true
        } else {
            loudRun = 0
            if (heardSpeech) quietFor += sliceMs
        }
        return when {
            heardSpeech && quietFor >= pauseMs -> Verdict.Finished
            elapsed >= maxMs -> if (heardSpeech) Verdict.TooLong else Verdict.NothingSaid
            !heardSpeech && elapsed >= giveUpMs -> Verdict.NothingSaid
            else -> Verdict.Listening
        }
    }
}
