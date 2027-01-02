package com.adamstudio.workspace.service

import android.graphics.Bitmap
import android.media.Image
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure screen frame scaling, change detection, and JPEG encoding helpers for Gemini Live screen sharing.
 * Handles ImageReader rowStride padding safely so captured frames are never skewed, and reuses bitmap
 * + ByteArrayOutputStream buffers to minimize GC pauses during continuous real-time capture.
 */
object LiveScreenFrameEncoder {
    data class ScaledSize(val width: Int, val height: Int)

    /**
     * Reusable per-capture-thread buffers to avoid allocating large ARGB_8888 bitmaps on every frame.
     */
    class FrameScratch {
        private val cacheLock = Any()
        var paddedBitmap: Bitmap? = null
        var croppedBitmap: Bitmap? = null
        var cropPixels: IntArray? = null
        var cachedCropPixels: IntArray? = null
        var cachedWidth: Int = 0
        var cachedHeight: Int = 0
        val jpegOut = ByteArrayOutputStream(32 * 1024)

        fun ensurePadded(width: Int, height: Int): Bitmap {
            val cur = paddedBitmap
            if (cur != null && !cur.isRecycled && cur.width == width && cur.height == height) {
                return cur
            }
            cur?.let { runCatching { it.recycle() } }
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                paddedBitmap = it
            }
        }

