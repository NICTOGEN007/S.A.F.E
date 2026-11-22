package com.studyplanner.app.ui

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.studyplanner.app.phone.ShakeDetector
import com.studyplanner.app.phone.ShakeSensitivity
import com.studyplanner.app.phone.ShakeToLock

/**
 * Shake to lock: while the unlocked app is on screen, a shake locks it at once, for when someone takes the phone out
 * of your hand. It listens only while the app is in front (no background work at all), and while it does, the
 * flashlight gesture stands aside so the same shake doesn't switch the light too.
 */
@Composable
fun ShakeToLockEffect(enabled: Boolean, sensitivity: ShakeSensitivity, onShake: () -> Unit) {
    val context = LocalContext.current
    val currentOnShake by rememberUpdatedState(onShake)
    LifecycleResumeEffect(enabled, sensitivity) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (!enabled || accelerometer == null) return@LifecycleResumeEffect onPauseOrDispose {}
        val detector = ShakeDetector(sensitivity)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (detector.onSample(event.timestamp, event.values[0], event.values[1], event.values[2])) {
                    buzz(context)
                    currentOnShake()
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_GAME)
        ShakeToLock.listening = true
        onPauseOrDispose {
            sensors.unregisterListener(listener)
            ShakeToLock.listening = false
        }
    }
}

private fun buzz(context: android.content.Context) {
    runCatching {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
        vibrator.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
    }
}
