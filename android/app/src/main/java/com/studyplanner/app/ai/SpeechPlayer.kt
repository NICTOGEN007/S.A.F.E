package com.studyplanner.app.ai

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plays the server's spoken sentences one after another, as they arrive. [stop] cuts it off at once, which
 * is what interrupting a reply does. Call [enqueue] and [stop] from one thread (the main thread).
 */
class SpeechPlayer(private val scope: CoroutineScope) {

    private val _speaking = MutableStateFlow(false)

    /** True from the first queued sentence until the last one has finished playing. */
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private val _level = MutableStateFlow(0f)

    /** How loud the sound being heard right now is, 0..1, for the orb to move with. */
    val level: StateFlow<Float> = _level.asStateFlow()

    private var queue = Channel<ByteArray>(Channel.UNLIMITED)
    private var pending = AtomicInteger(0)
    private var worker: Job? = null
    private var meter: Job? = null

    // Loudness of everything written to the current track, one value per slice, read back at the play head.
    private val envelope = ArrayList<Float>()
    @Volatile private var meterTrack: AudioTrack? = null
    @Volatile private var sliceFrames = 1

    fun enqueue(wav: ByteArray) {
        if (worker == null) {
            val q = queue
            val count = pending
            worker = scope.launch(Dispatchers.IO) { play(q, count) }
            meter = scope.launch(Dispatchers.Default) { follow() }
        }
        pending.incrementAndGet()
        _speaking.value = true
        queue.trySend(wav)
    }

    fun stop() {
        worker?.cancel()
        worker = null
        meter?.cancel()
        meter = null
        meterTrack = null
        _level.value = 0f
        queue.close()
        queue = Channel(Channel.UNLIMITED)
        pending = AtomicInteger(0)
        _speaking.value = false
    }

    private suspend fun play(input: Channel<ByteArray>, pending: AtomicInteger) {
        var track: AudioTrack? = null
        var rate = 0
        var channels = 0
        var framesWritten = 0L
        try {
            while (true) {
                val wav = input.receiveCatching().getOrNull() ?: return
                val info = Wav.parse(wav)
                if (info == null) {
                    pending.decrementAndGet()
                    if (pending.get() == 0) idle(input)
                    continue
                }
                if (track != null && (rate != info.sampleRate || channels != info.channels)) {
                    drain(track, framesWritten, pending, info.sampleRate)
                    meterTrack = null
                    track.release()
                    track = null
                }
                if (track == null) {
                    track = newTrack(info.sampleRate, info.channels)
                    rate = info.sampleRate
                    channels = info.channels
                    framesWritten = 0
                    synchronized(envelope) { envelope.clear() }
                    sliceFrames = rate / SLICES_PER_SECOND
                    track.play()
                    meterTrack = track
                }
                val slices = Wav.envelope(wav, info, sliceFrames)
                synchronized(envelope) { slices.forEach(envelope::add) }
                var offset = info.dataOffset
                val end = info.dataOffset + info.dataLength
                while (offset < end) {
                    currentCoroutineContext().ensureActive()
                    val n = track.write(wav, offset, minOf(CHUNK, end - offset))
                    if (n <= 0) break
                    offset += n
                }
                framesWritten += info.dataLength / (2 * info.channels)
                pending.decrementAndGet()
                if (pending.get() == 0) {
                    // Nothing else waiting: let this sentence finish, but start the next one the moment it arrives.
                    drain(track, framesWritten, pending, rate)
                    if (pending.get() == 0) {
                        meterTrack = null
                        track.release()
                        track = null
                        idle(input)
                    }
                }
            }
        } finally {
            // Cut off (stop) or finished: free the speaker either way.
            meterTrack = null
            track?.let { runCatching { it.pause(); it.flush() }; it.release() }
        }
    }

    /** Publishes the loudness at the play head, so the orb moves with what is being heard, not what was queued. */
    private suspend fun follow() {
        while (true) {
            delay(METER_MS)
            val track = meterTrack
            val level = if (track == null) 0f else runCatching {
                val frame = (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL) / sliceFrames
                synchronized(envelope) { envelope.getOrNull(frame.toInt()) } ?: 0f
            }.getOrDefault(0f)
            _level.value = level
        }
    }

    /** Marks the player idle, unless it was stopped meanwhile and a newer queue has taken over. */
    private fun idle(input: Channel<ByteArray>) {
        if (input === queue) _speaking.value = false
    }

    /** Waits until what has been written has been heard, or until more sound is queued behind it. */
    private suspend fun drain(track: AudioTrack, frames: Long, pending: AtomicInteger, rate: Int) {
        val deadline = System.currentTimeMillis() + frames * 1000 / rate + 1500
        while (System.currentTimeMillis() < deadline && pending.get() == 0) {
            if ((track.playbackHeadPosition.toLong() and 0xFFFFFFFFL) >= frames) return
            delay(20)
        }
    }

    private fun newTrack(rate: Int, channels: Int): AudioTrack {
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(mask)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, rate * channels * 2 / 2)) // about half a second
            .build()
    }

    private companion object {
        const val CHUNK = 8192
        const val SLICES_PER_SECOND = 50
        const val METER_MS = 30L
    }
}
