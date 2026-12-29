package com.adamstudio.workspace.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Pure deterministic motion math for the real-time AI cursor overlay.
 * Guarantees smooth distance-proportional continuous interpolation with ZERO sudden teleports.
 */
object LiveCursorMotionMath {

    const val MIN_GLIDE_DURATION_MS = 130L
    const val MAX_GLIDE_DURATION_MS = 440L
    private const val MIN_MOVE_THRESHOLD_PX = 2.0f

    fun distance(x0: Float, y0: Float, x1: Float, y1: Float): Float {
        return hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()
    }

    fun computeGlideDurationMs(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        minMs: Long = MIN_GLIDE_DURATION_MS,
        maxMs: Long = MAX_GLIDE_DURATION_MS,
    ): Long {
        val dist = distance(x0, y0, x1, y1)
        if (dist < MIN_MOVE_THRESHOLD_PX) return 0L
        return (110f + dist * 0.24f).roundToLong().coerceIn(minMs, maxMs.coerceAtLeast(minMs))
    }

    fun cubicInOutEase(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return if (t < 0.5f) {
            4f * t * t * t
        } else {
            1f - (-2f * t + 2f).pow(3) / 2f
        }
    }

    fun interpolatePoint(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        fraction: Float,
    ): Pair<Float, Float> {
        val eased = cubicInOutEase(fraction)
        val x = x0 + (x1 - x0) * eased
        val y = y0 + (y1 - y0) * eased
        return x to y
    }

    fun interpolateLinear(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        fraction: Float,
    ): Pair<Float, Float> {
        val t = fraction.coerceIn(0f, 1f)
        return (x0 + (x1 - x0) * t) to (y0 + (y1 - y0) * t)
    }

    fun sampleTrajectory(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        steps: Int,
        linear: Boolean = false,
    ): List<Pair<Float, Float>> {
        val safeSteps = steps.coerceAtLeast(2)
        val out = ArrayList<Pair<Float, Float>>(safeSteps + 1)
        for (i in 0..safeSteps) {
            val f = i.toFloat() / safeSteps.toFloat()
            out.add(
                if (linear) interpolateLinear(x0, y0, x1, y1, f)
                else interpolatePoint(x0, y0, x1, y1, f),
            )
        }
        return out
    }
}

