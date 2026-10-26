package com.studyplanner.app.ai

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

/** The state of the line to the server. */
sealed interface Link {
    data object Disconnected : Link
    data object Connecting : Link
    data object Connected : Link
    /** [reason] is written for the person using the app, never a stack trace. */
    data class Failed(val reason: String) : Link
}

/**
 * One WebSocket to the assistant server (see `server/app.py` in the repo for the protocol). It holds no
 * state about the conversation: it connects, sends, and turns what comes back into [ServerMessage]s.
 *
 * The token travels only in the `Authorization` header over TLS and is never logged.
 */
class AssistantClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS) // keeps the line alive through NAT and notices a dead one
        .readTimeout(0, TimeUnit.MILLISECONDS) // a reply can take a while; the ping detects a dead line
        .connectTimeout(15, TimeUnit.SECONDS)
        .build(),
) {
    private val _link = MutableStateFlow<Link>(Link.Disconnected)
    val link: StateFlow<Link> = _link.asStateFlow()

    private val _messages = MutableSharedFlow<ServerMessage>(extraBufferCapacity = 256)
    val messages: SharedFlow<ServerMessage> = _messages.asSharedFlow()

    @Volatile private var socket: WebSocket? = null

    /** Bumped by every connect and close, so a callback from an older line can tell it is stale. */
    @Volatile private var generation = 0

    /** Opens the line; any previous one is closed first. [url] must already be a normalized wss:// address. */
    fun connect(url: String, token: String) {
        close()
        val mine = ++generation
        _link.value = Link.Connecting
        val request = try {
            Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        } catch (e: IllegalArgumentException) {
            _link.value = Link.Failed("That server address isn't valid.")
            return
        }
        val pairer = FramePairer()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            // A late callback from a line we already replaced must not touch the new one.
            private fun current() = generation == mine

            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (current()) _link.value = Link.Connected
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (current()) pairer.onText(text)?.let { _messages.tryEmit(it) }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (current()) pairer.onBinary(bytes.toByteArray())?.let { _messages.tryEmit(it) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!current()) return
                socket = null
                pairer.reset()
                // 1008 is the server saying no to the token.
                _link.value = if (code == 1008) Link.Failed(REJECTED) else Link.Disconnected
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!current()) return
                socket = null
                pairer.reset()
                _link.value = Link.Failed(explain(t, response?.code))
            }
        })
    }

    fun close() {
        generation++
        val s = socket ?: return
        socket = null
        s.close(1000, null)
        _link.value = Link.Disconnected
    }

    /** False when there is no open line, so the caller can say so instead of silently dropping the message. */
    fun sendText(text: String, speak: Boolean): Boolean = send(AiRequests.text(text, speak))
    fun startAudio(sampleRate: Int): Boolean = send(AiRequests.audioStart(sampleRate))
    fun sendAudio(pcm: ByteArray): Boolean = socket?.send(pcm.toByteString()) ?: false
    fun endAudio(): Boolean = send(AiRequests.AUDIO_END)
    fun abortAudio(): Boolean = send(AiRequests.AUDIO_ABORT)
    fun cancel(): Boolean = send(AiRequests.CANCEL)

    private fun send(json: String): Boolean = socket?.send(json) ?: false

    companion object {
        const val REJECTED = "The server refused the token, or has paused this phone after too many wrong tries."

        internal fun explain(t: Throwable, httpCode: Int?): String = when {
            // The server refuses a wrong token before the upgrade completes.
            httpCode == 401 || httpCode == 403 -> REJECTED
            httpCode == 404 -> "The address is right but the assistant isn't there. The address should end in /ws."
            httpCode != null && httpCode >= 500 -> "The server is up but having trouble (error $httpCode)."
            t is java.net.UnknownHostException -> "Can't find that address. Check the name, and that this phone is online."
            t is javax.net.ssl.SSLException -> "The secure connection failed. Check the address and that the server's certificate is valid."
            t is java.net.SocketTimeoutException -> "The server didn't answer. Is the PC on and the server running?"
            t is java.net.ConnectException -> "Can't reach the server. Is the PC on, the server running and the port forwarded?"
            else -> "Connection lost."
        }
    }
}
