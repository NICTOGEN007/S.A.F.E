package com.studyplanner.app.ui

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.studyplanner.app.ai.AssistantController
import com.studyplanner.app.ai.WakeState
import com.studyplanner.app.ai.WakeWordConfig
import com.studyplanner.app.ai.WakeWordConfigStore
import com.studyplanner.app.ai.WakeWordService
import com.studyplanner.app.ai.Pairing
import com.studyplanner.app.ai.PairingLink
import com.studyplanner.app.cloud.CloudBackend
import com.studyplanner.app.cloud.CloudConfig
import com.studyplanner.app.cloud.CloudConfigStore
import com.studyplanner.app.cloud.UploadWorker
import com.studyplanner.app.crypto.FileCrypto
import com.studyplanner.app.crypto.UnlockResult
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.StudyPlannerApp
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.ChatMessage
import com.studyplanner.app.data.DestroyReport
import com.studyplanner.app.data.SelfDestruct
import com.studyplanner.app.data.NewsItem
import com.studyplanner.app.data.Profile
import com.studyplanner.app.news.NewsPrefs
import com.studyplanner.app.news.NewsRepository
import com.studyplanner.app.news.NewsTopic
import com.studyplanner.app.phone.PhoneControls
import com.studyplanner.app.phone.PhoneControlsStore
import com.studyplanner.app.phone.ShakeService
import com.studyplanner.app.phone.ShakeState
import com.studyplanner.app.data.Recording
import com.studyplanner.app.data.ScheduleSlot
import com.studyplanner.app.data.SettingsStore
import com.studyplanner.app.data.SkipDate
import com.studyplanner.app.data.TodoTask
import com.studyplanner.app.data.VaultItem
import com.studyplanner.app.recording.RecorderStatus
import com.studyplanner.app.recording.RecordingPlan
import com.studyplanner.app.recording.RecordingFiles
import com.studyplanner.app.recording.TimetableService
import com.studyplanner.app.todo.TodoAlarms
import com.studyplanner.app.vault.VaultFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Playhead and length of the clip being played, in milliseconds. */
data class PlaybackPosition(val positionMs: Int = 0, val durationMs: Int = 0)

