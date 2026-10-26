package com.studyplanner.app.ai

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/** How a capture ended. */
enum class CaptureEnd { Spoke, NothingSaid, Stopped, Failed }

/**
 * Streams microphone audio (16 kHz, 16-bit mono) in small pieces while you talk and stops by itself when you
 * pause. The caller owns the network: it gets each piece through [capture]'s callback.
 *
 * The caller must hold the microphone permission and be in the foreground.
 */
class MicStreamer {

    @Volatile private var stopRequested = false

    /** Ends the capture now, as if you had stopped talking. */
    fun stop() {
        stopRequested = true
    }

    @SuppressLint("MissingPermission") // checked by the caller before starting
    suspend fun capture(onChunk: (ByteArray) -> Unit, onLevel: (Float) -> Unit): CaptureEnd =
        withContext(Dispatchers.IO) {
            stopRequested = false
            val sliceSamples = SAMPLE_RATE * SLICE_MS / 1000
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuffer <= 0) return@withContext CaptureEnd.Failed
            val record = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuffer, sliceSamples * 2 * 4),
                )
            } catch (e: Exception) {
                return@withContext CaptureEnd.Failed
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return@withContext CaptureEnd.Failed
            }
            val endpointer = Endpointer(SLICE_MS)
            val samples = ShortArray(sliceSamples)
            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) return@withContext CaptureEnd.Failed
                while (true) {
                    if (stopRequested) return@withContext if (endpointer.heardSpeech) CaptureEnd.Stopped else CaptureEnd.NothingSaid
                    var filled = 0
                    while (filled < sliceSamples) {
                        val n = record.read(samples, filled, sliceSamples - filled)
                        if (n <= 0) return@withContext CaptureEnd.Failed
                        filled += n
                    }
                    val bytes = ByteArray(sliceSamples * 2)
                    var sumSquares = 0.0
                    for (i in 0 until sliceSamples) {
                        val s = samples[i].toInt()
                        bytes[2 * i] = (s and 0xFF).toByte()
                        bytes[2 * i + 1] = (s shr 8).toByte()
                        sumSquares += s.toDouble() * s
                    }
                    val level = sqrt(sumSquares / sliceSamples).toInt()
                    onChunk(bytes)
                    onLevel((level / 6000f).coerceIn(0f, 1f))
                    when (endpointer.feed(level)) {
                        Endpointer.Verdict.Listening -> Unit
                        Endpointer.Verdict.Finished, Endpointer.Verdict.TooLong -> return@withContext CaptureEnd.Spoke
                        Endpointer.Verdict.NothingSaid -> return@withContext CaptureEnd.NothingSaid
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                CaptureEnd.Failed
            } finally {
                runCatching { record.stop() }
                record.release()
            }
        }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val SLICE_MS = 50
    }
}
