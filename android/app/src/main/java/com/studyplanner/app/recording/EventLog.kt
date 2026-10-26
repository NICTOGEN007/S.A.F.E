package com.studyplanner.app.recording

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A small on-device diary of what the timetable did ("service started",
 * "recording began", "alarm fired but service was not running", why the process
 * last died…). It exists so a missed recording can be explained from the phone
 * itself, without a cable. It records events only — never audio, passwords or
 * class names — and lives in app-private storage.
 */
object EventLog {

    private const val MAX_LINES = 300
    private val lock = Any()
    private val stamp = SimpleDateFormat("d MMM HH:mm:ss", Locale.getDefault())

    private fun file(context: Context) = File(context.filesDir, "events.log")

    fun add(context: Context, message: String) {
        synchronized(lock) {
            runCatching {
                val f = file(context)
                f.appendText("${stamp.format(Date())}  $message\n")
                if (f.length() > 64_000) {
                    f.writeText(f.readLines().takeLast(MAX_LINES).joinToString("\n", postfix = "\n"))
                }
            }
        }
    }

    /** Newest first. */
    fun read(context: Context, limit: Int = 60): List<String> = synchronized(lock) {
        runCatching { file(context).readLines().takeLast(limit).reversed() }.getOrDefault(emptyList())
    }

    fun clear(context: Context) {
        synchronized(lock) { runCatching { file(context).delete() } }
    }

    /** Notes why the previous run of the app ended (killed by the system, swiped away, crashed…). */
    fun logLastExit(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val last = am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return
            val reason = when (last.reason) {
                android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by you"
                android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "killed: low memory"
                android.app.ApplicationExitInfo.REASON_CRASH,
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "crashed"
                android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "killed: resource use"
                android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "restarted: permission changed"
                android.app.ApplicationExitInfo.REASON_FREEZER -> "frozen by the system"
                android.app.ApplicationExitInfo.REASON_OTHER -> "killed by the system / battery manager"
                android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "restarted: app was updated"
                android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
                android.app.ApplicationExitInfo.REASON_ANR -> "not responding"
                android.app.ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
                else -> "ended (code ${last.reason})"
            }
            add(context, "Previous run $reason at ${stamp.format(Date(last.timestamp))}")
        }
    }
}