/**
 * Backs every screen. Data flows follow [Vault.activeProfile]: in the REAL
 * profile they read the real database, in DECOY the decoy's, and while locked
 * they're empty — so the decoy can never surface real recordings.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(private val app: Application) : AndroidViewModel(app) {

    private companion object {
        const val NEWS_STALE_MS = 60 * 60 * 1000L
        const val VIEWER_MAX_PX = 2048
        /** How long the app stays unlocked behind a system picker it opened. */
        const val TRIP_GRACE_MS = 90_000L
        /** The picker must actually open this soon after being asked for, or the grace doesn't apply. */
        const val TRIP_START_MS = 5_000L
    }

    val vaultState = Vault.state
    val activeProfile: StateFlow<Profile?> = Vault.activeProfile
    val recorderStatus: StateFlow<RecorderStatus> = TimetableService.status

    private fun db(p: Profile) = AppDatabase.get(app, p)
    private fun settings(p: Profile) = SettingsStore(app, p)
    private fun currentProfile() = Vault.activeProfile.value ?: Profile.REAL

    val recordings: StateFlow<List<Recording>> = activeProfile
        .flatMapLatest { p -> if (p == null) flowOf(emptyList()) else db(p).recordingDao().observeAll() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val slots: StateFlow<List<ScheduleSlot>> = activeProfile
        .flatMapLatest { p -> if (p == null) flowOf(emptyList()) else db(p).scheduleDao().observeSlots() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val skipDates: StateFlow<List<SkipDate>> = activeProfile
        .flatMapLatest { p -> if (p == null) flowOf(emptyList()) else db(p).scheduleDao().observeSkipDates() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val armed: StateFlow<Boolean> = activeProfile
        .flatMapLatest { p -> if (p == null) flowOf(false) else settings(p).armed }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val bitrate: StateFlow<Int> = activeProfile
        .flatMapLatest { p -> if (p == null) flowOf(SettingsStore.DEFAULT_BITRATE) else settings(p).bitrateKbps }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SettingsStore.DEFAULT_BITRATE)

    // Vault files exist only in the REAL profile; the decoy never sees them.
    val vaultItems: StateFlow<List<VaultItem>> = activeProfile
        .flatMapLatest { p -> if (p == Profile.REAL) db(p).vaultDao().observeAll() else flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // --- the assistant (real profile only) ---

    val assistant = AssistantController(app, viewModelScope)
    val chat: StateFlow<List<ChatMessage>> = activeProfile
        .flatMapLatest { p -> if (p == Profile.REAL) db(p).chatDao().observeAll() else flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        // The line to the server, the microphone and the spoken answers exist only while the real profile is open.
        viewModelScope.launch {
            activeProfile.collect { p -> if (p == Profile.REAL) assistant.activate() else assistant.deactivate() }
        }
    }

    // --- wake word (real profile only; the settings card isn't reachable from the decoy) ---

    private val _wakeConfig = MutableStateFlow(WakeWordConfigStore.load(app))
    val wakeConfig: StateFlow<WakeWordConfig> = _wakeConfig.asStateFlow()
    val wakeState: StateFlow<WakeState> = WakeWordService.state

    /** Applies [change] to the saved wake word settings and, unless [save] is false, saves them and updates the service. */
    fun updateWakeWord(save: Boolean = true, change: (WakeWordConfig) -> WakeWordConfig) {
        val config = change(_wakeConfig.value)
        _wakeConfig.value = config
        if (!save) return
        WakeWordConfigStore.save(app, config)
        WakeWordService.apply(app)
    }

    /** Copies a custom wake word file the person picked and switches to it. */
    fun importWakeWord(uri: Uri): Boolean {
        if (!WakeWordConfigStore.importCustom(app, uri)) return false
        updateWakeWord { it.copy(customWord = true) }
        return true
    }

    /** Makes the service match the saved settings, e.g. once the microphone permission has been granted. */
    fun refreshWakeWord() = WakeWordService.apply(app)

    // --- phone controls (More > Phone controls; they work outside the app's lock, like the wake word) ---

    val phoneControls: StateFlow<PhoneControls> = PhoneControlsStore.config.also { PhoneControlsStore.load(app) }
    val shakeState: StateFlow<ShakeState> = ShakeService.state

    /** Saves [change] to the phone controls and starts or stops the shake service to match. */
    fun updatePhoneControls(change: (PhoneControls) -> PhoneControls) {
        PhoneControlsStore.save(app, change(phoneControls.value))
        ShakeService.apply(app)
    }

    // --- vault lifecycle ---

    fun setup(real: CharArray, decoy: CharArray, lockdown: CharArray, onDone: (String) -> Unit) =
        viewModelScope.launch {
            val code = withContext(Dispatchers.Default) {
                Vault.setup(real, decoy, lockdown)
            }
            onDone(code)
        }

    fun unlock(password: CharArray, onResult: (UnlockResult) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.Default) { Vault.unlock(password) }
        if (result == UnlockResult.DECOY) seedDecoyIfEmpty()
        if (result == UnlockResult.LOCKDOWN) selfDestruct()
        onResult(result)
    }

    /** The self-destruct screen's state: null normally, then running, then done with what was destroyed. */
    data class Destruct(val report: DestroyReport? = null)

    private val _destruct = MutableStateFlow<Destruct?>(null)
    val destruct: StateFlow<Destruct?> = _destruct

    /** Shows the wipe screen at once, then erases everything local (cloud copies are left alone). */
    private fun selfDestruct() {
        _destruct.value = Destruct()
        assistant.deactivate()
        // The app scope, not the screen's: the wipe must finish even if the screen is closed.
        StudyPlannerApp.appScope.launch { _destruct.value = Destruct(SelfDestruct.execute(app)) }
    }

    /** The animation is over: close the app, and let Android clear whatever is left. */
    fun finishSelfDestruct() = SelfDestruct.closeApp(app)

    /** Gives the decoy a believable, lived-in timetable the first time it opens. */
    private suspend fun seedDecoyIfEmpty() = withContext(Dispatchers.IO) {
        val dao = db(Profile.DECOY).scheduleDao()
        if (dao.slotCount() > 0) return@withContext
        val mon = 1; val tue = 1 shl 1; val wed = 1 shl 2; val thu = 1 shl 3; val fri = 1 shl 4
        listOf(
            ScheduleSlot(label = "Mathematics", daysMask = mon or wed, startMinute = 9 * 60, endMinute = 10 * 60),
            ScheduleSlot(label = "English", daysMask = tue or thu, startMinute = 11 * 60, endMinute = 12 * 60),
            ScheduleSlot(label = "History", daysMask = fri, startMinute = 14 * 60, endMinute = 15 * 60),
        ).forEach { dao.upsertSlot(it) }
    }

    fun unlockWithRecovery(code: CharArray, onResult: (UnlockResult) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.Default) { Vault.unlockWithRecovery(code) }
        onResult(result)
    }

    // --- pairing (QR code from the PC) ---

    private val _pairing = MutableStateFlow<Pairing?>(null)
    /** A scanned server waiting for the person to confirm. Held in memory only, and dropped when the app locks. */
    val pairing: StateFlow<Pairing?> = _pairing.asStateFlow()

    fun offerPairing(link: String) {
        PairingLink.parse(link)?.let { _pairing.value = it }
    }

    fun dismissPairing() {
        _pairing.value = null
    }

    /** Saves the scanned server. Returns what is wrong with it, or null when it was accepted. */
    fun acceptPairing(): String? {
        val p = _pairing.value ?: return null
        val error = assistant.saveServer(p.address, p.token, assistant.ui.value.config.speakReplies)
        if (error == null) _pairing.value = null
        return error
    }

    fun lock() {
        tripLock?.cancel()
        tripLock = null
        tripExpiresAt = 0L
        _pairing.value = null
        stopPlayback()
        Vault.lock()
    }

    // --- trips out to a system picker the app opened itself ---
    //
    // The app locks the moment it leaves the screen, but the system file picker is a separate screen, so opening it
    // used to lock the app: an export then had no key to decrypt with and wrote an empty file, and an import dropped
    // you at the lock screen. A picker the app opens gets a short grace instead. It still locks if you don't come
    // back within [TRIP_GRACE_MS], and on your return if that time has passed (e.g. the phone slept meanwhile).

    private var tripRequestedAt = 0L
    private var tripExpiresAt = 0L
    private var tripLock: Job? = null

    /** Call right before opening a system picker: the next trip out of the app doesn't lock it straight away. */
    fun expectPickerTrip() {
        tripRequestedAt = SystemClock.elapsedRealtime()
    }

    /** The app left the screen: lock now, or after the grace if a picker it opened is what covered it. */
    fun onLeftApp() {
        val now = SystemClock.elapsedRealtime()
        val requested = tripRequestedAt
        tripRequestedAt = 0L
        if (requested == 0L || now - requested > TRIP_START_MS) {
            lock()
            return
        }
        tripExpiresAt = now + TRIP_GRACE_MS
        tripLock?.cancel()
        tripLock = viewModelScope.launch {
            delay(TRIP_GRACE_MS)
            lock()
        }
    }

    /** Back on screen: end a picker trip, locking if it ran past its grace. */
    fun onReturnedToApp() {
        tripRequestedAt = 0L
        val expired = tripExpiresAt != 0L && SystemClock.elapsedRealtime() > tripExpiresAt
        tripLock?.cancel()
        tripLock = null
        tripExpiresAt = 0L
        if (expired) lock()
    }

    // --- timetable ---

    /**
     * Re-checks the timetable against the clock and starts/stops recording to
     * match. Needs the app in the foreground, so it runs when the app opens and
     * after every change — never from the background.
     */
    fun resumeTimetable() = viewModelScope.launch {
        val armedReal = settings(Profile.REAL).armed.first()
        val micGranted = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        // Only run in the background when there's a class to wait for; otherwise let a running service stop itself.
        val hasClass = RecordingPlan.hasAnyClass(db(Profile.REAL).scheduleDao().enabledSlots())
        if (armedReal && micGranted && hasClass) TimetableService.arm(app) else TimetableService.reconcileIfRunning(app)
    }

    private fun resyncIfReal() {
        if (currentProfile() == Profile.REAL && armed.value) resumeTimetable()
    }

    fun setArmed(value: Boolean) {
        viewModelScope.launch {
            settings(currentProfile()).setArmed(value)
            if (currentProfile() != Profile.REAL) return@launch
            if (value) TimetableService.arm(app) else TimetableService.disarm(app)
        }
    }

    fun setBitrate(kbps: Int) = viewModelScope.launch { settings(currentProfile()).setBitrateKbps(kbps) }

    fun recordTestClip() = TimetableService.test(app)

    /** Start a manual recording, or stop and save the one in progress. Real profile only. */
    fun toggleRecording() {
        if (currentProfile() == Profile.REAL) TimetableService.toggle(app)
    }

    fun saveSlot(slot: ScheduleSlot) = viewModelScope.launch {
        db(currentProfile()).scheduleDao().upsertSlot(slot)
        resyncIfReal()
    }

    fun deleteSlot(slot: ScheduleSlot) = viewModelScope.launch {
        db(currentProfile()).scheduleDao().deleteSlot(slot)
        resyncIfReal()
    }

    fun addSkipDate(epochDay: Long) = viewModelScope.launch {
        db(currentProfile()).scheduleDao().addSkipDate(SkipDate(epochDay))
        resyncIfReal()
    }

    fun removeSkipDate(date: SkipDate) = viewModelScope.launch {
        db(currentProfile()).scheduleDao().removeSkipDate(date)
        resyncIfReal()
    }

    // --- news (both profiles: it is public, so the decoy planner has a News tab too) ---

    val news: StateFlow<List<NewsItem>> = activeProfile
        .flatMapLatest { p -> if (p == null) flowOf(emptyList()) else db(p).newsDao().observeAll() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val newsRefreshing: StateFlow<Boolean> = NewsRepository.refreshing
    val newsUpdatedAt: StateFlow<Long> = NewsRepository.updatedAt

    private val _newsOffline = MutableStateFlow(false)
    /** True when the last refresh reached no news site at all. */
    val newsOffline: StateFlow<Boolean> = _newsOffline

    init {
        NewsRepository.loadUpdatedAt(app)
        NewsPrefs.load(app)
    }

    val newsTopics: StateFlow<Set<NewsTopic>> = NewsPrefs.enabled

    /** Switches a topic on or off. The stories on screen follow at once; a refresh brings the stored ones into line. */
    fun setNewsTopic(topic: NewsTopic, on: Boolean) {
        if (NewsPrefs.set(app, topic, on)) refreshNews(force = true)
    }

    /** Opening the tab refreshes only stale news; pulling down ([force]) always does. */
    fun refreshNews(force: Boolean = false) {
        viewModelScope.launch {
            val outcome = if (force) NewsRepository.refresh(app) else NewsRepository.refreshIfStale(app, NEWS_STALE_MS)
            if (outcome != NewsRepository.Outcome.Busy) _newsOffline.value = outcome == NewsRepository.Outcome.Offline
        }
    }

    // --- to-do (REAL profile only; the decoy has no to-do tab) ---

    val todos: StateFlow<List<TodoTask>> = activeProfile
        .flatMapLatest { p -> if (p == Profile.REAL) db(p).todoDao().observeAll() else flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        // Re-arm task alarms whenever the app starts, in case the system dropped them.
        viewModelScope.launch { TodoAlarms.rescheduleAll(app) }
    }

    fun saveTask(task: TodoTask) = viewModelScope.launch {
        db(Profile.REAL).todoDao().upsert(task.copy(title = task.title.trim()))
        TodoAlarms.rescheduleAll(app)
    }

    fun deleteTask(task: TodoTask) = viewModelScope.launch {
        db(Profile.REAL).todoDao().delete(task)
        TodoAlarms.rescheduleAll(app)
    }

    /** Tick a task off or back on. A repeating task is ticked for today only. */
    fun toggleTask(task: TodoTask, today: Long = java.time.LocalDate.now().toEpochDay()) {
        val doneNow = if (task.repeating) task.doneOn == today else task.doneOn >= 0
        saveTask(task.copy(doneOn = if (doneNow) -1 else today))
    }

    // --- cloud sync config ---

    fun loadCloudConfig(onLoaded: (CloudConfig) -> Unit) = viewModelScope.launch {
        val c = withContext(Dispatchers.IO) { CloudConfigStore.load(app) }
        onLoaded(c)
    }

    fun saveCloudConfig(config: CloudConfig, onDone: () -> Unit = {}) = viewModelScope.launch {
        withContext(Dispatchers.IO) {
            CloudConfigStore.save(app, config)
            UploadWorker.schedulePeriodic(app)
            UploadWorker.enqueue(app)
        }
        onDone()
    }

    fun testCloud(config: CloudConfig, onResult: (Boolean) -> Unit) = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) { runCatching { CloudBackend.from(config)?.test() ?: false }.getOrDefault(false) }
        onResult(ok)
    }

    // --- recordings ---

    fun toggleKeep(recording: Recording) = viewModelScope.launch {
        db(currentProfile()).recordingDao().update(recording.copy(keepForever = !recording.keepForever))
    }

    /** Pins (or unpins) every clip in a day at once. */
    fun setKeepForAll(clips: List<Recording>, keep: Boolean) = viewModelScope.launch {
        val dao = db(currentProfile()).recordingDao()
        clips.filter { it.keepForever != keep }.forEach { dao.update(it.copy(keepForever = keep)) }
    }

    fun deleteRecording(recording: Recording) = viewModelScope.launch(Dispatchers.IO) {
        if (_nowPlayingId.value == recording.id) stopPlayback()
        val file = File(recording.filePath)
        file.delete()
        db(currentProfile()).recordingDao().delete(recording)
        RecordingFiles.pruneIfEmpty(app, file.parentFile)
        val backend = CloudBackend.from(CloudConfigStore.load(app))
        recording.cloudId?.let { id -> runCatching { backend?.delete(id) } }
        file.parentFile?.name?.let { day -> runCatching { backend?.deleteFolderIfEmpty(day) } }
    }

    // --- vault files ---

    fun importFiles(uris: List<Uri>) = viewModelScope.launch(Dispatchers.IO) {
        uris.forEach { VaultFileStore.import(app, it) }
    }

    fun deleteVaultItem(item: VaultItem) = viewModelScope.launch(Dispatchers.IO) {
        VaultFileStore.delete(app, item)
    }

    /** Decrypts a vault image into memory for viewing; null if it can't be read. */
    fun openImage(item: VaultItem, onReady: (Bitmap?) -> Unit) = viewModelScope.launch {
        onReady(withContext(Dispatchers.Default) { VaultFileStore.decodeImage(item, VIEWER_MAX_PX) })
    }

    /** Encrypts a photo from the in-app camera into the vault. Real profile only; [onDone] gets whether it was saved. */
    fun savePhoto(jpeg: ByteArray, onDone: (Boolean) -> Unit) = viewModelScope.launch {
        val saved = currentProfile() == Profile.REAL &&
            withContext(Dispatchers.IO) { VaultFileStore.addPhoto(app, jpeg) } > 0
        onDone(saved)
    }

    fun exportItem(item: VaultItem, dest: Uri, onDone: (Boolean) -> Unit) = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) { VaultFileStore.exportTo(app, item, dest) }
        onDone(ok)
    }

    // --- playback ---

    private val _nowPlayingId = MutableStateFlow<Long?>(null)
    val nowPlayingId: StateFlow<Long?> = _nowPlayingId
    private val _playback = MutableStateFlow(PlaybackPosition())
    /** Where the playing clip is, for the seek bar. */
    val playback: StateFlow<PlaybackPosition> = _playback
    private var player: MediaPlayer? = null
    private var ticker: Job? = null
    private var decryptedTemp: File? = null

    fun togglePlayback(recording: Recording) {
        if (_nowPlayingId.value == recording.id) {
            stopPlayback()
            return
        }
        play(recording)
    }

    private fun play(recording: Recording) {
        stopPlayback()
        viewModelScope.launch {
            val source = resolvePlayableFile(recording) ?: return@launch
            player = MediaPlayer().apply {
                setDataSource(source.absolutePath)
                // A lecture is several hourly clips: roll on into the next one that day.
                setOnCompletionListener { playNextAfter(recording) }
                prepare()
                start()
            }
            _nowPlayingId.value = recording.id
            startTicker()
        }
    }

    /** Jumps the playing clip to [positionMs]; the bar updates straight away. */
    fun seekTo(positionMs: Int) {
        val p = player ?: return
        val target = positionMs.coerceIn(0, p.duration.coerceAtLeast(0))
        p.runCatching { seekTo(target) }
        _playback.value = _playback.value.copy(positionMs = target)
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                player?.runCatching {
                    _playback.value = PlaybackPosition(currentPosition, duration.coerceAtLeast(0))
                }
                delay(250)
            }
        }
    }

    private fun playNextAfter(finished: Recording) {
        val day = dayOf(finished)
        val next = recordings.value
            .filter { dayOf(it) == day && it.startedAt > finished.startedAt }
            .minByOrNull { it.startedAt }
        if (next != null) play(next) else stopPlayback()
    }

    private fun dayOf(r: Recording) =
        java.time.Instant.ofEpochMilli(r.startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()

    /** Decrypts an .enc recording into a temp cache file; plays plaintext directly. */
    private suspend fun resolvePlayableFile(recording: Recording): File? = withContext(Dispatchers.IO) {
        var src = File(recording.filePath)
        if (!src.name.endsWith(".enc")) return@withContext src
        val decryptor = Vault.decryptor() ?: return@withContext null

        // If the local copy was cleaned up but a cloud copy exists, fetch it first.
        var downloaded: File? = null
        if (!src.exists() && recording.cloudId != null) {
            val backend = CloudBackend.from(CloudConfigStore.load(app))
            if (backend != null) {
                val enc = File.createTempFile("dl_", ".enc", app.cacheDir)
                try {
                    backend.download(recording.cloudId, enc)
                    downloaded = enc
                    src = enc
                } catch (e: Exception) {
                    enc.delete()
                    return@withContext null
                }
            }
        }
        if (!src.exists()) return@withContext null

        val temp = File.createTempFile("play_", ".aac", app.cacheDir)
        try {
            FileCrypto.decrypt(src, temp, decryptor)
            decryptedTemp = temp
            temp
        } catch (e: Exception) {
            temp.delete()
            null
        } finally {
            downloaded?.delete()
        }
    }

    private fun stopPlayback() {
        ticker?.cancel()
        ticker = null
        _playback.value = PlaybackPosition()
        player?.runCatching { stop() }
        player?.release()
        player = null
        decryptedTemp?.delete()
        decryptedTemp = null
        _nowPlayingId.value = null
    }

    override fun onCleared() {
        stopPlayback()
        super.onCleared()
    }
}
