package com.studyplanner.app.phone

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.studyplanner.app.MainActivity
import com.studyplanner.app.R
import com.studyplanner.app.StudyPlannerApp
import com.studyplanner.app.recording.EventLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a gesture (shake for flashlight, twist for camera) is doing, for the Phone controls screen. */
sealed interface ShakeState {
    data object Off : ShakeState
    data object Ready : ShakeState
    /** Not feeling for shakes right now; it resumes by itself. */
    data class Paused(val why: String) : ShakeState
    /** It stopped and won't restart by itself. */
    data class Failed(val reason: String) : ShakeState
}

/**
 * The phone gestures: a small foreground service that runs while any of them is switched on, and works from any
 * screen and with the app closed or locked, like Motorola's gestures.
 *  - Shake for flashlight: reads the accelerometer and switches the flashlight when [ShakeDetector] spots a shake.
 *  - Twist for camera: reads the gyroscope and opens the vault camera when [TwistDetector] spots two twists.
 * It touches nothing but the motion sensors, the torch, and (for the twist) the vault camera screen.
 *
 * With the screen off a gesture stops listening unless its screen-off option is on, because then the service has to
 * hold a partial wake lock: the CPU would otherwise sleep and the sensor readings stop arriving.
 */
class ShakeService : LifecycleService(), SensorEventListener {

    private lateinit var sensors: SensorManager
    private lateinit var torch: Torch
    private var accelerometer: Sensor? = null
    private var gyroscope: Sensor? = null
    private var proximity: Sensor? = null
    private var detector: ShakeDetector? = null
    private val twist = TwistDetector()
    /** Why shake for flashlight can't work on this phone, or null if it can. */
    private var shakeProblem: String? = null
    private var config = PhoneControls()
    private var screenOn = true
    private var covered = false
    private var listeningShake = false
    private var listeningTwist = false
    private var wakeLock: PowerManager.WakeLock? = null

    /** Turns off a light this service switched on, after [PhoneControls.shakeAutoOff]. */
    private var autoOff: Job? = null
    private var autoOffLock: PowerManager.WakeLock? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenOn = intent.action != Intent.ACTION_SCREEN_OFF
            rearm()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        if (!startInForeground()) {
            // Restarted from the background, where Android may refuse a foreground service: the app starts it again.
            stopSelf()
            return
        }
        sensors = getSystemService(SensorManager::class.java)
        accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gyroscope = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        proximity = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        torch = Torch(this)
        shakeProblem = when {
            torch.cameraId == null -> "This phone has no flashlight."
            accelerometer == null -> "This phone has no motion sensor."
            else -> null
        }
        // Turned off some other way (another shake, quick settings, the camera app): nothing left to time.
        torch.onChange = { on -> if (!on) cancelAutoOff() }
        torch.start()
        screenOn = getSystemService(PowerManager::class.java).isInteractive
        val screenEvents = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(this, screenReceiver, screenEvents, ContextCompat.RECEIVER_NOT_EXPORTED)
        EventLog.add(this, "Phone gestures on")
        // A restart by the system after the process was killed has no app to load the settings, so load them here.
        PhoneControlsStore.load(this)
        // Follows the saved settings while it runs, so a changed option takes effect at once.
        lifecycleScope.launch {
            PhoneControlsStore.config.collect { c ->
                if (!c.needsService) { stopSelf(); return@collect }
                if (c.shakeSensitivity != config.shakeSensitivity) detector = null
                config = c
                rearm()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        if (::sensors.isInitialized) {
            // Never leave on a light this service promised to turn off.
            if (autoOff?.isActive == true) torch.turnOff()
            cancelAutoOff()
            stopListening()
            runCatching { unregisterReceiver(screenReceiver) }
            torch.stop()
            EventLog.add(this, "Phone gestures off")
        }
        isRunning = false
        if (_state.value !is ShakeState.Failed) _state.value = ShakeState.Off
        if (_twistState.value !is ShakeState.Failed) _twistState.value = ShakeState.Off
        super.onDestroy()
    }

    /** Listens or not, to each sensor, to match the screen and the settings. */
    private fun rearm() {
        val shakeOn = config.shakeTorch && shakeProblem == null
        val twistOn = config.twistCamera && gyroscope != null
        val shakeNow = shakeOn && (screenOn || config.shakeScreenOff)
        val twistNow = twistOn && (screenOn || config.twistScreenOff)

        if (!screenOn && (shakeNow || twistNow)) acquireWakeLock() else releaseWakeLock()

        if (shakeNow && !listeningShake) {
            sensors.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME)
            listeningShake = true
        } else if (!shakeNow && listeningShake) {
            sensors.unregisterListener(this, accelerometer)
            listeningShake = false
            detector = null
        }
        // The pocket guard is skipped on phones without a proximity sensor.
        if (shakeNow && config.shakePocketGuard && proximity != null) {
            sensors.registerListener(this, proximity, SensorManager.SENSOR_DELAY_NORMAL)
        } else {
            proximity?.let { sensors.unregisterListener(this, it) }
            covered = false
        }
        if (twistNow && !listeningTwist) {
            sensors.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME)
            listeningTwist = true
        } else if (!twistNow && listeningTwist) {
            sensors.unregisterListener(this, gyroscope)
            listeningTwist = false
            twist.reset()
        }

