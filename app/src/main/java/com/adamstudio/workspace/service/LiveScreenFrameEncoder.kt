package com.adamstudio.workspace.service

import android.graphics.Bitmap
import android.media.Image
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure screen frame scaling & JPEG encoding helpers for Gemini Live screen sharing.
 * Handles ImageReader rowStride padding safely so captured frames are never skewed.
 */
object LiveScreenFrameEncoder {
    data class ScaledSize(val width: Int, val height: Int)

    fun calculateScaledSize(srcWidth: Int, srcHeight: Int, maxEdgePx: Int): ScaledSize {
        if (srcWidth <= 0 || srcHeight <= 0 || maxEdgePx <= 0) {
            return ScaledSize(width = 720, height = 1280)
        }
        val longest = max(srcWidth, srcHeight)
        if (longest <= maxEdgePx) {
            return ScaledSize(
                width = ensureEven(srcWidth),
                height = ensureEven(srcHeight),
            )
        }
        val scale = maxEdgePx.toDouble() / longest.toDouble()
        return ScaledSize(
            width = ensureEven((srcWidth * scale).roundToInt().coerceAtLeast(2)),
            height = ensureEven((srcHeight * scale).roundToInt().coerceAtLeast(2)),
        )
    }

    private fun ensureEven(value: Int): Int = if (value % 2 == 0) value else (value + 1).coerceAtLeast(2)

    fun encodeImageToJpeg(image: Image, jpegQuality: Int): ByteArray? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || rowStride <= 0) return null

        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + (rowPadding / pixelStride).coerceAtLeast(0)

        var paddedBitmap: Bitmap? = null
        var croppedBitmap: Bitmap? = null
        return try {
            buffer.rewind()
            paddedBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
            paddedBitmap.copyPixelsFromBuffer(buffer)
            val sourceBitmap = if (paddedWidth != width) {
                croppedBitmap = Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
                croppedBitmap
            } else {
                paddedBitmap
            }
            val out = ByteArrayOutputStream(32 * 1024)
            val ok = sourceBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(30, 90), out)
            if (ok) out.toByteArray() else null
        } catch (_: Throwable) {
            null
        } finally {
            if (croppedBitmap != null && croppedBitmap !== paddedBitmap) {
                runCatching { croppedBitmap.recycle() }
            }
            if (paddedBitmap != null) {
                runCatching { paddedBitmap.recycle() }
            }
        }
    }
}
