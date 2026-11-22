package com.studyplanner.app.ai

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineActivationException
import ai.picovoice.porcupine.PorcupineActivationLimitException
import ai.picovoice.porcupine.PorcupineActivationRefusedException
import ai.picovoice.porcupine.PorcupineActivationThrottledException
import ai.picovoice.porcupine.PorcupineException
import ai.picovoice.porcupine.PorcupineInvalidArgumentException
import com.studyplanner.app.MainActivity
import com.studyplanner.app.R
import com.studyplanner.app.StudyPlannerApp
import com.studyplanner.app.recording.EventLog
import com.studyplanner.app.recording.TimetableService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the wake word is doing right now, for the settings card. */
sealed interface WakeState {
    data object Off : WakeState
    data object Listening : WakeState
    /** Not listening for now, with the reason in plain words; it resumes by itself. */
    data class Paused(val why: String) : WakeState
    /** The word was heard and the assistant is being asked. */
    data object Working : WakeState
    /** It stopped and won't restart by itself. */
    data class Failed(val reason: String) : WakeState
}

/**
 * Hands-free assistant: a microphone foreground service that feeds the 16 kHz microphone to Porcupine (the wake
 * word engine, which runs entirely on the phone), and when it hears the word, asks the assistant server one spoken
 * question and plays the answer. Nothing leaves the phone until the word is heard.
 *
 * It deliberately works outside the app's lock (the app locks the moment you leave it, which would make a wake word
 * pointless), so it is opt-in. It keeps no chat history and never touches the vault or the databases; the server
 * address and token are the only things it reads, from the same Keystore-encrypted file the Ask tab uses.
 *
 * Android only lets a microphone service start while the app is open, so [start] is called from the open app.
 * While the app is on screen, or the lecture recorder is running, it lets go of the microphone.
 */
class WakeWordService : LifecycleService() {

