package com.studyplanner.app.security

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.studyplanner.app.StudyPlannerApp
import com.studyplanner.app.recording.EventLog
import com.studyplanner.app.vault.VaultFileStore
import com.studyplanner.app.vault.uprightJpeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * The intruder photo: after a wrong password on the lock screen, the front camera quietly takes a photo of whoever is
 * holding the phone, and it is encrypted into the vault (only the public key is needed, so this works while locked).
 *
 * There is no preview and no shutter sound. Android still shows its green camera dot for the moment the camera is on;
 * that can't be hidden. The camera opens only after a wrong password, stays ready for [KEEP_OPEN_MS] in case of
 * another try, and is let go when the lock screen closes.
 */
class IntruderCamera(context: Context, private val owner: LifecycleOwner) {

    private val app = context.applicationContext
    private val lock = Mutex()
    private var provider: ProcessCameraProvider? = null
    private var capture: ImageCapture? = null
    private var readyAt = 0L
    private var lastUse = 0L

    private fun allowed() =
        ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /**
     * Counts a wrong password and, when the setting is on and the camera allowed, photographs the person who typed it.
     * Suspends while the photo is taken (about a second); the encrypting carries on in the background.
     */
    suspend fun onWrongPassword() {
        IntruderStore.recordAttempt(app)
        EventLog.add(app, "Wrong password on the lock screen")
        if (!IntruderStore.enabled.value || !allowed()) return
        val jpeg = lock.withLock { snap() } ?: return
        val takenAt = System.currentTimeMillis()
        // The app's scope, not the lock screen's: the photo must reach the vault even if the screen closes now.
        StudyPlannerApp.appScope.launch(Dispatchers.IO) {
            val id = VaultFileStore.addPhoto(app, jpeg, takenAt, VaultFileStore.timedName("Intruder", takenAt, "jpg"))
            if (id > 0) IntruderStore.recordPhoto(app)
        }
    }

    private suspend fun snap(): ByteArray? {
        // The vault camera releases every camera use when it closes, ours included; bind again if that happened.
        val cached = capture?.takeIf { c -> runCatching { provider?.isBound(c) == true }.getOrDefault(false) }
        val ic = cached ?: run { capture = null; bind() } ?: return null
        // Give a camera that just opened a moment to set its exposure, or the first photo comes out dark.
        val wait = readyAt - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastUse = System.currentTimeMillis()
        val jpeg = suspendCancellableCoroutine { cont ->
            ic.takePicture(worker, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bytes = try { uprightJpeg(image) } catch (e: Throwable) { null } finally { image.close() }
                    if (cont.isActive) cont.resume(bytes)
                }

                override fun onError(exception: ImageCaptureException) {
                    if (cont.isActive) cont.resume(null)
                }
            })
        }
        scheduleRelease()
        return jpeg
    }

    private suspend fun bind(): ImageCapture? {
        val p = runCatching { ProcessCameraProvider.awaitInstance(app) }.getOrNull() ?: return null
        if (!runCatching { p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)) return null
        val ic = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(PHOTO_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build(),
            )
            .build()
        return runCatching {
            p.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, ic)
            provider = p
            capture = ic
            readyAt = System.currentTimeMillis() + WARM_UP_MS
            ic
        }.getOrNull()
    }

    private fun scheduleRelease() {
        StudyPlannerApp.appScope.launch(Dispatchers.Main) {
            delay(KEEP_OPEN_MS)
            if (System.currentTimeMillis() - lastUse >= KEEP_OPEN_MS) release()
        }
    }

    /** Lets go of the camera. Call on the main thread, e.g. when the lock screen closes. */
    fun release() {
        val c = capture ?: return
        runCatching { provider?.unbind(c) }
        capture = null
        provider = null
    }

    private companion object {
        // Shared and never shut down: a photo still being taken when the lock screen closes must have somewhere to land.
        val worker = Executors.newSingleThreadExecutor()
        val PHOTO_SIZE = android.util.Size(1600, 1200)
        const val WARM_UP_MS = 900L
        const val KEEP_OPEN_MS = 30_000L
    }
}