        fun ensureCropped(width: Int, height: Int): Bitmap {
            val cur = croppedBitmap
            if (cur != null && !cur.isRecycled && cur.width == width && cur.height == height) {
                return cur
            }
            cur?.let { runCatching { it.recycle() } }
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                croppedBitmap = it
            }
        }

        fun ensureCropPixels(size: Int): IntArray {
            val cur = cropPixels
            if (cur != null && cur.size == size) return cur
            return IntArray(size).also { cropPixels = it }
        }

        /**
         * Promotes the active ARGB buffer into the cached snapshot slot via pointer swap
         * (zero heap allocation after steady-state warmup at 30 FPS).
         */
        fun swapCaptureToCache(width: Int, height: Int): ArgbFrame? {
            val active = cropPixels ?: return null
            if (width <= 0 || height <= 0 || active.size < width * height) return null
            synchronized(cacheLock) {
                val previousCache = cachedCropPixels
                cachedCropPixels = active
                cachedWidth = width
                cachedHeight = height
                cropPixels = if (previousCache != null && previousCache.size == active.size) {
                    previousCache
                } else {
                    null
                }
            }
            return ArgbFrame(pixels = active, width = width, height = height)
        }

        /**
         * Returns an isolated defensive copy of the most recently swapped cached ARGB frame
         * so caller-thread JPEG encoding never races against capture-thread buffer reuse.
         */
        fun copyCachedArgbFrame(): ArgbFrame? = synchronized(cacheLock) {
            val buf = cachedCropPixels ?: return@synchronized null
            val w = cachedWidth
            val h = cachedHeight
            val needed = w * h
            if (w <= 0 || h <= 0 || needed <= 0 || buf.size < needed) return@synchronized null
            ArgbFrame(pixels = buf.copyOf(needed), width = w, height = h)
        }

        fun release() {
            croppedBitmap?.let { runCatching { it.recycle() } }
            croppedBitmap = null
            paddedBitmap?.let { runCatching { it.recycle() } }
            paddedBitmap = null
            cropPixels = null
            synchronized(cacheLock) {
                cachedCropPixels = null
                cachedWidth = 0
                cachedHeight = 0
            }
            jpegOut.reset()
        }
    }

    fun calculateScaledSize(srcWidth: Int, srcHeight: Int, maxEdgePx: Int): ScaledSize {
        if (srcWidth <= 0 || srcHeight <= 0 || maxEdgePx <= 0) {
            return ScaledSize(
                width = LiveConfigRegistry.tuning.defaultDisplayWidthPx,
                height = LiveConfigRegistry.tuning.defaultDisplayHeightPx,
            )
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

    data class AdaptiveIntervals(
        val minIntervalMs: Long,
        val keepaliveMs: Long,
    )

    /**
     * Dynamically relaxes frame rate when screen content is static or network quality degrades
     * so duplex voice remains crystal clear with lower memory & bandwidth overhead.
     */
    fun computeAdaptiveIntervals(
        baseMinIntervalMs: Long,
        baseKeepaliveMs: Long,
        consecutiveStaticFrames: Int,
        isLowBandwidth: Boolean,
    ): AdaptiveIntervals {
        val safeBaseMin = baseMinIntervalMs.coerceIn(33L, 1_000L)
        val safeBaseKeepalive = baseKeepaliveMs.coerceIn(250L, 3_000L)
        val staticCount = consecutiveStaticFrames.coerceAtLeast(0)
        val networkMultiplier = if (isLowBandwidth) 2L else 1L
        val staticKeepaliveMs = when {
            staticCount >= 6 -> maxOf(safeBaseKeepalive * 2L, 2_200L)
            staticCount >= 3 -> maxOf((safeBaseKeepalive * 3L) / 2L, 1_500L)
            else -> safeBaseKeepalive
        }
        return AdaptiveIntervals(
            minIntervalMs = (safeBaseMin * networkMultiplier).coerceAtMost(1_500L),
            keepaliveMs = (staticKeepaliveMs * networkMultiplier).coerceAtMost(4_000L),
        )
    }

    /**
     * Event-driven burst + keepalive frame gating policy:
     * - Forced frames (UI change / tool action / rotation) bypass throttle immediately.
     * - Changed screen content sends as soon as [minIntervalMs] elapses (fast visual sync).
     * - Identical static screens skip redundant JPEG uploads until [keepaliveMs] heartbeat elapses.
     */
    /**
     * Fast pre-gate executed BEFORE scanning ImageReader pixel buffers so high-FPS compositors
     * do not waste CPU computing sparse signatures for frames that cannot be sent yet.
     */
    fun shouldCheckSignature(
        nowMs: Long,
        lastSentMs: Long,
        minIntervalMs: Long,
        keepaliveMs: Long,
        forced: Boolean,
    ): Boolean {
        if (lastSentMs <= 0L || forced) return true
        val elapsed = (nowMs - lastSentMs).coerceAtLeast(0L)
        return elapsed >= minIntervalMs || elapsed >= keepaliveMs
    }

    fun shouldSendFrame(
        nowMs: Long,
        lastSentMs: Long,
        minIntervalMs: Long,
        keepaliveMs: Long,
        forced: Boolean,
        signatureChanged: Boolean,
    ): Boolean {
        if (lastSentMs <= 0L) return true
        if (forced) return true
        val elapsed = (nowMs - lastSentMs).coerceAtLeast(0L)
        if (elapsed >= keepaliveMs) return true
        return signatureChanged && elapsed >= minIntervalMs
    }

    /**
     * Computes a fast deterministic 64-bit hash over a sparse grid of RGBA pixels (<1 ms).
     * Avoids full-frame memcmp while catching UI scrolls, text updates, dialogs, and video changes.
     */
    fun computeFrameSignature(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
    ): Long {
        if (width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0) return 0L
        val limit = buffer.limit()
        val rows = 16
        val cols = 16
        val yStep = (height / rows).coerceAtLeast(1)
        val xStep = (width / cols).coerceAtLeast(1)
        var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
        val prime = 1099511628211L
        hash = (hash xor width.toLong()) * prime
        hash = (hash xor height.toLong()) * prime

        var y = yStep / 2
        while (y < height) {
            val rowOffset = y * rowStride
            var x = xStep / 2
            while (x < width) {
                val idx = rowOffset + x * pixelStride
                if (idx + 2 < limit) {
                    val r = buffer.get(idx).toLong() and 0xFFL
                    val g = buffer.get(idx + 1).toLong() and 0xFFL
                    val b = buffer.get(idx + 2).toLong() and 0xFFL
                    // Quantize bottom 2 bits slightly to ignore imperceptible sensor/dither noise.
                    val rgb = ((r and 0xFCL) shl 16) or ((g and 0xFCL) shl 8) or (b and 0xFCL)
                    hash = (hash xor rgb) * prime
                }
                x += xStep
            }
            y += yStep
        }
        return hash
    }

    private fun ensureEven(value: Int): Int = if (value % 2 == 0) value else (value + 1).coerceAtLeast(2)

    fun encodeImageToJpeg(
        image: Image,
        jpegQuality: Int,
        scratch: FrameScratch? = null,
    ): ByteArray? {
        var ownPadded: Bitmap? = null
        var ownCropped: Bitmap? = null
        return try {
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

            buffer.rewind()
            val paddedBitmap = if (scratch != null) {
                scratch.ensurePadded(paddedWidth, height)
            } else {
                Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888).also { ownPadded = it }
            }
            paddedBitmap.copyPixelsFromBuffer(buffer)

            val sourceBitmap = if (paddedWidth != width) {
                if (scratch != null) {
                    val target = scratch.ensureCropped(width, height)
                    val pixels = scratch.ensureCropPixels(width * height)
                    paddedBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                    target.setPixels(pixels, 0, width, 0, 0, width, height)
                    target
                } else {
                    Bitmap.createBitmap(paddedBitmap, 0, 0, width, height).also { ownCropped = it }
                }
            } else {
                paddedBitmap
            }

            val out = if (scratch != null) {
                scratch.jpegOut.reset()
                scratch.jpegOut
            } else {
                ByteArrayOutputStream(32 * 1024)
            }
            val cfg = LiveConfigRegistry.modelsConfig
            val ok = sourceBitmap.compress(
                Bitmap.CompressFormat.JPEG,
                jpegQuality.coerceIn(cfg.encoderJpegMinQuality, cfg.encoderJpegMaxQuality),
                out,
            )
            if (ok) out.toByteArray() else null
        } catch (_: Throwable) {
            null
        } finally {
            if (ownCropped != null && ownCropped !== ownPadded) {
                runCatching { ownCropped.recycle() }
            }
            if (ownPadded != null) {
                runCatching { ownPadded.recycle() }
            }
        }
    }

    data class ArgbFrame(val pixels: IntArray, val width: Int, val height: Int)

    /**
     * Extracts rowStride-clean ARGB_8888 pixels into reusable [scratch] buffers for zero-JPEG
     * native WebRTC I420 video track ingestion.
     */
    fun extractArgbPixels(
        image: Image,
        scratch: FrameScratch,
    ): ArgbFrame? {
        return try {
            val plane = image.planes.firstOrNull() ?: return null
            val buffer = plane.buffer ?: return null
            extractArgbPixelsFromBuffer(
                buffer = buffer,
                width = image.width,
                height = image.height,
                pixelStride = plane.pixelStride,
                rowStride = plane.rowStride,
                scratch = scratch,
            )
        } catch (_: IllegalStateException) {
            null
        }
    }

    internal fun extractArgbPixelsFromBuffer(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        pixelStride: Int,
        rowStride: Int,
        scratch: FrameScratch,
    ): ArgbFrame? {
        if (width <= 0 || height <= 0 || pixelStride < 3 || rowStride <= 0) return null
        val limit = buffer.limit().toLong()
        val requiredLast = (height - 1).toLong() * rowStride + (width - 1).toLong() * pixelStride + 2
        if (requiredLast >= limit) return null

        val pixels = scratch.ensureCropPixels(width * height)
        var dst = 0
        for (y in 0 until height) {
            val rowOffset = y * rowStride
            for (x in 0 until width) {
                val idx = rowOffset + x * pixelStride
                val r = buffer.get(idx).toInt() and 0xFF
                val g = buffer.get(idx + 1).toInt() and 0xFF
                val b = buffer.get(idx + 2).toInt() and 0xFF
                val a = if (pixelStride >= 4 && (idx + 3).toLong() < limit) {
                    buffer.get(idx + 3).toInt() and 0xFF
                } else {
                    0xFF
                }
                pixels[dst++] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return ArgbFrame(pixels = pixels, width = width, height = height)
    }

    /**
     * Encodes an [ArgbFrame] from the active WebRTC live stream into a JPEG snapshot on demand
     * for the multimodal UI Navigator without interrupting the real-time video track.
     */
    fun encodeArgbFrameToJpeg(
        frame: ArgbFrame,
        jpegQuality: Int = LiveConfigRegistry.modelsConfig.encoderArgbJpegDefaultQuality,
        maxEdgePx: Int = 0,
    ): ByteArray? {
        if (frame.width <= 0 || frame.height <= 0 || frame.pixels.size < frame.width * frame.height) {
            return null
        }
        var bitmap: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            bitmap = Bitmap.createBitmap(frame.pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
            val target = if (maxEdgePx > 0 && max(frame.width, frame.height) > maxEdgePx) {
                val size = calculateScaledSize(frame.width, frame.height, maxEdgePx)
                scaled = Bitmap.createScaledBitmap(bitmap, size.width, size.height, true)
                scaled
            } else {
                bitmap
            }
            val out = ByteArrayOutputStream(24 * 1024)
            val cfg = LiveConfigRegistry.modelsConfig
            val ok = target.compress(
                Bitmap.CompressFormat.JPEG,
                jpegQuality.coerceIn(cfg.encoderArgbJpegMinQuality, cfg.encoderArgbJpegMaxQuality),
                out,
            )
            if (ok) out.toByteArray() else null
        } catch (_: Throwable) {
            null
        } finally {
            if (scaled != null && scaled !== bitmap) {
                runCatching { scaled.recycle() }
            }
            bitmap?.let { runCatching { it.recycle() } }
        }
    }

    /**
     * Parses JPEG width and height directly from the SOF header in pure Kotlin (works identically
     * on Android devices and JVM/Robolectric tests without decoding pixel buffers).
     */
    fun readJpegDimensions(jpegBytes: ByteArray?): Pair<Int, Int>? {
        if (jpegBytes == null || jpegBytes.size < 4) return null
        if ((jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) {
            return null
        }
        var offset = 2
        while (offset + 3 < jpegBytes.size) {
            if ((jpegBytes[offset].toInt() and 0xFF) != 0xFF) {
                offset += 1
                continue
            }
            while (offset < jpegBytes.size && (jpegBytes[offset].toInt() and 0xFF) == 0xFF) {
                offset += 1
            }
            if (offset >= jpegBytes.size) return null
            val marker = jpegBytes[offset].toInt() and 0xFF
            offset += 1
            if (marker == 0xD9 || marker == 0xDA) return null
            if (marker == 0x01 || marker in 0xD0..0xD7) continue
            if (offset + 1 >= jpegBytes.size) return null
            val segmentLength = ((jpegBytes[offset].toInt() and 0xFF) shl 8) or
                (jpegBytes[offset + 1].toInt() and 0xFF)
            if (segmentLength < 2 || offset + segmentLength > jpegBytes.size) return null
            val isSofMarker = marker in 0xC0..0xC3 ||
                marker in 0xC5..0xC7 ||
                marker in 0xC9..0xCB ||
                marker in 0xCD..0xCF
            if (isSofMarker) {
                if (segmentLength < 7 || offset + 6 >= jpegBytes.size) return null
                val height = ((jpegBytes[offset + 3].toInt() and 0xFF) shl 8) or
                    (jpegBytes[offset + 4].toInt() and 0xFF)
                val width = ((jpegBytes[offset + 5].toInt() and 0xFF) shl 8) or
                    (jpegBytes[offset + 6].toInt() and 0xFF)
                return if (width > 0 && height > 0) width to height else null
            }
            offset += segmentLength
        }
        return null
    }
}
