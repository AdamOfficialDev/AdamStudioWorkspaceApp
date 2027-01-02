package com.adamstudio.workspace.service

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure deterministic motion math for the real-time AI cursor overlay.
 * Guarantees smooth distance-proportional continuous interpolation with ZERO sudden teleports.
 */
object LiveCursorMotionMath {

    const val MIN_GLIDE_DURATION_MS = 30L
    const val MAX_GLIDE_DURATION_MS = 70L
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
        return (26f + dist * 0.022f).roundToLong().coerceIn(minMs, maxMs.coerceAtLeast(minMs))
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
 * Temporary SkyDive-style visual callout drawn on the transparent AI cursor overlay canvas.
 */
data class ScreenAnnotation(
    val id: String,
    val style: String, // circle | box | arrow
    val px: Float,
    val py: Float,
    val widthPx: Float = 180f,
    val heightPx: Float = 180f,
    val endPx: Float = Float.NaN,
    val endPy: Float = Float.NaN,
    val label: String = "",
    val colorKey: String = "sky", // sky | emerald | amber | red
    val createdAtMs: Long = System.currentTimeMillis(),
    val expiresAtMs: Long = createdAtMs + 3_200L,
)

/**
 * Full-screen transparent overlay controller rendering a real-time SkyDive-inspired desktop AI pointer
 * inside [LiveDeviceControlService].
 *
 * Attachment strategy:
 * 1. Primary: [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] added strictly via the
 *    [AccessibilityService] instance's own [WindowManager] (trusted window token, exempt from
 *    Android 12+ untrusted-touch opacity limits, automatically ignored by accessibility tree scans).
 * 2. Fallback: If `TYPE_ACCESSIBILITY_OVERLAY` fails on restrictive OEM skins (or in contexts
 *    without an active accessibility token) AND overlay permission is granted, gracefully falls back
 *    to [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY] with [FALLBACK_OVERLAY_ALPHA] (0.78f,
 *    safely under Android 12+'s 0.8f untrusted-touch threshold) so touches still pass right through.
 * 3. Honest reporting: Never swallows `addView` exceptions silently; logs with `Log.w/Log.e` and
 *    emits exact `(attached, mode, error)` updates via [onOverlayStatusChanged].
 */
open class LiveCursorOverlayController(
    context: Context,
    isAccessibilityServiceContext: Boolean = context is AccessibilityService,
) {
    @Volatile
    private var windowContext: Context = context

    @Volatile
    private var appContext: Context = runCatching { context.applicationContext }.getOrNull() ?: context

    @Volatile
    private var isAccessibilityContext: Boolean = isAccessibilityServiceContext

    @Volatile
    private var accessibilityWindowManager: WindowManager? = null

    @Volatile
    private var fallbackWindowManager: WindowManager? = null

    @Volatile
    private var displayManager: DisplayManager? =
        resolveDisplayManager(context, appContext)

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var cursorView: CursorCanvasView? = null

    @Volatile
    private var attachedWindowManager: WindowManager? = null

    @Volatile
    private var isAttached: Boolean = false

    @Volatile
    private var attachedMode: String = MODE_NONE

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var cursorEnabled: Boolean = true

    @Volatile
    private var sessionActive: Boolean = false

    private val curPos = AtomicReference(Float.NaN to Float.NaN)

    private fun readCurPos(): Pair<Float, Float> = curPos.get()

    /**
     * Returns the exact clamped physical screen pixel coordinate of the live cursor pointer tip
     * without relying on visual estimation from screenshots or video streams.
     */
    fun getCurrentCursorPositionPx(): Pair<Int, Int> {
        ensureInitializedCoords()
        val (rawX, rawY) = readCurPos()
        val (cx, cy) = clampToScreen(rawX, rawY)
        return cx.roundToInt() to cy.roundToInt()
    }

    private fun writeCurPos(x: Float, y: Float) {
        curPos.set(x to y)
    }

    @Volatile
    var onOverlayStatusChanged: ((attached: Boolean, mode: String, error: String?) -> Unit)? = null

    @Volatile
    var onOverlayOriginChanged: ((originX: Int, originY: Int) -> Unit)? = null

    @Volatile
    var debugCrosshairEnabled: Boolean = false

    @Volatile
    private var lastOriginX: Int = 0

    @Volatile
    private var lastOriginY: Int = 0

    @Volatile
    internal var allowBlockingAwaitOnRobolectricForTest: Boolean = false

    @Volatile
    internal var addViewOverrideForTest: ((wm: WindowManager, view: View, params: WindowManager.LayoutParams) -> Unit)? = null

    @Volatile
    internal var windowOriginOverrideForTest: (() -> Pair<Int, Int>)? = null

    @Volatile
    private var moveAnimator: ValueAnimator? = null
    @Volatile
    private var dragAnimator: ValueAnimator? = null
    @Volatile
    private var rippleAnimator: ValueAnimator? = null
    @Volatile
    private var holdAnimator: ValueAnimator? = null
    @Volatile
    private var activeMoveContinuation: CancellableContinuation<Unit>? = null
    private val motionEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private var displayListenerRegistered = false

    private val motionHistory = CopyOnWriteArrayList<CursorMotionEvent>()
    private val activeAnnotations = CopyOnWriteArrayList<ScreenAnnotation>()
    private val annotationIdCounter = java.util.concurrent.atomic.AtomicLong(0L)

    private val clearDebugOverlayRunnable = Runnable {
        cursorView?.clearDebugOverlay()
    }

    private val pruneAnnotationsRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val removed = activeAnnotations.removeIf { it.expiresAtMs <= now }
            val nextExpiry = activeAnnotations.minOfOrNull { it.expiresAtMs }
            if (removed) {
                cursorView?.setAnnotationsSnapshot(activeAnnotations.toList())
            }
            if (nextExpiry != null) {
                val delayMs = (nextExpiry - now).coerceIn(100L, 12_000L)
                mainHandler.postDelayed(this, delayMs)
            }
        }
    }

    private val idleDimRunnable = Runnable {
        cursorView?.let { v ->
            v.isDimmed = true
            v.isMovingGlow = false
            v.animate().alpha(IDLE_DIM_ALPHA).setDuration(300L).start()
            v.invalidate()
        }
    }

    private val clearLabelRunnable = Runnable {
        cursorView?.let { v ->
            v.actionLabel = ""
            v.isMovingGlow = false
            v.invalidate()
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

    fun overlayMode(): String = attachedMode

    fun lastAttachError(): String? = lastError

    fun isUsingAccessibilityServiceContext(): Boolean = isAccessibilityContext

    fun currentPosition(): Pair<Float, Float>? {
        val (x, y) = readCurPos()
        return if (!x.isNaN() && !y.isNaN()) x to y else null
    }

    fun activeAnnotations(): List<ScreenAnnotation> {
        val now = System.currentTimeMillis()
        activeAnnotations.removeIf { it.expiresAtMs <= now }
        return activeAnnotations.toList()
    }

    internal fun activeAnnotationsForTest(): List<ScreenAnnotation> = activeAnnotations()

    internal fun drawOverlayForTest(canvas: Canvas, widthPx: Int, heightPx: Int) {
        val (x, y) = readCurPos()
        val view = cursorView ?: CursorCanvasView(windowContext).apply {
            pointerX = if (x.isNaN()) widthPx * 0.5f else x
            pointerY = if (y.isNaN()) heightPx * 0.5f else y
            setAnnotationsSnapshot(activeAnnotations())
        }
        view.layout(0, 0, widthPx.coerceAtLeast(320), heightPx.coerceAtLeast(320))
        view.draw(canvas)
    }

    internal fun currentViewAlphaForTest(): Float? = cursorView?.alpha

    internal fun currentActionLabelForTest(): String = cursorView?.actionLabel.orEmpty()

    internal fun recentMotionEvents(): List<CursorMotionEvent> = motionHistory.toList()

    internal fun clearMotionEventsForTest() {
        motionHistory.clear()
    }

    protected open fun resolveWindowManager(ctx: Context, forAccessibility: Boolean): WindowManager? {
        return runCatching {
            ctx.getSystemService(WindowManager::class.java)
        }.onFailure { err ->
            Log.w(TAG, "Unable to resolve WindowManager (accessibility=$forAccessibility): ${err.message}")
        }.getOrNull()
    }

    protected open fun canDrawFallbackOverlay(): Boolean {
        LiveBalGuard.canDrawOverlaysOverride?.let { return it(appContext) }
        return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            true
        } else {
            runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)
        }
    }

    /**
     * Rebinds this controller to the active [AccessibilityService] instance once Android completes
     * `attachBaseContext()` / `onServiceConnected()`, preventing `applicationContext` latching and
     * guaranteeing a valid window token for `TYPE_ACCESSIBILITY_OVERLAY`.
     */
    fun rebindContext(newContext: Context, isAccessibilityService: Boolean = newContext is AccessibilityService) {
        if (newContext === windowContext && isAccessibilityService == isAccessibilityContext) {
            return
        }
        runOnMain {
            detachOnMain(emitDisabledStatus = false)
            windowContext = newContext
            appContext = runCatching { newContext.applicationContext }.getOrNull() ?: newContext
            isAccessibilityContext = isAccessibilityService
            accessibilityWindowManager =
                if (isAccessibilityService) resolveWindowManager(newContext, forAccessibility = true) else null
            fallbackWindowManager = resolveWindowManager(appContext, forAccessibility = false)
            displayManager = resolveDisplayManager(newContext, appContext)
            if (cursorEnabled && sessionActive) {
                ensureAttachedOnMain()
            }
        }
    }

    fun setState(enabled: Boolean, liveSessionActive: Boolean) {
        cursorEnabled = enabled
        sessionActive = liveSessionActive
        runOnMain {
            if (enabled && liveSessionActive) {
                ensureAttachedOnMain()
            } else {
                detachOnMain(emitDisabledStatus = true)
            }
        }
    }

    fun pulseActionWake(liveSessionActive: Boolean = true, actionLabel: String = "") {
        if (!cursorEnabled) return
        if (liveSessionActive) sessionActive = true
        runOnMain {
            if (cursorEnabled && sessionActive) {
                ensureAttachedOnMain()
                wakeCursorOnMain(actionLabel = actionLabel)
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
            detachOnMain(emitDisabledStatus = true)
        } else {
            mainHandler.post { detachOnMain(emitDisabledStatus = true) }
        }
    }

    /**
     * Smoothly glides the cursor from its current position `(curX, curY)` to `(px, py)`
     * and suspends until arrival when an overlay view is actively attached on a UI thread.
     * In headless Robolectric tests or main-thread calls, updates coordinates immediately without
     * stalling test coroutines while still recording exact motion events.
     */
    suspend fun moveToAndAwait(
        px: Float,
        py: Float,
        awaitArrival: Boolean = true,
        actionLabel: String = "",
    ) {
        if (!cursorEnabled) return
        ensureInitializedCoords()
        val (clampedX, clampedY) = clampToScreen(px, py)
        val (startX, startY) = readCurPos()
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
        if (!isAttached || durationMs <= 0L || (isRobolectric && !allowBlockingAwaitOnRobolectricForTest)) {
            writeCurPos(clampedX, clampedY)
            runOnMain {
                cursorView?.let { v ->
                    wakeCursorOnMain(actionLabel = actionLabel)
                    v.isMovingGlow = durationMs > 0L
                    v.updatePointer(clampedX, clampedY, recordTrail = durationMs > 0L, isDragTrail = false)
                }
            }
            return
        }

        // Even when awaitArrival == false (or called on main thread), still glide smoothly via
        // ValueAnimator instead of teleporting in a single frame.
        if (!awaitArrival || onMainThread) {
            val epoch = motionEpoch.incrementAndGet()
            runOnMain {
                if (motionEpoch.get() != epoch) return@runOnMain
                startMoveAnimatorOnMain(
                    clampedX = clampedX,
                    clampedY = clampedY,
                    durationMs = durationMs,
                    actionLabel = actionLabel,
                    cont = null,
                    expectedEpoch = epoch,
                )
            }
            return
        }

        val myEpoch = motionEpoch.incrementAndGet()
        val myAnimRef = java.util.concurrent.atomic.AtomicReference<ValueAnimator?>(null)
        val completed = withTimeoutOrNull(durationMs + 40L) {
            suspendCancellableCoroutine { cont ->
                mainHandler.post {
                    if (!cont.isActive || motionEpoch.get() != myEpoch) {
                        if (cont.isActive) cont.resume(Unit)
                        return@post
                    }
                    val anim = startMoveAnimatorOnMain(
                        clampedX = clampedX,
                        clampedY = clampedY,
                        durationMs = durationMs,
                        actionLabel = actionLabel,
                        cont = cont,
                        expectedEpoch = myEpoch,
                    )
                    myAnimRef.set(anim)
                    if (anim != null) {
                        cont.invokeOnCancellation {
                            mainHandler.post {
                                if (moveAnimator === anim) {
                                    anim.cancel()
                                    moveAnimator = null
                                }
                            }
                        }
                    }
                }
            }
        } != null
        if (motionEpoch.get() != myEpoch) {
            // A newer move or drag superseded this request; never clobber its target coords or pointer.
            return
        }
        writeCurPos(clampedX, clampedY)
        if (!completed) {
            runOnMain {
                if (motionEpoch.get() != myEpoch) return@runOnMain
                val myAnim = myAnimRef.get()
                val activeMove = moveAnimator
                val activeDrag = dragAnimator
                val supersededByNewMotion = (myAnim != null && activeMove != null && activeMove !== myAnim) ||
                    (activeDrag?.isRunning == true) ||
                    (myAnim == null && activeMove?.isRunning == true)
                if (!supersededByNewMotion) {
                    if (myAnim != null && activeMove === myAnim) {
                        myAnim.cancel()
                        moveAnimator = null
                    }
                    activeMoveContinuation = null
                    cursorView?.let { v ->
                        v.isMovingGlow = false
                        v.updatePointer(clampedX, clampedY, recordTrail = false, isDragTrail = false)
                    }
                }
            }
        }
    }

    private fun startMoveAnimatorOnMain(
        clampedX: Float,
        clampedY: Float,
        durationMs: Long,
        actionLabel: String,
        cont: CancellableContinuation<Unit>?,
        expectedEpoch: Long = motionEpoch.get(),
    ): ValueAnimator? {
        if (motionEpoch.get() != expectedEpoch) {
            if (cont?.isActive == true) cont.resume(Unit)
            return null
        }
        val view = cursorView
        if (!isAttached || view == null || !cursorEnabled) {
            writeCurPos(clampedX, clampedY)
            if (cont?.isActive == true) cont.resume(Unit)
            return null
        }
        activeMoveContinuation?.let { prev ->
            activeMoveContinuation = null
            if (prev.isActive) prev.resume(Unit)
        }
        moveAnimator?.cancel()
        moveAnimator = null
        dragAnimator?.cancel()
        dragAnimator = null
        wakeCursorOnMain(actionLabel = actionLabel)
        view.isMovingGlow = true

        val (curXNow, curYNow) = readCurPos()
        val fromX = if (curXNow.isNaN()) clampedX else curXNow
        val fromY = if (curYNow.isNaN()) clampedY else curYNow
        activeMoveContinuation = cont

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            var wasCancelled = false
            addUpdateListener { anim ->
                if (wasCancelled || moveAnimator !== anim) return@addUpdateListener
                val f = anim.animatedFraction
                val (nx, ny) = LiveCursorMotionMath.interpolatePoint(fromX, fromY, clampedX, clampedY, f)
                writeCurPos(nx, ny)
                cursorView?.updatePointer(nx, ny, recordTrail = true, isDragTrail = false)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (moveAnimator === animation) {
                        moveAnimator = null
                    }
                    if (!wasCancelled && moveAnimator == null) {
                        writeCurPos(clampedX, clampedY)
                        cursorView?.let { v ->
                            v.isMovingGlow = false
                            v.updatePointer(clampedX, clampedY, recordTrail = false, isDragTrail = false)
                        }
                    }
                    if (cont != null && activeMoveContinuation === cont) {
                        activeMoveContinuation = null
                        if (cont.isActive) cont.resume(Unit)
                    }
                }

                override fun onAnimationCancel(animation: Animator) {
                    wasCancelled = true
                    if (moveAnimator === animation) {
                        moveAnimator = null
                        cursorView?.isMovingGlow = false
                    }
                    if (cont != null && activeMoveContinuation === cont) {
                        activeMoveContinuation = null
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            })
        }
        moveAnimator = animator
        animator.start()
        return animator
    }

    fun triggerTapRipple(
        px: Float,
        py: Float,
        doubleTap: Boolean = false,
        actionLabel: String = if (doubleTap) "2× Ketuk" else "Ketuk",
    ) {
        if (!cursorEnabled) return
        val (clampedX, clampedY) = clampToScreen(px, py)
        if (!isAttached || (moveAnimator?.isRunning != true && dragAnimator?.isRunning != true)) {
            writeCurPos(clampedX, clampedY)
        }
        recordMotionEvent(
            CursorMotionEvent(
                kind = if (doubleTap) "DOUBLE_TAP_RIPPLE" else "TAP_RIPPLE",
                fromX = clampedX,
                fromY = clampedY,
                toX = clampedX,
                toY = clampedY,
                durationMs = if (doubleTap) 380L else 260L,
            ),
        )
        if (!isAttached) return
        runOnMain {
            val view = cursorView ?: return@runOnMain
            wakeCursorOnMain(actionLabel = actionLabel)
            if (moveAnimator?.isRunning != true && dragAnimator?.isRunning != true) {
                view.updatePointer(clampedX, clampedY, recordTrail = false, isDragTrail = false)
            }
            rippleAnimator?.cancel()
            view.rippleX = clampedX
            view.rippleY = clampedY
            view.isDoubleRipple = doubleTap
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (doubleTap) 380L else 260L
                interpolator = LinearInterpolator()
                addUpdateListener { a ->
                    if (rippleAnimator !== a) return@addUpdateListener
                    view.rippleProgress = a.animatedFraction
                    view.invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (rippleAnimator === animation) {
                            rippleAnimator = null
                            view.rippleProgress = -1f
                            view.invalidate()
                        }
                    }
                    override fun onAnimationCancel(animation: Animator) {
                        if (rippleAnimator === animation) {
                            rippleAnimator = null
                            view.rippleProgress = -1f
                            view.invalidate()
                        }
                    }
                })
            }
            rippleAnimator = anim
            anim.start()
        }
    }

    fun startLongPressHalo(px: Float, py: Float, durationMs: Long, actionLabel: String = "Tahan") {
        if (!cursorEnabled) return
        val (clampedX, clampedY) = clampToScreen(px, py)
        val safeDuration = durationMs.coerceIn(350L, 2_200L)
        writeCurPos(clampedX, clampedY)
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
            wakeCursorOnMain(actionLabel = actionLabel)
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
                        if (holdAnimator !== animation) return
                        holdAnimator = null
                        view.holdProgress = -1f
                        view.invalidate()
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        if (holdAnimator !== animation) return
                        holdAnimator = null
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
    fun animateDragAlong(
        startPx: Float,
        startPy: Float,
        endPx: Float,
        endPy: Float,
        durationMs: Long,
        actionLabel: String = "Geser",
    ) {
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
            writeCurPos(ex, ey)
            if (isAttached) {
                runOnMain {
                    cursorView?.let { v ->
                        wakeCursorOnMain(actionLabel = actionLabel)
                        v.isDragPressing = false
                        v.updatePointer(ex, ey, recordTrail = true, isDragTrail = true)
                    }
                }
            }
            return
        }
        val dragEpoch = motionEpoch.incrementAndGet()
        runOnMain {
            if (motionEpoch.get() != dragEpoch) return@runOnMain
            val view = cursorView ?: return@runOnMain
            wakeCursorOnMain(actionLabel = actionLabel)
            moveAnimator?.cancel()
            moveAnimator = null
            dragAnimator?.cancel()
            dragAnimator = null
            writeCurPos(sx, sy)
            view.isDragPressing = true
            view.isMovingGlow = true
            view.updatePointer(sx, sy, recordTrail = true, isDragTrail = true)
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = safeDuration
                interpolator = LinearInterpolator()
                var wasCancelled = false
                addUpdateListener { a ->
                    if (wasCancelled || dragAnimator !== a) return@addUpdateListener
                    val (nx, ny) = LiveCursorMotionMath.interpolateLinear(sx, sy, ex, ey, a.animatedFraction)
                    writeCurPos(nx, ny)
                    view.updatePointer(nx, ny, recordTrail = true, isDragTrail = true)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (dragAnimator === animation) {
                            dragAnimator = null
                        }
                        if (!wasCancelled && dragAnimator == null) {
                            writeCurPos(ex, ey)
                            view.isDragPressing = false
                            view.isMovingGlow = false
                            view.updatePointer(ex, ey, recordTrail = false, isDragTrail = false)
                        }
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        wasCancelled = true
                        if (dragAnimator === animation) {
                            dragAnimator = null
                            view.isDragPressing = false
                            view.isMovingGlow = false
                            view.invalidate()
                        }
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
        writeCurPos(ex, ey)
        runOnMain {
            dragAnimator?.cancel()
            dragAnimator = null
            cursorView?.let { v ->
                v.isDragPressing = false
                v.isMovingGlow = false
                v.updatePointer(ex, ey, recordTrail = false, isDragTrail = false)
            }
            scheduleLabelClear()
        }
    }

    /**
     * Shows a temporary SkyDive-style screen annotation (`circle`, `box`, or `arrow`) on the
     * existing pass-through cursor overlay window with automatic expiration.
     */
    fun showAnnotation(
        styleRaw: String,
        px: Float,
        py: Float,
        widthPx: Float = 180f,
        heightPx: Float = 180f,
        endPx: Float = Float.NaN,
        endPy: Float = Float.NaN,
        label: String = "",
        colorKey: String = "sky",
        durationMs: Long = 3_200L,
    ): ScreenAnnotation? {
        val style = styleRaw.trim().lowercase()
        if (style == "clear" || style == "none") {
            clearAnnotations()
            return null
        }
        val normalizedStyle = when (style) {
            "circle", "ring", "highlight" -> "circle"
            "box", "rect", "rectangle", "frame" -> "box"
            "arrow", "pointer" -> "arrow"
            else -> return null
        }
        val (cx, cy) = clampToScreen(px, py)
        val safeW = widthPx.coerceIn(48f, 1_400f)
        val safeH = heightPx.coerceIn(48f, 1_800f)
        val (safeEndX, safeEndY) = if (!endPx.isNaN() && !endPy.isNaN()) {
            clampToScreen(endPx, endPy)
        } else if (normalizedStyle == "arrow") {
            clampToScreen(cx - safeW * 0.65f, cy - safeH * 0.55f)
        } else {
            Float.NaN to Float.NaN
        }
        val safeColor = when (colorKey.trim().lowercase()) {
            "emerald", "green", "hijau" -> "emerald"
            "amber", "yellow", "orange", "kuning" -> "amber"
            "red", "merah", "danger" -> "red"
            else -> "sky"
        }
        val now = System.currentTimeMillis()
        val safeDuration = durationMs.coerceIn(600L, 12_000L)
        val annotation = ScreenAnnotation(
            id = "ann_${annotationIdCounter.incrementAndGet()}",
            style = normalizedStyle,
            px = cx,
            py = cy,
            widthPx = safeW,
            heightPx = safeH,
            endPx = safeEndX,
            endPy = safeEndY,
            label = label.trim().take(32),
            colorKey = safeColor,
            createdAtMs = now,
            expiresAtMs = now + safeDuration,
        )
        activeAnnotations.removeIf { it.expiresAtMs <= now }
        activeAnnotations.add(annotation)
        while (activeAnnotations.size > MAX_ACTIVE_ANNOTATIONS) {
            activeAnnotations.removeAt(0)
        }
        runOnMain {
            if (cursorEnabled && sessionActive && !isAttached) {
                ensureAttachedOnMain()
            }
            cursorView?.let { v ->
                v.setAnnotationsSnapshot(activeAnnotations.toList())
            }
            mainHandler.removeCallbacks(pruneAnnotationsRunnable)
            mainHandler.postDelayed(pruneAnnotationsRunnable, safeDuration)
        }
        return annotation
    }

    fun clearAnnotations() {
        activeAnnotations.clear()
        runOnMain {
            mainHandler.removeCallbacks(pruneAnnotationsRunnable)
            cursorView?.setAnnotationsSnapshot(emptyList())
        }
    }

    fun showTransientStatusLabel(label: String) {
        val clean = label.trim().take(28)
        if (clean.isEmpty()) return
        runOnMain {
            if (isAttached) {
                wakeCursorOnMain(actionLabel = clean)
            }
        }
    }

    /**
     * Returns the current overlay window's top-left origin in physical screen coordinates.
     * On devices where a fallback overlay is pushed down by the status bar or cutout, this
     * non-zero origin is compensated inside [CursorCanvasView.onDraw].
     */
    fun getOverlayOriginPx(): Pair<Int, Int> {
        val origin = readWindowOrigin(cursorView)
        updateObservedOrigin(origin.first, origin.second)
        return origin
    }

    /**
     * Re-reads display metrics and overlay window origin, clamping cursor position cleanly.
     */
    fun recalibrate(): Pair<Int, Int> {
        val origin = getOverlayOriginPx()
        runOnMain {
            clampPositionToCurrentDisplay()
            cursorView?.invalidate()
        }
        return origin
    }

    /**
     * Displays a temporary calibration crosshair at exact screen pixel `(px, py)` plus an
     * optional target element bounding box for visual alignment verification.
     */
    fun showTargetDebugOverlay(
        px: Float,
        py: Float,
        targetRect: Rect? = null,
        label: String = "",
        durationMs: Long = 550L,
    ) {
        if (!debugCrosshairEnabled) return
        val (cx, cy) = clampToScreen(px, py)
        val safeDuration = durationMs.coerceIn(150L, 3_000L)
        val rectCopy = targetRect?.let { Rect(it) }
        runOnMain {
            if (cursorEnabled && sessionActive && !isAttached) {
                ensureAttachedOnMain()
            }
            cursorView?.setDebugOverlay(cx, cy, rectCopy, label.take(36), safeDuration)
            mainHandler.removeCallbacks(clearDebugOverlayRunnable)
            mainHandler.postDelayed(clearDebugOverlayRunnable, safeDuration)
        }
    }

    internal fun getLastCanvasOriginForTest(): Pair<Int, Int> = lastOriginX to lastOriginY

    internal fun renderOverlayToCanvasForTest(canvas: Canvas, viewWidth: Int = 1080, viewHeight: Int = 2400) {
        val (curXNow, curYNow) = readCurPos()
        val view = cursorView ?: CursorCanvasView(windowContext).also {
            it.originReader = { readWindowOrigin(it) }
            it.onOriginObserved = ::updateObservedOrigin
            it.pointerX = if (curXNow.isNaN()) 540f else curXNow
            it.pointerY = if (curYNow.isNaN()) 1200f else curYNow
            cursorView = it
        }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(viewWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(viewHeight, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, viewWidth, viewHeight)
        view.draw(canvas)
    }

    private fun readWindowOrigin(view: View?): Pair<Int, Int> {
        val override = windowOriginOverrideForTest
        if (override != null) return override()
        if (view == null) return 0 to 0
        val loc = IntArray(2)
        runCatching { view.getLocationOnScreen(loc) }
        return loc[0] to loc[1]
    }

    private fun updateObservedOrigin(ox: Int, oy: Int) {
        if (ox != lastOriginX || oy != lastOriginY) {
            lastOriginX = ox
            lastOriginY = oy
            onOverlayOriginChanged?.invoke(ox, oy)
        }
    }

    private fun ensureInitializedCoords() {
        val (x, y) = readCurPos()
        if (x.isNaN() || y.isNaN()) {
            val metrics = LiveDisplayGeometry.resolveRealDisplayMetrics(windowContext)
            writeCurPos(
                metrics.widthPx.coerceAtLeast(320) * 0.5f,
                metrics.heightPx.coerceAtLeast(320) * 0.46f,
            )
        }
    }

    private fun clampToScreen(px: Float, py: Float): Pair<Float, Float> {
        val metrics = LiveDisplayGeometry.resolveRealDisplayMetrics(windowContext)
        val maxW = (metrics.widthPx.coerceAtLeast(320) - 1).toFloat()
        val maxH = (metrics.heightPx.coerceAtLeast(320) - 1).toFloat()
        return px.coerceIn(0f, maxW) to py.coerceIn(0f, maxH)
    }

    private fun clampPositionToCurrentDisplay() {
        val (x, y) = readCurPos()
        if (x.isNaN() || y.isNaN()) return
        val (cx, cy) = clampToScreen(x, y)
        writeCurPos(cx, cy)
        cursorView?.updatePointer(cx, cy, recordTrail = false, isDragTrail = false)
    }

    internal fun buildOverlayParamsForTest(windowType: Int, alphaValue: Float = 1.0f): WindowManager.LayoutParams =
        buildOverlayParams(windowType, alphaValue)

    private fun buildOverlayParams(windowType: Int, alphaValue: Float): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            alpha = alphaValue
            title = OVERLAY_WINDOW_TITLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun attachAttachStateListener(view: CursorCanvasView): View.OnAttachStateChangeListener {
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                // Attachment confirmed by WindowManager; detach handler relies on view identity.
            }

            override fun onViewDetachedFromWindow(v: View) {
                if (v === cursorView) {
                    cancelAnimationsAndTimersOnMain()
                    unregisterDisplayListener()
                    cursorView = null
                    attachedWindowManager = null
                    isAttached = false
                    attachedMode = MODE_NONE
                    Log.w(TAG, "Cursor overlay window was detached unexpectedly by the OS.")
                    emitStatus(attached = false, mode = MODE_NONE, error = "Jendela kursor dilepas oleh sistem.")
                }
            }
        }
        view.addOnAttachStateChangeListener(listener)
        return listener
    }

    private fun cancelAnimationsAndTimersOnMain() {
        mainHandler.removeCallbacks(idleDimRunnable)
        mainHandler.removeCallbacks(clearLabelRunnable)
        mainHandler.removeCallbacks(clearDebugOverlayRunnable)
        mainHandler.removeCallbacks(pruneAnnotationsRunnable)
        activeAnnotations.clear()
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
    }

    private fun addViewToWindowManager(wm: WindowManager, view: View, params: WindowManager.LayoutParams) {
        val testHook = addViewOverrideForTest
        if (testHook != null) {
            testHook(wm, view, params)
        } else {
            wm.addView(view, params)
        }
    }

    private fun ensureAttachedOnMain() {
        if (isAttached) return
        ensureInitializedCoords()

        var accessibilityErr: String? = null

        // 1. Primary path: trusted TYPE_ACCESSIBILITY_OVERLAY via the AccessibilityService's own WindowManager.
        if (isAccessibilityContext) {
            val a11yWm = accessibilityWindowManager ?: resolveWindowManager(windowContext, forAccessibility = true)
                ?.also { accessibilityWindowManager = it }
            if (a11yWm != null) {
                val (initX, initY) = readCurPos()
                val view = CursorCanvasView(windowContext).apply {
                    pointerX = initX
                    pointerY = initY
                    alpha = 1f
                    originReader = { readWindowOrigin(this) }
                    onOriginObserved = ::updateObservedOrigin
                }
                val params = buildOverlayParams(
                    windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    alphaValue = 1.0f,
                )
                val attachListener = attachAttachStateListener(view)
                try {
                    addViewToWindowManager(a11yWm, view, params)
                    cursorView = view
                    attachedWindowManager = a11yWm
                    isAttached = true
                    attachedMode = MODE_ACCESSIBILITY
                    lastError = null
                    registerDisplayListener()
                    scheduleIdleDim()
                    val origin = readWindowOrigin(view)
                    updateObservedOrigin(origin.first, origin.second)
                    Log.i(TAG, "Cursor overlay attached via TYPE_ACCESSIBILITY_OVERLAY.")
                    emitStatus(attached = true, mode = MODE_ACCESSIBILITY, error = null)
                    return
                } catch (err: Throwable) {
                    view.removeOnAttachStateChangeListener(attachListener)
                    accessibilityErr = "${err.javaClass.simpleName}: ${err.message ?: "token overlay tidak valid"}"
                    Log.e(TAG, "Failed to attach TYPE_ACCESSIBILITY_OVERLAY: $accessibilityErr", err)
                }
            } else {
                accessibilityErr = "WindowManager Aksesibilitas tidak tersedia"
                Log.w(TAG, accessibilityErr)
            }
        } else {
            accessibilityErr = "Konteks Layanan Aksesibilitas belum aktif"
        }

        // 2. Fallback path: TYPE_APPLICATION_OVERLAY with safe untrusted-touch alpha (0.78f < 0.8f).
        if (canDrawFallbackOverlay()) {
            val fbWm = fallbackWindowManager ?: resolveWindowManager(appContext, forAccessibility = false)
                ?.also { fallbackWindowManager = it }
            if (fbWm != null) {
                val (fbInitX, fbInitY) = readCurPos()
                val view = CursorCanvasView(appContext).apply {
                    pointerX = fbInitX
                    pointerY = fbInitY
                    alpha = 1f
                    originReader = { readWindowOrigin(this) }
                    onOriginObserved = ::updateObservedOrigin
                }
                val params = buildOverlayParams(
                    windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    alphaValue = FALLBACK_OVERLAY_ALPHA,
                )
                val attachListener = attachAttachStateListener(view)
                try {
                    addViewToWindowManager(fbWm, view, params)
                    cursorView = view
                    attachedWindowManager = fbWm
                    isAttached = true
                    attachedMode = MODE_APP_OVERLAY_FALLBACK
                    lastError = null
                    registerDisplayListener()
                    scheduleIdleDim()
                    val origin = readWindowOrigin(view)
                    updateObservedOrigin(origin.first, origin.second)
                    Log.w(
                        TAG,
                        "Cursor overlay attached via TYPE_APPLICATION_OVERLAY fallback (alpha=$FALLBACK_OVERLAY_ALPHA); primary error=$accessibilityErr",
                    )
                    emitStatus(attached = true, mode = MODE_APP_OVERLAY_FALLBACK, error = null)
                    return
                } catch (fbErr: Throwable) {
                    view.removeOnAttachStateChangeListener(attachListener)
                    val fbMsg = "${fbErr.javaClass.simpleName}: ${fbErr.message ?: "gagal membuat overlay"}"
                    val combined = "Aksesibilitas ($accessibilityErr) | Fallback ($fbMsg)"
                    Log.e(TAG, "Failed to attach cursor overlay fallback: $combined", fbErr)
                    lastError = combined
                    isAttached = false
                    attachedMode = MODE_NONE
                    emitStatus(attached = false, mode = MODE_NONE, error = combined)
                    return
                }
            }
        }

        // 3. Both paths unavailable: record honest error so UI surfaces the exact reason.
        val reason = if (!isAccessibilityContext) {
            "Layanan Aksesibilitas belum aktif & izin Tampil di Atas Aplikasi lain belum diberikan."
        } else {
            "Overlay Aksesibilitas gagal ($accessibilityErr) & izin Tampil di Atas Aplikasi lain belum aktif."
        }
        Log.e(TAG, "Cursor overlay could not be attached: $reason")
        lastError = reason
        isAttached = false
        attachedMode = MODE_NONE
        emitStatus(attached = false, mode = MODE_NONE, error = reason)
    }

    private fun detachOnMain(emitDisabledStatus: Boolean) {
        cancelAnimationsAndTimersOnMain()

        unregisterDisplayListener()
        val view = cursorView
        val wm = attachedWindowManager ?: accessibilityWindowManager ?: fallbackWindowManager
        cursorView = null
        attachedWindowManager = null
        val wasAttached = isAttached
        isAttached = false
        attachedMode = MODE_NONE
        if (emitDisabledStatus) {
            lastError = null
        }
        if (view != null) {
            runCatching { wm?.removeViewImmediate(view) }.onFailure { err ->
                Log.w(TAG, "removeViewImmediate failed during detach: ${err.message}")
            }
        }
        if (emitDisabledStatus && (wasAttached || cursorEnabled.not() || sessionActive.not())) {
            emitStatus(attached = false, mode = MODE_NONE, error = null)
        }
    }

    private fun wakeCursorOnMain(actionLabel: String = "") {
        mainHandler.removeCallbacks(idleDimRunnable)
        cursorView?.let { v ->
            if (v.isDimmed || v.alpha < 0.99f) {
                v.isDimmed = false
                v.animate().alpha(1f).setDuration(140L).start()
            }
            if (actionLabel.isNotBlank()) {
                v.actionLabel = actionLabel
                v.invalidate()
                scheduleLabelClear()
            }
        }
        scheduleIdleDim()
    }

    private fun scheduleLabelClear() {
        mainHandler.removeCallbacks(clearLabelRunnable)
        mainHandler.postDelayed(clearLabelRunnable, ACTION_LABEL_TIMEOUT_MS)
    }

    private fun scheduleIdleDim() {
        mainHandler.removeCallbacks(idleDimRunnable)
        mainHandler.postDelayed(idleDimRunnable, IDLE_DIM_DELAY_MS)
    }

    private fun emitStatus(attached: Boolean, mode: String, error: String?) {
        onOverlayStatusChanged?.invoke(attached, mode, error)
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

    private fun resolveDisplayManager(primary: Context, fallback: Context): DisplayManager? {
        return runCatching { primary.getSystemService(DisplayManager::class.java) }.getOrNull()
            ?: runCatching { fallback.getSystemService(DisplayManager::class.java) }.getOrNull()
    }

    private class CursorCanvasView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val scaledDensity = context.resources.displayMetrics.scaledDensity.coerceAtLeast(density)
        var pointerX: Float = 0f
        var pointerY: Float = 0f
        var isDragPressing: Boolean = false
        var isMovingGlow: Boolean = false
        var isDimmed: Boolean = false
        var actionLabel: String = ""
        var rippleX: Float = 0f
        var rippleY: Float = 0f
        var rippleProgress: Float = -1f
        var isDoubleRipple: Boolean = false
        var holdProgress: Float = -1f
        @Volatile
        private var annotations: List<ScreenAnnotation> = emptyList()
        var originReader: (() -> Pair<Int, Int>)? = null
        var onOriginObserved: ((Int, Int) -> Unit)? = null

        @Volatile
        private var debugTargetX: Float = Float.NaN
        @Volatile
        private var debugTargetY: Float = Float.NaN
        @Volatile
        private var debugTargetRect: Rect? = null
        @Volatile
        private var debugTargetLabel: String = ""
        @Volatile
        private var debugOverlayExpiresAtMs: Long = 0L

        fun setAnnotationsSnapshot(items: List<ScreenAnnotation>) {
            annotations = items
            invalidate()
        }

        fun setDebugOverlay(px: Float, py: Float, rect: Rect?, label: String, durationMs: Long) {
            debugTargetX = px
            debugTargetY = py
            debugTargetRect = rect
            debugTargetLabel = label
            debugOverlayExpiresAtMs = System.currentTimeMillis() + durationMs
            invalidate()
        }

        fun clearDebugOverlay() {
            debugOverlayExpiresAtMs = 0L
            debugTargetRect = null
            debugTargetLabel = ""
            invalidate()
        }

        private data class TrailSample(val x: Float, val y: Float, val timeMs: Long, val drag: Boolean)
        private val trailLock = Any()
        private val trail = ArrayDeque<TrailSample>(24)

        private val cursorStrokeColor = ContextCompat.getColor(context, R.color.live_cursor_stroke)
        private val cursorCoreColor = ContextCompat.getColor(context, R.color.live_cursor_core)
        private val cursorGlowColor = ContextCompat.getColor(context, R.color.live_cursor_glow)
        private val cursorSuccessColor = ContextCompat.getColor(context, R.color.live_cursor_success_ring)
        private val cursorAmberColor = ContextCompat.getColor(context, R.color.live_cursor_annotation_amber)
        private val cursorCyanColor = ContextCompat.getColor(context, R.color.live_cursor_annotation_cyan)
        private val cursorErrorRingColor = ContextCompat.getColor(context, R.color.live_cursor_error_ring)
        private val cursorCrosshairColor = ContextCompat.getColor(context, R.color.live_cursor_crosshair)
        private val cursorLabelBgColor = ContextCompat.getColor(context, R.color.live_cursor_label_bg)
        private val cursorLabelTextColor = ContextCompat.getColor(context, R.color.live_cursor_label_text)

        private val arrowPath = Path()
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(130, Color.red(cursorStrokeColor), Color.green(cursorStrokeColor), Color.blue(cursorStrokeColor))
            style = Paint.Style.FILL
        }
        private val outerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cursorStrokeColor
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            strokeJoin = Paint.Join.MITER
            strokeMiter = 4f
        }
        private val innerWhiteRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cursorCoreColor
            style = Paint.Style.STROKE
            strokeWidth = 1.1f * density
            strokeJoin = Paint.Join.MITER
            strokeMiter = 4f
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cursorGlowColor
            style = Paint.Style.FILL
        }
        private val accentDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cursorSuccessColor
            style = Paint.Style.FILL
        }
        private val hotspotRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cursorGlowColor
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
        private val hotspotCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cursorCoreColor
            style = Paint.Style.FILL
        }
        private val tipGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.8f * density
        }
        private val holdArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 3.6f * density
            color = cursorSuccessColor
        }
        private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val dragDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, Color.red(cursorSuccessColor), Color.green(cursorSuccessColor), Color.blue(cursorSuccessColor))
            style = Paint.Style.FILL
        }
        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cursorLabelBgColor
            style = Paint.Style.FILL
        }
        private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, Color.red(cursorGlowColor), Color.green(cursorGlowColor), Color.blue(cursorGlowColor))
            style = Paint.Style.STROKE
            strokeWidth = 1.25f * density
        }
        private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cursorLabelTextColor
            textSize = 11f * scaledDensity
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val holdRect = RectF()
        private val pillRect = RectF()
        private val annotationRect = RectF()
        private val annotationFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val annotationStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val annotationArrowHeadPath = Path()

        fun updatePointer(x: Float, y: Float, recordTrail: Boolean, isDragTrail: Boolean) {
            pointerX = x
            pointerY = y
            if (recordTrail) {
                val now = System.currentTimeMillis()
                synchronized(trailLock) {
                    trail.addLast(TrailSample(x, y, now, isDragTrail))
                    val maxTrailPts = LiveConfigRegistry.tuning.cursorTrailMaxPoints
                    while (trail.size > maxTrailPts) {
                        trail.removeFirst()
                    }
                }
            }
            postInvalidateOnAnimation()
        }

        private val debugCrosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, Color.red(cursorAmberColor), Color.green(cursorAmberColor), Color.blue(cursorAmberColor))
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
        }
        private val debugBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, Color.red(cursorSuccessColor), Color.green(cursorSuccessColor), Color.blue(cursorSuccessColor))
            style = Paint.Style.STROKE
            strokeWidth = 2.0f * density
        }
        private val debugBoxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(38, Color.red(cursorSuccessColor), Color.green(cursorSuccessColor), Color.blue(cursorSuccessColor))
            style = Paint.Style.FILL
        }
        private val debugDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cursorCrosshairColor
            style = Paint.Style.FILL
        }
        private val debugRectF = RectF()
        private val winLocBuf = IntArray(2)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val now = System.currentTimeMillis()
            val trailSnapshot: List<TrailSample> = synchronized(trailLock) {
                val maxTrailAge = LiveConfigRegistry.tuning.cursorTrailMaxAgeMs
                while (trail.isNotEmpty() && now - trail.first().timeMs > maxTrailAge) {
                    trail.removeFirst()
                }
                if (trail.isEmpty()) emptyList() else trail.toList()
            }

            val (originX, originY) = originReader?.invoke() ?: run {
                runCatching { getLocationOnScreen(winLocBuf) }
                winLocBuf[0] to winLocBuf[1]
            }
            onOriginObserved?.invoke(originX, originY)

            val viewW = width.takeIf { it > 0 }?.toFloat() ?: 0f
            val viewH = height.takeIf { it > 0 }?.toFloat() ?: 0f

            // Translate from physical screen coordinates to overlay window-local canvas coordinates.
            // Eliminates vertical/horizontal drift when a fallback window sits below status bar / cutout.
            canvas.save()
            canvas.translate(-originX.toFloat(), -originY.toFloat())
            try {
            // 0. SkyDive-style temporary visual annotations (circle / box / arrow + callout pill)
            val currentAnnotations = annotations
            var hasActiveAnnotations = false
            if (currentAnnotations.isNotEmpty()) {
                for (ann in currentAnnotations) {
                    val remaining = ann.expiresAtMs - now
                    if (remaining <= 0L) continue
                    hasActiveAnnotations = true
                    val fade = when {
                        remaining < 450L -> (remaining / 450f).coerceIn(0f, 1f)
                        now - ann.createdAtMs < 160L -> ((now - ann.createdAtMs) / 160f).coerceIn(0.2f, 1f)
                        else -> 1f
                    }
                    val annColor = when (ann.colorKey) {
                        "emerald" -> cursorSuccessColor
                        "amber" -> cursorAmberColor
                        "red" -> cursorErrorRingColor
                        else -> cursorCyanColor
                    }
                    val cr = Color.red(annColor)
                    val cg = Color.green(annColor)
                    val cb = Color.blue(annColor)
                    annotationFillPaint.color = Color.argb((42f * fade).toInt().coerceIn(0, 80), cr, cg, cb)
                    annotationStrokePaint.color = Color.argb((235f * fade).toInt().coerceIn(0, 255), cr, cg, cb)
                    val labelAnchorX: Float
                    val labelAnchorY: Float
                    when (ann.style) {
                        "box" -> {
                            val halfW = ann.widthPx * 0.5f
                            val halfH = ann.heightPx * 0.5f
                            annotationRect.set(ann.px - halfW, ann.py - halfH, ann.px + halfW, ann.py + halfH)
                            val rad = 14f * density
                            canvas.drawRoundRect(annotationRect, rad, rad, annotationFillPaint)
                            canvas.drawRoundRect(annotationRect, rad, rad, annotationStrokePaint)
                            labelAnchorX = annotationRect.centerX()
                            labelAnchorY = annotationRect.top - 10f * density
                        }
                        "arrow" -> {
                            val sx = if (ann.endPx.isNaN()) ann.px - ann.widthPx * 0.6f else ann.endPx
                            val sy = if (ann.endPy.isNaN()) ann.py - ann.heightPx * 0.5f else ann.endPy
                            canvas.drawLine(sx, sy, ann.px, ann.py, annotationStrokePaint)
                            val angle = kotlin.math.atan2((ann.py - sy).toDouble(), (ann.px - sx).toDouble())
                            val headLen = 14f * density
                            val wing = 0.52
                            annotationArrowHeadPath.reset()
                            annotationArrowHeadPath.moveTo(ann.px, ann.py)
                            annotationArrowHeadPath.lineTo(
                                (ann.px - headLen * kotlin.math.cos(angle - wing)).toFloat(),
                                (ann.py - headLen * kotlin.math.sin(angle - wing)).toFloat(),
                            )
                            annotationArrowHeadPath.lineTo(
                                (ann.px - headLen * kotlin.math.cos(angle + wing)).toFloat(),
                                (ann.py - headLen * kotlin.math.sin(angle + wing)).toFloat(),
                            )
                            annotationArrowHeadPath.close()
                            annotationFillPaint.color = Color.argb((235f * fade).toInt().coerceIn(0, 255), cr, cg, cb)
                            canvas.drawPath(annotationArrowHeadPath, annotationFillPaint)
                            labelAnchorX = sx
                            labelAnchorY = sy - 10f * density
                        }
                        else -> {
                            val radius = (maxOf(ann.widthPx, ann.heightPx) * 0.5f).coerceAtLeast(24f * density)
                            canvas.drawCircle(ann.px, ann.py, radius, annotationFillPaint)
                            canvas.drawCircle(ann.px, ann.py, radius, annotationStrokePaint)
                            labelAnchorX = ann.px
                            labelAnchorY = ann.py - radius - 10f * density
                        }
                    }
                    if (ann.label.isNotBlank()) {
                        val textW = pillTextPaint.measureText(ann.label)
                        val padH = 9f * density
                        val pillW = textW + padH * 2f
                        val pillH = 22f * density
                        val maxW = if (viewW > 0f) originX + viewW else (labelAnchorX + pillW)
                        val minX = originX + 8f * density
                        val minY = originY + 8f * density
                        val lx = (labelAnchorX - pillW * 0.5f).coerceIn(minX, (maxW - pillW - 8f * density).coerceAtLeast(minX))
                        val ly = (labelAnchorY - pillH).coerceAtLeast(minY)
                        pillRect.set(lx, ly, lx + pillW, ly + pillH)
                        val corner = pillH * 0.5f
                        pillBgPaint.alpha = (232f * fade).toInt().coerceIn(0, 232)
                        pillBorderPaint.color = Color.argb((220f * fade).toInt().coerceIn(0, 220), cr, cg, cb)
                        canvas.drawRoundRect(pillRect, corner, corner, pillBgPaint)
                        canvas.drawRoundRect(pillRect, corner, corner, pillBorderPaint)
                        val fm = pillTextPaint.fontMetrics
                        val baseline = ly + (pillH - (fm.descent - fm.ascent)) * 0.5f - fm.ascent
                        pillTextPaint.alpha = (255f * fade).toInt().coerceIn(0, 255)
                        canvas.drawText(ann.label, lx + padH, baseline, pillTextPaint)
                        pillTextPaint.alpha = 255
                        pillBgPaint.alpha = 232
                        pillBorderPaint.color = Color.argb(215, 56, 189, 248)
                    }
                }
            }

            // 1. Fading luminous ribbon trail
            if (trailSnapshot.size >= 2) {
                for (i in 1 until trailSnapshot.size) {
                    val prev = trailSnapshot[i - 1]
                    val cur = trailSnapshot[i]
                    val ageFrac = 1f - ((now - cur.timeMs) / 480f).coerceIn(0f, 1f)
                    val idxFrac = i.toFloat() / trailSnapshot.size.toFloat()
                    val alpha = ((if (cur.drag) 190 else 120) * ageFrac * idxFrac).toInt().coerceIn(0, 220)
                    if (alpha > 4) {
                        trailPaint.color = if (cur.drag) {
                            Color.argb(alpha, 16, 185, 129)
                        } else {
                            Color.argb(alpha, 56, 189, 248)
                        }
                        trailPaint.strokeWidth = ((if (cur.drag) 6.0f else 3.6f) * density) * idxFrac.coerceAtLeast(0.35f)
                        canvas.drawLine(prev.x, prev.y, cur.x, cur.y, trailPaint)
                    }
                }
            }

            // 2. Soft tip aura during movement or active action so user always tracks the exact hotspot
            if (isMovingGlow || actionLabel.isNotBlank() || !isDimmed) {
                tipGlowPaint.color = if (isDragPressing) {
                    Color.argb(72, 16, 185, 129)
                } else {
                    Color.argb(if (isMovingGlow) 84 else 42, 56, 189, 248)
                }
                canvas.drawCircle(pointerX, pointerY, (if (isMovingGlow) 14f else 10f) * density, tipGlowPaint)
            }

            // 3. Tap / Double-tap expanding ripple rings
            if (rippleProgress in 0f..1f) {
                val p1 = rippleProgress
                val r1 = (8f + 28f * p1) * density
                ripplePaint.color = Color.argb(((1f - p1) * 235).toInt().coerceIn(0, 255), 56, 189, 248)
                canvas.drawCircle(rippleX, rippleY, r1, ripplePaint)

                if (isDoubleRipple && p1 > 0.24f) {
                    val p2 = ((p1 - 0.24f) / 0.76f).coerceIn(0f, 1f)
                    val r2 = (8f + 30f * p2) * density
                    ripplePaint.color = Color.argb(((1f - p2) * 230).toInt().coerceIn(0, 255), 16, 185, 129)
                    canvas.drawCircle(rippleX, rippleY, r2, ripplePaint)
                }
            }

            // 4. Long-press progressive hold ring centered at pointer tip
            if (holdProgress in 0f..1f) {
                val radius = 19f * density
                holdRect.set(pointerX - radius, pointerY - radius, pointerX + radius, pointerY + radius)
                canvas.drawArc(holdRect, -90f, holdProgress * 360f, false, holdArcPaint)
            }

            // 5. Active drag contact dot at exact finger position
            if (isDragPressing) {
                canvas.drawCircle(pointerX, pointerY, 9f * density, dragDotPaint)
            }

            // 6. SkyDive-inspired high-contrast desktop arrow pointer (tip locked strictly at pointerX, pointerY)
            // Subtle press scale pivots strictly around the exact touch hotspot so visual tip never drifts.
            val tapScale = when {
                isDragPressing -> 0.90f
                rippleProgress in 0f..0.38f -> 1f - 0.12f * kotlin.math.sin((rippleProgress / 0.38f) * kotlin.math.PI).toFloat()
                else -> 1f
            }
            val s = 26f * density
            canvas.save()
            if (tapScale != 1f) {
                canvas.scale(tapScale, tapScale, pointerX, pointerY)
            }
            buildArrowPath(arrowPath, pointerX + 1.4f * density, pointerY + 1.8f * density, s)
            canvas.drawPath(arrowPath, shadowPaint)

            buildArrowPath(arrowPath, pointerX, pointerY, s)
            canvas.drawPath(arrowPath, outerOutlinePaint)
            canvas.drawPath(arrowPath, fillPaint)
            canvas.drawPath(arrowPath, innerWhiteRimPaint)

            // Crisp emerald collar indicator inside the arrow body
            canvas.drawCircle(pointerX + s * 0.34f, pointerY + s * 0.50f, 2.8f * density, accentDotPaint)
            canvas.restore()

            // Mathematical hotspot anchor dot centered strictly at (pointerX, pointerY)
            hotspotRingPaint.color = if (isDragPressing) Color.rgb(16, 185, 129) else Color.rgb(14, 165, 233)
            canvas.drawCircle(pointerX, pointerY, 1.5f * density, hotspotCorePaint)
            canvas.drawCircle(pointerX, pointerY, 2.1f * density, hotspotRingPaint)

            // 7. Compact floating micro action pill next to cursor while executing
            val label = actionLabel
            if (label.isNotBlank()) {
                val textW = pillTextPaint.measureText(label)
                val padH = 9f * density
                val pillW = textW + padH * 2f
                val pillH = 22f * density
                val maxW = if (viewW > 0f) originX + viewW else (pointerX + pillW + 40f * density)
                val maxH = if (viewH > 0f) originY + viewH else (pointerY + pillH + 60f * density)
                val minX = originX + 8f * density
                val minY = originY + 8f * density
                var px = pointerX + s * 0.72f
                if (px + pillW + 8f * density > maxW) {
                    px = (pointerX - pillW - 8f * density).coerceAtLeast(minX)
                }
                var py = pointerY + s * 0.74f
                if (py + pillH + 8f * density > maxH) {
                    py = (pointerY - pillH - 8f * density).coerceAtLeast(minY)
                }
                pillRect.set(px, py, px + pillW, py + pillH)
                val corner = pillH * 0.5f
                canvas.drawRoundRect(pillRect, corner, corner, pillBgPaint)
                canvas.drawRoundRect(pillRect, corner, corner, pillBorderPaint)
                val fm = pillTextPaint.fontMetrics
                val baseline = py + (pillH - (fm.descent - fm.ascent)) * 0.5f - fm.ascent
                canvas.drawText(label, px + padH, baseline, pillTextPaint)
            }

            // 8. Calibration Debug Crosshair & Target Bounding Box (only when explicitly enabled)
            val hasDebugOverlay = now < debugOverlayExpiresAtMs && !debugTargetX.isNaN() && !debugTargetY.isNaN()
            if (hasDebugOverlay) {
                debugTargetRect?.let { tr ->
                    debugRectF.set(tr.left.toFloat(), tr.top.toFloat(), tr.right.toFloat(), tr.bottom.toFloat())
                    canvas.drawRect(debugRectF, debugBoxFillPaint)
                    canvas.drawRect(debugRectF, debugBoxPaint)
                }
                val arm = 22f * density
                canvas.drawLine(debugTargetX - arm, debugTargetY, debugTargetX + arm, debugTargetY, debugCrosshairPaint)
                canvas.drawLine(debugTargetX, debugTargetY - arm, debugTargetX, debugTargetY + arm, debugCrosshairPaint)
                canvas.drawCircle(debugTargetX, debugTargetY, 3.2f * density, debugDotPaint)
                if (debugTargetLabel.isNotBlank()) {
                    val textW = pillTextPaint.measureText(debugTargetLabel)
                    val padH = 7f * density
                    val pillW = textW + padH * 2f
                    val pillH = 20f * density
                    val maxW = if (viewW > 0f) originX + viewW else (debugTargetX + pillW)
                    val minX = originX + 8f * density
                    val minY = originY + 8f * density
                    val lx = (debugTargetX - pillW * 0.5f).coerceIn(minX, (maxW - pillW - 8f * density).coerceAtLeast(minX))
                    val ly = (debugTargetY - 30f * density - pillH).coerceAtLeast(minY)
                    pillRect.set(lx, ly, lx + pillW, ly + pillH)
                    canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, pillBgPaint)
                    canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, debugCrosshairPaint)
                    val fm = pillTextPaint.fontMetrics
                    val baseline = ly + (pillH - (fm.descent - fm.ascent)) * 0.5f - fm.ascent
                    canvas.drawText(debugTargetLabel, lx + padH, baseline, pillTextPaint)
                }
            }

            if (trailSnapshot.isNotEmpty() || hasActiveAnnotations || hasDebugOverlay) {
                postInvalidateOnAnimation()
            }
            } finally {
                canvas.restore()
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
        private const val TAG = "LiveCursorOverlay"
        private const val OVERLAY_WINDOW_TITLE = "AdamStudioAiCursor"
        const val MODE_NONE = "none"
        const val MODE_ACCESSIBILITY = "accessibility_overlay"
        const val MODE_APP_OVERLAY_FALLBACK = "application_overlay_fallback"

        internal val IDLE_DIM_DELAY_MS: Long
            get() = LiveConfigRegistry.tuning.cursorIdleDimDelayMs
        internal val IDLE_DIM_ALPHA: Float
            get() = LiveConfigRegistry.tuning.cursorIdleDimAlpha
        internal val FALLBACK_OVERLAY_ALPHA: Float
            get() = LiveConfigRegistry.tuning.cursorFallbackOverlayAlpha
        private val ACTION_LABEL_TIMEOUT_MS: Long
            get() = LiveConfigRegistry.tuning.cursorActionLabelTimeoutMs
        private val MAX_HISTORY_EVENTS: Int
            get() = LiveConfigRegistry.tuning.cursorMaxHistoryEvents
        private val MAX_ACTIVE_ANNOTATIONS: Int
            get() = LiveConfigRegistry.tuning.cursorMaxActiveAnnotations
    }
}
