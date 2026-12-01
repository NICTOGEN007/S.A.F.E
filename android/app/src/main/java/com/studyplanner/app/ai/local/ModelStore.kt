package com.studyplanner.app.ai.local

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** What the download or import is doing, for the Settings card. */
sealed interface TransferState {
    data object Idle : TransferState

    /** [verifying] is the checksum pass after the last byte; [importing] is a copy from the file picker. */
    data class Running(
        val slot: ModelSlot,
        val doneBytes: Long,
        val totalBytes: Long,
        val verifying: Boolean = false,
        val importing: Boolean = false,
    ) : TransferState

    data class Failed(val slot: ModelSlot, val message: String) : TransferState
}

/**
 * The model files, kept in `filesDir/models/`: private to the app, not backed up (`allowBackup` is off), and removed by
 * a lockdown wipe with everything else. Downloads resume where they stopped and are checked before they count.
 */
class ModelStore(context: Context, private val scope: CoroutineScope) {

    private val app = context.applicationContext
    private val files = ModelFiles(File(app.filesDir, "models"))
    private val dir get() = files.dir

    private val _installed = MutableStateFlow<Map<ModelSlot, Long>>(emptyMap())
    /** Slot to its size on disk, for every slot whose model is fully in place. */
    val installed: StateFlow<Map<ModelSlot, Long>> = _installed.asStateFlow()

    private val _transfer = MutableStateFlow<TransferState>(TransferState.Idle)
    val transfer: StateFlow<TransferState> = _transfer.asStateFlow()

