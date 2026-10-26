package com.studyplanner.app.recording

import android.content.Context
import com.studyplanner.app.data.Profile
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * On-disk layout for recordings: one folder per day, one file per hourly clip.
 *
 *     recordings/2026-10-27/090000.enc   (9:00 clip, encrypted)
 *     recordings/2026-10-27/100000.enc   (10:00 clip)
 *
 * While a clip is being captured it is a plaintext `.aac` next to where its
 * `.enc` will go; the cloud mirrors the same relative paths. File names carry
 * only times — class names stay in the (local) database.
 */
object RecordingFiles {

    private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val TIME = DateTimeFormatter.ofPattern("HHmmss")

    fun root(context: Context) = File(context.filesDir, Profile.REAL.dirName).apply { mkdirs() }

    /** A fresh plaintext capture file for a clip starting at [startMillis]. */
    fun newCaptureFile(context: Context, startMillis: Long, zone: ZoneId = ZoneId.systemDefault()): File {
        val at = Instant.ofEpochMilli(startMillis).atZone(zone)
        val dir = File(root(context), at.format(DAY)).apply { mkdirs() }
        val base = at.format(TIME)
        var candidate = File(dir, "$base.aac")
        var n = 2
        // Two clips can't share a second in practice, but never overwrite one.
        while (candidate.exists() || File(dir, "$base.enc").exists()) {
            candidate = File(dir, "${base}_$n.aac")
            n++
        }
        return candidate
    }

    /** Path of [file] relative to the recordings root, e.g. `2026-10-27/090000.enc`. */
    fun relativeName(context: Context, file: File): String =
        file.relativeTo(root(context)).path.replace(File.separatorChar, '/')

    /** Recovers a clip's start time from its `day/HHmmss` path (used after a crash). */
    fun startFromPath(file: File, zone: ZoneId = ZoneId.systemDefault()): Long? = runCatching {
        val day = LocalDate.parse(file.parentFile!!.name, DAY)
        val time = LocalTime.parse(file.nameWithoutExtension.substringBefore('_'), TIME)
        day.atTime(time).atZone(zone).toInstant().toEpochMilli()
    }.getOrNull()

    /** Deletes [dir] if it's an empty day folder inside the recordings root. */
    fun pruneIfEmpty(context: Context, dir: File?) {
        if (dir == null || dir == root(context)) return
        if (dir.isDirectory && dir.list().isNullOrEmpty()) dir.delete()
    }
}
