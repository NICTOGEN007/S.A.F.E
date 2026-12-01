package com.studyplanner.app.ai

import android.app.Application
import android.content.pm.ApplicationInfo
import com.studyplanner.app.ai.local.ActionDispatcher
import com.studyplanner.app.ai.local.ActionOutcome
import com.studyplanner.app.ai.local.LocalAi
import com.studyplanner.app.ai.local.LocalAiException
import com.studyplanner.app.ai.local.LocalSpeaker
import com.studyplanner.app.ai.local.ModelState
import com.studyplanner.app.ai.local.ParsedReminder
import com.studyplanner.app.ai.local.Prompts
import com.studyplanner.app.ai.local.ReminderJson
import com.studyplanner.app.ai.local.ReminderParser
import com.studyplanner.app.ai.local.Turn
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.ChatMessage
import com.studyplanner.app.data.Profile
import com.studyplanner.app.recording.TimetableService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the assistant is doing right now, for the Ask screen. */
enum class Phase { Idle, Listening, Thinking, Speaking }

data class AssistantUi(
    val config: AiConfig = AiConfig(),
    val link: Link = Link.Disconnected,
    val phase: Phase = Phase.Idle,
    /** Microphone loudness 0..1 while listening, to animate the mic button. */
    val level: Float = 0f,
    /** The answer so far, while it is still being written. */
    val streaming: String = "",
    /** A short, plain message about something that just went wrong or didn't work out. */
    val notice: String? = null,
    /** Questions can be answered by the model on this phone when the PC can't be reached (the on-phone AI is on). */
    val localAsk: Boolean = false,
    /** A reminder worked out on the phone, waiting for Add / Edit / Dismiss. Nothing is saved until one is tapped. */
    val pendingReminder: ParsedReminder? = null,
)

/**
 * The conversation with the assistant server: connection, microphone, spoken answers and the saved chat.
 * It only ever runs for the real profile; [deactivate] drops everything the moment the app locks or wipes.
 * When the PC can't be reached and the on-phone AI is on, questions go to the model on this phone instead.
 * All functions are called on the main thread.
 */
class AssistantController(private val app: Application, private val scope: CoroutineScope, private val local: LocalAi) {

    private val client = AssistantClient()
    private val player = SpeechPlayer(scope)
    private val mic = MicStreamer()
    private val speaker = LocalSpeaker(app)

    private val _ui = MutableStateFlow(AssistantUi())
    val ui: StateFlow<AssistantUi> = _ui.asStateFlow()

    private val allowInsecure = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private fun chat() = AppDatabase.get(app, Profile.REAL).chatDao()

    private var jobs = emptyList<Job>()
    private var reconnect: Job? = null
    private var capture: Job? = null
    private var active = false
    private var failedAttempts = 0

    /** A question has been sent and its answer hasn't finished. */
    private var awaiting = false

    /** The question being answered is going to the model on this phone, not the server. */
    private var localActive = false
    private var localJob: Job? = null

    /** After an interrupt, the leftovers of the old answer are ignored until the server confirms it stopped. */
    private var cancelling = false

    // --- lifecycle ---

    fun activate() {
        if (active) return
        active = true
        _ui.value = AssistantUi(config = AiConfigStore.load(app))
        speaker.onDone = {
            _ui.update { if (it.phase == Phase.Speaking && !awaiting) it.copy(phase = Phase.Idle, level = 0f) else it }
        }
        jobs = listOf(
            scope.launch {
                combine(local.ready, local.settings) { ready, s -> ready && s.offlineAsk }
                    .collect { on -> _ui.update { it.copy(localAsk = on) } }
            },
            scope.launch { client.messages.collect(::onMessage) },
            scope.launch { client.link.collect(::onLink) },
            scope.launch { player.speaking.collect(::onSpeaking) },
            // While it talks, the orb moves with its voice; while listening, with yours (set by the microphone).
            scope.launch { player.level.collect { l -> _ui.update { if (it.phase == Phase.Speaking) it.copy(level = l) else it } } },
        )
        connect()
    }

    /** Lock, wipe or sign-out: nothing may keep listening, talking or holding the line. */
    fun deactivate() {
        if (!active) return
        active = false
        reconnect?.cancel()
        capture?.cancel()
        mic.stop()
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        player.stop()
        client.close()
        localJob?.cancel()
        localJob = null
        localActive = false
        speaker.shutdown()
        local.shutdown()
        awaiting = false
        cancelling = false
        _ui.value = AssistantUi()
    }

    // --- settings ---

