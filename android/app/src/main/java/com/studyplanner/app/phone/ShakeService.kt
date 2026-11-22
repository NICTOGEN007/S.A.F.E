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
import kotlinx.coroutines.launch

/** What shake for flashlight is doing, for the Phone controls screen. */
sealed interface ShakeState {
    data object Off : ShakeState
    data object Ready : ShakeState
    /** Not feeling for shakes right now; it resumes by itself. */
    data class Paused(val why: String) : ShakeState
    /** It stopped and won't restart by itself. */
    data class Failed(val reason: String) : ShakeState
}

/**
 * Shake for flashlight: a small foreground service that reads the accelerometer and switches the flashlight when
 * [ShakeDetector] spots a shake. It works from any screen and with the app closed or locked, like Motorola's
 * "chop chop" gesture. It touches nothing but the motion sensors and the torch.
 *
 * With the screen off it stops listening unless [PhoneControls.shakeScreenOff] is on, because then it has to hold a
 * partial wake lock: the CPU would otherwise sleep and the sensor readings stop arriving.
 */
class ShakeService : LifecycleService(), SensorEventListener {

    private lateinit var sensors: SensorManager
    private lateinit var torch: Torch
    private var accelerometer: Sensor? = null
    private var proximity: Sensor? = null
    private var detector: ShakeDetector? = null
    private var config = PhoneControls()
    private var screenOn = true
    private var covered = false
    private var listening = false
    private var wakeLock: PowerManager.WakeLock? = null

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
        proximity = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        torch = Torch(this)
        when {
            torch.cameraId == null -> { fail("This phone has no flashlight."); return }
            accelerometer == null -> { fail("This phone has no motion sensor."); return }
        }
        torch.start()
        screenOn = getSystemService(PowerManager::class.java).isInteractive
        val screenEvents = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(this, screenReceiver, screenEvents, ContextCompat.RECEIVER_NOT_EXPORTED)
        EventLog.add(this, "Shake for flashlight on")
        // A restart by the system after the process was killed has no app to load the settings, so load them here.
        PhoneControlsStore.load(this)
        // Follows the saved settings while it runs, so a changed option takes effect at once.
        lifecycleScope.launch {
            PhoneControlsStore.config.collect { c ->
                if (!c.shakeTorch) { stopSelf(); return@collect }
                if (c != config) detector = null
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
            stopListening()
            runCatching { unregisterReceiver(screenReceiver) }
            torch.stop()
            EventLog.add(this, "Shake for flashlight off")
        }
        isRunning = false
        if (_state.value !is ShakeState.Failed) _state.value = ShakeState.Off
        super.onDestroy()
    }

    /** Listens or not, to match the screen and the settings. */
    private fun rearm() {
        if (!config.shakeTorch) return
        if (!screenOn && !config.shakeScreenOff) {
            stopListening()
            _state.value = ShakeState.Paused("Paused while the screen is off")
            return
        }
        if (!screenOn) acquireWakeLock() else releaseWakeLock()
        if (!listening) {
            sensors.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME)
            listening = true
        }
        // The pocket guard is skipped on phones without a proximity sensor.
        if (config.shakePocketGuard && proximity != null) {
            sensors.registerListener(this, proximity, SensorManager.SENSOR_DELAY_NORMAL)
        } else {
            proximity?.let { sensors.unregisterListener(this, it) }
            covered = false
        }
        _state.value = ShakeState.Ready
    }

    private fun stopListening() {
        sensors.unregisterListener(this)
        listening = false
        covered = false
        detector = null
        releaseWakeLock()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_PROXIMITY -> {
                val distance = event.values[0]
                covered = distance < event.sensor.maximumRange && distance < NEAR_CM
                if (covered) detector?.reset()
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (covered) return
                val d = detector ?: ShakeDetector(config.shakeSensitivity).also { detector = it }
                if (d.onSample(event.timestamp, event.values[0], event.values[1], event.values[2])) onShake()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun onShake() {
        val on = torch.toggle() ?: run {
            buzz(FAILED_BUZZ)
            return
        }
        buzz(if (on) ON_BUZZ else OFF_BUZZ)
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

    private fun fail(reason: String) {
        EventLog.add(this, "Shake for flashlight stopped: $reason")
        _state.value = ShakeState.Failed(reason)
        stopSelf()
    }

    private fun startInForeground(): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        true
    } catch (e: Exception) {
        Log.e(TAG, "Could not start the shake service", e)
        EventLog.add(this, "Shake for flashlight could not start: ${e.javaClass.simpleName}")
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
        // 1004 this service, 1005 the after-restart reminder, 20000+ to-dos.
        private const val NOTIFICATION_ID = 1004

        /** Closer than this (in cm) counts as covered; many sensors only ever report 0 or their maximum. */
        private const val NEAR_CM = 3f

        // One short buzz for on, two for off, a long one when the light couldn't be switched.
        private val ON_BUZZ = longArrayOf(0, 40)
        private val OFF_BUZZ = longArrayOf(0, 30, 90, 30)
        private val FAILED_BUZZ = longArrayOf(0, 250)

        @Volatile var isRunning = false
            private set

        private val _state = MutableStateFlow<ShakeState>(ShakeState.Off)
        val state: StateFlow<ShakeState> = _state.asStateFlow()

        /**
         * Makes the service match the saved settings: starts it when shake for flashlight is on, stops it otherwise.
         * Call from the open app or the boot receiver, where Android lets a foreground service start.
         */
        fun apply(context: Context) {
            val config = PhoneControlsStore.load(context)
            if (!config.shakeTorch) {
                stop(context)
                return
            }
            if (_state.value is ShakeState.Failed) _state.value = ShakeState.Off
            try {
                context.startForegroundService(Intent(context, ShakeService::class.java))
            } catch (e: Exception) {
                // Android 12+ refuses a foreground service started from the background; the next app open starts it.
                Log.w(TAG, "Could not start the shake service", e)
            }
        }

        fun stop(context: Context) {
            if (isRunning) context.stopService(Intent(context, ShakeService::class.java))
        }
    }
}
