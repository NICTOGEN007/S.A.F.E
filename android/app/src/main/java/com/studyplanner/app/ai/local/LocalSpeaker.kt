package com.studyplanner.app.ai.local

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Reads an on-phone answer aloud with Android's own text-to-speech, for when the PC (which normally speaks) isn't
 * there. Created on first use, so a phone that never asks for speech never starts the engine. All calls and callbacks
 * are on the main thread.
 */
class LocalSpeaker(context: Context) {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var waiting: String? = null
    private var utterance = 0

    /** Set by the caller: called when speaking has finished or failed (not when it is cut off by [stop]). */
    var onDone: () -> Unit = {}

    var speaking = false
        private set

    fun speak(text: String) {
        speaking = true
        when {
            tts == null -> {
                waiting = text
                tts = TextToSpeech(app) { status -> main.post { engineReady(status == TextToSpeech.SUCCESS) } }
            }
            ready -> say(text)
            else -> waiting = text // the engine is still starting
        }
    }

    private fun engineReady(ok: Boolean) {
        ready = ok
        val pending = waiting
        waiting = null
        val engine = tts
        if (!ok || engine == null) return finished()
        if (engine.setLanguage(Locale.getDefault()) < TextToSpeech.LANG_AVAILABLE) engine.setLanguage(Locale.US)
        if (pending != null) say(pending)
    }

    private fun say(text: String) {
        val engine = tts ?: return finished()
        val id = "safe-${++utterance}"
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { main.post { if (utteranceId == id) finished() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { main.post { if (utteranceId == id) finished() } }
        })
        val limit = TextToSpeech.getMaxSpeechInputLength() - 100
        if (engine.speak(text.take(limit), TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) finished()
    }

    private fun finished() {
        val was = speaking
        speaking = false
        if (was) onDone()
    }

    /** Cuts the speech off at once. */
    fun stop() {
        waiting = null
        tts?.stop()
        speaking = false
    }

    /** Lock or sign-out: let the engine go. */
    fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
        ready = false
    }
}