data class CursorMotionEvent(
    val kind: String, // MOVE_TO | TAP_RIPPLE | DOUBLE_TAP_RIPPLE | LONG_PRESS_HOLD | DRAG_ALONG
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
    val durationMs: Long,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Full-screen transparent [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] controller
 * rendering a real-time desktop-style AI pointer inside [LiveDeviceControlService].
 *
 * Key properties:
 * - Zero touch interference (`FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE`) and automatically ignored
 *   by Accessibility tree scans (`TYPE_ACCESSIBILITY_OVERLAY`).
 * - Single overlay surface animated on a 60-120Hz Canvas (`ValueAnimator`), completely avoiding
 *   per-frame `WindowManager.updateViewLayout()` IPC stutter.
 * - Remembers its exact `(curX, curY)` resting position even after auto-dimming, so every next
 *   move glides continuously from where the cursor already sits without ever teleporting.
 */
class LiveCursorOverlayController(
    private val context: Context,
) {
    private val appContext: Context = runCatching { context.applicationContext }.getOrNull() ?: context
    private val windowManager: WindowManager? = runCatching {
        appContext.getSystemService(WindowManager::class.java)
    }.getOrNull()
    private val displayManager: DisplayManager? = runCatching {
        appContext.getSystemService(DisplayManager::class.java)
    }.getOrNull()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var cursorView: CursorCanvasView? = null

    @Volatile
    private var isAttached: Boolean = false

    @Volatile
    private var cursorEnabled: Boolean = true

    @Volatile
    private var sessionActive: Boolean = false

    @Volatile
    private var curX: Float = Float.NaN

    @Volatile
    private var curY: Float = Float.NaN

    private var moveAnimator: ValueAnimator? = null
    private var dragAnimator: ValueAnimator? = null
    private var rippleAnimator: ValueAnimator? = null
    private var holdAnimator: ValueAnimator? = null
    private var activeMoveContinuation: CancellableContinuation<Unit>? = null
    private var displayListenerRegistered = false

    private val motionHistory = CopyOnWriteArrayList<CursorMotionEvent>()

    private val idleDimRunnable = Runnable {
        cursorView?.let { v ->
            v.isDimmed = true
            v.animate().alpha(IDLE_DIM_ALPHA).setDuration(320L).start()
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY || displayId == Display.INVALID_DISPLAY) {
                mainHandler.post { clampPositionToCurrentDisplay() }
            }
        }
    }

    fun isOverlayAttached(): Boolean = isAttached

    fun currentPosition(): Pair<Float, Float>? {
        return if (!curX.isNaN() && !curY.isNaN()) curX to curY else null
    }

    internal fun recentMotionEvents(): List<CursorMotionEvent> = motionHistory.toList()

    internal fun clearMotionEventsForTest() {
        motionHistory.clear()
    }

    fun setState(enabled: Boolean, liveSessionActive: Boolean) {
        cursorEnabled = enabled
        sessionActive = liveSessionActive
        runOnMain {
            if (enabled && liveSessionActive) {
                ensureAttachedOnMain()
            } else {
                detachOnMain()
            }
        }
    }

    fun pulseActionWake(liveSessionActive: Boolean = true) {
        if (!cursorEnabled) return
        if (liveSessionActive) sessionActive = true
        runOnMain {
            if (cursorEnabled && sessionActive) {
                ensureAttachedOnMain()
                wakeCursorOnMain()
            }
        }
    }

    fun attachForService() {
        if (cursorEnabled && sessionActive) {
            runOnMain { ensureAttachedOnMain() }
        }
    }

    fun destroy() {
        val cont = activeMoveContinuation
        activeMoveContinuation = null
        if (cont?.isActive == true) cont.resume(Unit)
        if (Looper.myLooper() == Looper.getMainLooper()) {
            detachOnMain()
        } else {
            mainHandler.post { detachOnMain() }
        }
    }

    @Volatile
    internal var allowBlockingAwaitOnRobolectricForTest: Boolean = false

    /**
     * Smoothly glides the cursor from its current position `(curX, curY)` to `(px, py)`
     * and suspends until arrival when an overlay view is actively attached on a UI thread.
     * In headless Robolectric tests or main-thread calls, updates coordinates immediately without
     * stalling test coroutines while still recording exact motion events.
     */
    suspend fun moveToAndAwait(px: Float, py: Float, awaitArrival: Boolean = true) {
        if (!cursorEnabled) return
        ensureInitializedCoords()
        val (clampedX, clampedY) = clampToScreen(px, py)
        val startX = curX
        val startY = curY
        val durationMs = LiveCursorMotionMath.computeGlideDurationMs(startX, startY, clampedX, clampedY)
        recordMotionEvent(
            CursorMotionEvent(
                kind = "MOVE_TO",
                fromX = startX,
                fromY = startY,
                toX = clampedX,
                toY = clampedY,
                durationMs = durationMs,
            ),
        )

        val isRobolectric = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        val onMainThread = Looper.myLooper() == Looper.getMainLooper()
        if (!awaitArrival || !isAttached || durationMs <= 0L || onMainThread || (isRobolectric && !allowBlockingAwaitOnRobolectricForTest)) {
            curX = clampedX
            curY = clampedY
            runOnMain {
                cursorView?.let { v ->
                    wakeCursorOnMain()
                    v.updatePointer(clampedX, clampedY, recordTrail = durationMs > 0L, isDragTrail = false)
                }
            }
            return
        }

        withTimeoutOrNull(durationMs + 90L) {
            suspendCancellableCoroutine { cont ->
                mainHandler.post {
                    if (!isAttached || cursorView == null || !cursorEnabled) {
                        curX = clampedX
                        curY = clampedY
                        if (cont.isActive) cont.resume(Unit)
                        return@post
                    }
                    activeMoveContinuation?.let { prev ->
                        activeMoveContinuation = null
                        if (prev.isActive) prev.resume(Unit)
                    }
                    moveAnimator?.cancel()
                    dragAnimator?.cancel()
                    wakeCursorOnMain()

                    val fromX = if (curX.isNaN()) clampedX else curX
                    val fromY = if (curY.isNaN()) clampedY else curY
                    activeMoveContinuation = cont

                    val animator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = durationMs
                        interpolator = LinearInterpolator()
                        addUpdateListener { anim ->
                            val f = anim.animatedFraction
                            val (nx, ny) = LiveCursorMotionMath.interpolatePoint(fromX, fromY, clampedX, clampedY, f)
                            curX = nx
                            curY = ny
                            cursorView?.updatePointer(nx, ny, recordTrail = true, isDragTrail = false)
                        }
                        addListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                curX = clampedX
                                curY = clampedY
                                cursorView?.updatePointer(clampedX, clampedY, recordTrail = false, isDragTrail = false)
                                val pending = activeMoveContinuation
                                if (pending === cont) {
                                    activeMoveContinuation = null
                                    if (pending.isActive) pending.resume(Unit)
                                }
                            }

                            override fun onAnimationCancel(animation: Animator) {
                                val pending = activeMoveContinuation
                                if (pending === cont) {
                                    activeMoveContinuation = null
                                    if (pending.isActive) pending.resume(Unit)
                                }
                            }
                        })
                    }
                    cont.invokeOnCancellation {
                        mainHandler.post { animator.cancel() }
                    }
                    moveAnimator = animator
                    animator.start()
                }
            }
        }
        curX = clampedX
        curY = clampedY
    }

    fun triggerTapRipple(px: Float, py: Float, doubleTap: Boolean = false) {
        if (!cursorEnabled) return
        val (clampedX, clampedY) = clampToScreen(px, py)
        curX = clampedX
        curY = clampedY
        recordMotionEvent(
            CursorMotionEvent(
                kind = if (doubleTap) "DOUBLE_TAP_RIPPLE" else "TAP_RIPPLE",
                fromX = clampedX,
                fromY = clampedY,
                toX = clampedX,
                toY = clampedY,
                durationMs = if (doubleTap) 360L else 240L,
            ),
        )
        if (!isAttached) return
        runOnMain {
            val view = cursorView ?: return@runOnMain
            wakeCursorOnMain()
            rippleAnimator?.cancel()
            view.rippleX = clampedX
            view.rippleY = clampedY
            view.isDoubleRipple = doubleTap
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (doubleTap) 360L else 240L
                interpolator = LinearInterpolator()
                addUpdateListener { a ->
                    view.rippleProgress = a.animatedFraction
                    view.invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        view.rippleProgress = -1f
                        view.invalidate()
                    }
                })
            }
            rippleAnimator = anim
            anim.start()
        }
    }

    fun startLongPressHalo(px: Float, py: Float, durationMs: Long) {
        if (!cursorEnabled) return
        val (clampedX, clampedY) = clampToScreen(px, py)
        val safeDuration = durationMs.coerceIn(350L, 2_200L)
        curX = clampedX
        curY = clampedY
        recordMotionEvent(
            CursorMotionEvent(
                kind = "LONG_PRESS_HOLD",
                fromX = clampedX,
                fromY = clampedY,
                toX = clampedX,
                toY = clampedY,
                durationMs = safeDuration,
            ),
        )
        if (!isAttached) return
        runOnMain {
            val view = cursorView ?: return@runOnMain
            wakeCursorOnMain()
            holdAnimator?.cancel()
            view.holdProgress = 0f
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = safeDuration
                interpolator = LinearInterpolator()
                addUpdateListener { a ->
                    view.holdProgress = a.animatedFraction
                    view.invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        view.holdProgress = -1f
                        view.invalidate()
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        view.holdProgress = -1f
                        view.invalidate()
                    }
                })
            }
            holdAnimator = anim
            anim.start()
        }
    }

    fun finishLongPressHalo() {
        runOnMain {
            holdAnimator?.cancel()
            cursorView?.let { v ->
                v.holdProgress = -1f
                v.invalidate()
            }
        }
    }

    /**
     * Animates the cursor smoothly from `(startPx, startPy)` to `(endPx, endPy)` concurrently
     * with the Accessibility gesture stroke so drag/scroll trails match the real finger path.
     */
    fun animateDragAlong(startPx: Float, startPy: Float, endPx: Float, endPy: Float, durationMs: Long) {
        if (!cursorEnabled) return
        val (sx, sy) = clampToScreen(startPx, startPy)
        val (ex, ey) = clampToScreen(endPx, endPy)
        val safeDuration = durationMs.coerceIn(100L, 1_600L)
        recordMotionEvent(
            CursorMotionEvent(
                kind = "DRAG_ALONG",
                fromX = sx,
                fromY = sy,
                toX = ex,
                toY = ey,
                durationMs = safeDuration,
            ),
        )
        val isRobolectric = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        if (!isAttached || (isRobolectric && !allowBlockingAwaitOnRobolectricForTest)) {
            curX = ex
            curY = ey
            if (isAttached) {
                runOnMain {
                    cursorView?.let { v ->
                        wakeCursorOnMain()
                        v.isDragPressing = false
                        v.updatePointer(ex, ey, recordTrail = true, isDragTrail = true)
                    }
                }
            }
            return
        }
        runOnMain {
            val view = cursorView ?: return@runOnMain
            wakeCursorOnMain()
            moveAnimator?.cancel()
            dragAnimator?.cancel()
            curX = sx
            curY = sy
            view.isDragPressing = true
            view.updatePointer(sx, sy, recordTrail = true, isDragTrail = true)
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = safeDuration
                interpolator = LinearInterpolator()
                addUpdateListener { a ->
                    val (nx, ny) = LiveCursorMotionMath.interpolateLinear(sx, sy, ex, ey, a.animatedFraction)
                    curX = nx
                    curY = ny
                    view.updatePointer(nx, ny, recordTrail = true, isDragTrail = true)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        curX = ex
                        curY = ey
                        view.isDragPressing = false
                        view.updatePointer(ex, ey, recordTrail = false, isDragTrail = false)
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        view.isDragPressing = false
                        view.invalidate()
                    }
                })
            }
            dragAnimator = anim
            anim.start()
        }
    }

    fun finishDrag(endPx: Float, endPy: Float) {
        if (!cursorEnabled) return
        val (ex, ey) = clampToScreen(endPx, endPy)
        curX = ex
        curY = ey
        runOnMain {
            dragAnimator?.cancel()
            cursorView?.let { v ->
                v.isDragPressing = false
                v.updatePointer(ex, ey, recordTrail = false, isDragTrail = false)
            }
        }
    }

    private fun ensureInitializedCoords() {
        if (curX.isNaN() || curY.isNaN()) {
            val metrics = LiveDisplayGeometry.resolveRealDisplayMetrics(appContext)
            curX = metrics.widthPx.coerceAtLeast(320) * 0.5f
            curY = metrics.heightPx.coerceAtLeast(320) * 0.48f
        }
    }

    private fun clampToScreen(px: Float, py: Float): Pair<Float, Float> {
        val metrics = LiveDisplayGeometry.resolveRealDisplayMetrics(appContext)
        val maxW = (metrics.widthPx.coerceAtLeast(320) - 1).toFloat()
        val maxH = (metrics.heightPx.coerceAtLeast(320) - 1).toFloat()
        return px.coerceIn(0f, maxW) to py.coerceIn(0f, maxH)
    }

    private fun clampPositionToCurrentDisplay() {
        if (curX.isNaN() || curY.isNaN()) return
        val (cx, cy) = clampToScreen(curX, curY)
        curX = cx
        curY = cy
        cursorView?.updatePointer(cx, cy, recordTrail = false, isDragTrail = false)
    }

    private fun ensureAttachedOnMain() {
        if (isAttached) return
        val wm = windowManager ?: return
        ensureInitializedCoords()
        val view = CursorCanvasView(appContext).apply {
            pointerX = curX
            pointerY = curY
            alpha = 1f
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val added = runCatching {
            wm.addView(view, params)
            true
        }.getOrDefault(false)
        if (added) {
            cursorView = view
            isAttached = true
            registerDisplayListener()
            scheduleIdleDim()
        }
    }

    private fun detachOnMain() {
        mainHandler.removeCallbacks(idleDimRunnable)
        moveAnimator?.cancel()
        moveAnimator = null
        dragAnimator?.cancel()
        dragAnimator = null
        rippleAnimator?.cancel()
        rippleAnimator = null
        holdAnimator?.cancel()
        holdAnimator = null
        val pending = activeMoveContinuation
        activeMoveContinuation = null
        if (pending?.isActive == true) pending.resume(Unit)

        unregisterDisplayListener()
        val view = cursorView
        cursorView = null
        isAttached = false
        if (view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
    }

    private fun wakeCursorOnMain() {
        mainHandler.removeCallbacks(idleDimRunnable)
        cursorView?.let { v ->
            if (v.isDimmed || v.alpha < 0.99f) {
                v.isDimmed = false
                v.animate().alpha(1f).setDuration(140L).start()
            }
        }
        scheduleIdleDim()
    }

    private fun scheduleIdleDim() {
        mainHandler.removeCallbacks(idleDimRunnable)
        mainHandler.postDelayed(idleDimRunnable, IDLE_DIM_DELAY_MS)
    }

    private fun registerDisplayListener() {
        if (!displayListenerRegistered) {
            runCatching {
                displayManager?.registerDisplayListener(displayListener, mainHandler)
                displayListenerRegistered = true
            }
        }
    }

    private fun unregisterDisplayListener() {
        if (displayListenerRegistered) {
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            displayListenerRegistered = false
        }
    }

    private fun recordMotionEvent(event: CursorMotionEvent) {
        motionHistory.add(event)
        while (motionHistory.size > MAX_HISTORY_EVENTS) {
            motionHistory.removeAt(0)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private class CursorCanvasView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        var pointerX: Float = 0f
        var pointerY: Float = 0f
        var isDragPressing: Boolean = false
        var isDimmed: Boolean = false
        var rippleX: Float = 0f
        var rippleY: Float = 0f
        var rippleProgress: Float = -1f
        var isDoubleRipple: Boolean = false
        var holdProgress: Float = -1f

        private data class TrailSample(val x: Float, val y: Float, val timeMs: Long, val drag: Boolean)
        private val trail = ArrayDeque<TrailSample>(24)

        private val arrowPath = Path()
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(115, 4, 8, 18)
            style = Paint.Style.FILL
        }
        private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(10, 14, 24)
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(34, 211, 238) // Luminous Cyan
            style = Paint.Style.FILL
        }
        private val hubDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(16, 185, 129) // Emerald core indicator
            style = Paint.Style.FILL
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * density
        }
        private val holdArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 3.2f * density
            color = Color.rgb(16, 185, 129)
        }
        private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val dragDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 16, 185, 129)
            style = Paint.Style.FILL
        }
        private val holdRect = RectF()

        fun updatePointer(x: Float, y: Float, recordTrail: Boolean, isDragTrail: Boolean) {
            pointerX = x
            pointerY = y
            if (recordTrail) {
                val now = System.currentTimeMillis()
                trail.addLast(TrailSample(x, y, now, isDragTrail))
                while (trail.size > 18) {
                    trail.removeFirst()
                }
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val now = System.currentTimeMillis()
            while (trail.isNotEmpty() && now - trail.first().timeMs > 460L) {
                trail.removeFirst()
            }

            // 1. Fading motion ribbon trail
            if (trail.size >= 2) {
                val samples = trail.toList()
                for (i in 1 until samples.size) {
                    val prev = samples[i - 1]
                    val cur = samples[i]
                    val ageFrac = 1f - ((now - cur.timeMs) / 460f).coerceIn(0f, 1f)
                    val idxFrac = i.toFloat() / samples.size.toFloat()
                    val alpha = ((if (cur.drag) 170 else 95) * ageFrac * idxFrac).toInt().coerceIn(0, 200)
                    if (alpha > 4) {
                        trailPaint.color = if (cur.drag) {
                            Color.argb(alpha, 16, 185, 129)
                        } else {
                            Color.argb(alpha, 34, 211, 238)
                        }
                        trailPaint.strokeWidth = ((if (cur.drag) 5.5f else 3.2f) * density) * idxFrac.coerceAtLeast(0.35f)
                        canvas.drawLine(prev.x, prev.y, cur.x, cur.y, trailPaint)
                    }
                }
            }

            // 2. Tap / Double-tap ripple rings
            if (rippleProgress in 0f..1f) {
                val p1 = rippleProgress
                val r1 = (7f + 24f * p1) * density
                ripplePaint.color = Color.argb(((1f - p1) * 225).toInt().coerceIn(0, 255), 34, 211, 238)
                canvas.drawCircle(rippleX, rippleY, r1, ripplePaint)

                if (isDoubleRipple && p1 > 0.25f) {
                    val p2 = ((p1 - 0.25f) / 0.75f).coerceIn(0f, 1f)
                    val r2 = (7f + 26f * p2) * density
                    ripplePaint.color = Color.argb(((1f - p2) * 220).toInt().coerceIn(0, 255), 16, 185, 129)
                    canvas.drawCircle(rippleX, rippleY, r2, ripplePaint)
                }
            }

            // 3. Long-press progressive hold ring centered at pointer tip
            if (holdProgress in 0f..1f) {
                val radius = 17f * density
                holdRect.set(pointerX - radius, pointerY - radius, pointerX + radius, pointerY + radius)
                canvas.drawArc(holdRect, -90f, holdProgress * 360f, false, holdArcPaint)
            }

            // 4. Active drag contact glow at tip
            if (isDragPressing) {
                canvas.drawCircle(pointerX, pointerY, 8.5f * density, dragDotPaint)
            }

            // 5. Desktop-style arrow pointer with tip locked cleanly at (pointerX, pointerY)
            val s = 22f * density
            buildArrowPath(arrowPath, pointerX + 1.5f * density, pointerY + 2f * density, s)
            canvas.drawPath(arrowPath, shadowPaint)

            buildArrowPath(arrowPath, pointerX, pointerY, s)
            canvas.drawPath(arrowPath, fillPaint)
            canvas.drawPath(arrowPath, outlinePaint)

            // Crisp emerald dot near the arrow collar so pointer remains unmistakable on light & dark UIs
            canvas.drawCircle(pointerX + s * 0.34f, pointerY + s * 0.50f, 2.6f * density, hubDotPaint)

            if (trail.isNotEmpty()) {
                postInvalidateOnAnimation()
            }
        }

        private fun buildArrowPath(path: Path, tipX: Float, tipY: Float, size: Float) {
            path.reset()
            path.moveTo(tipX, tipY)
            path.lineTo(tipX, tipY + size * 0.96f)
            path.lineTo(tipX + size * 0.27f, tipY + size * 0.72f)
            path.lineTo(tipX + size * 0.45f, tipY + size * 1.10f)
            path.lineTo(tipX + size * 0.60f, tipY + size * 1.03f)
            path.lineTo(tipX + size * 0.42f, tipY + size * 0.65f)
            path.lineTo(tipX + size * 0.74f, tipY + size * 0.65f)
            path.close()
        }
    }

    companion object {
        private const val IDLE_DIM_DELAY_MS = 4_500L
        private const val IDLE_DIM_ALPHA = 0.28f
        private const val MAX_HISTORY_EVENTS = 48
    }
}
