package com.studyplanner.app.vault

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

private const val JPEG_QUALITY = 92

/**
 * A captured frame as an upright JPEG. The camera hands over a JPEG that may still need turning; it is turned here,
 * in memory, rather than by an EXIF tag, so every viewer shows it the right way up.
 */
internal fun uprightJpeg(image: ImageProxy): ByteArray {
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
