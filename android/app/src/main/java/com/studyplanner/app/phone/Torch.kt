package com.studyplanner.app.phone

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper

/**
 * The flashlight, through the camera service's torch mode (no camera permission needed). It follows the torch's real
 * state, so a light switched on from quick settings is switched off by the next shake rather than turned on again.
 */
class Torch(context: Context) {

    private val cameras = context.getSystemService(CameraManager::class.java)

    /** The camera whose flash is the flashlight: the back one if it has a flash, or null if the phone has none. */
    val cameraId: String? = findFlashCamera()

    @Volatile var isOn = false
        private set

    /** Told (on the main thread) whenever the light goes on or off, by this app or any other way. */
    var onChange: ((Boolean) -> Unit)? = null

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
            if (id != cameraId) return
            isOn = enabled
            onChange?.invoke(enabled)
        }

        // The camera is being used by an app, which also turns the torch off.
        override fun onTorchModeUnavailable(id: String) {
            if (id != cameraId) return
            isOn = false
            onChange?.invoke(false)
        }
    }

    fun start() {
        if (cameraId != null) cameras.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
    }

    fun stop() {
        runCatching { cameras.unregisterTorchCallback(callback) }
    }

    /** Switches the light over. Returns the new state, or null if it couldn't be switched (e.g. the camera is in use). */
    fun toggle(): Boolean? {
        val id = cameraId ?: return null
        val next = !isOn
        return try {
            cameras.setTorchMode(id, next)
            isOn = next
            next
        } catch (e: CameraAccessException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Switches the light off if it's on. */
    fun turnOff() {
        val id = cameraId ?: return
        if (!isOn) return
        try {
            cameras.setTorchMode(id, false)
            isOn = false
        } catch (e: CameraAccessException) {
        } catch (e: IllegalArgumentException) {
        }
    }

    private fun findFlashCamera(): String? = try {
        val withFlash = cameras.cameraIdList.filter { id ->
            cameras.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
        withFlash.firstOrNull { id ->
            cameras.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: withFlash.firstOrNull()
    } catch (e: Exception) {
        null
    }
}
