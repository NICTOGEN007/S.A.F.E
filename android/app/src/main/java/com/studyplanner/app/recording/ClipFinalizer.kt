package com.studyplanner.app.recording

import android.content.Context
import android.util.Log
import com.studyplanner.app.cloud.UploadWorker
import com.studyplanner.app.crypto.FileCrypto
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.Recording
import com.studyplanner.app.data.SelfDestruct
import java.io.File
import java.util.Collections

/**
 * Turns a finished plaintext clip into a stored recording: encrypt (atomically,
 * via a `.part` file), index it in the database, delete the plaintext, queue the
 * upload. Each step is safe to repeat, so a clip interrupted half-way (process
 * killed) is simply finalized again by [recoverOrphans] next time.
 */
object ClipFinalizer {

    private const val TAG = "ClipFinalizer"

    /** Clips currently being finalized, so crash recovery doesn't race them. */
    private val inFlight: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    suspend fun finalize(context: Context, plain: File, startedAt: Long, endedAt: Long, label: String) {
        if (!inFlight.add(plain.absolutePath)) return
        try {
            if (SelfDestruct.isPending(context)) {
                // The phone is being wiped and the keys are gone: this clip can't be stored, and must not linger.
                plain.delete()
                return
            }
            val enc = File(plain.parentFile, plain.nameWithoutExtension + ".enc")
            val part = File(plain.parentFile, enc.name + ".part")
            try {
                FileCrypto.encrypt(plain, part, Vault.encryptor())
                if (enc.exists()) enc.delete()
                if (!part.renameTo(enc)) throw IllegalStateException("rename failed")
            } catch (e: Exception) {
                // Keep the plaintext so a later recovery pass can retry.
                Log.e(TAG, "Encryption failed for ${plain.name}", e)
                part.delete()
                return
            }
            val dao = AppDatabase.get(context).recordingDao()
            if (dao.findByPath(enc.absolutePath) == null) {
                dao.insert(
                    Recording(
                        title = label,
                        filePath = enc.absolutePath,
                        startedAt = startedAt,
                        durationMs = (endedAt - startedAt).coerceAtLeast(0),
                        sizeBytes = enc.length(),
                    ),
                )
            }
            plain.delete()
            UploadWorker.enqueue(context)
        } finally {
            inFlight.remove(plain.absolutePath)
        }
    }

    /**
     * Finalizes any plaintext clip left behind by a crash or a killed process.
     * [exclude] is the clip being recorded right now, if any.
     */
    suspend fun recoverOrphans(context: Context, exclude: File?) {
        val root = RecordingFiles.root(context)
        val orphans = root.walkTopDown()
            .filter { it.isFile && it.extension == "aac" && it != exclude && it.absolutePath !in inFlight }
            .toList()
        for (clip in orphans) {
            if (clip.length() == 0L) {
                clip.delete()
                continue
            }
            val start = RecordingFiles.startFromPath(clip) ?: clip.lastModified()
            Log.i(TAG, "Recovering interrupted clip ${clip.name}")
            finalize(context, clip, start, clip.lastModified(), "Recovered")
        }
        // Leftover partial encryptions from an interrupted finalize.
        root.walkTopDown().filter { it.isFile && it.name.endsWith(".enc.part") }.forEach { it.delete() }
    }
}
