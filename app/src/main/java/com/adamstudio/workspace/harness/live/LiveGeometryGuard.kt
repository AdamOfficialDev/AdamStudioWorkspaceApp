package com.adamstudio.workspace.harness.live

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.adamstudio.workspace.service.IndexedScreenNode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure geometric verification & anti-misclick guardrails for the Live Agent Harness.
 *
 * Centralizes real-display coordinate rounding, per-pixel portrait/landscape calibration,
 * container scroll-axis detection (vertical vs horizontal), snapshot staleness checks,
 * swipe spans, and full-screen wrapper filtering so capture, Accessibility bounds, and
 * touch injection stay aligned to 1px accuracy.
 */
object LiveGeometryGuard {

    private val NON_ALNUM_REGEX = Regex("""[\s\-_.]""")

    const val SCROLL_AXIS_VERTICAL = "vertical"
    const val SCROLL_AXIS_HORIZONTAL = "horizontal"
    const val SCROLL_AXIS_BOTH = "both"

    enum class CoordSpace(val wireName: String) {
        NORMALIZED("normalized"),
        PIXEL("pixel"),
        FRAME_PIXEL("frame_pixel"),
    }

    data class ResolvedPixelPoint(
        val px: Int,
        val py: Int,
        val xNorm: Int,
        val yNorm: Int,
        val coordSpace: CoordSpace,
    )

    fun parseCoordSpace(raw: String?): CoordSpace? {
        return when (raw?.trim()?.lowercase()) {
            "pixel", "px", "display_pixel", "screen_pixel" -> CoordSpace.PIXEL
            "frame_pixel", "image_pixel", "screenshot_pixel" -> CoordSpace.FRAME_PIXEL
            "normalized", "norm", "0_1000", "real_display_0_1000" -> CoordSpace.NORMALIZED
            else -> null
        }
    }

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

    /**
     * Resolves an input coordinate pair to exact physical display pixels `(px, py)` calibrated for
     * active [screenW] x [screenH] (supporting both Portrait & Landscape) and optional screenshot/stream
     * [frameW] x [frameH].
     *
     * Priority:
     * 1. Explicit [px]/[py] always resolve 1:1 in physical display pixel space (`PIXEL`).
     * 2. Explicit [coordSpaceRaw] (`"pixel"`, `"frame_pixel"`, `"normalized"`).
     * 3. Auto mode when [coordSpaceRaw] is blank/`"auto"`: if either [x] or [y] exceeds `1000.0`,
     *    both values are treated as raw physical display pixels so per-pixel coordinates on e.g.
     *    `1080x2400` or `2400x1080` never get crushed to edge `1000`.
     */
    fun resolvePointToPixel(
        x: Double? = null,
        y: Double? = null,
        px: Double? = null,
        py: Double? = null,
        coordSpaceRaw: String? = null,
        screenW: Int,
        screenH: Int,
        frameW: Int = 0,
        frameH: Int = 0,
    ): ResolvedPixelPoint? {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)

        if (px != null && !px.isNaN() && py != null && !py.isNaN()) {
            val safePx = px.roundToInt().coerceIn(0, w - 1)
            val safePy = py.roundToInt().coerceIn(0, h - 1)
            val (nx, ny) = pixelToNormalizedRounded(safePx, safePy, w, h)
            return ResolvedPixelPoint(safePx, safePy, nx, ny, CoordSpace.PIXEL)
        }

        if (x == null || x.isNaN() || y == null || y.isNaN()) return null

        val explicitSpace = parseCoordSpace(coordSpaceRaw)
        val effectiveSpace = explicitSpace ?: if (x > 1000.0 || y > 1000.0) {
            CoordSpace.PIXEL
        } else {
            CoordSpace.NORMALIZED
        }

