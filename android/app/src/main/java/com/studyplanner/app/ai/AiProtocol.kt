package com.studyplanner.app.ai

import org.json.JSONObject

/** What the assistant server sends. A spoken piece arrives as its JSON line and then a binary WAV; see [FramePairer]. */
sealed interface ServerMessage {
    /** What the server heard you say. */
    data class Transcript(val text: String) : ServerMessage

    /** Nothing intelligible was heard. */
    data object Empty : ServerMessage

    /** One sentence of a streamed answer, with its spoken WAV when there is one. */
    class ReplyChunk(val text: String, val audio: ByteArray?) : ServerMessage

    /** The streamed answer is complete; [text] is all of it. */
    data class ReplyEnd(val text: String) : ServerMessage

    /** A whole answer in one piece (spending-limit notices, or a server that doesn't stream). */
    class Reply(val text: String, val audio: ByteArray?) : ServerMessage

    /** Sent unprompted, e.g. a reminder that has come due. */
    class Announcement(val text: String, val audio: ByteArray?) : ServerMessage

    /** The reply you interrupted has stopped. */
    data object Cancelled : ServerMessage

    data class Error(val message: String) : ServerMessage
}

/** The JSON messages the app sends. Kept as plain functions so they can be tested without a socket. */
object AiRequests {
    /** [speak] false asks for a text-only answer, which is what typing in the chat does. */
    fun text(text: String, speak: Boolean): String =
        JSONObject().put("type", "text").put("text", text).put("speak", speak).toString()

    fun audioStart(sampleRate: Int): String =
        JSONObject().put("type", "audio_start").put("sample_rate", sampleRate).toString()

    const val AUDIO_END = """{"type":"audio_end"}"""
    const val AUDIO_ABORT = """{"type":"audio_abort"}"""
    const val CANCEL = """{"type":"cancel"}"""
}

/**
 * Turns the server's frames into [ServerMessage]s. A message that says `"audio": true` is held until the
 * binary frame that follows it, so the rest of the app never sees a header without its sound.
 * Not thread-safe: feed it from the socket's callback thread only.
 */
class FramePairer {
    private var waiting: ((ByteArray) -> ServerMessage)? = null

    fun onText(json: String): ServerMessage? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        // A new header while one still waits for its sound: that sound isn't coming, send the text alone.
        val dropped = waiting?.let { it(ByteArray(0)).withoutAudio() }
        waiting = null
        val hasAudio = o.optBoolean("audio", false)
        val text = o.optString("text")
        val message: ServerMessage? = when (o.optString("type")) {
            "transcript" -> ServerMessage.Transcript(text)
            "empty" -> ServerMessage.Empty
            "reply_end" -> ServerMessage.ReplyEnd(text)
            "cancelled" -> ServerMessage.Cancelled
            "error" -> ServerMessage.Error(o.optString("message", "Something went wrong."))
            "reply_chunk" -> spoken(hasAudio) { ServerMessage.ReplyChunk(text, it) }
            "reply" -> spoken(hasAudio) { ServerMessage.Reply(text, it) }
            "announcement" -> spoken(hasAudio) { ServerMessage.Announcement(text, it) }
            else -> null
        }
        return dropped ?: message
    }

    fun onBinary(bytes: ByteArray): ServerMessage? {
        val finish = waiting ?: return null
        waiting = null
        return finish(bytes)
    }

    /** Anything still waiting for sound when the connection ends is lost. */
    fun reset() {
        waiting = null
    }

    private fun spoken(hasAudio: Boolean, build: (ByteArray?) -> ServerMessage): ServerMessage? {
        if (!hasAudio) return build(null)
        waiting = { audio -> build(audio) }
        return null
    }

    private fun ServerMessage.withoutAudio(): ServerMessage = when (this) {
        is ServerMessage.ReplyChunk -> ServerMessage.ReplyChunk(text, null)
        is ServerMessage.Reply -> ServerMessage.Reply(text, null)
        is ServerMessage.Announcement -> ServerMessage.Announcement(text, null)
        else -> this
    }
}
