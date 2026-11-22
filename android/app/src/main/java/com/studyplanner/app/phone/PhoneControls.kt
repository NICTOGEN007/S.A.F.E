package com.studyplanner.app.phone

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How long a flashlight switched on by a shake stays on before turning itself off. */
enum class ShakeAutoOff(val label: String, val seconds: Int) {
    Never("Never", 0),
    HalfMinute("30 s", 30),
    Minute("1 min", 60),
    FiveMinutes("5 min", 300);

    companion object {
        val DEFAULT = Minute

        fun parse(name: String?): ShakeAutoOff = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/**
 * The phone features set up in More > Phone controls. Each feature is off until switched on.
 * New features add their own fields here.
 */
data class PhoneControls(
    /** Shake the phone to switch the flashlight on or off (see [ShakeService]). */
    val shakeTorch: Boolean = false,
    val shakeSensitivity: ShakeSensitivity = ShakeSensitivity.DEFAULT,
    /** Keep feeling for a shake with the screen off. Holds the CPU partly awake, so it costs battery. */
    val shakeScreenOff: Boolean = false,
    /** Ignore shakes while the proximity sensor is covered, i.e. the phone is in a pocket or bag. */
    val shakePocketGuard: Boolean = true,
    /** Turn a flashlight that a shake switched on back off after this long. */
    val shakeAutoOff: ShakeAutoOff = ShakeAutoOff.DEFAULT,
    /** Shake the phone while S.A.F.E is open to lock it at once. Works only while the app is on screen. */
    val shakeLock: Boolean = false,
    /** Twist the wrist twice to open the vault camera (see [TwistDetector]). */
    val twistCamera: Boolean = false,
    /** Keep feeling for the twist with the screen off. Costs battery, like [shakeScreenOff]. */
    val twistScreenOff: Boolean = false,
) {
    /** The background gesture service is needed for these; shake to lock runs inside the app instead. */
    val needsService: Boolean get() = shakeTorch || twistCamera
}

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
    private const val SHAKE_AUTO_OFF = "shake_auto_off"
    private const val SHAKE_LOCK = "shake_lock"
    private const val TWIST_CAMERA = "twist_camera"
    private const val TWIST_SCREEN_OFF = "twist_screen_off"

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
            shakeAutoOff = ShakeAutoOff.parse(p.getString(SHAKE_AUTO_OFF, null)),
            shakeLock = p.getBoolean(SHAKE_LOCK, defaults.shakeLock),
            twistCamera = p.getBoolean(TWIST_CAMERA, defaults.twistCamera),
            twistScreenOff = p.getBoolean(TWIST_SCREEN_OFF, defaults.twistScreenOff),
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
            putString(SHAKE_AUTO_OFF, config.shakeAutoOff.name)
            putBoolean(SHAKE_LOCK, config.shakeLock)
            putBoolean(TWIST_CAMERA, config.twistCamera)
            putBoolean(TWIST_SCREEN_OFF, config.twistScreenOff)
        }
    }
}

/**
 * Set while the open, unlocked app is feeling for a shake to lock itself. The flashlight gesture stands aside then,
 * so one shake doesn't both lock the app and switch the light.
 */
object ShakeToLock {
    @Volatile var listening = false
}
