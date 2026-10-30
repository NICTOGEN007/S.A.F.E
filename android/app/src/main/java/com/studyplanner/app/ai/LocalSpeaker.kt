package com.studyplanner.app.ai

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Says short confirmations ("Calling Ahmed.") with the phone's own text-to-speech, so they need no trip to the
 * server. [speak] returns when the sentence has been spoken (or gave up). Call from one coroutine at a time.
 */
class LocalSpeaker(private val context: Context) {

    private var engine: TextToSpeech? = null
    private var failed = false

    private suspend fun ready(): TextToSpeech? {
        engine?.let { return it }
        if (failed) return null
        val up = CompletableDeferred<Boolean>()
        val created = TextToSpeech(context) { status -> up.complete(status == TextToSpeech.SUCCESS) }
        if (withTimeoutOrNull(INIT_MS) { up.await() } != true) {
            created.shutdown()
            failed = true
            return null
        }
        engine = created
        return created
    }

    suspend fun speak(text: String) {
        val tts = ready() ?: return
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Unit>()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(Unit) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { if (utteranceId == id) done.complete(Unit) }
            override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) done.complete(Unit) }
        })
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) return
        withTimeoutOrNull(SPEAK_MS) { done.await() }
    }

    fun shutdown() {
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
        engine = null
    }

    private companion object {
        const val INIT_MS = 4_000L
        const val SPEAK_MS = 20_000L
    }
}
