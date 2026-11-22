package com.studyplanner.app.phone

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone features set up in More > Phone controls. Each feature is off until switched on.
 * Shake for flashlight is the first; new features add their own fields here.
 */
data class PhoneControls(
    /** Shake the phone to switch the flashlight on or off (see [ShakeService]). */
    val shakeTorch: Boolean = false,
    val shakeSensitivity: ShakeSensitivity = ShakeSensitivity.DEFAULT,
    /** Keep feeling for a shake with the screen off. Holds the CPU partly awake, so it costs battery. */
    val shakeScreenOff: Boolean = false,
    /** Ignore shakes while the proximity sensor is covered, i.e. the phone is in a pocket or bag. */
    val shakePocketGuard: Boolean = true,
)

/**
 * Saved [PhoneControls]. Plain preferences: none of this is secret, and both the app and the background service read
 * it. A lockdown wipe deletes it with the rest of the app's preferences.
 */
object PhoneControlsStore {
    private const val PREFS = "phone_controls"
    private const val SHAKE_TORCH = "shake_torch"
    private const val SHAKE_SENSITIVITY = "shake_sensitivity"
    private const val SHAKE_SCREEN_OFF = "shake_screen_off"
    private const val SHAKE_POCKET_GUARD = "shake_pocket_guard"

    private val _config = MutableStateFlow(PhoneControls())
    val config: StateFlow<PhoneControls> = _config.asStateFlow()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): PhoneControls {
        val p = prefs(context)
        val defaults = PhoneControls()
        _config.value = PhoneControls(
            shakeTorch = p.getBoolean(SHAKE_TORCH, defaults.shakeTorch),
            shakeSensitivity = ShakeSensitivity.parse(p.getString(SHAKE_SENSITIVITY, null)),
            shakeScreenOff = p.getBoolean(SHAKE_SCREEN_OFF, defaults.shakeScreenOff),
            shakePocketGuard = p.getBoolean(SHAKE_POCKET_GUARD, defaults.shakePocketGuard),
        )
        return _config.value
    }

    fun save(context: Context, config: PhoneControls) {
        _config.value = config
        prefs(context).edit {
            putBoolean(SHAKE_TORCH, config.shakeTorch)
            putString(SHAKE_SENSITIVITY, config.shakeSensitivity.name)
            putBoolean(SHAKE_SCREEN_OFF, config.shakeScreenOff)
            putBoolean(SHAKE_POCKET_GUARD, config.shakePocketGuard)
        }
    }
}
