package com.studyplanner.app.recording

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File

/**
 * Thin wrapper around [MediaRecorder] that writes mono AAC into an .m4a file.
 * Mono is plenty for speech and roughly halves file size versus stereo.
 */
class Recorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    var currentFile: File? = null
        private set
    var startedAtMillis: Long = 0
        private set

    val isRecording: Boolean get() = recorder != null

    /** Begins recording into [outputDir]; returns the file, or null on failure. */
    fun start(outputDir: File, bitrateKbps: Int): File? {
        if (recorder != null) return currentFile
        outputDir.mkdirs()
        val file = File(outputDir, "rec_${System.currentTimeMillis()}.m4a")
        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION") MediaRecorder()
        }
        return try {
            mr.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioSamplingRate(44_100)
                setAudioEncodingBitRate(bitrateKbps * 1000)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            recorder = mr
            currentFile = file
            startedAtMillis = System.currentTimeMillis()
            file
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording", e)
            runCatching { mr.release() }
            file.delete()
            recorder = null
            currentFile = null
            null
        }
    }

    /** Stops and releases; returns the finished file, or null if nothing recorded. */
    fun stop(): File? {
        val mr = recorder ?: return null
        val file = currentFile
        recorder = null
        return try {
            mr.stop()
            file
        } catch (e: Exception) {
            // stop() throws if stopped too soon (no frames) — discard the file.
            Log.e(TAG, "Failed to stop cleanly", e)
            file?.delete()
            null
        } finally {
            runCatching { mr.release() }
            currentFile = null
        }
    }

    companion object {
        private const val TAG = "Recorder"
    }
}
