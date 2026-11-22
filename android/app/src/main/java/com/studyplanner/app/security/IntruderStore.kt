package com.studyplanner.app.security

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Wrong passwords typed since the real owner last looked: shown once on Home after a real unlock. */
data class IntruderReport(val attempts: Int, val photos: Int, val firstAt: Long, val lastAt: Long)

/**
 * The intruder photo setting and the tally of wrong passwords. Plain preferences, because both are needed on the lock
 * screen, before anything can be decrypted. The tally holds only counts and times; the photos themselves are in the
 * encrypted vault. A lockdown wipe deletes it with the rest of the app's preferences.
 */
object IntruderStore {
    private const val PREFS = "intruder"
    private const val ENABLED = "photo_enabled"
    private const val ATTEMPTS = "attempts"
    private const val PHOTOS = "photos"
    private const val FIRST_AT = "first_at"
    private const val LAST_AT = "last_at"

    private val _enabled = MutableStateFlow(true)
    /** Take a photo with the front camera on every wrong password. On by default; it needs the camera permission. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _report = MutableStateFlow<IntruderReport?>(null)
    val report: StateFlow<IntruderReport?> = _report.asStateFlow()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context) {
        val p = prefs(context)
        _enabled.value = p.getBoolean(ENABLED, true)
        val attempts = p.getInt(ATTEMPTS, 0)
        _report.value = if (attempts == 0) null else IntruderReport(
            attempts = attempts,
            photos = p.getInt(PHOTOS, 0),
            firstAt = p.getLong(FIRST_AT, 0),
            lastAt = p.getLong(LAST_AT, 0),
        )
    }

    fun setEnabled(context: Context, on: Boolean) {
        _enabled.value = on
        prefs(context).edit { putBoolean(ENABLED, on) }
    }

    @Synchronized
    fun recordAttempt(context: Context, at: Long = System.currentTimeMillis()) {
        val p = prefs(context)
        val attempts = p.getInt(ATTEMPTS, 0) + 1
        p.edit(commit = true) {
            putInt(ATTEMPTS, attempts)
            if (attempts == 1) putLong(FIRST_AT, at)
            putLong(LAST_AT, at)
        }
        load(context)
    }

    @Synchronized
    fun recordPhoto(context: Context) {
        val p = prefs(context)
        p.edit(commit = true) { putInt(PHOTOS, p.getInt(PHOTOS, 0) + 1) }
        load(context)
    }

    /** The owner has seen the report. */
    @Synchronized
    fun clearReport(context: Context) {
        prefs(context).edit { remove(ATTEMPTS); remove(PHOTOS); remove(FIRST_AT); remove(LAST_AT) }
        _report.value = null
    }
}
