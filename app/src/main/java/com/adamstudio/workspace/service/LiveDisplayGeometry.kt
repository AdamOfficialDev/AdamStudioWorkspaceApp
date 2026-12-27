package com.adamstudio.workspace.service

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.hardware.display.DisplayManager

/**
 * Single source of truth for real physical screen geometry used across:
 * 1. `MediaProjection` virtual display capture (`LiveScreenShareService`)
 * 2. Accessibility UI node bounds normalization (`LiveDeviceControlService.dumpScreenElements`)
 * 3. Touch gesture dispatch (`tap`, `long_press`, `double_tap`, `swipe`, `drag`)
 *
 * Using `resources.displayMetrics` in a Service/AccessibilityService excludes system bars
 * (status bar / navigation bar / display cutout), causing severe vertical Y drift when
 * mapping coordinates between screenshots, node bounds, and injected touch gestures.
 */
object LiveDisplayGeometry {
    data class RealDisplayMetrics(
        val widthPx: Int,
        val heightPx: Int,
        val densityDpi: Int,
    )

    fun resolveRealDisplayMetrics(context: Context): RealDisplayMetrics {
        val fallbackDensity = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)
        val fallbackW = context.resources.displayMetrics.widthPixels.coerceAtLeast(360)
        val fallbackH = context.resources.displayMetrics.heightPixels.coerceAtLeast(640)

        val wm = runCatching { context.getSystemService(WindowManager::class.java) }.getOrNull()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return RealDisplayMetrics(
                    widthPx = bounds.width(),
                    heightPx = bounds.height(),
                    densityDpi = fallbackDensity,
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
                return RealDisplayMetrics(
                    widthPx = realMetrics.widthPixels,
                    heightPx = realMetrics.heightPixels,
                    densityDpi = realMetrics.densityDpi.takeIf { it > 0 } ?: fallbackDensity,
                )
            }
        }

        return RealDisplayMetrics(
            widthPx = fallbackW,
            heightPx = fallbackH,
            densityDpi = fallbackDensity,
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
