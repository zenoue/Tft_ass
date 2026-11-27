package com.tftass.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max

object ImageUtil {
    /** Longest edge sent to the model; larger images only cost more tokens. */
    private const val MAX_EDGE = 1568

    /** Decodes, downsizes and JPEG-encodes an image. Returns base64 (no line breaks). */
    fun loadAsBase64Jpeg(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return null

        val longest = max(decoded.width, decoded.height)
        val bitmap = if (longest > MAX_EDGE) {
            val scale = MAX_EDGE.toFloat() / longest
            Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true)
        } else decoded

        val bytes = ByteArrayOutputStream().use { os ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, os)
            os.toByteArray()
        }
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun decode(base64: String): Bitmap? = runCatching {
        val bytes = Base64.decode(base64, Base64.NO_WRAP)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

/** Downscales a bitmap to the model-friendly size and returns base64 JPEG. */
fun Bitmap.toModelJpegBase64(): String {
    val longest = max(width, height)
    val scaled = if (longest > 1568) {
        val s = 1568f / longest
        Bitmap.createScaledBitmap(this, (width * s).toInt(), (height * s).toInt(), true)
    } else this
    val bytes = ByteArrayOutputStream().use { os ->
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, os)
        os.toByteArray()
    }
    return Base64.encodeToString(bytes, Base64.NO_WRAP)
}
