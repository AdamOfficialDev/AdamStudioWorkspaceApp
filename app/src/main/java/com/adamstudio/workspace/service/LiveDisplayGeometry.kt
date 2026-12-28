package com.adamstudio.workspace.service

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager

/**
 * Single source of truth for real physical screen geometry used across:
 * 1. `MediaProjection` virtual display capture (`LiveScreenShareService`)
 * 2. Accessibility UI node bounds normalization & per-pixel calibration (`LiveDeviceControlService.dumpScreenElements`)
 * 3. Touch gesture dispatch (`tap`, `long_press`, `double_tap`, `swipe`, `drag`)
 *
 * Using `resources.displayMetrics` in a Service/AccessibilityService excludes system bars
 * (status bar / navigation bar / display cutout), causing severe vertical Y drift when
 * mapping coordinates between screenshots, node bounds, and injected touch gestures.
 */
object LiveDisplayGeometry {
    const val ORIENTATION_PORTRAIT = "portrait"
    const val ORIENTATION_LANDSCAPE = "landscape"

    data class RealDisplayMetrics(
        val widthPx: Int,
        val heightPx: Int,
        val densityDpi: Int,
        val rotationDegrees: Int = 0,
        val orientation: String = if (widthPx > heightPx) ORIENTATION_LANDSCAPE else ORIENTATION_PORTRAIT,
    )

    fun resolveRotationDegrees(context: Context): Int {
        val dm = runCatching { context.getSystemService(DisplayManager::class.java) }.getOrNull()
        val rotation = runCatching { dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation }.getOrNull()
        return when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    fun resolveOrientationLabel(widthPx: Int, heightPx: Int, rotationDegrees: Int): String {
        return when {
            widthPx > heightPx -> ORIENTATION_LANDSCAPE
            heightPx > widthPx -> ORIENTATION_PORTRAIT
            rotationDegrees == 90 || rotationDegrees == 270 -> ORIENTATION_LANDSCAPE
            else -> ORIENTATION_PORTRAIT
        }
    }

    fun resolveRealDisplayMetrics(context: Context): RealDisplayMetrics {
        val fallbackDensity = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)
        val fallbackW = context.resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val fallbackH = context.resources.displayMetrics.heightPixels.coerceAtLeast(320)
        val rotationDegrees = resolveRotationDegrees(context)

        val wm = runCatching { context.getSystemService(WindowManager::class.java) }.getOrNull()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                val w = bounds.width()
                val h = bounds.height()
                return RealDisplayMetrics(
                    widthPx = w,
                    heightPx = h,
                    densityDpi = fallbackDensity,
                    rotationDegrees = rotationDegrees,
                    orientation = resolveOrientationLabel(w, h, rotationDegrees),
                )
            }
        }

        // Fallback via DisplayManager (works safely on Service & Application contexts on all APIs).
        val dm = runCatching { context.getSystemService(DisplayManager::class.java) }.getOrNull()
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            val realMetrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            val ok = runCatching {
                display.getRealMetrics(realMetrics)
                realMetrics.widthPixels > 0 && realMetrics.heightPixels > 0
            }.getOrDefault(false)
            if (ok) {
                val w = realMetrics.widthPixels
                val h = realMetrics.heightPixels
                return RealDisplayMetrics(
                    widthPx = w,
                    heightPx = h,
                    densityDpi = realMetrics.densityDpi.takeIf { it > 0 } ?: fallbackDensity,
                    rotationDegrees = rotationDegrees,
                    orientation = resolveOrientationLabel(w, h, rotationDegrees),
                )
            }
        }

        return RealDisplayMetrics(
            widthPx = fallbackW,
            heightPx = fallbackH,
            densityDpi = fallbackDensity,
            rotationDegrees = rotationDegrees,
            orientation = resolveOrientationLabel(fallbackW, fallbackH, rotationDegrees),
        )
    }

    /**
     * Converts pixel coordinate `(px, py)` inside a `(screenW, screenH)` real display
     * to rounded normalized coordinates in `[0, 1000]`.
     */
    fun pixelToNormalized(px: Int, py: Int, screenW: Int, screenH: Int): Pair<Int, Int> {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val xNorm = ((px.coerceIn(0, w).toDouble() / w.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        val yNorm = ((py.coerceIn(0, h).toDouble() / h.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        return xNorm to yNorm
    }

    /**
     * Rounds pixel coordinate inside `(screenW, screenH)` to `[0, 1000]` with nearest-integer precision.
     */
    fun pixelToNormalizedRounded(px: Int, py: Int, screenW: Int, screenH: Int): Pair<Int, Int> {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val xNorm = Math.round((px.coerceIn(0, w).toDouble() / w.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        val yNorm = Math.round((py.coerceIn(0, h).toDouble() / h.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        return xNorm to yNorm
    }
}
