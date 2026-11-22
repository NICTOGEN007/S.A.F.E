package com.studyplanner.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileDescriptorOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.studyplanner.app.vault.VaultCamera
import com.studyplanner.app.vault.VaultFileStore
import com.studyplanner.app.vault.VideoBuffer
import com.studyplanner.app.vault.uprightJpeg
import kotlinx.coroutines.delay
import java.util.concurrent.Executors

private enum class CameraMode { Photo, Video }

/**
 * The vault camera: photos are taken into memory and videos recorded into memory, and both are encrypted straight
 * into the vault. They never reach the gallery, shared storage or a plaintext file. Full screen.
 *
 * It needs no unlocked vault (encrypting takes only the public key) and shows nothing from the vault but what was just
 * taken, so the same screen serves the twist gesture over the lock screen ([lockedNote] then says so).
 */
@Composable
fun CameraScreen(onClose: () -> Unit, lockedNote: Boolean = false) {
    val context = LocalContext.current
    fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var asked by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        asked = true
    }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    BackHandler(onBack = onClose)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            Viewfinder(lockedNote)
        } else {
            CameraPermission(
                denied = asked,
                onAllow = { ask.launch(Manifest.permission.CAMERA) },
                onOpenSettings = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()),
                        )
                    }
                },
            )
        }
        RoundButton(Icons.Default.Close, "Close camera", onClose, Modifier.statusBarsPadding().padding(14.dp))
    }
}

