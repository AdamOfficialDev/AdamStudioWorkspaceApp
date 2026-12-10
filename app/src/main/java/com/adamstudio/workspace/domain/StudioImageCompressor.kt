package com.adamstudio.workspace.domain

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max

data class CompressedWebpImage(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val base64: String,
)

object StudioImageCompressor {
    fun compressImageBytesToWebp(
        rawBytes: ByteArray,
        sourceMime: String = "image/png",
        maxLongestSidePx: Int = 1600,
        maxTargetBytes: Int = 900_000,
        qualitySteps: IntArray = intArrayOf(82, 68, 54),
    ): CompressedWebpImage? {
        if (rawBytes.isEmpty()) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }

        var sampleSize = 1
        val longestBounds = max(bounds.outWidth, bounds.outHeight)
        if (longestBounds > maxLongestSidePx) {
            val halfTarget = (maxLongestSidePx * 3) / 4
            while ((longestBounds / (sampleSize * 2)) >= halfTarget) {
                sampleSize *= 2
            }
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            ?: return null

        val maxDim = max(decoded.width, decoded.height)
        val bmp = if (maxDim > maxLongestSidePx) {
            val scale = maxLongestSidePx.toFloat() / maxDim.toFloat()
            Bitmap.createScaledBitmap(
                decoded,
                max(1, (decoded.width * scale).toInt()),
                max(1, (decoded.height * scale).toInt()),
                true,
            )
        } else {
            decoded
        }

        val webpFormat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }

        var encodedWebp = ByteArray(0)
        for (quality in qualitySteps) {
            val baos = ByteArrayOutputStream()
            val ok = runCatching { bmp.compress(webpFormat, quality, baos) }.getOrDefault(false)
            if (ok) {
                encodedWebp = baos.toByteArray()
                if (encodedWebp.isNotEmpty() && encodedWebp.size <= maxTargetBytes) break
            }
        }

        val outWidth = bmp.width
        val outHeight = bmp.height
        if (bmp !== decoded) bmp.recycle()
        decoded.recycle()

        val useWebp = encodedWebp.isNotEmpty() &&
            (encodedWebp.size <= rawBytes.size || !sourceMime.equals("image/webp", ignoreCase = true))
        val finalBytes = if (useWebp) encodedWebp else rawBytes
        val finalMime = if (useWebp) {
            "image/webp"
        } else {
            sourceMime.takeIf { it.startsWith("image/", ignoreCase = true) } ?: "image/webp"
        }

        return CompressedWebpImage(
            bytes = finalBytes,
            mimeType = finalMime,
            width = outWidth,
            height = outHeight,
            base64 = Base64.encodeToString(finalBytes, Base64.NO_WRAP),
        )
    }

    fun compressBase64ImageToWebp(
        base64Data: String,
        sourceMime: String = "image/png",
        maxLongestSidePx: Int = 1600,
        maxTargetBytes: Int = 750_000,
        qualitySteps: IntArray = intArrayOf(82, 68, 54),
    ): CompressedWebpImage? {
        val clean = base64Data.substringAfter("base64,", base64Data).replace(Regex("\\s+"), "")
        if (clean.isEmpty()) return null
        val decodedBytes = runCatching { Base64.decode(clean, Base64.DEFAULT) }.getOrNull() ?: return null
        return compressImageBytesToWebp(
            rawBytes = decodedBytes,
            sourceMime = sourceMime,
            maxLongestSidePx = maxLongestSidePx,
            maxTargetBytes = maxTargetBytes,
            qualitySteps = qualitySteps,
        )
    }
}
