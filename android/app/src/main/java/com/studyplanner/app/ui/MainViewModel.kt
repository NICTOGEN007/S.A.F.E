package com.studyplanner.app.ui

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.util.LruCache
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.studyplanner.app.ai.AssistantController
import com.studyplanner.app.ai.local.BriefStory
import com.studyplanner.app.ai.local.LocalAi
import com.studyplanner.app.ai.local.ModelSlot
import com.studyplanner.app.ai.local.LocalAiException
import com.studyplanner.app.ai.local.LocalAiSettings
import com.studyplanner.app.ai.local.LocalRequest
import com.studyplanner.app.ai.local.ParsedReminder
import com.studyplanner.app.ai.local.Prompts
import com.studyplanner.app.ai.local.SpeedResult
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
import com.studyplanner.app.focus.FocusApp
import com.studyplanner.app.focus.FocusEngine
import com.studyplanner.app.focus.FocusPlan
import com.studyplanner.app.focus.FocusRules
import com.studyplanner.app.focus.FocusRulesStore
import com.studyplanner.app.focus.FocusStatus
import com.studyplanner.app.security.IntruderReport
import com.studyplanner.app.security.IntruderStore
import com.studyplanner.app.vault.VaultFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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
        const val KEY_BRIEF_TEXT = "brief_summary"
        const val KEY_BRIEF_FOR = "brief_summary_for"
        const val VIEWER_MAX_PX = 2048
        const val NOTE_PREVIEW_CHARS = 240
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

    // The model on this phone. Off until switched on in Settings, and only ever used while the real profile is open.
    val localAi = LocalAi(app, viewModelScope)
    val assistant = AssistantController(app, viewModelScope, localAi)
    val chat: StateFlow<List<ChatMessage>> = activeProfile
        .flatMapLatest { p -> if (p == Profile.REAL) db(p).chatDao().observeAll() else flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        // The line to the server, the microphone and the spoken answers exist only while the real profile is open.
        viewModelScope.launch {
            activeProfile.collect { p -> if (p == Profile.REAL) assistant.activate() else assistant.deactivate() }
        }
    }

    // --- on-phone AI (More > Settings > On-phone AI; real profile only, and none of it exists while the switch is off) ---

    /** The settings as the screens should see them: all off in the decoy, so it can never show or use the model. */
    val aiSettings: StateFlow<LocalAiSettings> = combine(activeProfile, localAi.settings) { p, s ->
        if (p == Profile.REAL) s else LocalAiSettings()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LocalAiSettings())

    private fun aiFeature(on: (LocalAiSettings) -> Boolean): StateFlow<Boolean> =
        combine(activeProfile, localAi.chatReady, localAi.settings) { p, ready, s -> p == Profile.REAL && ready && on(s) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Each is true only when the master switch, that feature's switch and an installed model are all in place. */
    val aiBriefOn: StateFlow<Boolean> = aiFeature { it.briefSummary }
    val aiNotesOn: StateFlow<Boolean> = aiFeature { it.notesHelper }

    /** Streams an answer from the model. Only the real profile may; anything else fails at once. */
    fun aiGenerate(request: LocalRequest): Flow<String> =
        if (activeProfile.value == Profile.REAL) localAi.generate(request)
        else flow { throw LocalAiException("On-phone AI isn't available here.") }

    private val _aiTest = MutableStateFlow<String?>(null)
    /** The result (or failure) of Settings > Test model; null before one has run. */
    val aiTest: StateFlow<String?> = _aiTest.asStateFlow()
    private var aiTestJob: Job? = null

    /** Settings > Test model for one slot: the chat model's speed, or the action model's call for a sample sentence. */
    fun testModel(slot: ModelSlot) {
        if (aiTestJob?.isActive == true) return
        _aiTest.value = if (slot == ModelSlot.CHAT) "Loading the chat model and writing a short answer…" else "Loading the action model and asking it for a reminder…"
        aiTestJob = viewModelScope.launch {
            _aiTest.value = try {
                if (slot == ModelSlot.CHAT) {
                    val r: SpeedResult = localAi.speedTest()
                    "%.1f words per second on the %s (%d words in %.1f s; %.1f s until it started writing)".format(
                        r.wordsPerSecond, if (r.gpu) "GPU" else "CPU", r.words, r.seconds, r.loadSeconds,
                    )
                } else {
                    localAi.actionTest()
                }
            } catch (e: LocalAiException) {
                e.message
            }
        }
    }

    fun clearAiTest() { _aiTest.value = null }

    /** Adds a reminder worked out in the Ask chat to the to-do list. Always a plain entry: it never sets an alarm. */
    fun addReminder(r: ParsedReminder) {
        saveTask(TodoTask(title = r.title, minuteOfDay = r.minuteOfDay, daysMask = r.daysMask, dateEpochDay = r.dateEpochDay, alarm = false))
        assistant.reminderSaved(r)
    }

    /** The card's Add button. */
    fun addPendingReminder() {
        assistant.takePendingReminder()?.let(::addReminder)
    }

    // --- the news brief's summary (generated on the phone from the day's headlines; public, so kept between runs) ---

    data class BriefSummary(val text: String = "", val loading: Boolean = false, val error: String? = null)

    private val _briefSummary = MutableStateFlow(BriefSummary())
    val briefSummary: StateFlow<BriefSummary> = _briefSummary.asStateFlow()
    private var briefJob: Job? = null
    private var briefTriedFor = 0L

    /**
     * Shows the brief's summary for the stories as refreshed at [updatedAt]: the saved one if it was made for them,
     * otherwise a new one written now (once per refresh, unless [force]). Does nothing while the feature is off.
     */
    fun loadBriefSummary(stories: List<NewsItem>, updatedAt: Long, force: Boolean = false) {
        if (!aiBriefOn.value || stories.isEmpty() || updatedAt == 0L) return
        val prefs = app.getSharedPreferences("news", android.content.Context.MODE_PRIVATE)
        if (!force && prefs.getLong(KEY_BRIEF_FOR, 0L) == updatedAt) {
            val saved = prefs.getString(KEY_BRIEF_TEXT, "").orEmpty()
            if (saved.isNotBlank()) { _briefSummary.value = BriefSummary(saved); return }
        }
        if (!force && (briefTriedFor == updatedAt || briefJob?.isActive == true)) return
        briefTriedFor = updatedAt
        briefJob?.cancel()
        _briefSummary.value = BriefSummary(loading = true)
        val request = Prompts.brief(stories.map { BriefStory(it.title, it.source, it.snippet) })
        briefJob = viewModelScope.launch {
            val text = StringBuilder()
            try {
                aiGenerate(request).collect { piece ->
                    text.append(piece)
                    _briefSummary.value = BriefSummary(text.toString().trim(), loading = true)
                }
                val done = text.toString().trim()
                if (done.isNotEmpty()) prefs.edit().putLong(KEY_BRIEF_FOR, updatedAt).putString(KEY_BRIEF_TEXT, done).apply()
                _briefSummary.value = BriefSummary(done, error = if (done.isEmpty()) "The model didn't write a summary." else null)
            } catch (e: LocalAiException) {
                _briefSummary.value = BriefSummary(text.toString().trim(), error = e.message)
            } finally {
                // Cancelled (the app locked, or the switch went off): drop the spinner rather than leave it turning.
                if (_briefSummary.value.loading) _briefSummary.value = BriefSummary(text.toString().trim())
            }
        }
    }

    // --- phone controls (More > Phone controls; they work outside the app's lock) ---

    val phoneControls: StateFlow<PhoneControls> = PhoneControlsStore.config.also { PhoneControlsStore.load(app) }
    val shakeState: StateFlow<ShakeState> = ShakeService.state
    val twistState: StateFlow<ShakeState> = ShakeService.twistState

    /** Saves [change] to the phone controls and starts or stops the shake service to match. */
    fun updatePhoneControls(change: (PhoneControls) -> PhoneControls) {
        PhoneControlsStore.save(app, change(phoneControls.value))
        ShakeService.apply(app)
    }

    // --- focus lock (More > Focus) ---

    val focusRules: StateFlow<FocusRules> = FocusRulesStore.rules.also { FocusRulesStore.load(app) }
    val focusStatus: StateFlow<FocusStatus> = FocusEngine.status

    private fun changeFocus(change: (FocusRules) -> FocusRules) = viewModelScope.launch(Dispatchers.IO) {
        runCatching { FocusRulesStore.update(app, change) }
        FocusEngine.apply(app)
    }

    fun refreshFocus() = viewModelScope.launch(Dispatchers.IO) { FocusEngine.apply(app) }

    suspend fun focusApps(): List<FocusApp> = withContext(Dispatchers.IO) { FocusEngine.listApps(app) }

    /** Bans [pkg] for good. Nothing in the app can undo it. */
    fun banApp(pkg: String) = changeFocus { it.copy(banned = it.banned + pkg, blocked = it.blocked - pkg, unblocking = it.unblocking - pkg) }

    fun blockApp(pkg: String) = changeFocus { FocusPlan.block(it, pkg) }

    /** Unblocks [pkg]: at once for now, after a wait once testing is over (FocusPlan.UNBLOCK_DELAY_MS). */
    fun unblockApp(pkg: String) = changeFocus { FocusPlan.requestUnblock(it, pkg, System.currentTimeMillis()) }

    fun blockSite(site: String) = changeFocus { if (site in it.sites) it else it.copy(sites = it.sites + site) }

    fun unblockSite(site: String) = changeFocus { it.copy(sites = it.sites - site) }

    /** Sets who to call to turn the lock off. Once only: it can never be changed. */
    fun setTrustedNumber(number: String) = viewModelScope.launch(Dispatchers.IO) {
        runCatching { FocusRulesStore.update(app) { FocusPlan.setTrustedNumber(it, number, System.currentTimeMillis()) } }
        FocusEngine.grantCallLog(app)
        FocusEngine.apply(app)
    }

    /**
     * Only while the blocks are lifted: gives up the lock so S.A.F.E can be uninstalled. [onDone] gets whether it may
     * go ahead (the caller then opens Android's uninstall prompt, which the person can still cancel).
     */
    fun releaseForUninstall(onDone: (Boolean) -> Unit) = viewModelScope.launch {
        onDone(withContext(Dispatchers.IO) { FocusEngine.releaseForUninstall(app) })
    }

    /** Starts the 7-day wait to turn the lock off; asking again changes nothing. */
    fun startWeekUnlock() = changeFocus { FocusPlan.requestWeekUnlock(it, System.currentTimeMillis()) }

    /** Cancels the wait at once. Starting again means a whole new week. */
    fun cancelWeekUnlock() = changeFocus { FocusPlan.cancelWeekUnlock(it) }

    /** Checks the call log for an answered call to the trusted person and, if there is one, turns the lock off. */
    fun unlockByCall(onResult: (FocusEngine.CallUnlock) -> Unit) = viewModelScope.launch {
        onResult(withContext(Dispatchers.IO) { FocusEngine.unlockByCall(app) })
    }

    // --- intruder photo (Settings > Security) ---

    val intruderPhotoOn: StateFlow<Boolean> = IntruderStore.enabled
    /** Wrong passwords since the owner last looked. Shown on Home in the real profile only. */
    val intruderReport: StateFlow<IntruderReport?> = IntruderStore.report

    fun setIntruderPhoto(on: Boolean) = IntruderStore.setEnabled(app, on)

    fun dismissIntruderReport() = IntruderStore.clearReport(app)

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
        localAi.shutdown()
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
        thumbs.evictAll()
        notePreviews.evictAll()
        tripLock?.cancel()
        tripLock = null
        tripExpiresAt = 0L
        _pairing.value = null
        stopPlayback()
        // Whatever the model was writing, and the model itself, goes with the unlocked session.
        localAi.shutdown()
        briefJob?.cancel()
        aiTestJob?.cancel()
        _aiTest.value = null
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

    /**
     * A permission prompt was answered. Prompts are see-through and don't take the app off the screen, so the grace
     * [expectPickerTrip] armed for them must not linger for a later, unrelated exit.
     */
    fun cancelPickerTrip() {
        tripRequestedAt = 0L
    }

    /** The app left the screen: lock now, or after the grace if a picker it opened is what covered it. */
    fun onLeftApp() {
        // The model only runs while the app is on screen, whether or not the lock follows at once.
        localAi.shutdown()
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

    private val _vaultAdding = MutableStateFlow(0)
    /** How many picked files are still being encrypted into the vault. */
    val vaultAdding: StateFlow<Int> = _vaultAdding.asStateFlow()

    fun importFiles(uris: List<Uri>) = viewModelScope.launch(Dispatchers.IO) {
        _vaultAdding.update { it + uris.size }
        uris.forEach { uri ->
            try {
                VaultFileStore.import(app, uri)
            } finally {
                _vaultAdding.update { it - 1 }
            }
        }
    }

    fun deleteVaultItem(item: VaultItem) = deleteVaultItems(listOf(item))

    fun deleteVaultItems(items: List<VaultItem>) = viewModelScope.launch(Dispatchers.IO) {
        items.forEach { item ->
            thumbs.remove(item.id)
            VaultFileStore.delete(app, item)
        }
    }

    /** Exports [items] into a folder picked with the system's folder picker; [onDone] gets how many made it. */
    fun exportItemsToFolder(items: List<VaultItem>, folder: Uri, onDone: (Int) -> Unit) = viewModelScope.launch {
        val n = withContext(Dispatchers.IO) { VaultFileStore.exportToFolder(app, items, folder) }
        onDone(n)
    }

    // --- notes in the vault ---

    // The opening of each note for its grid tile, decrypted into memory and dropped on lock like the thumbnails.
    // Keyed by the encrypted file, which changes whenever the note is saved.
    private val notePreviews = LruCache<String, String>(200)

    suspend fun notePreview(item: VaultItem): String? {
        notePreviews.get(item.encPath)?.let { return it }
        val text = withContext(vaultWork) { VaultFileStore.readNote(item) } ?: return null
        return text.take(NOTE_PREVIEW_CHARS).also { notePreviews.put(item.encPath, it) }
    }

    fun cachedNotePreview(item: VaultItem): String? = notePreviews.get(item.encPath)

    suspend fun readNote(item: VaultItem): String? = withContext(vaultWork) { VaultFileStore.readNote(item) }

    /** Saves a note: a new one when [item] is null. Empty new notes aren't kept. [onDone] gets whether it was saved. */
    fun saveNote(item: VaultItem?, text: String, onDone: (Boolean) -> Unit = {}) = viewModelScope.launch {
        if (currentProfile() != Profile.REAL) return@launch onDone(false)
        val ok = withContext(Dispatchers.IO) {
            when {
                item == null && text.isBlank() -> true
                item == null -> VaultFileStore.addNote(app, text) > 0
                else -> VaultFileStore.updateNote(app, item, text) != null
            }
        }
        onDone(ok)
    }

    /**
     * Saves a note whose editor went away without being closed, because the app locked. The vault has just locked, so
     * there's no profile to check; the editor only ever exists in the real vault. Runs in the app's scope so it
     * finishes whatever happens to the screen.
     */
    fun saveNoteOnLeave(item: VaultItem?, text: String) {
        if (item == null && text.isBlank()) return
        StudyPlannerApp.appScope.launch {
            runCatching { if (item == null) VaultFileStore.addNote(app, text) else VaultFileStore.updateNote(app, item, text) }
        }
    }

    // Decrypted thumbnails for the vault grid, in memory only (up to an eighth of the app's memory). Emptied when the
    // app locks, so nothing decrypted outlives the unlocked session.
    private val thumbs = object : LruCache<Long, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount / 1024
    }

    // Decrypting is CPU and disk work; a couple at a time keeps a fast scroll from queueing dozens at once.
    private val vaultWork = Dispatchers.IO.limitedParallelism(2)

    /** The grid thumbnail for an image item (made and saved, encrypted, the first time); null if it has none. */
    suspend fun thumbnail(item: VaultItem): Bitmap? {
        thumbs.get(item.id)?.let { return it }
        val bitmap = withContext(vaultWork) { VaultFileStore.loadThumb(item) } ?: return null
        thumbs.put(item.id, bitmap)
        return bitmap
    }

    /** A cached thumbnail, without decrypting anything: for drawing straight away while the full image loads. */
    fun cachedThumbnail(item: VaultItem): Bitmap? = thumbs.get(item.id)

    /** The full image for the viewer, decrypted into memory. */
    suspend fun fullImage(item: VaultItem): Bitmap? =
        withContext(vaultWork) { VaultFileStore.decodeImage(item, VIEWER_MAX_PX) }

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