    /** Saves the server details. Returns what is wrong with them, or null when they were accepted. */
    fun saveServer(address: String, token: String, speakReplies: Boolean): String? {
        val checked = AiAddress.normalize(address, allowInsecure)
        if (checked is AddressCheck.Bad) return checked.reason
        val cleanToken = token.trim()
        if (cleanToken.length < 16) return "The token looks too short. Paste the whole thing."
        if (cleanToken.any { it.isWhitespace() }) return "The token can't contain spaces."
        val config = AiConfig((checked as AddressCheck.Ok).url, cleanToken, speakReplies)
        AiConfigStore.save(app, config)
        _ui.update { it.copy(config = config, notice = null) }
        connect()
        return null
    }

    fun setSpeakReplies(on: Boolean) {
        val config = _ui.value.config.copy(speakReplies = on)
        if (config.isSet) AiConfigStore.save(app, config)
        _ui.update { it.copy(config = config) }
    }

    fun forgetServer() {
        interrupt()
        reconnect?.cancel()
        client.close()
        AiConfigStore.clear(app)
        _ui.update { it.copy(config = AiConfig(), notice = null) }
    }

    // --- connection ---

    /** Opens the line if there is somewhere to open it to and it isn't open already. */
    fun connect() {
        val config = _ui.value.config
        if (!active || !config.isSet) return
        if (_ui.value.link == Link.Connected || _ui.value.link == Link.Connecting) return
        val checked = AiAddress.normalize(config.address, allowInsecure)
        if (checked !is AddressCheck.Ok) {
            _ui.update { it.copy(link = Link.Failed((checked as AddressCheck.Bad).reason)) }
            return
        }
        client.connect(checked.url, config.token)
    }

    /** Reconnects now, e.g. from the retry button; also forgets that a wrong token was ever refused. */
    fun retry() {
        reconnect?.cancel()
        failedAttempts = 0
        client.close()
        connect()
    }

    private fun onLink(link: Link) {
        _ui.update { it.copy(link = link) }
        // An answer being written on this phone doesn't depend on the line, so a dropped line doesn't cut it off.
        if (link != Link.Connected && (awaiting && !localActive || _ui.value.phase == Phase.Listening)) {
            dropActivity("The connection was lost.")
        }
        reconnect?.cancel()
        if (link == Link.Connected) failedAttempts = 0
        // A wrong token won't fix itself; anything else is worth another go, a little later each time.
        val retryable = link == Link.Disconnected || (link is Link.Failed && link.reason != AssistantClient.REJECTED)
        if (active && retryable && _ui.value.config.isSet) {
            val wait = minOf(RECONNECT_DELAY_MS shl minOf(failedAttempts, 4), RECONNECT_MAX_MS)
            failedAttempts++
            reconnect = scope.launch {
                delay(wait)
                connect()
            }
        }
    }

    /** The line dropped mid-question: stop whatever was under way and say so. */
    private fun dropActivity(why: String) {
        capture?.cancel()
        mic.stop()
        player.stop()
        persistStreaming()
        awaiting = false
        cancelling = false
        _ui.update { it.copy(phase = Phase.Idle, level = 0f, notice = why) }
    }

    // --- asking ---

    fun sendText(text: String) {
        val question = text.trim()
        if (question.isEmpty()) return
        if (useLocal()) return askLocal(question)
        if (!readyToAsk()) return
        interrupt()
        scope.launch { save(fromUser = true, question) }
        beginWaiting()
        // Typed questions are answered aloud only when Voice is on; spoken ones always are.
        if (!client.sendText(question, speak = _ui.value.config.speakReplies)) dropActivity("Not connected.")
    }

    /** Starts listening, or ends it if already listening. [micAllowed] is whether the permission is held. */
    fun toggleMic(micAllowed: Boolean) {
        if (_ui.value.phase == Phase.Listening) {
            mic.stop()
            return
        }
        // The microphone sends your voice to the PC, so without it there is nothing to listen for.
        if (useLocal()) {
            _ui.update { it.copy(notice = "Your PC isn't connected, so voice is off. Type your question instead.") }
            return
        }
        if (!micAllowed) {
            _ui.update { it.copy(notice = "Allow the microphone to talk to the assistant.") }
            return
        }
        if (TimetableService.status.value.recording) {
            _ui.update { it.copy(notice = "The lecture recorder is using the microphone. Type instead, or stop it first.") }
            return
        }
        if (!readyToAsk()) return
        interrupt()
        if (!client.startAudio(MicStreamer.SAMPLE_RATE)) {
            _ui.update { it.copy(notice = "Not connected.") }
            return
        }
        _ui.update { it.copy(phase = Phase.Listening, notice = null, level = 0f) }
        capture = scope.launch {
            val end = mic.capture(onChunk = { client.sendAudio(it) }, onLevel = { l -> _ui.update { it.copy(level = l) } })
            withContext(Dispatchers.Main.immediate) { onCaptureEnded(end) }
        }
    }

