package com.adamstudio.workspace.harness.live

import android.graphics.Rect
import com.adamstudio.workspace.service.IndexedScreenNode
import kotlin.math.abs

/**
 * Pure geometric verification & anti-misclick guardrails for the Live Agent Harness.
 *
 * Centralizes real-display coordinate rounding, snapshot staleness checks, swipe spans,
 * and full-screen wrapper filtering so capture, Accessibility bounds, and touch injection
 * never drift out of sync.
 */
object LiveGeometryGuard {

    private val NON_ALNUM_REGEX = Regex("""[\s\-_.]""")

    fun pixelToNormalizedRounded(px: Int, py: Int, screenW: Int, screenH: Int): Pair<Int, Int> {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val xNorm = Math.round((px.coerceIn(0, w).toDouble() / w.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        val yNorm = Math.round((py.coerceIn(0, h).toDouble() / h.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        return xNorm to yNorm
    }

    fun normalizedToPixel(xNorm: Double, yNorm: Double, screenW: Int, screenH: Int): Pair<Int, Int> {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val clampedX = xNorm.coerceIn(0.0, 1000.0)
        val clampedY = yNorm.coerceIn(0.0, 1000.0)
        val px = Math.round((clampedX / 1000.0) * w).toInt().coerceIn(0, w - 1)
        val py = Math.round((clampedY / 1000.0) * h).toInt().coerceIn(0, h - 1)
        return px to py
    }

    fun isSnapshotStale(
        snapshot: IndexedScreenNode,
        currentPrimaryPackage: String,
        currentScreenW: Int,
        currentScreenH: Int,
    ): Boolean {
        if (snapshot.observedScreenW > 0 && snapshot.observedScreenH > 0) {
            if (snapshot.observedScreenW != currentScreenW || snapshot.observedScreenH != currentScreenH) {
                return true
            }
        }
        if (snapshot.windowType == "app" &&
            snapshot.packageName.isNotBlank() &&
            currentPrimaryPackage.isNotBlank() &&
            !snapshot.packageName.equals(currentPrimaryPackage, ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    /**
     * Returns true when a node spans almost the entire viewport (e.g. a video player
     * surface or root FrameLayout), which should be penalized vs actual action buttons.
     */
    fun isFullScreenContainer(rect: Rect, screenW: Int, screenH: Int): Boolean {
        val totalArea = screenW.toLong().coerceAtLeast(1L) * screenH.toLong().coerceAtLeast(1L)
        val nodeArea = rect.width().toLong().coerceAtLeast(0L) * rect.height().toLong().coerceAtLeast(0L)
        return nodeArea >= (totalArea * 65L) / 100L
    }

    /**
     * Guards ancestor `ACTION_CLICK` / `ACTION_LONG_CLICK` traversal so clicking a non-clickable
     * button label/icon (e.g., TikTok comment button) never climbs into the full-screen video
     * player container and accidentally pauses the playing video.
     */
    fun shouldClimbToParentForClick(parentRect: Rect, screenW: Int, screenH: Int): Boolean {
        return parentRect.width() > 0 && parentRect.height() > 0 &&
            !isFullScreenContainer(parentRect, screenW, screenH)
    }

    fun isWithinTolerance(ax: Int, ay: Int, bx: Int, by: Int, maxManhattanPx: Int): Boolean {
        return abs(ax - bx) + abs(ay - by) <= maxManhattanPx
    }

    fun compactKey(raw: String): String = raw.trim().lowercase().replace(NON_ALNUM_REGEX, "")

    fun computeSwipeCoords(
        direction: String,
        amount: String,
        screenW: Int,
        screenH: Int,
    ): FloatArray? {
        val w = screenW.toFloat().coerceAtLeast(1f)
        val h = screenH.toFloat().coerceAtLeast(1f)
        val midX = w * 0.5f
        val midY = h * 0.5f
        val (spanStart, spanEnd) = when (amount.trim().lowercase()) {
            "small" -> 0.62f to 0.38f
            "large" -> 0.85f to 0.15f
            else -> 0.76f to 0.24f
        }
        val (hStart, hEnd) = when (amount.trim().lowercase()) {
            "small" -> 0.68f to 0.32f
            "large" -> 0.88f to 0.12f
            else -> 0.80f to 0.20f
        }
        return when (direction.trim().lowercase()) {
            "down" -> floatArrayOf(midX, h * spanStart, midX, h * spanEnd)
            "up" -> floatArrayOf(midX, h * spanEnd, midX, h * spanStart)
            "left" -> floatArrayOf(w * hStart, midY, w * hEnd, midY)
            "right" -> floatArrayOf(w * hEnd, midY, w * hStart, midY)
            else -> null
        }
    }
}