    private var job: Job? = null

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS) // a multi-gigabyte download has no sensible overall limit
            .followRedirects(true)
            .followSslRedirects(false) // never bounced from https to plain http
            .build()
    }

    init {
        files.migrateLegacy() // an older version's Gemma files are removed, and a file you imported becomes the chat model
        refresh()
    }

    fun fileFor(slot: ModelSlot): File = files.file(slot)

    fun isInstalled(slot: ModelSlot): Boolean = slot in _installed.value

    /** What is in a slot: the stock model's name, or the file name you imported. Null if the slot is empty. */
    fun sourceName(slot: ModelSlot): String? = if (isInstalled(slot)) files.sourceName(slot) else null

    /** Looks at the folder again. Cheap; called after anything that changes it. */
    fun refresh() {
        _installed.value = files.installed()
    }

    fun clearFailure() {
        if (_transfer.value is TransferState.Failed) _transfer.value = TransferState.Idle
    }

    // --- download ---

    fun startDownload(model: KnownModel) {
        if (_transfer.value is TransferState.Running) return
        job = scope.launch(Dispatchers.IO) {
            try {
                download(model)
                _transfer.value = TransferState.Idle
            } catch (e: CancellationException) {
                _transfer.value = TransferState.Idle
                throw e
            } catch (e: IOException) {
                // The partial file is kept, so the next tap carries on from there.
                _transfer.value = TransferState.Failed(model.slot, e.message ?: "The download stopped. Tap Download to carry on.")
            } finally {
                refresh()
            }
        }
    }

    /** Stops a download or import. A download's partial file stays so it can resume; an import's is deleted. */
    fun cancelTransfer() {
        job?.cancel()
        job = null
    }

    private suspend fun download(model: KnownModel) {
        val url = model.url
        if (!url.startsWith("https://")) throw IOException("Models are only downloaded over https.")
        dir.mkdirs()
        val target = files.file(model.slot)
        val part = files.partFile(model.slot)
        if (target.length() == model.sizeBytes) return

        var have = part.length()
        if (have > model.sizeBytes) { part.delete(); have = 0 }
        val needed = model.sizeBytes - have + FREE_SPACE_MARGIN
        if (dir.usableSpace < needed) {
            throw IOException("Not enough free space. ${model.label} needs about ${(model.sizeBytes - have) / MB + FREE_SPACE_MARGIN / MB} MB.")
        }
        _transfer.value = TransferState.Running(model.slot, have, model.sizeBytes)

        if (have < model.sizeBytes) {
            val request = Request.Builder().url(url)
                .header("User-Agent", "SAFE-Planner")
                .apply { if (have > 0) header("Range", "bytes=$have-") }
                .build()
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> have = 0 // the server ignored the range: start over
                    206 -> Unit
                    416 -> { part.delete(); throw IOException("The partial download was no good. Tap Download to start again.") }
                    else -> throw IOException("The download server said ${response.code}. Try again later.")
                }
                val body = response.body ?: throw IOException("The download server sent nothing.")
                var done = have
                var lastReport = 0L
                java.io.FileOutputStream(part, have > 0).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(BUFFER)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            val now = System.nanoTime()
                            if (now - lastReport > REPORT_EVERY_NS) {
                                lastReport = now
                                _transfer.update { if (it is TransferState.Running) it.copy(doneBytes = done) else it }
                            }
                        }
                    }
                }
            }
        }

        if (part.length() != model.sizeBytes) {
            throw IOException("The download stopped early (${part.length() / MB} of ${model.sizeBytes / MB} MB). Tap Download to carry on.")
        }
        _transfer.value = TransferState.Running(model.slot, part.length(), model.sizeBytes, verifying = true)
        val actual = withContext(Dispatchers.IO) { sha256Hex(part) }
        if (!actual.equals(model.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("The downloaded file is damaged (its checksum doesn't match). Tap Download to fetch it again.")
        }
        target.delete()
        if (!part.renameTo(target)) throw IOException("Couldn't put the model in place.")
        files.setSourceName(model.slot, model.label)
    }


    // --- import ---

    /** Copies a `.litertlm` the person picked into the app's folder as the model for [slot]. Any file with that ending is accepted. */
    fun importFrom(uri: Uri, slot: ModelSlot) {
        if (_transfer.value is TransferState.Running) return
        job = scope.launch(Dispatchers.IO) {
            val temp = files.importTemp
            try {
                import(uri, slot, temp)
                _transfer.value = TransferState.Idle
            } catch (e: CancellationException) {
                temp.delete()
                _transfer.value = TransferState.Idle
                throw e
            } catch (e: IOException) {
                temp.delete()
                _transfer.value = TransferState.Failed(slot, e.message ?: "Couldn't import that file.")
            } catch (e: SecurityException) {
                temp.delete()
                _transfer.value = TransferState.Failed(slot, "Android wouldn't let the app read that file.")
            } finally {
                refresh()
            }
        }
    }

    private suspend fun import(uri: Uri, slot: ModelSlot, temp: File) {
        var name = ""
        var size = -1L
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0).orEmpty()
                size = if (c.isNull(1)) -1 else c.getLong(1)
            }
        }
        if (!name.endsWith(".litertlm", ignoreCase = true)) throw IOException("That isn't a .litertlm model file.")
        dir.mkdirs()
        if (size >= 0 && dir.usableSpace < size + FREE_SPACE_MARGIN) throw IOException("Not enough free space for that file.")
        _transfer.value = TransferState.Running(slot, 0, size.coerceAtLeast(0), importing = true)
        val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Couldn't open that file.")
        input.use { copyWithProgress(it, temp, slot, size) }
        if (temp.length() < MIN_MODEL_BYTES) throw IOException("That file is too small to be a model.")
        val target = files.file(slot)
        target.delete()
        if (!temp.renameTo(target)) throw IOException("Couldn't put the model in place.")
        files.setSourceName(slot, name)
    }

    private suspend fun copyWithProgress(input: InputStream, out: File, slot: ModelSlot, total: Long) {
        var done = 0L
        var lastReport = 0L
        java.io.FileOutputStream(out).use { o ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                o.write(buffer, 0, n)
                done += n
                val now = System.nanoTime()
                if (now - lastReport > REPORT_EVERY_NS) {
                    lastReport = now
                    _transfer.value = TransferState.Running(slot, done, total.coerceAtLeast(done), importing = true)
                }
            }
        }
    }

    // --- delete ---

    /** Frees the storage a model takes. The caller unloads the model first. */
    fun delete(slot: ModelSlot) {
        files.delete(slot)
        refresh()
    }

    private companion object {
        const val MB = 1024L * 1024L
        const val BUFFER = 256 * 1024
        const val REPORT_EVERY_NS = 250_000_000L
        /** Room to spare beyond the file itself, for the engine's cache and the rest of the app. */
        const val FREE_SPACE_MARGIN = 300L * MB
        const val MIN_MODEL_BYTES = ModelFiles.MIN_MODEL_BYTES
    }
}

/** SHA-256 of a file as lowercase hex, read in chunks so a multi-gigabyte model never sits in memory. */
internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 20)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