@SuppressLint("MissingPermission") // audio is recorded only when the microphone is allowed; checked right there
@Composable
private fun Viewfinder(lockedNote: Boolean) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember { ContextCompat.getMainExecutor(context) }
    // Turning the picture upright and re-encoding it takes a moment, so it runs off the main thread, one at a time.
    val worker = remember { Executors.newSingleThreadExecutor() }

    var mode by remember { mutableStateOf(CameraMode.Photo) }
    var back by remember { mutableStateOf(true) }
    var canFlip by remember { mutableStateOf(false) }
    var flash by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var torch by remember { mutableStateOf(false) }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var saved by remember { mutableIntStateOf(0) }
    var saving by remember { mutableIntStateOf(0) }
    var thumb by remember { mutableStateOf<Bitmap?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var blink by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var recordedNanos by remember { mutableLongStateOf(0L) }

    val previewView = remember {
        PreviewView(context).apply {
            // Show the whole frame that will be saved, not a cropped one.
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val fourByThree = remember { AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO) }
    val sixteenByNine = remember { AspectRatioStrategy(AspectRatio.RATIO_16_9, AspectRatioStrategy.FALLBACK_RULE_AUTO) }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(fourByThree)
                    // About 12 MP. A 50 or 200 MP sensor at full size would not fit in memory to be turned upright.
                    .setResolutionStrategy(
                        ResolutionStrategy(MAX_PHOTO_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                    )
                    .build(),
            )
            .build()
    }
    val videoCapture = remember {
        // Full HD, or the best below it the camera can do. 4K would fill the memory it records into within a minute.
        val quality = QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))
        VideoCapture.withOutput(Recorder.Builder().setQualitySelector(quality).build())
    }

    LaunchedEffect(flash) { imageCapture.flashMode = flash }
    LaunchedEffect(camera, torch, mode) {
        camera?.cameraControl?.enableTorch(torch && mode == CameraMode.Video)
    }

    // Photos and videos follow how the phone is held, though the app itself stays in portrait.
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = surfaceRotation(orientation)
                imageCapture.targetRotation = rotation
                // A video keeps the rotation it started with.
                if (recording == null) videoCapture.targetRotation = rotation
            }
        }
        listener.enable()
        onDispose {
            listener.disable()
            worker.shutdown()
        }
    }

    LaunchedEffect(back, mode) {
        val p = runCatching { ProcessCameraProvider.awaitInstance(context) }.getOrNull()
        if (p == null) {
            message = "Couldn't open the camera."
            return@LaunchedEffect
        }
        provider = p
        canFlip = runCatching {
            p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) && p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
        }.getOrDefault(false)
        runCatching {
            p.unbindAll()
            camera = null
            val preview = Preview.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(if (mode == CameraMode.Photo) fourByThree else sixteenByNine)
                        .build(),
                )
                .build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val lens = if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            val output = if (mode == CameraMode.Photo) imageCapture else videoCapture
            camera = p.bindToLifecycle(lifecycleOwner, lens, preview, output)
        }.onFailure { message = "Couldn't open the camera. Another app may be using it." }
    }
    // Let go of the camera the moment the screen closes, not just when the app does. The provider is captured here:
    // reading the state inside onDispose would see the new provider when it first arrives and unbind the camera
    // that was just bound (a black viewfinder).
    DisposableEffect(provider) {
        val bound = provider
        onDispose { bound?.unbindAll() }
    }
    // Closing the camera mid-video stops the recording; it is still encrypted into the vault (see the Finalize event).
    DisposableEffect(Unit) {
        onDispose { recording?.stop() }
    }

    LaunchedEffect(blink) {
        if (blink) { delay(90); blink = false }
    }
    LaunchedEffect(message) {
        if (message != null) { delay(3_500); message = null }
    }

    fun shoot() {
        blink = true
        saving++
        imageCapture.takePicture(worker, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val jpeg = try {
                    uprightJpeg(image)
                } catch (e: Throwable) { // includes running out of memory on a huge frame
                    null
                } finally {
                    image.close()
                }
                val small = jpeg?.let { runCatching { thumbnail(it, THUMB_PX) }.getOrNull() }
                mainExecutor.execute {
                    if (jpeg == null) {
                        saving--
                        message = "Couldn't take the photo."
                        return@execute
                    }
                    VaultCamera.savePhoto(context, jpeg) { ok ->
                        saving--
                        if (ok) { saved++; thumb = small } else message = "Couldn't save the photo to the vault."
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                mainExecutor.execute {
                    saving--
                    message = "Couldn't take the photo."
                }
            }
        })
    }

    fun startRecording() {
        val buffer = runCatching { VideoBuffer.create(context) }.getOrElse {
            message = "Couldn't start the video."
            return
        }
        val options = FileDescriptorOutputOptions.Builder(buffer.descriptor)
            .setFileSizeLimit(VideoBuffer.sizeLimit(context))
            .build()
        val micAllowed = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val takenAt = System.currentTimeMillis()
        recordedNanos = 0
        recording = runCatching {
            videoCapture.output.prepareRecording(context, options)
                .apply { if (micAllowed) withAudioEnabled() }
                .start(mainExecutor) { event ->
                    when (event) {
                        is VideoRecordEvent.Status -> recordedNanos = event.recordingStats.recordedDurationNanos
                        is VideoRecordEvent.Finalize -> {
                            recording = null
                            if (event.error in USABLE_ENDINGS) {
                                saving++
                                VaultCamera.saveVideo(context, buffer, takenAt) { ok ->
                                    saving--
                                    if (ok) saved++ else message = "Couldn't save the video to the vault."
                                }
                                if (event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED) {
                                    message = "The video reached the memory set aside for it, so it stopped. It's saved."
                                }
                            } else {
                                buffer.close()
                                message = "Couldn't record the video."
                            }
                        }
                    }
                }
        }.getOrElse {
            buffer.close()
            message = "Couldn't start the video."
            null
        }
    }

    AndroidView({ previewView }, Modifier.fillMaxSize())
    if (blink) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)))

    val busy = recording != null
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(14.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (back && mode == CameraMode.Photo) {
                val (icon, label) = when (flash) {
                    ImageCapture.FLASH_MODE_AUTO -> Icons.Default.FlashAuto to "Flash: auto"
                    ImageCapture.FLASH_MODE_ON -> Icons.Default.FlashOn to "Flash: on"
                    else -> Icons.Default.FlashOff to "Flash: off"
                }
                RoundButton(icon, label, { flash = nextFlash(flash) })
            } else if (back && mode == CameraMode.Video && camera?.cameraInfo?.hasFlashUnit() == true) {
                RoundButton(
                    if (torch) Icons.Default.FlashlightOn else Icons.Default.FlashlightOff,
                    if (torch) "Light: on" else "Light: off",
                    { torch = !torch },
                )
            }
        }
        Row(
            Modifier.align(Alignment.CenterHorizontally).clip(CircleShape)
                .background(if (busy) Bento.Coral else Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (busy) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Bento.Ink))
                Text(clock(recordedNanos), color = Bento.Ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            } else {
                Icon(Icons.Default.Lock, contentDescription = null, tint = Bento.Lemon, modifier = Modifier.size(14.dp))
                Text(
                    if (lockedNote) "Saved only to the vault · S.A.F.E stays locked" else "Saved only to the vault",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        Box(Modifier.weight(1f))
        message?.let {
            Text(
                it,
                Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 24.dp).padding(bottom = 12.dp)
                    .clip(RoundedCornerShape(12.dp)).background(Bento.Coral).padding(horizontal = 14.dp, vertical = 8.dp),
                color = Bento.Ink,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        }
        // Photo or video. Hidden while recording, so a stray tap can't cut a video short.
        if (!busy) {
            Row(
                Modifier.align(Alignment.CenterHorizontally).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CameraMode.entries.forEach { m ->
                    val on = m == mode
                    Text(
                        m.name,
                        Modifier.clip(CircleShape).background(if (on) Bento.Lemon else Color.Transparent)
                            .clickable(role = Role.Tab) { mode = m }
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        color = if (on) Bento.Ink else Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The last photo, from memory, and how many went into the vault while the camera was open.
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.12f))
                        .border(2.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    thumb?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                }
                Text(
                    when {
                        saving > 0 -> "Saving…"
                        saved == 1 -> "1 saved"
                        else -> "$saved saved"
                    },
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            when (mode) {
                CameraMode.Photo -> Shutter(
                    enabled = camera != null && saving < MAX_IN_FLIGHT,
                    description = "Take photo",
                    onClick = ::shoot,
                )
                CameraMode.Video -> Shutter(
                    enabled = camera != null && (busy || saving == 0),
                    description = if (busy) "Stop recording" else "Record video",
                    fill = Bento.Coral,
                    shape = if (busy) RoundedCornerShape(8.dp) else CircleShape,
                    shrink = busy,
                    onClick = { if (busy) recording?.stop() else startRecording() },
                )
            }
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                if (canFlip && !busy) RoundButton(Icons.Default.Cameraswitch, "Switch camera", { back = !back; torch = false })
                else if (busy) Icon(Icons.Default.Videocam, contentDescription = null, tint = Bento.Coral)
            }
        }
    }
}

@Composable
private fun Shutter(
    enabled: Boolean,
    description: String,
    onClick: () -> Unit,
    fill: Color = Color.White,
    shape: Shape = CircleShape,
    shrink: Boolean = false,
) {
    Box(
        Modifier.size(78.dp).clip(CircleShape).border(4.dp, Color.White, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(if (shrink) 22.dp else 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().clip(shape).background(if (enabled) fill else fill.copy(alpha = 0.4f)))
    }
}

@Composable
private fun RoundButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(46.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = Color.White) }
}