    private fun onCaptureEnded(end: CaptureEnd) {
        if (!active) return
        _ui.update { it.copy(level = 0f) }
        when (end) {
            CaptureEnd.Spoke, CaptureEnd.Stopped -> {
                if (client.endAudio()) beginWaiting() else dropActivity("Not connected.")
            }
            CaptureEnd.NothingSaid -> {
                client.abortAudio()
                _ui.update { it.copy(phase = Phase.Idle, notice = "I didn't hear anything.") }
            }
            CaptureEnd.Failed -> {
                client.abortAudio()
                _ui.update { it.copy(phase = Phase.Idle, notice = "Couldn't use the microphone. Is another app using it?") }
            }
        }
    }

    /** Stops the answer in progress (or the listening), whatever stage it's at. */
    fun interrupt() {
        val busy = awaiting || player.speaking.value || speaker.speaking || _ui.value.phase == Phase.Listening
        if (!busy) return
        mic.stop()
        capture?.cancel()
        player.stop()
        speaker.stop()
        persistStreaming()
        localJob?.cancel()
        localJob = null
        if (awaiting && !localActive && client.cancel()) cancelling = true
        localActive = false
        awaiting = false
        _ui.update { it.copy(phase = Phase.Idle, level = 0f, streaming = "") }
        if (cancelling) scope.launch {
            delay(CANCEL_WAIT_MS)
            cancelling = false // the server never confirmed; stop ignoring its messages
        }
    }

    fun clearNotice() = _ui.update { it.copy(notice = null) }

    fun clearChat() {
        scope.launch { chat().clear() }
    }

    /** Offline: the line to the PC isn't up, and the model on this phone has been switched on and installed. */
    private fun useLocal() = _ui.value.localAsk && _ui.value.link != Link.Connected

    private fun readyToAsk(): Boolean {
        val s = _ui.value
        return when {
            !s.config.isSet -> { _ui.update { it.copy(notice = "Set up the server first.") }; false }
            s.link != Link.Connected -> { connect(); _ui.update { it.copy(notice = "Not connected yet. Try again in a moment.") }; false }
            else -> true
        }
    }

    private fun beginWaiting() {
        awaiting = true
        cancelling = false
        _ui.update { it.copy(phase = Phase.Thinking, streaming = "", notice = null) }
    }

    // --- answering on this phone (the PC can't be reached) ---

    private fun askLocal(question: String) {
        interrupt()
        localActive = true
        beginWaiting()
        if (local.modelState.value == ModelState.Unloaded) {
            _ui.update { it.copy(notice = "Loading the model on your phone. The first answer takes a moment.") }
        }
        localJob = scope.launch {
            val me = coroutineContext[Job]
            try {
                save(fromUser = true, question)
                if (ReminderParser.looksLikeReminder(question)) answerReminder(question) else answerQuestion(question)
            } catch (e: LocalAiException) {
                persistStreaming()
                _ui.update { it.copy(phase = Phase.Idle, notice = e.message) }
            } finally {
                // An interrupt (or a newer question) has already taken over this state; only a job still in charge tidies it.
                if (localJob === me) {
                    localJob = null
                    localActive = false
                    awaiting = false
                }
            }
        }
    }

    private suspend fun answerQuestion(question: String) {
        val history = chat().recent(HISTORY_LINES).let { lines ->
            // The question was only just saved, so it is the last line: it is sent on its own below.
            if (lines.lastOrNull()?.let { it.fromUser && it.text == question } == true) lines.dropLast(1) else lines
        }.map { Turn(it.fromUser, it.text) }
        val text = StringBuilder()
        local.generate(Prompts.chat(question, history)).collect { piece ->
            text.append(piece)
            _ui.update { it.copy(streaming = text.toString().trimStart()) }
        }
        val answer = text.toString().trim()
        if (answer.isEmpty()) {
            _ui.update { it.copy(phase = Phase.Idle, streaming = "", notice = "The model didn't write anything. Try asking again.") }
            return
        }
        save(fromUser = false, answer, onDevice = true)
        _ui.update { it.copy(streaming = "", phase = Phase.Idle) }
        // Typed questions are answered aloud only when Voice is on, as with the server.
        if (_ui.value.config.speakReplies) {
            _ui.update { it.copy(phase = Phase.Speaking) }
            speaker.speak(answer)
        }
    }