        val (resolvedPx, resolvedPy, actualSpace) = when (effectiveSpace) {
            CoordSpace.PIXEL -> Triple(
                x.roundToInt().coerceIn(0, w - 1),
                y.roundToInt().coerceIn(0, h - 1),
                CoordSpace.PIXEL,
            )
            CoordSpace.FRAME_PIXEL -> {
                if (frameW > 0 && frameH > 0) {
                    val scaledX = ((x / frameW.toDouble()) * w.toDouble()).roundToInt().coerceIn(0, w - 1)
                    val scaledY = ((y / frameH.toDouble()) * h.toDouble()).roundToInt().coerceIn(0, h - 1)
                    Triple(scaledX, scaledY, CoordSpace.FRAME_PIXEL)
                } else {
                    Triple(
                        x.roundToInt().coerceIn(0, w - 1),
                        y.roundToInt().coerceIn(0, h - 1),
                        CoordSpace.PIXEL,
                    )
                }
            }
            CoordSpace.NORMALIZED -> {
                val (nxPx, nyPx) = normalizedToPixel(x, y, w, h)
                Triple(nxPx, nyPx, CoordSpace.NORMALIZED)
            }
        }
        val (nx, ny) = pixelToNormalizedRounded(resolvedPx, resolvedPy, w, h)
        return ResolvedPixelPoint(resolvedPx, resolvedPy, nx, ny, actualSpace)
    }

    /**
     * Detects the native Android scroll axis (`"horizontal"`, `"vertical"`, or `"both"`) of a
     * scrollable container by inspecting its [AccessibilityNodeInfo] scroll actions first, then
     * class semantics (`HorizontalScrollView`, `ViewPager2`, `NumberPicker`, etc.), then bounds aspect ratio.
     */
    fun detectScrollAxis(
        actionIds: Collection<Int>,
        className: String,
        rect: Rect,
        screenH: Int = 0,
    ): String {
        val scrollLeftId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
        val scrollRightId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
        val scrollUpId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
        val scrollDownId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id

        val hasHorizontalActions = scrollLeftId in actionIds || scrollRightId in actionIds
        val hasVerticalActions = scrollUpId in actionIds || scrollDownId in actionIds
        if (hasHorizontalActions && hasVerticalActions) return SCROLL_AXIS_BOTH
        if (hasHorizontalActions) return SCROLL_AXIS_HORIZONTAL
        if (hasVerticalActions) return SCROLL_AXIS_VERTICAL

        val lowerClass = className.trim().lowercase()
        val isHorizontalClass = lowerClass.contains("horizontalscrollview") ||
            lowerClass.contains("viewpager") ||
            lowerClass.contains("tablayout") ||
            lowerClass.contains("carousel")
        val isVerticalClass = lowerClass.contains("nestedscrollview") ||
            lowerClass.contains("listview") ||
            lowerClass.contains("numberpicker") ||
            lowerClass.contains("wheel")
        if (isHorizontalClass && !isVerticalClass) return SCROLL_AXIS_HORIZONTAL
        if (isVerticalClass && !isHorizontalClass) return SCROLL_AXIS_VERTICAL

        val w = rect.width().coerceAtLeast(0)
        val h = rect.height().coerceAtLeast(0)
        if (w > 0 && h > 0) {
            val isShortHorizontalStrip = screenH > 0 && h < (screenH * 0.34f) && w > (h * 1.15f)
            if (w >= h * 1.45f || isShortHorizontalStrip) {
                return SCROLL_AXIS_HORIZONTAL
            }
        }
        return SCROLL_AXIS_VERTICAL
    }

    fun axisMatchesDirection(axis: String?, direction: String): Boolean {
        val cleanDir = direction.trim().lowercase()
        val horizontal = cleanDir == "left" || cleanDir == "right"
        val vertical = cleanDir == "up" || cleanDir == "down"
        if (!horizontal && !vertical) return false
        return when (axis?.trim()?.lowercase()) {
            SCROLL_AXIS_BOTH -> true
            SCROLL_AXIS_HORIZONTAL -> horizontal
            SCROLL_AXIS_VERTICAL -> vertical
            else -> true
        }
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
     * button label/icon (e.g., TikTok comment button or Settings item label) never climbs into
     * a full-screen video player container or an outer scrollable `RecyclerView`/`ScrollView`.
     */
    fun shouldClimbToParentForClick(
        parentRect: Rect,
        screenW: Int,
        screenH: Int,
        parentScrollable: Boolean = false,
    ): Boolean {
        if (parentScrollable) return false
        return parentRect.width() > 0 && parentRect.height() > 0 &&
            !isFullScreenContainer(parentRect, screenW, screenH)
    }

    fun isWithinTolerance(ax: Int, ay: Int, bx: Int, by: Int, maxManhattanPx: Int): Boolean {
        return abs(ax - bx) + abs(ay - by) <= maxManhattanPx
    }

    fun compactKey(raw: String): String = raw.trim().lowercase().replace(NON_ALNUM_REGEX, "")

    data class ScrollGestureTiming(
        val moveDurationMs: Long,
        val endHoldMs: Long,
    ) {
        val totalDurationMs: Long get() = moveDurationMs + endHoldMs
    }

    /**
     * Human-paced steady drag + brief end-hold before finger release so Android's
     * `VelocityTracker` drops near `0 px/s` on `ACTION_UP`, eliminating RecyclerView
     * fling overshoots while keeping transitions responsive.
     */
    fun computeScrollGestureTiming(amount: String): ScrollGestureTiming {
        return when (amount.trim().lowercase()) {
            "small" -> ScrollGestureTiming(moveDurationMs = 520L, endHoldMs = 110L)
            "large" -> ScrollGestureTiming(moveDurationMs = 820L, endHoldMs = 140L)
            else -> ScrollGestureTiming(moveDurationMs = 680L, endHoldMs = 130L)
        }
    }

    fun computeSwipeCoords(
        direction: String,
        amount: String,
        screenW: Int,
        screenH: Int,
    ): FloatArray? {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        return computeSwipeCoordsInBounds(
            direction = direction,
            amount = amount,
            containerRect = Rect(0, 0, w, h),
            screenW = w,
            screenH = h,
        )
    }

    /**
     * Computes human-measured swipe coordinates anchored safely inside [containerRect]
     * (with header/footer inset padding) so bottom sheets, side panels, and dialogs
     * scroll smoothly without overshooting or accidentally dragging sheet handles/toolbars.
     */
    fun computeSwipeCoordsInBounds(
        direction: String,
        amount: String,
        containerRect: Rect,
        screenW: Int,
        screenH: Int,
    ): FloatArray? {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val cleanAmt = amount.trim().lowercase()

        val rawLeft = containerRect.left.coerceIn(0, w - 1)
        val rawTop = containerRect.top.coerceIn(0, h - 1)
        val rawRight = containerRect.right.coerceIn(rawLeft + 1, w)
        val rawBottom = containerRect.bottom.coerceIn(rawTop + 1, h)
        val cw = (rawRight - rawLeft).coerceAtLeast(1)
        val ch = (rawBottom - rawTop).coerceAtLeast(1)

        // Pad away from status/navigation bars & sticky headers/footers without exceeding compact strip bounds.
        val edgePadX = minOf(maxOf((w * 0.04f).toInt(), (cw * 0.08f).toInt()), (cw * 0.20f).toInt().coerceAtLeast(2))
        val edgePadY = minOf(maxOf((h * 0.05f).toInt(), (ch * 0.10f).toInt()), (ch * 0.20f).toInt().coerceAtLeast(2))
        val safeLeft = (rawLeft + edgePadX).coerceIn(1, w - 2)
        val safeRight = (rawRight - edgePadX).coerceIn(safeLeft + 1, w - 1)
        val safeTop = (rawTop + edgePadY).coerceIn(1, h - 2)
        val safeBottom = (rawBottom - edgePadY).coerceIn(safeTop + 1, h - 1)

        val rawSafeW = (safeRight - safeLeft).toFloat().coerceAtLeast(1f)
        val rawSafeH = (safeBottom - safeTop).toFloat().coerceAtLeast(1f)
        val midX = safeLeft + rawSafeW * 0.5f
        val midY = safeTop + rawSafeH * 0.5f
        val safeW = rawSafeW.coerceAtLeast(40f)
        val safeH = rawSafeH.coerceAtLeast(80f)

        // Gentle human scroll fractions guaranteeing strong viewport overlap (>50%-82%).
        val vFraction = when (cleanAmt) {
            "small" -> 0.22f
            "large" -> 0.60f
            else -> 0.38f
        }
        val hFraction = when (cleanAmt) {
            "small" -> 0.28f
            "large" -> 0.70f
            else -> 0.50f
        }
        val vHalf = (safeH * vFraction * 0.5f).coerceAtLeast(24f)
        val hHalf = (safeW * hFraction * 0.5f).coerceAtLeast(24f)

        val yLow = (midY + vHalf).coerceIn(safeTop.toFloat(), safeBottom.toFloat())
        val yHigh = (midY - vHalf).coerceIn(safeTop.toFloat(), safeBottom.toFloat())
        val xRight = (midX + hHalf).coerceIn(safeLeft.toFloat(), safeRight.toFloat())
        val xLeft = (midX - hHalf).coerceIn(safeLeft.toFloat(), safeRight.toFloat())

        return when (direction.trim().lowercase()) {
            "down" -> floatArrayOf(midX, yLow, midX, yHigh)
            "up" -> floatArrayOf(midX, yHigh, midX, yLow)
            "left" -> floatArrayOf(xRight, midY, xLeft, midY)
            "right" -> floatArrayOf(xLeft, midY, xRight, midY)
            else -> null
        }
    }
}