@Composable
private fun CameraPermission(denied: Boolean, onAllow: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = Bento.Lemon, modifier = Modifier.size(48.dp))
        Text("Allow the camera", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold)
        Text(
            "Photos and videos are taken inside S.A.F.E and saved only to the encrypted vault. They never go to the gallery.",
            color = Color.White.copy(alpha = 0.75f),
            textAlign = TextAlign.Center,
        )
        Button(onClick = onAllow, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Bento.Lemon, contentColor = Bento.Ink)) {
            Text("Allow camera")
        }
        // Once refused twice, Android stops asking; only the app's settings page can allow it then.
        if (denied) OutlinedButton(onClick = onOpenSettings) { Text("Open app settings", color = Color.White) }
    }
}

private fun nextFlash(mode: Int) = when (mode) {
    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
    else -> ImageCapture.FLASH_MODE_OFF
}

/** The capture rotation for a device held at [degrees] (from [OrientationEventListener]). */
internal fun surfaceRotation(degrees: Int): Int = when (degrees) {
    in 45 until 135 -> Surface.ROTATION_270
    in 135 until 225 -> Surface.ROTATION_180
    in 225 until 315 -> Surface.ROTATION_90
    else -> Surface.ROTATION_0
}

/** "0:07", "12:45", "1:02:03" for a recording's length. */
internal fun clock(nanos: Long): String {
    val total = nanos / 1_000_000_000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun thumbnail(jpeg: ByteArray, maxDim: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
    if (bounds.outWidth <= 0) return null
    val sample = VaultFileStore.sampleSize(bounds.outWidth, bounds.outHeight, maxDim)
    return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

/**
 * How a recording may end and still be a whole video worth keeping: stopped by the person, by its size limit, or by
 * the camera closing (the app was left or the screen locked mid-video).
 */
private val USABLE_ENDINGS = setOf(
    VideoRecordEvent.Finalize.ERROR_NONE,
    VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
    VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
    VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
)

private val MAX_PHOTO_SIZE = android.util.Size(4032, 3024)
private const val THUMB_PX = 256

// Each photo waiting to be turned and encrypted holds tens of MB; don't let a burst of taps pile them up.
private const val MAX_IN_FLIGHT = 2