    /**
     * "Remind me to ...", worked out in this order, the cheapest first:
     *  1. [ReminderParser], which is instant and exact and needs no model;
     *  2. the action model (FunctionGemma), if one is installed: it makes a `create_reminder` call, checked before use;
     *  3. the chat model, asked for JSON, if one is installed and nothing above could read it.
     * The result is a card to confirm, never a saved entry, and a reminder made here is a to-do with no alarm. A call to
     * any other function is not acted on: the person is told it can't be done yet.
     */
    private suspend fun answerReminder(question: String) {
        var reminder = ReminderParser.parse(question)
        var unsupported = false
        if (reminder == null && local.actionReady.value) {
            val call = local.askAction(question)
            if (call != null) {
                when (val outcome = ActionDispatcher.dispatch(call)) {
                    is ActionOutcome.Reminder -> reminder = outcome.reminder
                    is ActionOutcome.Unsupported -> unsupported = true
                    ActionOutcome.Invalid -> Unit
                }
            }
        }
        if (reminder == null && !unsupported && local.chatReady.value) {
            val text = StringBuilder()
            local.generate(Prompts.reminder(question)).collect { text.append(it) }
            reminder = ReminderJson.parse(text.toString())
        }
        when {
            reminder != null -> save(fromUser = false, "Reminder ready: ${reminder.describe()}. Tap Add to put it in your to-do list. It won't sound an alarm.", onDevice = true)
            unsupported -> save(fromUser = false, "I can't do that yet.", onDevice = true)
            else -> save(fromUser = false, "I couldn't tell what or when. Try: remind me to call mum at 6pm tomorrow.", onDevice = true)
        }
        _ui.update { it.copy(phase = Phase.Idle, streaming = "", pendingReminder = reminder) }
    }

    /** Hands over the reminder waiting for a decision (to be saved) and clears the card. */
    fun takePendingReminder(): ParsedReminder? {
        val r = _ui.value.pendingReminder
        _ui.update { it.copy(pendingReminder = null) }
        return r
    }

    fun dismissReminder() {
        _ui.update { it.copy(pendingReminder = null) }
    }

    /** The reminder was added to the to-do list: say so in the chat. */
    fun reminderSaved(reminder: ParsedReminder) {
        scope.launch { save(fromUser = false, "Added to your to-do list: ${reminder.describe()}. No alarm is set.", onDevice = true) }
    }

    // --- what the server says ---

    private fun onMessage(m: ServerMessage) {
        when (m) {
            is ServerMessage.Transcript -> scope.launch { save(fromUser = true, m.text) }
            ServerMessage.Empty -> {
                awaiting = false
                _ui.update { it.copy(phase = Phase.Idle, notice = "I didn't catch that.") }
            }
            is ServerMessage.ReplyChunk -> if (!cancelling) {
                _ui.update { it.copy(streaming = (it.streaming + " " + m.text).trim()) }
                play(m.audio)
            }
            is ServerMessage.ReplyEnd -> if (!cancelling) {
                finishAnswer(m.text, null)
            }
            is ServerMessage.Reply -> if (!cancelling) {
                finishAnswer(m.text, m.audio)
            }
            is ServerMessage.Announcement -> {
                scope.launch { save(fromUser = false, m.text) }
                play(m.audio)
            }
            ServerMessage.Cancelled -> {
                cancelling = false
            }
            is ServerMessage.Error -> {
                awaiting = false
                persistStreaming()
                _ui.update { it.copy(phase = Phase.Idle, notice = m.message) }
            }
        }
    }

    private fun play(wav: ByteArray?) {
        // The server only sends sound when it was asked to speak, so whatever arrives is meant to be heard.
        if (wav != null) player.enqueue(wav)
    }

    private fun finishAnswer(text: String, wav: ByteArray?) {
        play(wav)
        awaiting = false
        scope.launch { save(fromUser = false, text) }
        _ui.update { it.copy(streaming = "", phase = if (player.speaking.value) Phase.Speaking else Phase.Idle) }
    }

    private fun onSpeaking(speaking: Boolean) {
        _ui.update {
            when {
                speaking && it.phase != Phase.Listening -> it.copy(phase = Phase.Speaking)
                !speaking && it.phase == Phase.Speaking -> it.copy(phase = if (awaiting) Phase.Thinking else Phase.Idle, level = 0f)
                else -> it
            }
        }
    }

    /** Keeps the part of an answer that was already written when it was cut short. */
    private fun persistStreaming() {
        val partial = _ui.value.streaming
        if (partial.isNotBlank()) {
            val onDevice = localActive
            scope.launch { save(fromUser = false, "$partial …", onDevice) }
        }
        _ui.update { it.copy(streaming = "") }
    }

    private suspend fun save(fromUser: Boolean, text: String, onDevice: Boolean = false) {
        if (text.isBlank()) return
        val dao = chat()
        dao.insert(ChatMessage(fromUser = fromUser, text = text.trim(), createdAt = System.currentTimeMillis(), onDevice = onDevice))
        dao.trim(KEEP_MESSAGES)
    }

    private companion object {
        const val RECONNECT_DELAY_MS = 4_000L
        const val RECONNECT_MAX_MS = 60_000L
        const val CANCEL_WAIT_MS = 3_000L
        const val KEEP_MESSAGES = 400
        const val HISTORY_LINES = 7
    }
}
