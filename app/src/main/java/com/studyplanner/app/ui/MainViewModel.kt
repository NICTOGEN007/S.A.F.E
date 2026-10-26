package com.studyplanner.app.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.studyplanner.app.cloud.CloudBackend
import com.studyplanner.app.cloud.CloudConfig
import com.studyplanner.app.cloud.CloudConfigStore
import com.studyplanner.app.cloud.RemoteUnlock
import com.studyplanner.app.cloud.UploadWorker
import com.studyplanner.app.crypto.FileCrypto
import com.studyplanner.app.crypto.UnlockResult
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.Profile
import com.studyplanner.app.data.Recording
import com.studyplanner.app.data.ScheduleSlot
import com.studyplanner.app.data.SettingsStore
import com.studyplanner.app.data.SkipDate
import com.studyplanner.app.data.VaultItem
import com.studyplanner.app.recording.RecorderStatus
import com.studyplanner.app.recording.RecordingFiles
import com.studyplanner.app.recording.TimetableService
import com.studyplanner.app.vault.VaultFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Backs every screen. Data flows follow [Vault.activeProfile]: in the REAL
 * profile they read the real database, in DECOY the decoy's, and while locked
 * they're empty — so the decoy can never surface real recordings.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(private val app: Application) : AndroidViewModel(app) {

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

    // --- vault lifecycle ---

    fun setup(real: CharArray, decoy: CharArray, lockdown: CharArray, onDone: (String) -> Unit) =
        viewModelScope.launch {
            val code = withContext(Dispatchers.Default) {
                val c = Vault.setup(real, decoy, lockdown)
                RemoteUnlock.provision(app, c)
                c
            }
            onDone(code)
        }

    fun unlock(password: CharArray, onResult: (UnlockResult) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.Default) { Vault.unlock(password) }
        if (result == UnlockResult.DECOY) seedDecoyIfEmpty()
        // If this (or an earlier) entry triggered lockdown, make sure the cloud
        // request is posted so a laptop can clear it. No-op otherwise.
        withContext(Dispatchers.IO) { RemoteUnlock.ensureRequestPosted(app) }
        onResult(result)
    }

    /** Called when the unlock screen appears, to pick up a laptop unlock promptly. */
    fun checkRemoteUnlock() = viewModelScope.launch(Dispatchers.IO) { RemoteUnlock.poll(app) }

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

    fun lock() {
        stopPlayback()
        Vault.lock()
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
        if (armedReal && micGranted) TimetableService.arm(app)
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

    fun openImage(item: VaultItem, onReady: (File?) -> Unit) = viewModelScope.launch {
        val f = withContext(Dispatchers.IO) { VaultFileStore.decryptToCache(app, item) }
        onReady(f)
    }

    fun exportItem(item: VaultItem, dest: Uri, onDone: (Boolean) -> Unit) = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) { VaultFileStore.exportTo(app, item, dest) }
        onDone(ok)
    }

    // --- playback ---

    private val _nowPlayingId = MutableStateFlow<Long?>(null)
    val nowPlayingId: StateFlow<Long?> = _nowPlayingId
    private var player: MediaPlayer? = null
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
