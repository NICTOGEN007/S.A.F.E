package com.studyplanner.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoCamera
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.studyplanner.app.vault.VaultFileStore
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * The vault camera: photos are taken into memory and encrypted straight into the vault. They never reach the gallery,
 * shared storage or a plaintext file. Full screen; real profile only (the caller makes sure).
 */
@Composable
fun CameraScreen(vm: MainViewModel, onClose: () -> Unit) {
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
            Viewfinder(vm)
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

@Composable
private fun Viewfinder(vm: MainViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember { ContextCompat.getMainExecutor(context) }
    // Turning the picture upright and re-encoding it takes a moment, so it runs off the main thread, one at a time.
    val worker = remember { Executors.newSingleThreadExecutor() }

    var back by remember { mutableStateOf(true) }
    var canFlip by remember { mutableStateOf(false) }
    var flash by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var saved by remember { mutableIntStateOf(0) }
    var saving by remember { mutableIntStateOf(0) }
    var thumb by remember { mutableStateOf<Bitmap?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var blink by remember { mutableStateOf(false) }

    val previewView = remember {
        PreviewView(context).apply {
            // Show the whole 4:3 frame that will be saved, not a cropped one.
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val fourByThree = remember {
        AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO)
    }
    val preview = remember {
        Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(fourByThree).build()).build()
    }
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

    LaunchedEffect(flash) { imageCapture.flashMode = flash }

    // Photos follow how the phone is held, though the app itself stays in portrait.
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation != ORIENTATION_UNKNOWN) imageCapture.targetRotation = surfaceRotation(orientation)
            }
        }
        listener.enable()
        onDispose {
            listener.disable()
            worker.shutdown()
        }
    }

    LaunchedEffect(back) {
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
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val lens = if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            p.bindToLifecycle(lifecycleOwner, lens, preview, imageCapture)
        }.onFailure { message = "Couldn't open the camera. Another app may be using it." }
    }
    // Let go of the camera the moment the screen closes, not just when the app does. The provider is captured here:
    // reading the state inside onDispose would see the new provider when it first arrives and unbind the camera
    // that was just bound (a black viewfinder).
    DisposableEffect(provider) {
        val bound = provider
        onDispose { bound?.unbindAll() }
    }

    LaunchedEffect(blink) {
        if (blink) { delay(90); blink = false }
    }
    LaunchedEffect(message) {
        if (message != null) { delay(3_000); message = null }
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
                    vm.savePhoto(jpeg) { ok ->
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

    AndroidView({ previewView }, Modifier.fillMaxSize())
    if (blink) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)))

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(14.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (back) {
                val (icon, label) = when (flash) {
                    ImageCapture.FLASH_MODE_AUTO -> Icons.Default.FlashAuto to "Flash: auto"
                    ImageCapture.FLASH_MODE_ON -> Icons.Default.FlashOn to "Flash: on"
                    else -> Icons.Default.FlashOff to "Flash: off"
                }
                RoundButton(icon, label, { flash = nextFlash(flash) })
            }
        }
        Row(
            Modifier.align(Alignment.CenterHorizontally).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Default.Lock, contentDescription = null, tint = Bento.Lemon, modifier = Modifier.size(14.dp))
            Text("Saved only to the vault", color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
        Box(Modifier.weight(1f))
        message?.let {
            Text(
                it,
                Modifier.align(Alignment.CenterHorizontally).padding(bottom = 12.dp).clip(RoundedCornerShape(12.dp))
                    .background(Bento.Coral).padding(horizontal = 14.dp, vertical = 8.dp),
                color = Bento.Ink,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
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
            Shutter(enabled = provider != null && saving < MAX_IN_FLIGHT, onClick = ::shoot)
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                if (canFlip) RoundButton(Icons.Default.Cameraswitch, "Switch camera", { back = !back })
            }
        }
    }
}

@Composable
private fun Shutter(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(78.dp).clip(CircleShape).border(4.dp, Color.White, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Take photo" }
            .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(if (enabled) Color.White else Color.White.copy(alpha = 0.4f)))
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
            "Photos are taken inside S.A.F.E and saved only to the encrypted vault. They never go to the gallery.",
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

/**
 * The captured frame as an upright JPEG. The camera hands over a JPEG that may still need turning; it is turned here,
 * in memory, rather than by an EXIF tag, so the vault's own viewer (which ignores EXIF) shows it the right way up.
 */
private fun uprightJpeg(image: ImageProxy): ByteArray {
    val rotation = image.imageInfo.rotationDegrees
    if (image.format == ImageFormat.JPEG && rotation == 0) {
        val buffer = image.planes[0].buffer
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }
    val frame = image.toBitmap()
    val upright = if (rotation == 0) frame else {
        Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
            .also { if (it !== frame) frame.recycle() }
    }
    return ByteArrayOutputStream().use { out ->
        upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        upright.recycle()
        out.toByteArray()
    }
}

private fun thumbnail(jpeg: ByteArray, maxDim: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
    if (bounds.outWidth <= 0) return null
    val sample = VaultFileStore.sampleSize(bounds.outWidth, bounds.outHeight, maxDim)
    return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

private val MAX_PHOTO_SIZE = android.util.Size(4032, 3024)
private const val JPEG_QUALITY = 92
private const val THUMB_PX = 256

// Each photo waiting to be turned and encrypted holds tens of MB; don't let a burst of taps pile them up.
private const val MAX_IN_FLIGHT = 2