        _state.value = when {
            !config.shakeTorch -> ShakeState.Off
            shakeProblem != null -> ShakeState.Failed(shakeProblem!!)
            shakeNow -> ShakeState.Ready
            else -> ShakeState.Paused("Paused while the screen is off")
        }
        _twistState.value = when {
            !config.twistCamera -> ShakeState.Off
            gyroscope == null -> ShakeState.Failed("This phone has no gyroscope.")
            twistNow -> ShakeState.Ready
            else -> ShakeState.Paused("Paused while the screen is off")
        }
    }

    private fun stopListening() {
        sensors.unregisterListener(this)
        listeningShake = false
        listeningTwist = false
        covered = false
        detector = null
        twist.reset()
        releaseWakeLock()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_PROXIMITY -> {
                val distance = event.values[0]
                covered = distance < event.sensor.maximumRange && distance < NEAR_CM
                if (covered && !torch.isOn) detector?.reset()
            }
            Sensor.TYPE_ACCELEROMETER -> {
                // The pocket guard only stops the light switching ON by accident. Switching it off is always allowed:
                // that's harmless, and some phones' proximity sensors (Samsung's touchscreen-based one) say "covered"
                // with the screen off, which used to leave the light stuck on.
                if (covered && !torch.isOn) return
                val d = detector ?: ShakeDetector(config.shakeSensitivity).also { detector = it }
                if (d.onSample(event.timestamp, event.values[0], event.values[1], event.values[2])) onShake()
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (twist.onSample(event.timestamp, event.values[0], event.values[1], event.values[2])) onTwist()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun onShake() {
        // The open app is using this shake to lock itself (Phone controls > Shake to lock).
        if (ShakeToLock.listening) return
        val on = torch.toggle() ?: run {
            buzz(FAILED_BUZZ)
            return
        }
        buzz(if (on) ON_BUZZ else OFF_BUZZ)
        if (on) startAutoOff() else cancelAutoOff()
    }

    private fun onTwist() {
        // Twisting shakes the phone a little; don't let the end of it count as a shake.
        detector?.reset()
        buzz(TWIST_BUZZ)
        EventLog.add(this, "Twist: opening the vault camera")
        QuickCamera.open(this)
    }

    /**
     * Schedules the light to go off after the chosen time. A short wake lock covers exactly that wait: with the screen
     * off the CPU would otherwise sleep and the timer wouldn't fire until something woke the phone.
     */
    private fun startAutoOff() {
        cancelAutoOff()
        val ms = config.shakeAutoOff.seconds * 1000L
        if (ms <= 0) return
        autoOffLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "S.A.F.E:torch-off")
            .apply { setReferenceCounted(false); acquire(ms + AUTO_OFF_SLACK_MS) }
        autoOff = lifecycleScope.launch {
            delay(ms)
            torch.turnOff()
            EventLog.add(applicationContext, "Flashlight turned itself off after ${config.shakeAutoOff.label}")
            autoOff = null
            releaseAutoOffLock()
        }
    }

    private fun cancelAutoOff() {
        autoOff?.cancel()
        autoOff = null
        releaseAutoOffLock()
    }

    private fun releaseAutoOffLock() {
        runCatching { autoOffLock?.takeIf { it.isHeld }?.release() }
        autoOffLock = null
    }

    private fun buzz(pattern: LongArray) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            }
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    // --- wake lock, foreground, failure ---

    // Held only with the screen off and the screen-off option on; released as soon as the screen comes on.
    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "S.A.F.E:shake").apply { acquire() }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private fun startInForeground(): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        true
    } catch (e: Exception) {
        Log.e(TAG, "Could not start the gesture service", e)
        EventLog.add(this, "Phone gestures could not start: ${e.javaClass.simpleName}")
        false
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, StudyPlannerApp.CHANNEL_ID)
            .setContentTitle(getString(R.string.shake_notification_title))
            .setContentText(getString(R.string.shake_notification_text))
            .setSmallIcon(R.drawable.ic_stat_timetable)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "ShakeService"
        // Every notification id in the app is distinct: 1001 timetable, 1002 (was the wake word), 1003 class-time alert,
        // 1004 this service, 1005 the after-restart reminder, 1006 the twist's camera prompt (QuickCamera),
        // 1007 the focus lock's install watcher, 1008 the focus lock's "week is up", 20000+ to-dos.
        private const val NOTIFICATION_ID = 1004

        /** Closer than this (in cm) counts as covered; many sensors only ever report 0 or their maximum. */
        private const val NEAR_CM = 3f

        // One short buzz for on, two for off, a long one when the light couldn't be switched.
        private val ON_BUZZ = longArrayOf(0, 40)
        private val OFF_BUZZ = longArrayOf(0, 30, 90, 30)
        private val FAILED_BUZZ = longArrayOf(0, 250)
        private val TWIST_BUZZ = longArrayOf(0, 60)

        /** The auto-off wake lock outlasts the timer a little, so the timer always fires first. */
        private const val AUTO_OFF_SLACK_MS = 10_000L

        @Volatile var isRunning = false
            private set

        private val _state = MutableStateFlow<ShakeState>(ShakeState.Off)
        /** Shake for flashlight. */
        val state: StateFlow<ShakeState> = _state.asStateFlow()

        private val _twistState = MutableStateFlow<ShakeState>(ShakeState.Off)
        /** Twist for camera. */
        val twistState: StateFlow<ShakeState> = _twistState.asStateFlow()

        /**
         * Makes the service match the saved settings: starts it when a background gesture is on, stops it otherwise.
         * Call from the open app or the boot receiver, where Android lets a foreground service start.
         */
        fun apply(context: Context) {
            val config = PhoneControlsStore.load(context)
            if (!config.needsService) {
                stop(context)
                return
            }
            if (_state.value is ShakeState.Failed) _state.value = ShakeState.Off
            if (_twistState.value is ShakeState.Failed) _twistState.value = ShakeState.Off
            try {
                context.startForegroundService(Intent(context, ShakeService::class.java))
            } catch (e: Exception) {
                // Android 12+ refuses a foreground service started from the background; the next app open starts it.
                Log.w(TAG, "Could not start the gesture service", e)
            }
        }

        fun stop(context: Context) {
            if (isRunning) context.stopService(Intent(context, ShakeService::class.java))
        }
    }
}