    private var loop: Job? = null
    private var inForeground = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        EventLog.add(this, "Wake service created")
        startInForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!inForeground) startInForeground()
        if (!inForeground) {
            // Restarted from the background, where a microphone service can't be claimed: the app must be reopened.
            fail("Open the app once to turn the wake word back on.")
            return START_NOT_STICKY
        }
        if (loop?.isActive != true) loop = lifecycleScope.launch { run() }
        return START_STICKY
    }

    override fun onDestroy() {
        EventLog.add(this, "Wake service stopped")
        loop?.cancel()
        releaseWakeLock()
        speaker?.shutdown()
        isRunning = false
        if (_state.value !is WakeState.Failed) _state.value = WakeState.Off
        super.onDestroy()
    }

    // --- main loop ---

    private suspend fun run() {
        var porcupine: Porcupine? = null
        var builtFor: WakeWordConfig? = null
        try {
            while (lifecycleScope.isActive) {
                val config = WakeWordConfigStore.load(this)
                if (!config.enabled || !config.hasKey) {
                    stopSelf()
                    return
                }
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    fail("Allow the microphone to use the wake word.")
                    return
                }
                val why = pauseReason()
                if (why != null) {
                    _state.value = WakeState.Paused(why)
                    delay(PAUSE_POLL_MS)
                    continue
                }
                if (porcupine == null || builtFor != config) {
                    porcupine?.delete()
                    porcupine = null
                    _state.value = WakeState.Paused("Starting…")
                    porcupine = try {
                        withContext(Dispatchers.IO) { build(config) }
                    } catch (e: PorcupineException) {
                        Log.e(TAG, "Could not start Porcupine", e)
                        fail(explain(e))
                        return
                    }
                    builtFor = config
                }
                when (withContext(Dispatchers.IO) { listen(porcupine!!, config) }) {
                    Heard.Word -> converse()
                    Heard.MicBusy -> {
                        _state.value = WakeState.Paused("The microphone is in use")
                        delay(MIC_RETRY_MS)
                    }
                    Heard.Interrupted -> Unit
                }
            }
        } finally {
            porcupine?.delete()
            releaseWakeLock()
        }
    }

    private fun pauseReason(): String? = when {
        appVisible -> "The app is open"
        TimetableService.status.value.recording -> "The lecture recorder is using the microphone"
        else -> null
    }

    private fun build(config: WakeWordConfig): Porcupine {
        val builder = Porcupine.Builder().setAccessKey(config.accessKey).setSensitivity(config.sensitivity)
        if (config.customWord) {
            val ppn = WakeWordConfigStore.customFile(this)
            if (!ppn.exists()) throw PorcupineInvalidArgumentException("No custom wake word has been imported.")
            builder.setKeywordPath(ppn.absolutePath)
        } else {
            builder.setKeyword(Porcupine.BuiltInKeyword.valueOf(config.keyword))
        }
        return builder.build(applicationContext)
    }

    private enum class Heard { Word, MicBusy, Interrupted }

    /** Listens until the word is heard, or something means it should let go of the microphone. Blocks; run on IO. */
    @SuppressLint("MissingPermission") // checked in run()
    private fun listen(porcupine: Porcupine, config: WakeWordConfig): Heard {
        val frame = porcupine.frameLength
        val rate = porcupine.sampleRate
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return Heard.MicBusy
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, frame * 2 * 8),
            )
        } catch (e: Exception) {
            return Heard.MicBusy
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return Heard.MicBusy
        }
        val samples = ShortArray(frame)
        val startedStamp = stamp
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) return Heard.MicBusy
            acquireWakeLock()
            _state.value = WakeState.Listening
            while (true) {
                if (pauseReason() != null || stamp != startedStamp || !isRunning) return Heard.Interrupted
                var filled = 0
                while (filled < frame) {
                    val n = record.read(samples, filled, frame - filled)
                    if (n <= 0) return Heard.MicBusy
                    filled += n
                }
                if (porcupine.process(samples) >= 0) return Heard.Word
            }
        } finally {
            runCatching { record.stop() }
            record.release()
            releaseWakeLock()
        }
    }

    // --- one question ---

    /**
     * The word was heard: beep, take one spoken question, then either run it as a phone command (open an app, call...)
     * or play the assistant's answer, and go back to listening.
     */
    private suspend fun converse() {
        _state.value = WakeState.Working
        val config = AiConfigStore.load(this)
        val commandsOn = WakeWordConfigStore.load(this).commands
        val checked = if (config.isSet) AiAddress.normalize(config.address, allowInsecure()) else null
        if (checked !is AddressCheck.Ok) {
            beep(ToneGenerator.TONE_PROP_NACK)
            return
        }
        val client = AssistantClient()
        val player = SpeechPlayer(lifecycleScope)
        try {
            client.connect(checked.url, config.token)
            val link = withTimeoutOrNull(CONNECT_MS) { client.link.first { it == Link.Connected || it is Link.Failed } }
            if (link != Link.Connected) {
                beep(ToneGenerator.TONE_PROP_NACK)
                return
            }
            val turn = ask(client, player, confirming = false, commandsOn = commandsOn) ?: return
            val command = turn.command ?: return // an ordinary question: its answer has already been played
            when (val plan = withContext(Dispatchers.IO) { CommandRunner(applicationContext).plan(command) }) {
                is CommandRunner.Plan.Say -> speaker().speak(plan.text)
                is CommandRunner.Plan.Confirm -> {
                    speaker().speak(plan.prompt)
                    when (ask(client, player, confirming = true, commandsOn = true)?.confirmed) {
                        true -> speaker().speak(withContext(Dispatchers.IO) { plan.action() })
                        false -> speaker().speak("Okay, cancelled.")
                        null -> speaker().speak("I didn't hear a yes, so I didn't do it.")
                    }
                }
            }
        } finally {
            player.stop()
            client.close()
        }
    }

    /** What one spoken turn came to: a phone command, a yes or no (when [ask] was waiting for one), or neither. */
    private class Turn(val command: VoiceCommand?, val confirmed: Boolean?)

    /**
     * Beeps, records one utterance and sends it. The server's transcript is checked as it arrives: a command (or, when
     * [confirming], any reply) stops the server's own answer so it isn't spoken over the phone's action. Otherwise the
     * assistant's answer is played to the end. Returns null if the question never got through.
     */
    private suspend fun ask(client: AssistantClient, player: SpeechPlayer, confirming: Boolean, commandsOn: Boolean): Turn? {
        // Subscribe before asking: the shared flow keeps nothing for late listeners.
        val finished = CompletableDeferred<Unit>()
        var command: VoiceCommand? = null
        var confirmed: Boolean? = null
        var local = false
        val listener = lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.messages.collect { m ->
                when (m) {
                    is ServerMessage.Transcript -> if (confirming || commandsOn) {
                        if (confirming) confirmed = VoiceCommandParser.parseConfirmation(m.text)
                        else command = VoiceCommandParser.parse(m.text)
                        if (confirming || command != null) {
                            local = true
                            client.cancel()
                            finished.complete(Unit)
                        }
                    }
                    is ServerMessage.ReplyChunk -> if (!local) m.audio?.let(player::enqueue)
                    is ServerMessage.Reply -> { if (!local) m.audio?.let(player::enqueue); finished.complete(Unit) }
                    is ServerMessage.ReplyEnd, ServerMessage.Empty, is ServerMessage.Error -> finished.complete(Unit)
                    else -> Unit
                }
            }
        }
        val dropped = lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.link.first { it != Link.Connected }
            finished.complete(Unit)
        }
        try {
            beep(ToneGenerator.TONE_PROP_ACK)
            delay(BEEP_SETTLE_MS) // so the beep itself isn't taken for speech
            if (!client.startAudio(MicStreamer.SAMPLE_RATE)) return null
            val end = MicStreamer().capture(onChunk = { client.sendAudio(it) }, onLevel = {})
            when (end) {
                CaptureEnd.Spoke, CaptureEnd.Stopped -> if (!client.endAudio()) return null
                CaptureEnd.NothingSaid, CaptureEnd.Failed -> { client.abortAudio(); return null }
            }
            withTimeoutOrNull(REPLY_MS) { finished.await() }
            if (!local) withTimeoutOrNull(SPEAK_MS) { player.speaking.first { !it } }
            return Turn(command, confirmed)
        } finally {
            listener.cancel()
            dropped.cancel()
        }
    }

    private var speaker: LocalSpeaker? = null
    private fun speaker() = speaker ?: LocalSpeaker(applicationContext).also { speaker = it }

    private fun beep(tone: Int) {
        runCatching {
            val gen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, BEEP_VOLUME)
            gen.startTone(tone, BEEP_MS)
            lifecycleScope.launch { delay(BEEP_MS + 200L); gen.release() }
        }
    }

    private fun allowInsecure() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    // --- wake lock, foreground, failure ---

    // Without this the CPU can sleep with the screen off and the microphone would go quiet. It is held only
    // while actually listening, and is released the moment the app opens or the word is heard.
    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "S.A.F.E:wake").apply { acquire() }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private fun fail(reason: String) {
        EventLog.add(this, "Wake word stopped: $reason")
        _state.value = WakeState.Failed(reason)
        stopSelf()
    }

    private fun startInForeground() {
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            inForeground = true
        } catch (e: Exception) {
            Log.e(TAG, "Could not start microphone foreground service", e)
            EventLog.add(this, "Wake word could not start as microphone service: ${e.javaClass.simpleName}")
            inForeground = false
        }
    }

    // The notification looks like the timetable's on purpose: it gives nothing away to someone glancing at the phone.
    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, StudyPlannerApp.CHANNEL_ID)
            .setContentTitle(getString(R.string.wake_notification_title))
            .setContentText(getString(R.string.wake_notification_text))
            .setSmallIcon(R.drawable.ic_stat_timetable)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "WakeWordService"
        private const val NOTIFICATION_ID = 1002
        private const val ACTION_START = "com.studyplanner.app.WAKE_START"
        private const val ACTION_STOP = "com.studyplanner.app.WAKE_STOP"

        private const val PAUSE_POLL_MS = 500L
        private const val MIC_RETRY_MS = 3_000L
        private const val CONNECT_MS = 8_000L
        private const val REPLY_MS = 60_000L
        private const val SPEAK_MS = 120_000L
        private const val BEEP_MS = 120
        private const val BEEP_SETTLE_MS = 250L
        private const val BEEP_VOLUME = 70

        @Volatile var isRunning = false
            private set

        /** True while the app is on screen (set by the activity): the in-app microphone has the microphone then. */
        @Volatile var appVisible = false

        /** Bumped whenever the saved settings change, so a running service picks them up. */
        @Volatile private var stamp = 0

        private val _state = MutableStateFlow<WakeState>(WakeState.Off)
        val state: StateFlow<WakeState> = _state.asStateFlow()

        /**
         * Makes the service match the saved settings: starts it when the wake word is on and usable, stops it otherwise.
         * Call from the open app, the only time Android lets a microphone service start.
         */
        fun apply(context: Context) {
            val config = WakeWordConfigStore.load(context)
            val micAllowed = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            stamp++
            if (config.enabled && config.hasKey && micAllowed) {
                if (_state.value is WakeState.Failed) _state.value = WakeState.Off
                context.startForegroundService(Intent(context, WakeWordService::class.java).setAction(ACTION_START))
            } else {
                stop(context)
                if (config.enabled && !micAllowed) _state.value = WakeState.Failed("Allow the microphone to use the wake word.")
            }
        }

        fun stop(context: Context) {
            if (isRunning) context.startService(Intent(context, WakeWordService::class.java).setAction(ACTION_STOP))
        }

        /** What went wrong, in words for the person using the app. */
        internal fun explain(e: PorcupineException): String = when (e) {
            is PorcupineActivationRefusedException -> "Picovoice refused this AccessKey. Check that you copied all of it."
            is PorcupineActivationLimitException -> "This AccessKey has reached its device limit. Free one in the Picovoice console."
            is PorcupineActivationThrottledException -> "Picovoice is throttling this AccessKey. Try again later."
            is PorcupineActivationException -> "Couldn't check the AccessKey with Picovoice. It needs internet the first time."
            is PorcupineInvalidArgumentException ->
                "The AccessKey or wake word file isn't valid. A custom word must be made for Android with the same AccessKey."
            else -> e.message ?: "The wake word engine couldn't start."
        }
    }
}
