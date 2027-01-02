package com.adamstudio.workspace.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveFailureKind
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Immutable snapshot of an indexed interactive node captured by [LiveDeviceControlService.dumpScreenElements].
 * Storing plain geometry + identity avoids retaining stale/recycled [AccessibilityNodeInfo] objects across frames.
 */
data class IndexedScreenNode(
    val index: Int,
    val text: String,
    val desc: String,
    val hint: String,
    val viewId: String,
    val className: String,
    val packageName: String,
    val windowType: String,
    val rect: Rect,
    val xNorm: Int,
    val yNorm: Int,
    val observedScreenW: Int,
    val observedScreenH: Int,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val enabled: Boolean,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val px: Int = rect.centerX(),
    val py: Int = rect.centerY(),
    val scrollAxis: String = "",
    val zone: String = "",
    val inWebView: Boolean = false,
    val isUriInput: Boolean = false,
) {
    val bestLabel: String
        get() = listOf(text, desc, hint, viewId).firstOrNull { it.isNotBlank() }.orEmpty()
}

/**
 * In-process bridge exposing the active [LiveDeviceControlService] instance safely
 * to [LiveDeviceActionExecutor] and Compose UI status indicators.
 */
enum class AccessibilityBridgeStatus {
    /** Toggle is on AND the AccessibilityService instance is actively bound in memory. */
    CONNECTED,

    /** Toggle still looks ON in Android Settings, but OS unbound/killed the service (common after updates/battery saver/HyperOS). */
    ENABLED_BUT_DISCONNECTED,

    /** Not enabled in Android Settings and not bound. */
    DISABLED,
}

data class LiveCoordinateLogEntry(
    val timestampMs: Long,
    val tool: String,
    val coordSpace: String,
    val rawPx: Int,
    val rawPy: Int,
    val finalPx: Int,
    val finalPy: Int,
    val snapped: Boolean,
    val dx: Int,
    val dy: Int,
    val tappedElement: String,
    val overlayMode: String,
    val overlayOriginX: Int,
    val overlayOriginY: Int,
    val orientation: String,
    val frameW: Int,
    val frameH: Int,
)

object LiveDeviceControlBridge {
    private val MAX_COORD_DEBUG_LOG: Int
        get() = LiveConfigRegistry.tuning.maxCoordDebugLog

    @Volatile
    internal var activeService: LiveDeviceControlService? = null

    @Volatile
    internal var onAccessibilityScreenPulse: (() -> Unit)? = null

    @Volatile
    internal var onUserManualTakeover: ((eventPackage: String) -> Unit)? = null

    private val uiMissionActive = java.util.concurrent.atomic.AtomicBoolean(false)
    private val aiGestureActiveUntilMs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastTakeoverNotifyMs = java.util.concurrent.atomic.AtomicLong(0L)

    fun setUiMissionActive(active: Boolean) {
        uiMissionActive.set(active)
        if (!active) {
            lastTakeoverNotifyMs.set(0L)
        }
    }

    fun isUiMissionActive(): Boolean = uiMissionActive.get()

    fun markAiGestureDispatch(
        graceWindowMs: Long = 650L,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val targetUntil = nowMs + graceWindowMs.coerceAtLeast(100L)
        while (true) {
            val prev = aiGestureActiveUntilMs.get()
            if (prev >= targetUntil) return
            if (aiGestureActiveUntilMs.compareAndSet(prev, targetUntil)) return
        }
    }

    internal fun resetAiGestureWindowForTest() {
        aiGestureActiveUntilMs.set(0L)
        lastTakeoverNotifyMs.set(0L)
        uiMissionActive.set(false)
    }

    fun isWithinAiGestureWindow(nowMs: Long = System.currentTimeMillis()): Boolean {
        return nowMs < aiGestureActiveUntilMs.get()
    }

    /**
     * Pure predicate determining whether an accessibility event represents a genuine human
     * touch/interaction that should immediately cancel an active autonomous UI mission.
     */
    internal fun shouldTriggerManualTakeover(
        missionActive: Boolean,
        eventType: Int,
        eventPackage: String,
        ownPackage: String,
        isSensitivePackage: Boolean,
        isWithinAiWindow: Boolean,
    ): Boolean {
        if (!missionActive) return false
        if (isWithinAiWindow) return false
        if (isSensitivePackage) return false
        if (eventPackage.isNotBlank() && ownPackage.isNotBlank() && eventPackage.equals(ownPackage, ignoreCase = true)) {
            return false
        }
        val isTouchStart = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
        return eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
            isTouchStart
    }

    internal fun notifyUserManualTakeover(eventPackage: String, nowMs: Long = System.currentTimeMillis()) {
        val prev = lastTakeoverNotifyMs.get()
        if (nowMs - prev < 500L) return
        if (!lastTakeoverNotifyMs.compareAndSet(prev, nowMs)) return
        onUserManualTakeover?.invoke(eventPackage)
    }

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _liveCursorEnabled = MutableStateFlow(true)
    val liveCursorEnabled: StateFlow<Boolean> = _liveCursorEnabled.asStateFlow()

    private val _liveSessionActive = MutableStateFlow(false)
    val liveSessionActive: StateFlow<Boolean> = _liveSessionActive.asStateFlow()

    private val _cursorOverlayAttached = MutableStateFlow(false)
    val cursorOverlayAttached: StateFlow<Boolean> = _cursorOverlayAttached.asStateFlow()

    private val _cursorOverlayMode = MutableStateFlow(LiveCursorOverlayController.MODE_NONE)
    val cursorOverlayMode: StateFlow<String> = _cursorOverlayMode.asStateFlow()

    private val _cursorOverlayError = MutableStateFlow<String?>(null)
    val cursorOverlayError: StateFlow<String?> = _cursorOverlayError.asStateFlow()

    private val _cursorOverlayOriginPx = MutableStateFlow("0,0")
    val cursorOverlayOriginPx: StateFlow<String> = _cursorOverlayOriginPx.asStateFlow()

    private val _debugCrosshairEnabled = MutableStateFlow(false)
    val debugCrosshairEnabled: StateFlow<Boolean> = _debugCrosshairEnabled.asStateFlow()

    private val _coordinateDebugLog = MutableStateFlow<List<LiveCoordinateLogEntry>>(emptyList())
    val coordinateDebugLog: StateFlow<List<LiveCoordinateLogEntry>> = _coordinateDebugLog.asStateFlow()

    @Volatile
    internal var fallbackAppContext: Context? = null

    internal fun setService(service: LiveDeviceControlService?) {
        activeService = service
        _isConnected.value = service != null
        if (service == null) {
            updateCursorOverlayDiagnostic(
                attached = false,
                mode = LiveCursorOverlayController.MODE_NONE,
                error = null,
            )
            updateCursorOverlayOrigin(0, 0)
        } else {
            service.cursorOverlayController?.debugCrosshairEnabled = _debugCrosshairEnabled.value
        }
    }

    internal fun updateCursorOverlayDiagnostic(attached: Boolean, mode: String, error: String?) {
        _cursorOverlayAttached.value = attached
        _cursorOverlayMode.value = mode
        _cursorOverlayError.value = error
    }

    internal fun updateCursorOverlayOrigin(originX: Int, originY: Int) {
        _cursorOverlayOriginPx.value = "$originX,$originY"
    }

    fun setDebugCrosshairEnabled(enabled: Boolean) {
        _debugCrosshairEnabled.value = enabled
        activeService?.cursorOverlayController?.debugCrosshairEnabled = enabled
    }

    fun recordCoordinateLog(entry: LiveCoordinateLogEntry) {
        val current = _coordinateDebugLog.value
        val updated = buildList(minOf(current.size + 1, MAX_COORD_DEBUG_LOG)) {
            add(entry)
            for (i in 0 until minOf(current.size, MAX_COORD_DEBUG_LOG - 1)) {
                add(current[i])
            }
        }
        _coordinateDebugLog.value = updated
    }

    fun clearCoordinateDebugLog() {
        _coordinateDebugLog.value = emptyList()
    }

    fun recalibrateCursorAndDisplay(): String {
        val svc = activeService
        if (svc == null) {
            updateCursorOverlayOrigin(0, 0)
            return "0,0"
        }
        return svc.recalibrateDisplayAndClearCache()
    }

    fun updateCursorOverlayState(enabled: Boolean, sessionActive: Boolean) {
        _liveCursorEnabled.value = enabled
        _liveSessionActive.value = sessionActive
        val svc = activeService
        if (svc == null) {
            updateCursorOverlayDiagnostic(
                attached = false,
                mode = LiveCursorOverlayController.MODE_NONE,
                error = null,
            )
            return
        }
        svc.cursorOverlayController?.debugCrosshairEnabled = _debugCrosshairEnabled.value
        svc.cursorOverlayController?.setState(enabled, sessionActive)
    }

    /**
     * Checks whether Android's secure setting lists our AccessibilityService enabled,
     * handling both full (`pkg/pkg.Class`) and shortened (`pkg/.Class`) flattened names.
     */
    fun isAccessibilitySettingEnabled(context: Context): Boolean {
        return runCatching {
            val expected = ComponentName(context.packageName, LiveDeviceControlService::class.java.name)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            matchesEnabledServicesString(enabled, expected)
        }.getOrDefault(false)
    }

    internal fun matchesEnabledServicesString(rawEnabledList: String, expected: ComponentName): Boolean {
        if (rawEnabledList.isBlank()) return false
        return rawEnabledList.split(':').any { entry ->
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) return@any false
            val parsed = ComponentName.unflattenFromString(trimmed)
            parsed != null && parsed == expected
        }
    }

    fun getAccessibilityStatus(context: Context): AccessibilityBridgeStatus = when {
        activeService != null -> AccessibilityBridgeStatus.CONNECTED
        isAccessibilitySettingEnabled(context) -> AccessibilityBridgeStatus.ENABLED_BUT_DISCONNECTED
        else -> AccessibilityBridgeStatus.DISABLED
    }

    /**
     * Returns true ONLY when the AccessibilityService is actively bound and ready to execute actions.
     * Prevents misleading "Kontrol ON" UI when Android/OEM killed the service binding while leaving the toggle ON.
     */
    fun isAccessibilityEnabled(context: Context): Boolean =
        getAccessibilityStatus(context) == AccessibilityBridgeStatus.CONNECTED

    fun buildAccessibilitySettingsIntent(): Intent {
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

/**
 * Android AccessibilityService powering user-initiated Gemini Live device control.
 *
 * Implements an observe-first multi-window UI indexer (skipping Adam Studio's own floating
 * overlay), rich semantic node metadata, deterministic index caching (`tap_node` / `type_text`),
 * long-press/double-tap/drag/smart-scroll gestures, clipboard-paste fallback, IME keys,
 * and extended Android global actions.
 *
 * Only executes actions explicitly requested during an active Live session; does nothing
 * passively in the background. Intended for personal/sideload use.
 */
open class LiveDeviceControlService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lastIndexedNodes = ConcurrentHashMap<Int, IndexedScreenNode>()

    @Volatile
    private var _cursorOverlayController: LiveCursorOverlayController? = null

    internal val cursorOverlayController: LiveCursorOverlayController?
        get() {
            val existing = _cursorOverlayController
            if (existing != null) {
                val hasBaseContext = runCatching { baseContext != null }.getOrDefault(false)
                if (hasBaseContext && !existing.isUsingAccessibilityServiceContext()) {
                    existing.rebindContext(this, isAccessibilityService = true)
                }
                return existing
            }
            val hasBaseContext = runCatching { baseContext != null }.getOrDefault(false)
            val ctx: Context? = if (hasBaseContext) this else LiveDeviceControlBridge.fallbackAppContext
            return ctx?.let {
                LiveCursorOverlayController(
                    context = it,
                    isAccessibilityServiceContext = hasBaseContext,
                ).also { created ->
                    bindCursorStatusCallback(created)
                    _cursorOverlayController = created
                }
            }
        }

    private fun bindCursorStatusCallback(controller: LiveCursorOverlayController) {
        controller.debugCrosshairEnabled = LiveDeviceControlBridge.debugCrosshairEnabled.value
        controller.onOverlayStatusChanged = { attached, mode, error ->
            if (LiveDeviceControlBridge.activeService === this || LiveDeviceControlBridge.activeService == null) {
                LiveDeviceControlBridge.updateCursorOverlayDiagnostic(attached, mode, error)
            }
        }
        controller.onOverlayOriginChanged = { ox, oy ->
            if (LiveDeviceControlBridge.activeService === this || LiveDeviceControlBridge.activeService == null) {
                LiveDeviceControlBridge.updateCursorOverlayOrigin(ox, oy)
            }
        }
    }

    open fun recalibrateDisplayAndClearCache(): String {
        lastIndexedNodes.clear()
        clearStandbySnapshot()
        lastScreenshotFrameW = 0
        lastScreenshotFrameH = 0
        clearMissionFrameDimensionsOverride()
        val origin = cursorOverlayController?.recalibrate() ?: (0 to 0)
        LiveDeviceControlBridge.updateCursorOverlayOrigin(origin.first, origin.second)
        return "${origin.first},${origin.second}"
    }

    internal fun seedIndexedNodesForTest(nodes: List<IndexedScreenNode>) {
        lastIndexedNodes.clear()
        nodes.forEach { lastIndexedNodes[it.index] = it }
    }

    private val screenshotExecutorLock = Any()
    @Volatile
    private var screenshotExecutor: ExecutorService? = null

    internal fun getScreenshotExecutor(): ExecutorService {
        val current = screenshotExecutor
        if (current != null && !current.isShutdown) return current
        return synchronized(screenshotExecutorLock) {
            val again = screenshotExecutor
            if (again != null && !again.isShutdown) {
                again
            } else {
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "live-screenshot-worker").apply { isDaemon = true }
                }.also { screenshotExecutor = it }
            }
        }
    }

    private fun shutdownScreenshotExecutor() {
        synchronized(screenshotExecutorLock) {
            runCatching { screenshotExecutor?.shutdownNow() }
            screenshotExecutor = null
        }
    }

    @Volatile
    private var lastObservedPackage: String = ""

    @Volatile
    private var lastScreenshotFrameW: Int = 0

    @Volatile
    private var lastScreenshotFrameH: Int = 0

    @Volatile
    private var missionFrameOverrideW: Int = 0

    @Volatile
    private var missionFrameOverrideH: Int = 0

    internal open fun setMissionFrameDimensionsOverride(widthPx: Int, heightPx: Int) {
        if (widthPx > 0 && heightPx > 0) {
            missionFrameOverrideW = widthPx
            missionFrameOverrideH = heightPx
        } else {
            missionFrameOverrideW = 0
            missionFrameOverrideH = 0
        }
    }

    internal open fun clearMissionFrameDimensionsOverride() {
        missionFrameOverrideW = 0
        missionFrameOverrideH = 0
    }

    data class StandbyScreenSnapshot(
        val packageName: String,
        val nodes: List<IndexedScreenNode>,
        val capturedAtMs: Long,
    )

    @Volatile
    private var latestStandbySnapshot: StandbyScreenSnapshot? = null

    fun getStandbySnapshot(): StandbyScreenSnapshot? = latestStandbySnapshot

    internal fun updateStandbySnapshot(packageName: String, nodes: List<IndexedScreenNode>, capturedAtMs: Long = System.currentTimeMillis()) {
        if (packageName.isBlank() || com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(packageName)) {
            latestStandbySnapshot = null
            return
        }
        latestStandbySnapshot = StandbyScreenSnapshot(
            packageName = packageName,
            nodes = nodes,
            capturedAtMs = capturedAtMs,
        )
        lastObservedPackage = packageName
    }

    internal fun clearStandbySnapshot() {
        latestStandbySnapshot = null
    }

    private val lastFrameTriggerMs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastWatcherPulseMs = java.util.concurrent.atomic.AtomicLong(0L)

    override fun onServiceConnected() {
        super.onServiceConnected()
        LiveDeviceControlBridge.fallbackAppContext = runCatching { applicationContext }.getOrNull() ?: this
        LiveDeviceControlBridge.setService(this)
        val controller = _cursorOverlayController?.also {
            bindCursorStatusCallback(it)
            it.rebindContext(this, isAccessibilityService = true)
        } ?: LiveCursorOverlayController(
            context = this,
            isAccessibilityServiceContext = true,
        ).also {
            bindCursorStatusCallback(it)
            _cursorOverlayController = it
        }
        controller.setState(
            enabled = LiveDeviceControlBridge.liveCursorEnabled.value,
            liveSessionActive = LiveDeviceControlBridge.liveSessionActive.value,
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Zero passive recording or keylogging: only run while screen share, watch rule, or active UI mission is running.
        if (event == null) return
        val type = event.eventType
        val eventPkg = event.packageName?.toString().orEmpty()
        val isSensitive = eventPkg.isNotBlank() &&
            com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(eventPkg)

        // Instant manual takeover: if user physically taps/scrolls/touches outside AI gesture grace window, yield immediately.
        val ownPkg = runCatching { packageName }.getOrNull()
            ?: LiveDeviceControlBridge.fallbackAppContext?.packageName
            .orEmpty()
        if (LiveDeviceControlBridge.shouldTriggerManualTakeover(
                missionActive = LiveDeviceControlBridge.isUiMissionActive(),
                eventType = type,
                eventPackage = eventPkg,
                ownPackage = ownPkg,
                isSensitivePackage = isSensitive,
                isWithinAiWindow = LiveDeviceControlBridge.isWithinAiGestureWindow(),
            )
        ) {
            LiveDeviceControlBridge.notifyUserManualTakeover(eventPkg)
            return
        }

        val sharingActive = LiveScreenShareBridge.isScreenSharing.value
        val watcherCallback = LiveDeviceControlBridge.onAccessibilityScreenPulse
        if (!sharingActive && watcherCallback == null) return

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (eventPkg.isNotBlank()) {
                val primaryPkg = if (isSensitive) eventPkg else currentPrimaryAppPackage()
                val shouldPause = resolveEffectivePrivacyPause(
                    eventPackage = eventPkg,
                    eventIsSensitive = isSensitive,
                    primaryAppPackage = primaryPkg,
                    primaryAppIsSensitive = com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(primaryPkg),
                    ownPackage = ownPkg,
                    currentlyPaused = LiveScreenShareBridge.isPrivacyPaused.value,
                )
                if (sharingActive) {
                    LiveScreenShareBridge.setPrivacyPaused(shouldPause)
                }
                if (shouldPause) return
            }
        }
        if (LiveScreenShareBridge.isPrivacyPaused.value) return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (sharingActive) {
            val minGapMs = if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) 60L else 120L
            val prev = lastFrameTriggerMs.get()
            if (now - prev >= minGapMs && lastFrameTriggerMs.compareAndSet(prev, now)) {
                LiveScreenShareBridge.requestImmediateFrame()
            }
        }
        if (watcherCallback != null) {
            val minWatchGapMs = if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) 60L else 140L
            val prevWatch = lastWatcherPulseMs.get()
            if (now - prevWatch >= minWatchGapMs && lastWatcherPulseMs.compareAndSet(prevWatch, now)) {
                watcherCallback.invoke()
            }
        }
    }

    override fun onInterrupt() {
        // Nothing queued passively.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _cursorOverlayController?.destroy()
        shutdownScreenshotExecutor()
        lastIndexedNodes.clear()
        clearStandbySnapshot()
        clearMissionFrameDimensionsOverride()
        LiveDeviceControlBridge.setService(null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        _cursorOverlayController?.destroy()
        _cursorOverlayController = null
        shutdownScreenshotExecutor()
        lastIndexedNodes.clear()
        clearStandbySnapshot()
        clearMissionFrameDimensionsOverride()
        LiveDeviceControlBridge.setService(null)
        super.onDestroy()
    }

    open fun getSnapshotNode(index: Int): IndexedScreenNode? = lastIndexedNodes[index]

    open fun getSnapshotNodes(): List<IndexedScreenNode> = lastIndexedNodes.values.sortedBy { it.index }

    open fun showScreenAnnotation(
        style: String,
        px: Double? = null,
        py: Double? = null,
        xNorm: Double? = null,
        yNorm: Double? = null,
        widthPx: Double? = null,
        heightPx: Double? = null,
        endPx: Double? = null,
        endPy: Double? = null,
        coordSpace: String? = null,
        label: String = "",
        colorKey: String = "sky",
        durationMs: Long = 3_200L,
        target: String? = null,
        index: Int? = null,
    ): JSONObject {
        val cleanStyle = style.trim().lowercase()
        val controller = cursorOverlayController
            ?: return JSONObject().put("ok", false).put("error", "Overlay kursor belum tersedia.")
        if (cleanStyle == "clear" || cleanStyle == "none") {
            controller.clearAnnotations()
            return JSONObject().put("ok", true).put("cleared", true)
        }

        val metrics = resolveActiveDisplayMetrics()
        val screenW = metrics.widthPx.coerceAtLeast(320)
        val screenH = metrics.heightPx.coerceAtLeast(320)
        val (frameW, frameH) = activeFrameDimensions()
        val origin = controller.getOverlayOriginPx()
        val explicitSpace = LiveGeometryGuard.parseCoordSpace(coordSpace)

        fun resolveArrowEndpoint(defaultSpace: LiveGeometryGuard.CoordSpace): Triple<Float, Float, JSONObject?> {
            if (endPx == null || endPx.isNaN() || endPy == null || endPy.isNaN()) {
                return Triple(Float.NaN, Float.NaN, null)
            }
            val endResolved = LiveGeometryGuard.resolvePointToPixel(
                px = endPx,
                py = endPy,
                coordSpaceRaw = explicitSpace?.wireName ?: defaultSpace.wireName,
                screenW = screenW,
                screenH = screenH,
                frameW = frameW,
                frameH = frameH,
            ) ?: return Triple(Float.NaN, Float.NaN, null)
            if (endResolved.frameOrientationMismatch) {
                return Triple(
                    Float.NaN,
                    Float.NaN,
                    JSONObject()
                        .put("ok", false)
                        .put("orientationMismatch", true)
                        .put(
                            "error",
                            "Orientasi frame tangkapan (${frameW}x$frameH) tidak cocok dengan orientasi layar aktif (${screenW}x$screenH). Re-observe layar terlebih dahulu.",
                        ),
                )
            }
            if (endResolved.frameDimensionsMissing) {
                return Triple(
                    Float.NaN,
                    Float.NaN,
                    JSONObject()
                        .put("ok", false)
                        .put("frameDimensionsMissing", true)
                        .put("coordSpaceUsed", endResolved.coordSpace.wireName)
                        .put(
                            "error",
                            "Dimensi frame tangkapan belum tersedia untuk coord_space='frame_pixel'. Gunakan target/index atau x/y ternormalisasi (0..1000, coord_space='normalized').",
                        ),
                )
            }
            return Triple(endResolved.px.toFloat(), endResolved.py.toFloat(), null)
        }

        fun resolveAnnotationSize(
            defaultWidth: Double,
            defaultHeight: Double,
            sizeSpace: LiveGeometryGuard.CoordSpace,
        ): Triple<Float, Float, JSONObject?> {
            val validW = widthPx?.takeIf { !it.isNaN() && it > 0.0 }
            val validH = heightPx?.takeIf { !it.isNaN() && it > 0.0 }
            if (validW == null && validH == null) {
                return Triple(defaultWidth.toFloat(), defaultHeight.toFloat(), null)
            }
            if (sizeSpace == LiveGeometryGuard.CoordSpace.FRAME_PIXEL && (frameW <= 0 || frameH <= 0)) {
                return Triple(
                    Float.NaN,
                    Float.NaN,
                    JSONObject()
                        .put("ok", false)
                        .put("frameDimensionsMissing", true)
                        .put("coordSpaceUsed", sizeSpace.wireName)
                        .put(
                            "error",
                            "Dimensi frame tangkapan belum tersedia untuk width_px/height_px dengan coord_space='frame_pixel'. Gunakan target/index atau coord_space='normalized'.",
                        ),
                )
            }
            val rawW = validW ?: validH ?: defaultWidth
            val rawH = validH ?: rawW
            val (scaledW, scaledH) = LiveGeometryGuard.resolveSizeToPixel(
                width = rawW,
                height = rawH,
                coordSpace = sizeSpace,
                screenW = screenW,
                screenH = screenH,
                frameW = frameW,
                frameH = frameH,
            )
            return Triple(scaledW, scaledH, null)
        }

        fun emitAnnotationResult(
            centerPx: Float,
            centerPy: Float,
            annW: Float,
            annH: Float,
            endX: Float,
            endY: Float,
            coordSpaceUsed: String,
            effectiveLabel: String,
            targetResolved: String? = null,
            warning: String? = null,
        ): JSONObject {
            val ann = controller.showAnnotation(
                styleRaw = cleanStyle,
                px = centerPx,
                py = centerPy,
                widthPx = annW,
                heightPx = annH,
                endPx = endX,
                endPy = endY,
                label = effectiveLabel,
                colorKey = colorKey,
                durationMs = durationMs,
            ) ?: return JSONObject()
                .put("ok", false)
                .put("error", "Gaya anotasi '$style' tidak dikenal. Gunakan circle, box, arrow, atau clear.")
            val roundedPx = ann.px.roundToInt()
            val roundedPy = ann.py.roundToInt()
            val elementLabel = targetResolved?.takeIf { it.isNotBlank() }
                ?: effectiveLabel.takeIf { it.isNotBlank() }
                ?: findBestNodeAtPixel(roundedPx, roundedPy)
            LiveDeviceControlBridge.recordCoordinateLog(
                LiveCoordinateLogEntry(
                    timestampMs = System.currentTimeMillis(),
                    tool = "highlight_screen_area",
                    coordSpace = coordSpaceUsed,
                    rawPx = roundedPx,
                    rawPy = roundedPy,
                    finalPx = roundedPx,
                    finalPy = roundedPy,
                    snapped = targetResolved != null && targetResolved != "cursor",
                    dx = 0,
                    dy = 0,
                    tappedElement = elementLabel,
                    overlayMode = LiveDeviceControlBridge.cursorOverlayMode.value,
                    overlayOriginX = origin.first,
                    overlayOriginY = origin.second,
                    orientation = metrics.orientation,
                    frameW = frameW,
                    frameH = frameH,
                ),
            )
            return JSONObject()
                .put("ok", true)
                .put("annotationId", ann.id)
                .put("style", ann.style)
                .put("px", roundedPx)
                .put("py", roundedPy)
                .put("widthPx", annW.roundToInt())
                .put("heightPx", annH.roundToInt())
                .put("coordSpaceUsed", coordSpaceUsed)
                .put("screenWidthPx", screenW)
                .put("screenHeightPx", screenH)
                .put("frameWidthPx", frameW)
                .put("frameHeightPx", frameH)
                .put("orientation", metrics.orientation)
                .put("overlayOriginPx", "${origin.first},${origin.second}")
                .apply {
                    if (!endX.isNaN() && !endY.isNaN()) {
                        put("endPx", endX.roundToInt())
                        put("endPy", endY.roundToInt())
                    }
                    if (!targetResolved.isNullOrBlank()) put("targetResolved", targetResolved)
                    if (!warning.isNullOrBlank()) put("coordSpaceWarning", warning)
                }
                .put("label", ann.label)
                .put("color", ann.colorKey)
                .put("durationMs", (ann.expiresAtMs - ann.createdAtMs).coerceAtLeast(0L))
        }

        val cleanTarget = target?.trim().orEmpty()
        val lowerTarget = cleanTarget.lowercase()
        // 1) Deterministic cursor highlight
        if (lowerTarget in setOf("cursor", "kursor", "pointer", "live_cursor")) {
            val endSpace = explicitSpace ?: LiveGeometryGuard.CoordSpace.PIXEL
            val (resolvedEndPx, resolvedEndPy, endErr) = resolveArrowEndpoint(endSpace)
            if (endErr != null) return endErr
            val (annW, annH, sizeErr) = resolveAnnotationSize(160.0, 160.0, explicitSpace ?: LiveGeometryGuard.CoordSpace.PIXEL)
            if (sizeErr != null) return sizeErr
            val (cx, cy) = controller.getCurrentCursorPositionPx()
            return emitAnnotationResult(
                centerPx = cx.toFloat(),
                centerPy = cy.toFloat(),
                annW = annW,
                annH = annH,
                endX = resolvedEndPx,
                endY = resolvedEndPy,
                coordSpaceUsed = "cursor",
                effectiveLabel = label,
                targetResolved = "cursor",
            )
        }

        // 2) Deterministic Accessibility node index lookup
        if (index != null) {
            val node = getSnapshotNode(index)
                ?: return JSONObject()
                    .put("ok", false)
                    .put("error", "Index $index tidak ditemukan di snapshot layar terakhir. Panggil observe_screen terlebih dahulu.")
            if (node.observedScreenW > 0 && node.observedScreenH > 0 &&
                LiveGeometryGuard.isFrameOrientationMismatched(node.observedScreenW, node.observedScreenH, screenW, screenH)
            ) {
                return JSONObject()
                    .put("ok", false)
                    .put("orientationMismatch", true)
                    .put(
                        "error",
                        "Orientasi snapshot node (${node.observedScreenW}x${node.observedScreenH}) tidak cocok dengan layar aktif (${screenW}x$screenH). Panggil observe_screen ulang.",
                    )
            }
            val endSpace = explicitSpace ?: LiveGeometryGuard.CoordSpace.PIXEL
            val (resolvedEndPx, resolvedEndPy, endErr) = resolveArrowEndpoint(endSpace)
            if (endErr != null) return endErr
            val padPx = 16.0
            val defaultW = (node.rect.width().coerceAtLeast(48) + padPx * 2.0)
            val defaultH = (node.rect.height().coerceAtLeast(48) + padPx * 2.0)
            val (annW, annH, sizeErr) = resolveAnnotationSize(defaultW, defaultH, explicitSpace ?: LiveGeometryGuard.CoordSpace.PIXEL)
            if (sizeErr != null) return sizeErr
            val resolvedLabel = label.ifBlank { node.bestLabel }
            return emitAnnotationResult(
                centerPx = node.rect.centerX().coerceIn(0, screenW - 1).toFloat(),
                centerPy = node.rect.centerY().coerceIn(0, screenH - 1).toFloat(),
                annW = annW,
                annH = annH,
                endX = resolvedEndPx,
                endY = resolvedEndPy,
                coordSpaceUsed = "node_index",
                effectiveLabel = resolvedLabel,
                targetResolved = node.bestLabel.ifBlank { "#$index" },
            )
        }

        // 3) Deterministic element/app label lookup when target is specified (e.g. target="Roblox")
        if (cleanTarget.isNotEmpty()) {
            val matchedPeek = peekBestMatchingNodeInfo(cleanTarget)
            val matchedRect: Rect?
            val matchedLabel: String
            var matchedScreenW = 0
            var matchedScreenH = 0
            if (matchedPeek?.rect != null && matchedPeek.rect.width() > 0 && matchedPeek.rect.height() > 0) {
                matchedRect = matchedPeek.rect
                matchedLabel = matchedPeek.label.ifBlank { cleanTarget }
                matchedScreenW = matchedPeek.screenW
                matchedScreenH = matchedPeek.screenH
            } else {
                val bestNode = getSnapshotNodes()
                    .filter { it.rect.width() > 0 && it.rect.height() > 0 }
                    .map { node ->
                        node to LiveElementMatcher.scoreCandidate(
                            query = cleanTarget,
                            text = node.text,
                            desc = node.desc,
                            hint = node.hint,
                            viewId = node.viewId,
                            clickable = node.clickable,
                            editable = node.editable,
                            rect = node.rect,
                            screenW = screenW,
                            screenH = screenH,
                            zone = node.zone,
                            inWebView = node.inWebView,
                        )
                    }
                    .filter { it.second >= 70 }
                    .maxByOrNull { it.second }
                    ?.first
                matchedRect = bestNode?.rect
                matchedLabel = bestNode?.bestLabel.orEmpty().ifBlank { cleanTarget }
                matchedScreenW = bestNode?.observedScreenW ?: 0
                matchedScreenH = bestNode?.observedScreenH ?: 0
            }
            if (matchedRect != null) {
                if (matchedScreenW > 0 && matchedScreenH > 0 &&
                    LiveGeometryGuard.isFrameOrientationMismatched(matchedScreenW, matchedScreenH, screenW, screenH)
                ) {
                    return JSONObject()
                        .put("ok", false)
                        .put("orientationMismatch", true)
                        .put(
                            "error",
                            "Orientasi snapshot elemen '$matchedLabel' (${matchedScreenW}x$matchedScreenH) tidak cocok dengan layar aktif (${screenW}x$screenH). Panggil observe_screen ulang.",
                        )
                }
                val endSpace = explicitSpace ?: LiveGeometryGuard.CoordSpace.PIXEL
                val (resolvedEndPx, resolvedEndPy, endErr) = resolveArrowEndpoint(endSpace)
                if (endErr != null) return endErr
                val padPx = 16.0
                val defaultW = (matchedRect.width().coerceAtLeast(48) + padPx * 2.0)
                val defaultH = (matchedRect.height().coerceAtLeast(48) + padPx * 2.0)
                val (annW, annH, sizeErr) = resolveAnnotationSize(defaultW, defaultH, explicitSpace ?: LiveGeometryGuard.CoordSpace.PIXEL)
                if (sizeErr != null) return sizeErr
                return emitAnnotationResult(
                    centerPx = matchedRect.centerX().coerceIn(0, screenW - 1).toFloat(),
                    centerPy = matchedRect.centerY().coerceIn(0, screenH - 1).toFloat(),
                    annW = annW,
                    annH = annH,
                    endX = resolvedEndPx,
                    endY = resolvedEndPy,
                    coordSpaceUsed = "node_target",
                    effectiveLabel = label.ifBlank { matchedLabel },
                    targetResolved = matchedLabel,
                )
            }
            val hasFallbackCoords = (xNorm != null && !xNorm.isNaN() && yNorm != null && !yNorm.isNaN()) ||
                (px != null && !px.isNaN() && py != null && !py.isNaN())
            if (!hasFallbackCoords) {
                return JSONObject()
                    .put("ok", false)
                    .put("error", "Elemen target '$cleanTarget' tidak ditemukan di layar aktif. Panggil observe_screen atau kirim koordinat x/y (0..1000, coord_space='normalized').")
            }
        }

        // 4) Explicit coordinate annotation (unified canonical resolver)
        val resolved = LiveGeometryGuard.resolvePointToPixel(
            x = xNorm,
            y = yNorm,
            px = px,
            py = py,
            coordSpaceRaw = coordSpace,
            screenW = screenW,
            screenH = screenH,
            frameW = frameW,
            frameH = frameH,
        ) ?: return JSONObject()
            .put("ok", false)
            .put("error", "Koordinat anotasi tidak valid. Kirim target/index, x/y (0–1000), atau px/py.")
        if (resolved.frameOrientationMismatch) {
            return JSONObject()
                .put("ok", false)
                .put("orientationMismatch", true)
                .put(
                    "error",
                    "Orientasi frame tangkapan (${frameW}x$frameH) tidak cocok dengan orientasi layar aktif (${screenW}x$screenH). Re-observe layar terlebih dahulu.",
                )
        }
        if (resolved.frameDimensionsMissing) {
            return JSONObject()
                .put("ok", false)
                .put("frameDimensionsMissing", true)
                .put("coordSpaceUsed", resolved.coordSpace.wireName)
                .put(
                    "error",
                    "Dimensi frame tangkapan belum tersedia untuk coord_space='frame_pixel'. Gunakan target/index atau x/y ternormalisasi (0..1000, coord_space='normalized').",
                )
        }
        val (resolvedEndPx, resolvedEndPy, endErr) = resolveArrowEndpoint(resolved.coordSpace)
        if (endErr != null) return endErr
        val (annW, annH, sizeErr) = resolveAnnotationSize(180.0, 180.0, resolved.coordSpace)
        if (sizeErr != null) return sizeErr
        val warning = if (
            resolved.coordSpace == LiveGeometryGuard.CoordSpace.PIXEL &&
            explicitSpace != LiveGeometryGuard.CoordSpace.PIXEL &&
            px != null && py != null &&
            LiveGeometryGuard.isLikelyNormalizedCoordPassedAsPixel(resolved.px, resolved.py, screenW, screenH)
        ) {
            "Koordinat (${resolved.px},${resolved.py}) tampak seperti nilai normalized (0..1000) yang dikirim ke px/py tanpa coord_space='normalized'. Jika posisi meleset, kirim ulang memakai x/y (0..1000, coord_space='normalized') atau target/index."
        } else {
            null
        }
        return emitAnnotationResult(
            centerPx = resolved.px.toFloat(),
            centerPy = resolved.py.toFloat(),
            annW = annW,
            annH = annH,
            endX = resolvedEndPx,
            endY = resolvedEndPy,
            coordSpaceUsed = resolved.coordSpace.wireName,
            effectiveLabel = label,
            warning = warning,
        )
    }

    open fun clearScreenAnnotations() {
        cursorOverlayController?.clearAnnotations()
    }

    open fun showCursorStatusLabel(label: String) {
        cursorOverlayController?.showTransientStatusLabel(label)
    }

    protected open fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics {
        val ctx = runCatching { baseContext }.getOrNull() ?: LiveDeviceControlBridge.fallbackAppContext
        return if (ctx != null) {
            LiveDisplayGeometry.resolveRealDisplayMetrics(ctx)
        } else {
            LiveDisplayGeometry.RealDisplayMetrics(
                widthPx = LiveConfigRegistry.tuning.defaultDisplayWidthPx,
                heightPx = LiveConfigRegistry.tuning.defaultDisplayHeightPx,
                densityDpi = 420,
                rotationDegrees = 0,
                orientation = LiveDisplayGeometry.ORIENTATION_PORTRAIT,
            )
        }
    }

    protected open fun activeFrameDimensions(): Pair<Int, Int> {
        if (missionFrameOverrideW > 0 && missionFrameOverrideH > 0) {
            return missionFrameOverrideW to missionFrameOverrideH
        }
        if (LiveScreenShareBridge.isScreenSharing.value) {
            val bridgeGeo = LiveScreenShareBridge.getActiveCaptureGeometry()
            if (bridgeGeo.frameWidthPx > 0 && bridgeGeo.frameHeightPx > 0) {
                return bridgeGeo.frameWidthPx to bridgeGeo.frameHeightPx
            }
            return 0 to 0
        }
        if (lastScreenshotFrameW > 0 && lastScreenshotFrameH > 0) {
            return lastScreenshotFrameW to lastScreenshotFrameH
        }
        return 0 to 0
    }

    private fun screenDimensions(): Pair<Int, Int> {
        val real = resolveActiveDisplayMetrics()
        return Pair(real.widthPx.coerceAtLeast(320), real.heightPx.coerceAtLeast(320))
    }

    open fun getCurrentForegroundPackage(): String = currentPrimaryAppPackage()

    private fun currentPrimaryAppPackage(): String {
        val roots = collectCandidateRoots()
        return roots.firstOrNull { it.second == "app" }?.first?.packageName?.toString().orEmpty()
            .ifBlank { roots.firstOrNull()?.first?.packageName?.toString().orEmpty() }
    }

    internal open fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> {
        val ownPackage = runCatching { packageName }.getOrNull()
            ?: LiveDeviceControlBridge.fallbackAppContext?.packageName
            .orEmpty()
        val result = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
        val winList = runCatching { windows }.getOrNull().orEmpty()
        val (_, screenH) = screenDimensions()

        if (winList.isNotEmpty()) {
            // Order: active/focused app windows & higher Android Z-order layers first.
            val sorted = winList.sortedByDescending { win ->
                val typeScore = when (win.type) {
                    AccessibilityWindowInfo.TYPE_APPLICATION -> 30
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD -> 20
                    AccessibilityWindowInfo.TYPE_SYSTEM -> 10
                    else -> 5
                }
                val layer = runCatching { win.layer }.getOrDefault(0)
                LiveGeometryGuard.computeWindowSortScore(
                    isActive = win.isActive,
                    isFocused = win.isFocused,
                    typeScore = typeScore,
                    windowLayer = layer,
                )
            }
            val hasAppWindow = winList.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val statusBarH = resolveStatusBarHeightPx()

            for (win in sorted) {
                val root = runCatching { win.root }.getOrNull() ?: continue
                val pkg = root.packageName?.toString().orEmpty()
                val winType = when (win.type) {
                    AccessibilityWindowInfo.TYPE_APPLICATION -> "app"
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "ime"
                    AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
                    AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "overlay"
                    else -> "other"
                }
                if (shouldSkipOverlayWindow(pkg, ownPackage, win.type, win.isFocused, win.isActive, winList.size)) {
                    continue
                }
                // Skip thin passive system status bar window (clock, network speed, mic privacy dot)
                // whenever an app window is present so taps never stray into SystemUI status bar.
                // Full notification shade / quick settings windows stay visible and interactive!
                if (winType == "system" && hasAppWindow && !win.isFocused) {
                    val winBounds = Rect().also { root.getBoundsInScreen(it) }
                    val isStatusStrip = LiveGeometryGuard.isSystemStatusBarPackage(pkg) &&
                        (winBounds.height() <= (screenH * 0.10f).toInt().coerceAtLeast(statusBarH + 12) ||
                            LiveGeometryGuard.isInsideStatusBarStrip(winBounds, statusBarH))
                    if (isStatusStrip) continue
                }
                result.add(root to winType)
            }
        }

        if (result.isEmpty()) {
            val active = runCatching { rootInActiveWindow }.getOrNull()
            if (active != null) {
                result.add(active to "app")
            }
        }
        return result
    }

    internal open fun resolveStatusBarHeightPx(): Int {
        val ctx = runCatching { baseContext }.getOrNull() ?: LiveDeviceControlBridge.fallbackAppContext
        if (ctx != null) {
            val resId = runCatching { ctx.resources.getIdentifier("status_bar_height", "dimen", "android") }.getOrDefault(0)
            if (resId > 0) {
                val h = runCatching { ctx.resources.getDimensionPixelSize(resId) }.getOrDefault(0)
                if (h > 0) return h
            }
        }
        return 0
    }

    private fun isNodeInsideWebView(node: AccessibilityNodeInfo?): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var steps = 0
        while (cur != null && steps < 16) {
            if (LiveGeometryGuard.isWebViewContainerClass(cur.className?.toString().orEmpty())) {
                return true
            }
            cur = runCatching { cur.parent }.getOrNull()
            steps += 1
        }
        return false
    }

    protected open fun captureQuickScreenSignature(): String {
        val roots = collectCandidateRoots()
        if (roots.isEmpty()) return ""
        val sb = StringBuilder(256)
        var count = 0
        val maxSamples = 32
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 18 || count >= maxSamples) return
            if (!runCatching { node.isVisibleToUser }.getOrDefault(true)) return
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { node.stateDescription?.toString()?.trim().orEmpty() }.getOrDefault("")
            } else {
                ""
            }
            val cls = node.className?.toString().orEmpty()
            val isProgress = cls.contains("ProgressBar", ignoreCase = true) || cls.contains("Spinner", ignoreCase = true)
            val checkable = runCatching { node.isCheckable }.getOrDefault(false)
            val checked = if (checkable) runCatching { node.isChecked }.getOrDefault(false) else false
            val selected = runCatching { node.isSelected }.getOrDefault(false)
            if (t.isNotEmpty() || d.isNotEmpty() || stateDesc.isNotEmpty() || node.isClickable || checkable || isProgress) {
                val r = Rect().also { node.getBoundsInScreen(it) }
                sb.append(t.take(18)).append(':').append(d.take(14))
                    .append(':').append(stateDesc.take(10))
                    .append(':').append(if (checkable) (if (checked) '1' else '0') else '-')
                    .append(if (selected) 's' else '-')
                    .append(if (isProgress) 'p' else '-')
                    .append('@').append(r.left / 16).append(',').append(r.top / 16).append('|')
                count += 1
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }
        val first = roots.firstOrNull()
        if (first != null) {
            sb.append(first.first.packageName?.toString().orEmpty()).append('#')
            walk(first.first, 0)
        }
        return sb.toString()
    }

    /** Lightweight UI signature hook used by orchestrator settle loops to avoid full tree dumps on unchanged ticks. */
    internal open fun captureLightUiSignature(): String = captureQuickScreenSignature()

    private fun hasVisibleProgressIndicatorNear(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val rootToScan = runCatching { node.parent }.getOrNull() ?: node
        var found = false
        var visited = 0
        fun walk(cur: AccessibilityNodeInfo?, depth: Int) {
            if (cur == null || found || depth > 4 || visited >= 32) return
            visited += 1
            if (!runCatching { cur.isVisibleToUser }.getOrDefault(true)) return
            val cls = cur.className?.toString().orEmpty()
            if (cls.contains("ProgressBar", ignoreCase = true) || cls.contains("Spinner", ignoreCase = true)) {
                found = true
                return
            }
            for (i in 0 until cur.childCount) {
                walk(cur.getChild(i), depth + 1)
                if (found) return
            }
        }
        walk(rootToScan, 0)
        return found
    }

    private fun isAsyncToggleTarget(target: AccessibilityNodeInfo?, snapshot: IndexedScreenNode?): Boolean {
        if (snapshot?.checkable == true) return true
        if (target == null) return false
        if (runCatching { target.isCheckable }.getOrDefault(false)) return true
        return findSingleDescendantCheckableState(target) != null
    }

    /**
     * Waits briefly after `ACTION_CLICK` returns `false` before deciding whether the tap failed
     * silently vs already triggered a UI transition or async network toggle spinner.
     * Prevents double-tapping switches (e.g. WhatsApp Read receipts turning ON then OFF).
     */
    private suspend fun verifyFalseActionClickAlreadyTookEffect(
        beforeSig: String,
        clickedNode: AccessibilityNodeInfo?,
        snapshot: IndexedScreenNode?,
        beforeCheckedState: Boolean?,
    ): Boolean {
        val isToggle = isAsyncToggleTarget(clickedNode, snapshot)
        val totalWaitMs = if (isToggle) 220L else 160L
        val sliceMs = 25L
        var waited = 0L
        while (waited < totalWaitMs) {
            if (waited > 0L) {
                delay(sliceMs)
            }
            val afterSig = captureQuickScreenSignature()
            if (beforeSig.isNotEmpty() && afterSig.isNotEmpty() && afterSig != beforeSig) {
                return true
            }
            if (clickedNode != null) {
                runCatching { clickedNode.refresh() }
                if (beforeCheckedState != null) {
                    val nowChecked = if (runCatching { clickedNode.isCheckable }.getOrDefault(false)) {
                        runCatching { clickedNode.isChecked }.getOrDefault(beforeCheckedState)
                    } else {
                        findSingleDescendantCheckableState(clickedNode) ?: beforeCheckedState
                    }
                    if (nowChecked != beforeCheckedState) return true
                }
                if (hasVisibleProgressIndicatorNear(clickedNode)) {
                    return true
                }
            }
            waited += sliceMs
        }
        return false
    }

    private fun recordUnifiedTapDiagnostics(
        tool: String,
        coordSpace: String,
        rawPx: Int,
        rawPy: Int,
        finalPx: Int,
        finalPy: Int,
        snapped: Boolean,
        dx: Int,
        dy: Int,
        targetLabel: String,
        targetRect: Rect?,
        metrics: LiveDisplayGeometry.RealDisplayMetrics,
        frameW: Int,
        frameH: Int,
    ): Pair<Int, Int> {
        val origin = cursorOverlayController?.getOverlayOriginPx() ?: (0 to 0)
        val debugLabel = buildString {
            append("$finalPx,$finalPy")
            if (snapped) append(" (snap $dx,$dy)")
            if (targetLabel.isNotBlank()) append(" · ${targetLabel.take(28)}")
        }
        cursorOverlayController?.showTargetDebugOverlay(
            px = finalPx.toFloat(),
            py = finalPy.toFloat(),
            targetRect = targetRect,
            label = debugLabel,
        )
        LiveDeviceControlBridge.recordCoordinateLog(
            LiveCoordinateLogEntry(
                timestampMs = System.currentTimeMillis(),
                tool = tool,
                coordSpace = coordSpace,
                rawPx = rawPx,
                rawPy = rawPy,
                finalPx = finalPx,
                finalPy = finalPy,
                snapped = snapped,
                dx = dx,
                dy = dy,
                tappedElement = targetLabel,
                overlayMode = LiveDeviceControlBridge.cursorOverlayMode.value,
                overlayOriginX = origin.first,
                overlayOriginY = origin.second,
                orientation = metrics.orientation,
                frameW = frameW,
                frameH = frameH,
            ),
        )
        return origin
    }

    fun isKeyboardOpen(): Boolean {
        return runCatching {
            windows.orEmpty().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrDefault(false)
    }

    open fun dumpScreenElements(maxElements: Int = DEFAULT_MAX_ELEMENTS): JSONObject {
        val result = scanScreenTree(maxElements = maxElements, commitToCache = true, includeDigest = false)
        return result.json
    }

    /**
     * Single-pass combined Accessibility snapshot + text digest (avoids double tree traversal
     * inside `LiveSubAgentEngine.runUiNavigatorMission`). Subclasses/test spies that override
     * `dumpScreenElements` or `extractScreenDigest` automatically fall back to their overrides.
     */
    open fun dumpScreenElementsAndDigest(
        maxElements: Int = DEFAULT_MAX_ELEMENTS,
        maxDigestItems: Int = 32,
    ): Pair<JSONObject, JSONObject> {
        if (javaClass != LiveDeviceControlService::class.java) {
            return dumpScreenElements(maxElements) to extractScreenDigest(maxDigestItems)
        }
        val result = scanScreenTree(
            maxElements = maxElements,
            commitToCache = true,
            includeDigest = true,
            maxDigestItems = maxDigestItems,
        )
        return result.json to (result.digestJson ?: JSONObject().put("ok", false))
    }

    open fun collectWatcherSnapshot(maxElements: Int = HARD_MAX_ELEMENTS): Pair<String, List<IndexedScreenNode>> {
        val activePkg = runCatching { rootInActiveWindow?.packageName?.toString().orEmpty() }
            .getOrDefault("")
            .ifBlank { runCatching { getCurrentForegroundPackage() }.getOrDefault("") }
        if (activePkg.isNotBlank() &&
            com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(activePkg)
        ) {
            LiveScreenShareBridge.telemetry.recordA11yScan(ipcMs = 0L, skippedSensitive = true)
            return activePkg to emptyList()
        }
        val startedMs = android.os.SystemClock.elapsedRealtime()
        val result = scanScreenTree(maxElements = maxElements, commitToCache = false, includeDigest = false)
        val ipcMs = (android.os.SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
        LiveScreenShareBridge.telemetry.recordA11yScan(ipcMs = ipcMs, skippedSensitive = false)
        return result.primaryPackage to result.nodes
    }

    private data class ScannedTreeResult(
        val primaryPackage: String,
        val nodes: List<IndexedScreenNode>,
        val json: JSONObject,
        val digestJson: JSONObject? = null,
    )

    private fun scanScreenTree(
        maxElements: Int,
        commitToCache: Boolean,
        includeDigest: Boolean = false,
        maxDigestItems: Int = 32,
    ): ScannedTreeResult {
        val cappedMax = maxElements.coerceIn(10, HARD_MAX_ELEMENTS)
        val roots = collectCandidateRoots()
        if (roots.isEmpty()) {
            val dm = resolveActiveDisplayMetrics()
            val sw = dm.widthPx.coerceAtLeast(1)
            val sh = dm.heightPx.coerceAtLeast(1)
            val emptyJson = JSONObject()
                .put("ok", false)
                .put("elementCount", 0)
                .put("elements", JSONArray())
                .put("screenWidthPx", sw)
                .put("screenHeightPx", sh)
                .put("orientation", dm.orientation)
                .put("rotationDegrees", dm.rotationDegrees)
                .put("error", "Pohon Aksesibilitas kosong (0 node); gunakan tangkapan layar visual.")
            cursorOverlayController?.let { ctrl ->
                val (cpx, cpy) = ctrl.getCurrentCursorPositionPx()
                val (cxNorm, cyNorm) = LiveDisplayGeometry.pixelToNormalizedRounded(cpx, cpy, sw, sh)
                emptyJson
                    .put("cursorPx", cpx)
                    .put("cursorPy", cpy)
                    .put("cursorX", cxNorm)
                    .put("cursorY", cyNorm)
            }
            return ScannedTreeResult(
                primaryPackage = "",
                nodes = emptyList(),
                json = emptyJson,
            )
        }

        data class DraftEntry(
            val priority: Int,
            val snapshot: IndexedScreenNode,
            val json: JSONObject,
            val domOrder: Int = 0,
            val inDialogOrDrawer: Boolean = false,
            val windowPriority: Int = 0,
        )

        val displayMetrics = resolveActiveDisplayMetrics()
        val screenW = displayMetrics.widthPx.coerceAtLeast(320)
        val screenH = displayMetrics.heightPx.coerceAtLeast(320)
        val screenArea = screenW.toLong() * screenH.toLong()
        val (frameW, frameH) = activeFrameDimensions()
        val drafts = mutableListOf<DraftEntry>()
        val layerBoxes = mutableListOf<LiveGeometryGuard.ZOrderLayerBox>()
        val seenKeys = HashSet<String>()
        val activeWindowTitles = mutableListOf<String>()
        val digestLines = if (includeDigest) LinkedHashSet<String>() else null
        val digestItemsArr = if (includeDigest) JSONArray() else null
        val safeMaxDigest = maxDigestItems.coerceIn(10, 120)

        var primaryPackage = ""
        var hasOmniboxInTree = false
        var omniboxRect: Rect? = null
        var hasWebContentInTree = false
        var activePageHost = ""
        var domCounter = 0
        val totalRoots = roots.size

        fun visit(
            node: AccessibilityNodeInfo?,
            depth: Int,
            winType: String,
            winPkg: String,
            ancestorInWebView: Boolean,
            windowIsPopupOrDialog: Boolean,
            ancestorInDialog: Boolean,
            windowPriority: Int,
        ) {
            if (node == null || depth > MAX_TREE_DEPTH || drafts.size >= INTERNAL_SCAN_LIMIT) return
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
            if (!visible) return

            val isPassword = runCatching { node.isPassword }.getOrDefault(false)
            val nodePkg = node.packageName?.toString().orEmpty().ifBlank { winPkg }
            val isSensitiveApp = com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(nodePkg)
            val rawText = node.text?.toString()?.trim().orEmpty()
            val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
            val desc = if (isSensitiveApp && rawDesc.isNotEmpty()) "[SENSITIVE]" else rawDesc
            val rawHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isSensitiveApp) {
                node.hintText?.toString()?.trim().orEmpty()
            } else {
                ""
            }
            val isShowingHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { node.isShowingHintText }.getOrDefault(false)
            } else {
                false
            }
            val rawViewId = node.viewIdResourceName?.toString().orEmpty()
            val resolvedTextHint = when {
                isSensitiveApp -> ResolvedFieldTextAndHint(
                    text = if (rawText.isNotEmpty()) "[SENSITIVE]" else "",
                    hint = "",
                )
                isPassword -> ResolvedFieldTextAndHint(
                    text = if (rawText.isNotEmpty() && !isShowingHint) {
                        com.adamstudio.workspace.harness.live.LivePrivacyGuard.MASKED_PASSWORD_TEXT
                    } else {
                        ""
                    },
                    hint = rawHint.ifBlank { if (isShowingHint) rawText else "" },
                )
                else -> resolveEffectiveTextAndHint(
                    rawText = rawText,
                    hintText = rawHint,
                    isShowingHintText = isShowingHint,
                    isEditable = node.isEditable,
                    contentDescription = rawDesc,
                    viewId = rawViewId,
                )
            }
            val text = resolvedTextHint.text
            val hint = resolvedTextHint.hint
            val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.stateDescription?.toString()?.trim().orEmpty()
            } else {
                ""
            }
            val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                node.paneTitle?.toString()?.trim().orEmpty()
            } else {
                ""
            }
            if (paneTitle.isNotEmpty() && activeWindowTitles.size < 4 && !activeWindowTitles.contains(paneTitle)) {
                activeWindowTitles.add(paneTitle.take(60))
            }

            val shortViewId = rawViewId.substringAfter(":id/", rawViewId.substringAfterLast('/'))
            val rawClassName = node.className?.toString().orEmpty()
            val className = rawClassName.substringAfterLast('.')
            val curInWebView = ancestorInWebView ||
                LiveGeometryGuard.isWebViewContainerClass(rawClassName)
            if (curInWebView) {
                hasWebContentInTree = true
            }
            val roleHint = runCatching {
                node.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString().orEmpty()
            }.getOrDefault("")
            val myDomOrder = ++domCounter
            val isOwnDialogContainer = LiveGeometryGuard.isModalOrDrawerContainer(
                className = rawClassName,
                viewId = shortViewId,
                roleHint = roleHint,
                paneTitle = paneTitle,
            )
            val curInDialog = ancestorInDialog || windowIsPopupOrDialog || isOwnDialogContainer
            if (isOwnDialogContainer && winType == "app" && depth > 0) {
                val containerRect = Rect().also { node.getBoundsInScreen(it) }
                val containerArea = containerRect.width().coerceAtLeast(0).toLong() *
                    containerRect.height().coerceAtLeast(0).toLong()
                if (containerArea in ((screenArea * 2L) / 100L)..screenArea) {
                    layerBoxes.add(
                        LiveGeometryGuard.ZOrderLayerBox(
                            rect = containerRect,
                            domOrder = myDomOrder,
                            inDialogOrDrawer = true,
                            blocksClicks = true,
                            windowPriority = windowPriority,
                        ),
                    )
                }
            }
            val inputType = runCatching { node.inputType }.getOrDefault(0)
            val isUriInput = (inputType and android.text.InputType.TYPE_MASK_VARIATION) ==
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            val clickable = node.isClickable
            val longClickable = node.isLongClickable
            val editable = node.isEditable
            val scrollable = node.isScrollable
            val checkable = node.isCheckable
            val checked = node.isChecked
            val selected = node.isSelected
            val enabled = node.isEnabled
            val focused = node.isFocused

            if (digestItemsArr != null && digestLines != null && digestItemsArr.length() < safeMaxDigest) {
                val candidateText = if (isSensitiveApp) "" else text.ifBlank { desc }.trim()
                if (candidateText.isNotBlank() && digestLines.add(candidateText.lowercase())) {
                    digestItemsArr.put(
                        JSONObject()
                            .put("text", candidateText.take(360))
                            .put("clickable", clickable)
                            .put("editable", editable),
                    )
                }
            }

            val hasSemantics = text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() || stateDesc.isNotEmpty()
            val descendantCheckableState = if (!checkable && clickable && !scrollable && depth > 0) {
                findSingleDescendantCheckableState(node)
            } else {
                null
            }
            val effectiveCheckable = checkable || descendantCheckableState != null
            val effectiveChecked = if (checkable) checked else (descendantCheckableState ?: false)
            val isInteractive = editable || clickable || longClickable || scrollable || effectiveCheckable

            if (hasSemantics || (isInteractive && depth > 0)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val validSize = rect.width() > 4 && rect.height() > 4 &&
                    rect.right > 0 && rect.bottom > 0 &&
                    rect.left < screenW && rect.top < screenH

                if (validSize) {
                    val clampedLeft = rect.left.coerceIn(0, screenW)
                    val clampedTop = rect.top.coerceIn(0, screenH)
                    val clampedRight = rect.right.coerceIn(0, screenW)
                    val clampedBottom = rect.bottom.coerceIn(0, screenH)
                    val clampedRect = Rect(clampedLeft, clampedTop, clampedRight, clampedBottom)
                    val cx = ((clampedLeft + clampedRight) / 2).coerceIn(0, (screenW - 1).coerceAtLeast(0))
                    val cy = ((clampedTop + clampedBottom) / 2).coerceIn(0, (screenH - 1).coerceAtLeast(0))
                    val (xNorm, yNorm) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                    val scrollAxis = if (scrollable) {
                        val actionIds = runCatching { node.actionList.map { it.id } }.getOrDefault(emptyList())
                        LiveGeometryGuard.detectScrollAxis(
                            actionIds = actionIds,
                            className = className,
                            rect = clampedRect,
                            screenH = screenH,
                        )
                    } else {
                        ""
                    }

                    val isOmnibox = !curInWebView && LiveGeometryGuard.isBrowserOmniboxNode(
                        viewId = shortViewId,
                        hint = hint,
                        text = text,
                        desc = desc,
                        rect = clampedRect,
                        screenH = screenH,
                        isUriInput = isUriInput,
                    )
                    if (isOmnibox) {
                        hasOmniboxInTree = true
                        if (omniboxRect == null) {
                            omniboxRect = Rect(clampedRect)
                        }
                        if (activePageHost.isEmpty() && !isSensitiveApp) {
                            activePageHost = LiveGeometryGuard.extractHostFromOmniboxText(text)
                        }
                    }
                    val nodeZone = when {
                        isOmnibox -> LiveGeometryGuard.ZONE_OMNIBOX
                        curInDialog -> LiveGeometryGuard.ZONE_MENU_POPUP
                        curInWebView -> LiveGeometryGuard.ZONE_WEBVIEW_CONTENT
                        LiveGeometryGuard.isBrowserChromeNode(
                            viewId = shortViewId,
                            rect = clampedRect,
                            screenH = screenH,
                            hasOmniboxInWindow = hasOmniboxInTree,
                            inWebView = curInWebView,
                            omniboxRect = omniboxRect,
                        ) -> LiveGeometryGuard.ZONE_BROWSER_CHROME
                        clampedRect.bottom <= (screenH * 0.14f) -> LiveGeometryGuard.ZONE_TOP_BAR
                        clampedRect.top >= (screenH * 0.88f) -> LiveGeometryGuard.ZONE_BOTTOM_BAR
                        else -> LiveGeometryGuard.ZONE_CONTENT
                    }

                    val dedupKey = buildDedupKey(
                        text = text,
                        desc = desc,
                        hint = hint,
                        viewId = shortViewId,
                        xNorm = xNorm,
                        yNorm = yNorm,
                        editable = editable,
                        scrollable = scrollable,
                    )

                    if (seenKeys.add(dedupKey)) {
                        val isFullScreen = LiveGeometryGuard.isFullScreenContainer(clampedRect, screenW, screenH)
                        val isCompactActionControl = (clickable || editable || longClickable || effectiveCheckable) &&
                            !isFullScreen &&
                            clampedRect.width() <= (screenW * 0.35f).toInt() &&
                            clampedRect.height() <= (screenH * 0.16f).toInt()
                        val labelForPriority = text.ifBlank { desc }.trim()
                        val normPriorityLabel = LiveElementMatcher.normalizeDynamicText(labelForPriority)
                        val isActionCta = normPriorityLabel.isNotEmpty() &&
                            LiveConfigRegistry.lexiconConfig.ctaPriorityKeywords
                                .any { kw -> LiveElementMatcher.containsWholePhrase(normPriorityLabel, kw) }
                        val priority = when {
                            curInDialog && (hasSemantics || isInteractive) && !isFullScreen -> -1
                            isActionCta && isInteractive && !isFullScreen -> -1
                            curInWebView && isCompactActionControl && hasSemantics && !isFullScreen -> -1
                            hasSemantics && !isFullScreen && isCompactActionControl -> 0
                            hasSemantics && !isFullScreen && labelForPriority.length <= 32 -> 0
                            isCompactActionControl -> 0
                            hasSemantics && !isFullScreen -> 1
                            (clickable || editable || longClickable || effectiveCheckable) && !isFullScreen -> 1
                            scrollable -> 1
                            else -> 3
                        }

                        val nodeSnapshot = IndexedScreenNode(
                            index = 0,
                            text = text.take(80),
                            desc = desc.take(80),
                            hint = hint.take(60),
                            viewId = shortViewId.take(48),
                            className = className,
                            packageName = node.packageName?.toString().orEmpty().ifBlank { winPkg },
                            windowType = winType,
                            rect = clampedRect,
                            xNorm = xNorm,
                            yNorm = yNorm,
                            observedScreenW = screenW,
                            observedScreenH = screenH,
                            clickable = clickable,
                            longClickable = longClickable,
                            editable = editable,
                            scrollable = scrollable,
                            enabled = enabled,
                            checkable = effectiveCheckable,
                            checked = effectiveChecked,
                            px = cx,
                            py = cy,
                            scrollAxis = scrollAxis,
                            zone = nodeZone,
                            inWebView = curInWebView,
                            isUriInput = isUriInput,
                        )

                        val (normL, normT) = LiveDisplayGeometry.pixelToNormalizedRounded(clampedLeft, clampedTop, screenW, screenH)
                        val (normR, normB) = LiveDisplayGeometry.pixelToNormalizedRounded(clampedRight, clampedBottom, screenW, screenH)
                        val normBounds = JSONArray()
                            .put(normL)
                            .put(normT)
                            .put(normR)
                            .put(normB)
                        val pixelBounds = JSONArray()
                            .put(clampedLeft)
                            .put(clampedTop)
                            .put(clampedRight)
                            .put(clampedBottom)

                        val obj = JSONObject()
                            .put("index", 0)
                            .put("x", xNorm)
                            .put("y", yNorm)
                            .put("px", cx)
                            .put("py", cy)
                            .put("bounds", normBounds)
                            .put("pixelBounds", pixelBounds)
                        if (text.isNotEmpty()) obj.put("text", text.take(80))
                        if (isPassword) obj.put("isPassword", true)
                        if (isSensitiveApp) obj.put("sensitiveScreen", true)
                        if (desc.isNotEmpty()) obj.put("desc", desc.take(80))
                        if (hint.isNotEmpty()) obj.put("hint", hint.take(60))
                        if (stateDesc.isNotEmpty() && !isSensitiveApp) obj.put("state", stateDesc.take(40))
                        if (shortViewId.isNotEmpty()) obj.put("viewId", shortViewId.take(48))
                        if (className.isNotEmpty()) obj.put("class", className)
                        if (clickable) obj.put("clickable", true)
                        if (longClickable) obj.put("longClickable", true)
                        if (editable) obj.put("editable", true)
                        if (scrollable) {
                            obj.put("scrollable", true)
                            if (scrollAxis.isNotEmpty()) obj.put("scrollAxis", scrollAxis)
                        }
                        if (effectiveCheckable) obj.put("checked", effectiveChecked)
                        if (selected) obj.put("selected", true)
                        if (!enabled) obj.put("enabled", false)
                        if (focused) obj.put("focused", true)
                        if (curInWebView) obj.put("inWebView", true)
                        if (nodeZone.isNotEmpty() && nodeZone != LiveGeometryGuard.ZONE_CONTENT) {
                            obj.put("zone", nodeZone)
                        }
                        if (winType != "app") obj.put("window", winType)
                        drafts.add(
                            DraftEntry(
                                priority = priority,
                                snapshot = nodeSnapshot,
                                json = obj,
                                domOrder = myDomOrder,
                                inDialogOrDrawer = curInDialog,
                                windowPriority = windowPriority,
                            ),
                        )
                    }
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                if (drafts.size >= INTERNAL_SCAN_LIMIT) break
                visit(
                    node = node.getChild(i),
                    depth = depth + 1,
                    winType = winType,
                    winPkg = winPkg,
                    ancestorInWebView = curInWebView,
                    windowIsPopupOrDialog = windowIsPopupOrDialog,
                    ancestorInDialog = curInDialog,
                    windowPriority = windowPriority,
                )
            }
        }

        for ((idx, pair) in roots.withIndex()) {
            val (root, winType) = pair
            if (drafts.size >= INTERNAL_SCAN_LIMIT) break
            val pkg = root.packageName?.toString().orEmpty()
            if (primaryPackage.isEmpty() && winType == "app" && pkg.isNotBlank()) {
                primaryPackage = pkg
            }
            val rootRect = Rect().also { root.getBoundsInScreen(it) }
            val winArea = rootRect.width().coerceAtLeast(0).toLong() * rootRect.height().coerceAtLeast(0).toLong()
            val isPopupOrDialog = winType == "app" && totalRoots > 1 && winArea in ((screenArea * 2L) / 100L)..((screenArea * 78L) / 100L)
            val windowPriority = totalRoots - idx
            if (isPopupOrDialog) {
                layerBoxes.add(
                    LiveGeometryGuard.ZOrderLayerBox(
                        rect = rootRect,
                        domOrder = Int.MAX_VALUE / 2 + windowPriority,
                        inDialogOrDrawer = true,
                        blocksClicks = true,
                        windowPriority = windowPriority,
                        isWindowBackdrop = true,
                    ),
                )
            }
            visit(
                node = root,
                depth = 0,
                winType = winType,
                winPkg = pkg,
                ancestorInWebView = false,
                windowIsPopupOrDialog = isPopupOrDialog,
                ancestorInDialog = isPopupOrDialog,
                windowPriority = windowPriority,
            )
        }
        if (primaryPackage.isEmpty()) {
            primaryPackage = roots.firstOrNull()?.first?.packageName?.toString().orEmpty()
        }

        // DFS order fix: browser toolbar controls (tab switcher, menu, home) can appear BEFORE
        // the omnibox node during tree traversal. Once an omnibox is confirmed anywhere in the tree,
        // reclassify non-WebView top/bottom toolbar strip nodes cleanly to ZONE_BROWSER_CHROME.
        if (hasOmniboxInTree) {
            for (i in drafts.indices) {
                val entry = drafts[i]
                val snap = entry.snapshot
                if (snap.inWebView ||
                    snap.zone == LiveGeometryGuard.ZONE_OMNIBOX ||
                    snap.zone == LiveGeometryGuard.ZONE_BROWSER_CHROME ||
                    snap.zone == LiveGeometryGuard.ZONE_MENU_POPUP ||
                    snap.zone == LiveGeometryGuard.ZONE_DIALOG
                ) {
                    continue
                }
                if (LiveGeometryGuard.isBrowserChromeNode(
                        viewId = snap.viewId,
                        rect = snap.rect,
                        screenH = screenH,
                        hasOmniboxInWindow = true,
                        inWebView = false,
                        omniboxRect = omniboxRect,
                    )
                ) {
                    entry.json.put("zone", LiveGeometryGuard.ZONE_BROWSER_CHROME)
                    drafts[i] = entry.copy(snapshot = snap.copy(zone = LiveGeometryGuard.ZONE_BROWSER_CHROME))
                }
            }
        }

        // Drop background nodes physically covered by a higher-layer popup/dialog/drawer so the
        // model strictly sees the topmost interactive layer first (never hidden background tabs/links).
        val unoccludedDrafts = if (layerBoxes.isNotEmpty()) {
            drafts.filterNot { entry ->
                val s = entry.snapshot
                LiveGeometryGuard.isPointOccludedByHigherLayer(
                    px = s.px,
                    py = s.py,
                    candidateDomOrder = entry.domOrder,
                    candidateInDialog = entry.inDialogOrDrawer,
                    candidateWindowPriority = entry.windowPriority,
                    layers = layerBoxes,
                )
            }.ifEmpty { drafts }
        } else {
            drafts
        }

        // Prioritize foreground drawers/popups (-1), then labeled & compact interactive controls so
        // fast-moving feeds or dense WebView pages (GitHub) never crowd out visible controls.
        val prioritized = unoccludedDrafts
            .sortedWith(compareBy<DraftEntry> { it.priority }.thenByDescending { it.inDialogOrDrawer })
            .take(cappedMax)

        val collectedNodes = ArrayList<IndexedScreenNode>(prioritized.size)
        val collectedJson = ArrayList<JSONObject>(prioritized.size)
        prioritized.forEachIndexed { idx, entry ->
            collectedNodes.add(entry.snapshot.copy(index = idx))
            entry.json.put("index", idx)
            collectedJson.add(entry.json)
        }

        if (commitToCache) {
            lastIndexedNodes.clear()
            collectedNodes.forEach { lastIndexedNodes[it.index] = it }
            lastObservedPackage = primaryPackage
        }

        val arr = JSONArray()
        collectedJson.forEach { arr.put(it) }

        val scrollContainersArr = JSONArray()
        collectedNodes
            .filter { it.scrollable && it.scrollAxis.isNotEmpty() }
            .sortedByDescending { it.rect.width().toLong() * it.rect.height().toLong() }
            .take(6)
            .forEach { sc ->
                val scObj = JSONObject()
                    .put("index", sc.index)
                    .put("axis", sc.scrollAxis)
                    .put(
                        "pixelBounds",
                        JSONArray()
                            .put(sc.rect.left)
                            .put(sc.rect.top)
                            .put(sc.rect.right)
                            .put(sc.rect.bottom),
                    )
                if (sc.viewId.isNotEmpty()) scObj.put("viewId", sc.viewId)
                if (sc.className.isNotEmpty()) scObj.put("class", sc.className)
                scrollContainersArr.put(scObj)
            }

        val sensitiveForeground = com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(primaryPackage) ||
            collectedJson.any { it.optBoolean("sensitiveScreen", false) }
        if (LiveScreenShareBridge.isScreenSharing.value) {
            LiveScreenShareBridge.setPrivacyPaused(sensitiveForeground)
        }

        val json = JSONObject()
            .put("ok", true)
            .put("package", primaryPackage)
            .put("sensitiveScreen", sensitiveForeground)
            .put("windowCount", roots.size)
            .put("keyboardOpen", isKeyboardOpen())
            .put("coordinateSpace", "real_display_0_1000")
            .put("pixelCoordinatesSupported", true)
            .put("screenWidth", screenW)
            .put("screenHeight", screenH)
            .put("screenWidthPx", screenW)
            .put("screenHeightPx", screenH)
            .put("orientation", displayMetrics.orientation)
            .put("rotationDegrees", displayMetrics.rotationDegrees)
            .apply {
                if (frameW > 0 && frameH > 0) {
                    put("frameWidthPx", frameW)
                    put("frameHeightPx", frameH)
                }
                cursorOverlayController?.getCurrentCursorPositionPx()?.let { (cx, cy) ->
                    val safeCx = cx.coerceIn(0, (screenW - 1).coerceAtLeast(0))
                    val safeCy = cy.coerceIn(0, (screenH - 1).coerceAtLeast(0))
                    val (cxNorm, cyNorm) = LiveDisplayGeometry.pixelToNormalizedRounded(safeCx, safeCy, screenW, screenH)
                    put("cursorPx", safeCx)
                    put("cursorPy", safeCy)
                    put("cursorX", cxNorm)
                    put("cursorY", cyNorm)
                }
                if (hasOmniboxInTree && !sensitiveForeground) {
                    put("isBrowser", true)
                }
                if (hasWebContentInTree && !sensitiveForeground) {
                    put("hasWebContent", true)
                }
                if (activePageHost.isNotBlank() && !sensitiveForeground) {
                    put("activePageHost", activePageHost)
                }
                if (activeWindowTitles.isNotEmpty() && !sensitiveForeground) {
                    put("titles", JSONArray(activeWindowTitles))
                }
                if (scrollContainersArr.length() > 0 && !sensitiveForeground) {
                    put("scrollContainers", scrollContainersArr)
                }
            }
            .put("elementCount", collectedJson.size)
            .put("elements", arr)

        val digestJson = if (digestItemsArr != null) {
            if (sensitiveForeground) {
                JSONObject()
                    .put("ok", true)
                    .put("package", primaryPackage)
                    .put("privacyRedacted", true)
                    .put("items", JSONArray())
                    .put("digestText", "Layar aplikasi sensitif ($primaryPackage) disembunyikan demi privasi.")
            } else {
                val digestText = buildString {
                    for (i in 0 until digestItemsArr.length()) {
                        val obj = digestItemsArr.optJSONObject(i) ?: continue
                        if (i > 0) append('\n')
                        append("- ").append(obj.optString("text"))
                    }
                }
                JSONObject()
                    .put("ok", true)
                    .put("package", primaryPackage)
                    .put("itemCount", digestItemsArr.length())
                    .put("items", digestItemsArr)
                    .put("digestText", digestText.take(6_000))
            }
        } else {
            null
        }

        return ScannedTreeResult(
            primaryPackage = primaryPackage,
            nodes = collectedNodes,
            json = json,
            digestJson = digestJson,
        )
    }

    suspend fun tapPixel(
        px: Int,
        py: Int,
        durationMs: Long = 80L,
        precomputedBeforeSig: String? = null,
    ): JSONObject {
        val metrics = resolveActiveDisplayMetrics()
        val screenW = metrics.widthPx.coerceAtLeast(320)
        val screenH = metrics.heightPx.coerceAtLeast(320)
        val safePx = px.coerceIn(0, (screenW - 1).coerceAtLeast(0))
        val safePy = py.coerceIn(0, (screenH - 1).coerceAtLeast(0))
        val (xNorm, yNorm) = LiveDisplayGeometry.pixelToNormalizedRounded(safePx, safePy, screenW, screenH)
        val hitLabel = findBestNodeAtPixel(safePx, safePy)
        val boundedDuration = durationMs.coerceIn(40L, 2_000L)
        val isLongPress = boundedDuration >= 450L
        val actionLabel = if (isLongPress) "Tahan" else "Ketuk"
        cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
        cursorOverlayController?.moveToAndAwait(safePx.toFloat(), safePy.toFloat(), awaitArrival = true, actionLabel = "")
        if (isLongPress) {
            cursorOverlayController?.startLongPressHalo(safePx.toFloat(), safePy.toFloat(), boundedDuration, actionLabel = "Tahan")
        } else {
            // Fire tap ripple right as touch dispatches so visual feedback stays locked to real touch timing.
            cursorOverlayController?.triggerTapRipple(safePx.toFloat(), safePy.toFloat(), doubleTap = false, actionLabel = actionLabel)
        }
        val ok = try {
            dispatchTapWithSingleRetry(safePx.toFloat(), safePy.toFloat(), boundedDuration, precomputedBeforeSig)
        } finally {
            if (isLongPress) {
                cursorOverlayController?.finishLongPressHalo()
            }
        }
        return JSONObject()
            .put("ok", ok)
            .put("x", xNorm)
            .put("y", yNorm)
            .put("px", safePx)
            .put("py", safePy)
            .put("screenWidth", screenW)
            .put("screenHeight", screenH)
            .put("screenWidthPx", screenW)
            .put("screenHeightPx", screenH)
            .put("orientation", metrics.orientation)
            .put("rotationDegrees", metrics.rotationDegrees)
            .apply {
                if (hitLabel.isNotBlank()) put("tappedElement", hitLabel)
                if (!ok) put("error", "Gesture tap ditolak atau dibatalkan oleh sistem.")
            }
    }

    open suspend fun tapAt(
        x: Double? = null,
        y: Double? = null,
        px: Double? = null,
        py: Double? = null,
        coordSpace: String? = null,
        durationMs: Long = 80L,
    ): JSONObject = tapAtWithOptions(
        x = x,
        y = y,
        px = px,
        py = py,
        coordSpace = coordSpace,
        durationMs = durationMs,
        snapToNode = true,
    )

    open suspend fun tapAtWithOptions(
        x: Double? = null,
        y: Double? = null,
        px: Double? = null,
        py: Double? = null,
        coordSpace: String? = null,
        durationMs: Long = 80L,
        snapToNode: Boolean = true,
    ): JSONObject {
        val metrics = resolveActiveDisplayMetrics()
        val screenW = metrics.widthPx.coerceAtLeast(320)
        val screenH = metrics.heightPx.coerceAtLeast(320)
        val (frameW, frameH) = activeFrameDimensions()
        val resolved = LiveGeometryGuard.resolvePointToPixel(
            x = x,
            y = y,
            px = px,
            py = py,
            coordSpaceRaw = coordSpace,
            screenW = screenW,
            screenH = screenH,
            frameW = frameW,
            frameH = frameH,
        ) ?: return JSONObject()
            .put("ok", false)
            .put("error", "Koordinat x/y atau px/py wajib diisi.")

        if (resolved.frameOrientationMismatch) {
            return JSONObject()
                .put("ok", false)
                .put("orientationMismatch", true)
                .put("coordSpaceUsed", resolved.coordSpace.wireName)
                .put(
                    "error",
                    "Orientasi frame (${frameW}x$frameH) tidak sesuai orientasi layar aktif (${screenW}x$screenH). Panggil observe_screen ulang sebelum mengetuk.",
                )
        }
        if (resolved.frameDimensionsMissing) {
            return JSONObject()
                .put("ok", false)
                .put("frameDimensionsMissing", true)
                .put("coordSpaceUsed", resolved.coordSpace.wireName)
                .put(
                    "error",
                    "Dimensi frame tangkapan belum tersedia untuk coord_space='frame_pixel'. Gunakan tap_node(index) atau x/y ternormalisasi (0..1000, coord_space='normalized').",
                )
        }

        val snap = if (snapToNode) {
            val candidates = collectClickableCandidates(screenW, screenH)
            LiveGeometryGuard.snapPointToNearbyClickable(
                px = resolved.px,
                py = resolved.py,
                candidates = candidates,
                screenW = screenW,
                screenH = screenH,
                densityDpi = metrics.densityDpi,
            )
        } else {
            LiveGeometryGuard.SnapResult(
                px = resolved.px,
                py = resolved.py,
                snapped = false,
                dx = 0,
                dy = 0,
                label = "",
                targetRect = null,
            )
        }
        val targetLabel = snap.label.ifBlank { findBestNodeAtPixel(snap.px, snap.py) }
        val origin = recordUnifiedTapDiagnostics(
            tool = if (durationMs >= 450L) "long_press" else "tap_screen",
            coordSpace = resolved.coordSpace.wireName,
            rawPx = resolved.px,
            rawPy = resolved.py,
            finalPx = snap.px,
            finalPy = snap.py,
            snapped = snap.snapped,
            dx = snap.dx,
            dy = snap.dy,
            targetLabel = targetLabel,
            targetRect = snap.targetRect,
            metrics = metrics,
            frameW = frameW,
            frameH = frameH,
        )

        val explicitSpace = LiveGeometryGuard.parseCoordSpace(coordSpace)
        val coordSpaceWarning = when {
            resolved.coordSpace == LiveGeometryGuard.CoordSpace.PIXEL &&
                explicitSpace != LiveGeometryGuard.CoordSpace.PIXEL &&
                px != null && py != null &&
                LiveGeometryGuard.isLikelyNormalizedCoordPassedAsPixel(resolved.px, resolved.py, screenW, screenH) ->
                "Koordinat (${resolved.px},${resolved.py}) tampak seperti nilai normalized (0..1000) yang dikirim ke px/py tanpa coord_space='normalized'."
            explicitSpace == null && x != null && y != null &&
                LiveGeometryGuard.isAmbiguousFramePixelRange(x, y, frameW, frameH, screenW, screenH) ->
                "Koordinat (${x.roundToInt()},${y.roundToInt()}) tanpa coord_space ambigu antara normalized (0..1000) dan frame_pixel (${frameW}x$frameH); sertakan coord_space eksplisit."
            else -> null
        }
        val result = tapPixel(snap.px, snap.py, durationMs)
            .put("coordSpaceUsed", resolved.coordSpace.wireName)
            .put("snapped", snap.snapped)
            .put("snapToNode", snapToNode)
            .put("overlayOriginPx", "${origin.first},${origin.second}")
            .apply {
                if (snap.snapped) {
                    put("rawPx", resolved.px)
                    put("rawPy", resolved.py)
                    put("snapDx", snap.dx)
                    put("snapDy", snap.dy)
                }
                if (!coordSpaceWarning.isNullOrBlank()) {
                    put("coordSpaceWarning", coordSpaceWarning)
                }
            }
        return result
    }

    suspend fun tapNormalized(xNorm: Double, yNorm: Double, durationMs: Long = 80L): JSONObject {
        return tapAt(x = xNorm, y = yNorm, coordSpace = LiveGeometryGuard.CoordSpace.NORMALIZED.wireName, durationMs = durationMs)
    }

    open suspend fun tapNodeByIndex(index: Int): JSONObject {
        val snapshot = lastIndexedNodes[index]
            ?: return JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    "Index $index tidak ditemukan di snapshot layar terakhir. Panggil observe_screen terlebih dahulu.",
                )

        val (screenW, screenH) = screenDimensions()
        val currentPkg = currentPrimaryAppPackage()
        if (isSnapshotStale(snapshot, currentPkg, screenW, screenH)) {
            return JSONObject()
                .put("ok", false)
                .put("appSwitched", true)
                .put("failureKind", LiveFailureKind.APP_SWITCHED.name)
                .put(
                    "error",
                    "Layar sudah berubah (${snapshot.packageName} -> $currentPkg atau resolusi berubah). Panggil observe_screen ulang sebelum mengetuk.",
                )
        }

        val metrics = resolveActiveDisplayMetrics()
        val (frameW, frameH) = activeFrameDimensions()
        val statusBarMinY = if (snapshot.windowType == "app") resolveStatusBarHeightPx() else 0

        // Prefer ONE verified click target:
        // - In WebView/browser pages, ACTION_CLICK frequently returns true falsely without triggering
        //   JS/React dropdowns or links, so fire a direct physical gesture touch at the node center!
        // - In native Android apps, invoke ACTION_CLICK at most ONCE on the first clickable node
        //   (never loop-click 6 ancestors), and only fall back to tapPixel if the screen signature
        //   did NOT change (prevents double-clicking Compose/Flutter buttons that return false).
        val liveMatch = findLiveNodeMatching(snapshot)
        if (liveMatch != null) {
            val snapWasFullScreen = LiveGeometryGuard.isFullScreenContainer(snapshot.rect, screenW, screenH)
            var clickableNode: AccessibilityNodeInfo? = liveMatch
            var depthUp = 0
            var firstClickable: AccessibilityNodeInfo? = null
            var firstClickableRect: Rect? = null
            while (clickableNode != null && depthUp < 6) {
                val candRect = Rect()
                clickableNode.getBoundsInScreen(candRect)
                if (depthUp > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH, clickableNode.isScrollable)) {
                    break
                }
                if (depthUp == 0 && !snapWasFullScreen && LiveGeometryGuard.isFullScreenContainer(candRect, screenW, screenH)) {
                    break
                }
                if (clickableNode.isClickable) {
                    firstClickable = clickableNode
                    firstClickableRect = if (candRect.width() > 0 && candRect.height() > 0) candRect else snapshot.rect
                    break
                }
                clickableNode = clickableNode.parent
                depthUp += 1
            }

            val liveRect = Rect().also { liveMatch.getBoundsInScreen(it) }
            val chosenRect = resolvePhysicalTapRect(liveRect, firstClickableRect, firstClickable, depthUp)
                .takeIf { it.width() > 0 && it.height() > 0 } ?: snapshot.rect
            val occluders = collectHigherLayerOccluders(liveMatch, chosenRect, screenW, screenH)
            val safePt = LiveGeometryGuard.pickSafeVisiblePointInRect(
                rect = chosenRect,
                screenW = screenW,
                screenH = screenH,
                occluders = occluders,
                minTopY = statusBarMinY,
            ) ?: (chosenRect.centerX().coerceIn(0, (screenW - 1).coerceAtLeast(0)) to chosenRect.centerY().coerceAtLeast(0).coerceAtMost((screenH - 1).coerceAtLeast(0)))
            val cx = safePt.first
            val cy = safePt.second
            val isWebView = snapshot.inWebView || isNodeInsideWebView(liveMatch)

            recordUnifiedTapDiagnostics(
                tool = "tap_node",
                coordSpace = "node_rect",
                rawPx = cx,
                rawPy = cy,
                finalPx = cx,
                finalPy = cy,
                snapped = false,
                dx = 0,
                dy = 0,
                targetLabel = snapshot.bestLabel,
                targetRect = chosenRect,
                metrics = metrics,
                frameW = frameW,
                frameH = frameH,
            )

            if (isWebView) {
                val beforeSig = captureQuickScreenSignature()
                val res = tapPixel(cx, cy, precomputedBeforeSig = beforeSig)
                val afterSig = captureQuickScreenSignature()
                val screenChanged = beforeSig.isNotEmpty() && afterSig.isNotEmpty() && afterSig != beforeSig
                return res
                    .put("index", index)
                    .put("matched", snapshot.bestLabel)
                    .put("method", "webview_gesture_tap_exact")
                    .put("screenChanged", screenChanged)
            }

            if (firstClickable != null) {
                val beforeSig = captureQuickScreenSignature()
                val beforeChecked = when {
                    runCatching { firstClickable.isCheckable }.getOrDefault(false) ->
                        runCatching { firstClickable.isChecked }.getOrDefault(false)
                    findSingleDescendantCheckableState(firstClickable) != null ->
                        findSingleDescendantCheckableState(firstClickable)
                    snapshot.checkable -> snapshot.checked
                    else -> null
                }
                cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
                cursorOverlayController?.moveToAndAwait(cx.toFloat(), cy.toFloat(), awaitArrival = false, actionLabel = "")
                val actionOk = firstClickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (actionOk) {
                    cursorOverlayController?.triggerTapRipple(cx.toFloat(), cy.toFloat(), doubleTap = false, actionLabel = "Ketuk")
                    val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                    return JSONObject()
                        .put("ok", true)
                        .put("index", index)
                        .put("matched", snapshot.bestLabel)
                        .put("method", "action_click")
                        .put("x", lx)
                        .put("y", ly)
                        .put("px", cx)
                        .put("py", cy)
                }
                // Guard against double-click: wait for async UI transitions/spinners/toggle updates
                // before deciding whether ACTION_CLICK failed silently vs already took effect.
                if (verifyFalseActionClickAlreadyTookEffect(beforeSig, firstClickable, snapshot, beforeChecked)) {
                    cursorOverlayController?.triggerTapRipple(cx.toFloat(), cy.toFloat(), doubleTap = false, actionLabel = "Ketuk")
                    val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                    return JSONObject()
                        .put("ok", true)
                        .put("index", index)
                        .put("matched", snapshot.bestLabel)
                        .put("method", "action_click_verified_change")
                        .put("screenChanged", true)
                        .put("x", lx)
                        .put("y", ly)
                        .put("px", cx)
                        .put("py", cy)
                }
            }

            // Single physical touch fallback only when no ACTION_CLICK caused any screen change.
            if (chosenRect.width() > 0 && chosenRect.height() > 0) {
                return tapPixel(cx, cy)
                    .put("index", index)
                    .put("matched", snapshot.bestLabel)
                    .put("method", "gesture_tap_exact")
            }
        }

        // Safety guard: never fire blind stale coordinates when an element vanished from the live tree.
        return JSONObject()
            .put("ok", false)
            .put(
                "error",
                if (snapshot.bestLabel.isNotBlank()) {
                    "Elemen #$index (\"${snapshot.bestLabel}\") sudah berpindah atau hilang dari layar. Panggil observe_screen ulang."
                } else {
                    "Elemen #$index sudah tidak ditemukan di layar aktif. Panggil observe_screen ulang."
                },
            )
    }

    open suspend fun tapElementByText(
        query: String,
        scope: String = "auto",
        userIntent: String = "",
    ): JSONObject {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Teks elemen kosong.")
        }
        val best = findBestMatchingNodeAcrossWindows(cleanQuery, scope = scope, userIntent = userIntent)
            ?: return JSONObject()
                .put("ok", false)
                .put("error", "Elemen \"$cleanQuery\" tidak ditemukan di layar aktif.")

        val bestResolved = resolveNodeTextAndHint(best)
        val matchedLabel = bestResolved.text.takeIf { it.isNotBlank() }
            ?: best.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: bestResolved.hint

        val metrics = resolveActiveDisplayMetrics()
        val screenW = metrics.widthPx.coerceAtLeast(320)
        val screenH = metrics.heightPx.coerceAtLeast(320)
        val (frameW, frameH) = activeFrameDimensions()
        val isWebView = isNodeInsideWebView(best)
        var clickableNode: AccessibilityNodeInfo? = best
        var depthUp = 0
        var firstClickable: AccessibilityNodeInfo? = null
        var firstClickableRect: Rect? = null
        while (clickableNode != null && depthUp < 6) {
            val candRect = Rect()
            clickableNode.getBoundsInScreen(candRect)
            if (depthUp > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH, clickableNode.isScrollable)) {
                break
            }
            if (clickableNode.isClickable) {
                firstClickable = clickableNode
                firstClickableRect = if (candRect.width() > 0 && candRect.height() > 0) candRect else Rect().also { best.getBoundsInScreen(it) }
                break
            }
            clickableNode = clickableNode.parent
            depthUp += 1
        }

        val fallbackRect = Rect().also { best.getBoundsInScreen(it) }
        val chosenRect = resolvePhysicalTapRect(fallbackRect, firstClickableRect, firstClickable, depthUp)
            .takeIf { it.width() > 0 && it.height() > 0 } ?: fallbackRect
        val occluders = collectHigherLayerOccluders(best, chosenRect, screenW, screenH)
        val safePt = LiveGeometryGuard.pickSafeVisiblePointInRect(
            rect = chosenRect,
            screenW = screenW,
            screenH = screenH,
            occluders = occluders,
            minTopY = resolveStatusBarHeightPx(),
        ) ?: (chosenRect.centerX().coerceIn(0, (screenW - 1).coerceAtLeast(0)) to chosenRect.centerY().coerceIn(0, (screenH - 1).coerceAtLeast(0)))
        val cx = safePt.first
        val cy = safePt.second

        recordUnifiedTapDiagnostics(
            tool = "tap_element",
            coordSpace = "node_rect",
            rawPx = cx,
            rawPy = cy,
            finalPx = cx,
            finalPy = cy,
            snapped = false,
            dx = 0,
            dy = 0,
            targetLabel = matchedLabel,
            targetRect = chosenRect,
            metrics = metrics,
            frameW = frameW,
            frameH = frameH,
        )

        if (isWebView) {
            val beforeSig = captureQuickScreenSignature()
            val res = tapPixel(cx, cy, precomputedBeforeSig = beforeSig)
            val afterSig = captureQuickScreenSignature()
            val screenChanged = beforeSig.isNotEmpty() && afterSig.isNotEmpty() && afterSig != beforeSig
            return res
                .put("matched", matchedLabel)
                .put("method", "webview_gesture_tap_exact")
                .put("screenChanged", screenChanged)
        }

        if (firstClickable != null) {
            val beforeSig = captureQuickScreenSignature()
            val beforeChecked = when {
                runCatching { firstClickable.isCheckable }.getOrDefault(false) ->
                    runCatching { firstClickable.isChecked }.getOrDefault(false)
                else -> findSingleDescendantCheckableState(firstClickable)
            }
            cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
            cursorOverlayController?.moveToAndAwait(cx.toFloat(), cy.toFloat(), awaitArrival = false, actionLabel = "")
            val actionOk = firstClickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (actionOk) {
                cursorOverlayController?.triggerTapRipple(cx.toFloat(), cy.toFloat(), doubleTap = false, actionLabel = "Ketuk")
                val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                return JSONObject()
                    .put("ok", true)
                    .put("matched", matchedLabel)
                    .put("method", "action_click")
                    .put("x", lx)
                    .put("y", ly)
                    .put("px", cx)
                    .put("py", cy)
            }
            if (verifyFalseActionClickAlreadyTookEffect(beforeSig, firstClickable, null, beforeChecked)) {
                cursorOverlayController?.triggerTapRipple(cx.toFloat(), cy.toFloat(), doubleTap = false, actionLabel = "Ketuk")
                val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                return JSONObject()
                    .put("ok", true)
                    .put("matched", matchedLabel)
                    .put("method", "action_click_verified_change")
                    .put("screenChanged", true)
                    .put("x", lx)
                    .put("y", ly)
                    .put("px", cx)
                    .put("py", cy)
            }
        }

        return tapPixel(cx, cy)
            .put("matched", matchedLabel)
            .put("method", "gesture_tap_exact")
    }

    data class TapTargetPeek(
        val resolved: Boolean,
        val px: Int = 0,
        val py: Int = 0,
        val hitLabel: String = "",
        val orientationMismatch: Boolean = false,
        val coordSpaceUsed: String = "",
        val snapped: Boolean = false,
        val screenH: Int = 0,
        val screenW: Int = 0,
        val zone: String = "",
        val inWebView: Boolean = false,
        val hitRect: Rect? = null,
        val frameDimensionsMissing: Boolean = false,
    )

    data class MatchedNodePeek(
        val label: String,
        val zone: String = "",
        val inWebView: Boolean = false,
        val rect: Rect? = null,
        val screenW: Int = 0,
        val screenH: Int = 0,
    )

    open fun peekTapTarget(
        x: Double? = null,
        y: Double? = null,
        px: Double? = null,
        py: Double? = null,
        coordSpace: String? = null,
    ): TapTargetPeek {
        val metrics = resolveActiveDisplayMetrics()
        val screenW = metrics.widthPx.coerceAtLeast(320)
        val screenH = metrics.heightPx.coerceAtLeast(320)
        val (frameW, frameH) = activeFrameDimensions()
        val resolved = LiveGeometryGuard.resolvePointToPixel(
            x = x,
            y = y,
            px = px,
            py = py,
            coordSpaceRaw = coordSpace,
            screenW = screenW,
            screenH = screenH,
            frameW = frameW,
            frameH = frameH,
        ) ?: return TapTargetPeek(resolved = false)
        if (resolved.frameOrientationMismatch) {
            return TapTargetPeek(
                resolved = true,
                orientationMismatch = true,
                coordSpaceUsed = resolved.coordSpace.wireName,
                screenH = screenH,
                screenW = screenW,
            )
        }
        if (resolved.frameDimensionsMissing) {
            return TapTargetPeek(
                resolved = true,
                frameDimensionsMissing = true,
                coordSpaceUsed = resolved.coordSpace.wireName,
                screenH = screenH,
                screenW = screenW,
            )
        }
        val candidates = collectClickableCandidates(screenW, screenH)
        val snap = LiveGeometryGuard.snapPointToNearbyClickable(
            px = resolved.px,
            py = resolved.py,
            candidates = candidates,
            screenW = screenW,
            screenH = screenH,
            densityDpi = metrics.densityDpi,
        )
        val pixelHit = findBestHitAtPixel(snap.px, snap.py)
        val hitLabel = snap.label.ifBlank { pixelHit.label }
        val hitZone = snap.zone.ifBlank { pixelHit.zone }
        val hitInWebView = snap.inWebView || pixelHit.inWebView
        val hitRect = snap.targetRect ?: pixelHit.rect
        return TapTargetPeek(
            resolved = true,
            px = snap.px,
            py = snap.py,
            hitLabel = hitLabel,
            coordSpaceUsed = resolved.coordSpace.wireName,
            snapped = snap.snapped,
            screenH = screenH,
            screenW = screenW,
            zone = hitZone,
            inWebView = hitInWebView,
            hitRect = hitRect,
        )
    }

    open fun peekBestMatchingNodeInfo(
        query: String,
        scope: String = "auto",
        userIntent: String = "",
    ): MatchedNodePeek? {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return null
        val match = findBestMatchingNodeDetailsAcrossWindows(cleanQuery, scope = scope, userIntent = userIntent)
            ?: return null
        val (screenW, screenH) = screenDimensions()
        return MatchedNodePeek(
            label = collectConciseNodeLabel(match.node),
            zone = match.zone,
            inWebView = match.inWebView,
            rect = Rect(match.rect),
            screenW = screenW,
            screenH = screenH,
        )
    }

    open fun peekBestMatchingNodeLabel(query: String): String {
        return peekBestMatchingNodeInfo(query)?.label.orEmpty()
    }

    /**
     * Fast-path tap for a node already located in the standby snapshot.
     * Fires cursor glide non-blockingly so ACTION_CLICK dispatches immediately while preserving
     * false-click transition/spinner verification to prevent accidental double-taps.
     */
    open suspend fun tapStandbyNodeFast(snapshot: IndexedScreenNode): JSONObject {
        val (screenW, screenH) = screenDimensions()
        val currentPkg = currentPrimaryAppPackage()
        if (isSnapshotStale(snapshot, currentPkg, screenW, screenH)) {
            return JSONObject()
                .put("ok", false)
                .put("appSwitched", true)
                .put("failureKind", LiveFailureKind.APP_SWITCHED.name)
                .put(
                    "error",
                    "Layar sudah berubah (${snapshot.packageName} -> $currentPkg atau resolusi berubah). Panggil observe_screen ulang sebelum mengetuk.",
                )
        }
        val liveMatch = findLiveNodeMatching(snapshot)
        if (liveMatch != null) {
            val snapWasFullScreen = LiveGeometryGuard.isFullScreenContainer(snapshot.rect, screenW, screenH)
            var clickableNode: AccessibilityNodeInfo? = liveMatch
            var depthUp = 0
            var firstClickable: AccessibilityNodeInfo? = null
            var firstClickableRect: Rect? = null
            while (clickableNode != null && depthUp < 6) {
                val candRect = Rect()
                clickableNode.getBoundsInScreen(candRect)
                if (depthUp > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH, clickableNode.isScrollable)) {
                    break
                }
                if (depthUp == 0 && !snapWasFullScreen && LiveGeometryGuard.isFullScreenContainer(candRect, screenW, screenH)) {
                    break
                }
                if (clickableNode.isClickable) {
                    firstClickable = clickableNode
                    firstClickableRect = if (candRect.width() > 0 && candRect.height() > 0) candRect else snapshot.rect
                    break
                }
                clickableNode = clickableNode.parent
                depthUp += 1
            }
            val liveRect = Rect().also { liveMatch.getBoundsInScreen(it) }
            val chosenRect = resolvePhysicalTapRect(liveRect, firstClickableRect, firstClickable, depthUp)
                .takeIf { it.width() > 0 && it.height() > 0 } ?: snapshot.rect
            val occluders = collectHigherLayerOccluders(liveMatch, chosenRect, screenW, screenH)
            val safePt = LiveGeometryGuard.pickSafeVisiblePointInRect(
                rect = chosenRect,
                screenW = screenW,
                screenH = screenH,
                occluders = occluders,
                minTopY = resolveStatusBarHeightPx(),
            ) ?: (chosenRect.centerX().coerceIn(0, (screenW - 1).coerceAtLeast(0)) to chosenRect.centerY().coerceIn(0, (screenH - 1).coerceAtLeast(0)))
            val cx = safePt.first
            val cy = safePt.second
            if (!snapshot.inWebView && !isNodeInsideWebView(liveMatch) && firstClickable != null) {
                val beforeSig = captureQuickScreenSignature()
                val beforeChecked = when {
                    runCatching { firstClickable.isCheckable }.getOrDefault(false) ->
                        runCatching { firstClickable.isChecked }.getOrDefault(false)
                    findSingleDescendantCheckableState(firstClickable) != null ->
                        findSingleDescendantCheckableState(firstClickable)
                    snapshot.checkable -> snapshot.checked
                    else -> null
                }
                cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
                cursorOverlayController?.moveToAndAwait(cx.toFloat(), cy.toFloat(), awaitArrival = false, actionLabel = "")
                if (firstClickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    cursorOverlayController?.triggerTapRipple(cx.toFloat(), cy.toFloat(), doubleTap = false, actionLabel = "Ketuk")
                    val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                    return JSONObject()
                        .put("ok", true)
                        .put("matched", snapshot.bestLabel)
                        .put("method", "fast_action_click")
                        .put("x", lx)
                        .put("y", ly)
                        .put("px", cx)
                        .put("py", cy)
                }
                if (verifyFalseActionClickAlreadyTookEffect(beforeSig, firstClickable, snapshot, beforeChecked)) {
                    cursorOverlayController?.triggerTapRipple(cx.toFloat(), cy.toFloat(), doubleTap = false, actionLabel = "Ketuk")
                    val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                    return JSONObject()
                        .put("ok", true)
                        .put("matched", snapshot.bestLabel)
                        .put("method", "fast_action_click_verified_change")
                        .put("screenChanged", true)
                        .put("x", lx)
                        .put("y", ly)
                        .put("px", cx)
                        .put("py", cy)
                }
            }
            if (chosenRect.width() > 0 && chosenRect.height() > 0) {
                return tapPixel(cx, cy)
                    .put("matched", snapshot.bestLabel)
                    .put("method", "fast_gesture_tap")
            }
        }
        return tapScreenNode(snapshot)
    }

    open suspend fun tapScreenNode(snapshot: IndexedScreenNode): JSONObject {
        val (screenW, screenH) = screenDimensions()
        val liveMatch = findLiveNodeMatching(snapshot)
        if (liveMatch != null) {
            val snapWasFullScreen = LiveGeometryGuard.isFullScreenContainer(snapshot.rect, screenW, screenH)
            var clickableNode: AccessibilityNodeInfo? = liveMatch
            var depthUp = 0
            var firstClickable: AccessibilityNodeInfo? = null
            var firstClickableRect: Rect? = null
            while (clickableNode != null && depthUp < 6) {
                val candRect = Rect()
                clickableNode.getBoundsInScreen(candRect)
                if (depthUp > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH, clickableNode.isScrollable)) {
                    break
                }
                if (depthUp == 0 && !snapWasFullScreen && LiveGeometryGuard.isFullScreenContainer(candRect, screenW, screenH)) {
                    break
                }
                if (clickableNode.isClickable) {
                    firstClickable = clickableNode
                    firstClickableRect = if (candRect.width() > 0 && candRect.height() > 0) candRect else snapshot.rect
                    break
                }
                clickableNode = clickableNode.parent
                depthUp += 1
            }
            val metrics = resolveActiveDisplayMetrics()
            val (frameW, frameH) = activeFrameDimensions()
            val liveRect = Rect().also { liveMatch.getBoundsInScreen(it) }
            val chosenRect = resolvePhysicalTapRect(liveRect, firstClickableRect, firstClickable, depthUp)
                .takeIf { it.width() > 0 && it.height() > 0 } ?: snapshot.rect
            val occluders = collectHigherLayerOccluders(liveMatch, chosenRect, screenW, screenH)
            val safePt = LiveGeometryGuard.pickSafeVisiblePointInRect(
                rect = chosenRect,
                screenW = screenW,
                screenH = screenH,
                occluders = occluders,
                minTopY = resolveStatusBarHeightPx(),
            ) ?: (chosenRect.centerX().coerceIn(0, (screenW - 1).coerceAtLeast(0)) to chosenRect.centerY().coerceIn(0, (screenH - 1).coerceAtLeast(0)))
            val cx = safePt.first
            val cy = safePt.second
            recordUnifiedTapDiagnostics(
                tool = "tap_screen_node",
                coordSpace = "node_rect",
                rawPx = cx,
                rawPy = cy,
                finalPx = cx,
                finalPy = cy,
                snapped = false,
                dx = 0,
                dy = 0,
                targetLabel = snapshot.bestLabel,
                targetRect = chosenRect,
                metrics = metrics,
                frameW = frameW,
                frameH = frameH,
            )
            if (snapshot.inWebView || isNodeInsideWebView(liveMatch)) {
                val beforeSig = captureQuickScreenSignature()
                val res = tapPixel(cx, cy, precomputedBeforeSig = beforeSig)
                val afterSig = captureQuickScreenSignature()
                val screenChanged = beforeSig.isNotEmpty() && afterSig.isNotEmpty() && afterSig != beforeSig
                return res
                    .put("matched", snapshot.bestLabel)
                    .put("method", "webview_gesture_tap_exact")
                    .put("screenChanged", screenChanged)
            }
            if (firstClickable != null) {
                val beforeSig = captureQuickScreenSignature()
                val beforeChecked = when {
                    runCatching { firstClickable.isCheckable }.getOrDefault(false) ->
                        runCatching { firstClickable.isChecked }.getOrDefault(false)
                    findSingleDescendantCheckableState(firstClickable) != null ->
                        findSingleDescendantCheckableState(firstClickable)
                    snapshot.checkable -> snapshot.checked
                    else -> null
                }
                cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
                cursorOverlayController?.moveToAndAwait(cx.toFloat(), cy.toFloat(), awaitArrival = false, actionLabel = "")
                if (firstClickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    cursorOverlayController?.triggerTapRipple(cx.toFloat(), cy.toFloat(), doubleTap = false, actionLabel = "Ketuk")
                    val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                    return JSONObject()
                        .put("ok", true)
                        .put("matched", snapshot.bestLabel)
                        .put("method", "action_click")
                        .put("x", lx)
                        .put("y", ly)
                        .put("px", cx)
                        .put("py", cy)
                }
                if (verifyFalseActionClickAlreadyTookEffect(beforeSig, firstClickable, snapshot, beforeChecked)) {
                    cursorOverlayController?.triggerTapRipple(cx.toFloat(), cy.toFloat(), doubleTap = false, actionLabel = "Ketuk")
                    val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                    return JSONObject()
                        .put("ok", true)
                        .put("matched", snapshot.bestLabel)
                        .put("method", "action_click_verified_change")
                        .put("screenChanged", true)
                        .put("x", lx)
                        .put("y", ly)
                        .put("px", cx)
                        .put("py", cy)
                }
            }
            if (chosenRect.width() > 0 && chosenRect.height() > 0) {
                return tapPixel(cx, cy)
                    .put("matched", snapshot.bestLabel)
                    .put("method", "gesture_tap_exact")
            }
        }
        val currentPkg = currentPrimaryAppPackage()
        if (!isSnapshotStale(snapshot, currentPkg, screenW, screenH) &&
            snapshot.rect.width() > 4 &&
            snapshot.rect.height() > 4 &&
            !LiveGeometryGuard.isFullScreenContainer(snapshot.rect, screenW, screenH)
        ) {
            return tapPixel(snapshot.rect.centerX(), snapshot.rect.centerY())
                .put("matched", snapshot.bestLabel)
                .put("method", "gesture_tap_snapshot")
        }
        return JSONObject()
            .put("ok", false)
            .put("error", "Elemen \"${snapshot.bestLabel}\" tidak lagi tersedia di layar aktif.")
    }

    open suspend fun longPressAt(
        x: Double? = null,
        y: Double? = null,
        px: Double? = null,
        py: Double? = null,
        coordSpace: String? = null,
        durationMs: Long = 700L,
    ): JSONObject {
        val bounded = durationMs.coerceIn(450L, 2_000L)
        return tapAt(x = x, y = y, px = px, py = py, coordSpace = coordSpace, durationMs = bounded)
            .put("durationMs", bounded)
    }

    suspend fun longPressNormalized(xNorm: Double, yNorm: Double, durationMs: Long = 700L): JSONObject {
        return longPressAt(
            x = xNorm,
            y = yNorm,
            coordSpace = LiveGeometryGuard.CoordSpace.NORMALIZED.wireName,
            durationMs = durationMs,
        )
    }

    suspend fun longPressElement(query: String? = null, index: Int? = null, durationMs: Long = 700L): JSONObject {
        val bounded = durationMs.coerceIn(450L, 2_000L)
        if (index != null) {
            val snapshot = lastIndexedNodes[index]
                ?: return JSONObject().put("ok", false).put("error", "Index $index tidak ada di snapshot terakhir.")
            val (screenW, screenH) = screenDimensions()
            val currentPkg = currentPrimaryAppPackage()
            if (isSnapshotStale(snapshot, currentPkg, screenW, screenH)) {
                return JSONObject()
                    .put("ok", false)
                    .put("appSwitched", true)
                    .put("failureKind", LiveFailureKind.APP_SWITCHED.name)
                    .put("error", "Layar sudah berubah (${snapshot.packageName} -> $currentPkg). Panggil observe_screen ulang.")
            }
            val liveMatch = findLiveNodeMatching(snapshot)
            if (liveMatch != null) {
                var target: AccessibilityNodeInfo? = liveMatch
                var up = 0
                while (target != null && up < 5) {
                    val candRect = Rect()
                    target.getBoundsInScreen(candRect)
                    if (up > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH, target.isScrollable)) {
                        break
                    }
                    if (target.isLongClickable) {
                        val targetRect = if (candRect.width() > 0 && candRect.height() > 0) candRect else snapshot.rect
                        val cx = targetRect.centerX().coerceIn(0, (screenW - 1).coerceAtLeast(0))
                        val cy = targetRect.centerY().coerceIn(0, (screenH - 1).coerceAtLeast(0))
                        cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
                        cursorOverlayController?.moveToAndAwait(cx.toFloat(), cy.toFloat(), awaitArrival = true, actionLabel = "")
                        cursorOverlayController?.startLongPressHalo(cx.toFloat(), cy.toFloat(), bounded, actionLabel = "Tahan")
                        val actionOk = target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                        cursorOverlayController?.finishLongPressHalo()
                        if (actionOk) {
                            val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                            return JSONObject()
                                .put("ok", true)
                                .put("index", index)
                                .put("matched", snapshot.bestLabel)
                                .put("method", "action_long_click")
                                .put("x", lx)
                                .put("y", ly)
                                .put("px", cx)
                                .put("py", cy)
                        }
                    }
                    target = target.parent
                    up += 1
                }
                val liveRect = Rect()
                liveMatch.getBoundsInScreen(liveRect)
                if (liveRect.width() > 0 && liveRect.height() > 0) {
                    return tapPixel(liveRect.centerX(), liveRect.centerY(), durationMs = bounded)
                        .put("index", index)
                        .put("matched", snapshot.bestLabel)
                        .put("method", "gesture_long_press_exact")
                        .put("durationMs", bounded)
                }
            }
            // Safety guard: never long-press stale cached coordinates when an element vanished.
            return JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    if (snapshot.bestLabel.isNotBlank()) {
                        "Elemen #$index (\"${snapshot.bestLabel}\") sudah tidak ada di posisi semula. Panggil observe_screen ulang."
                    } else {
                        "Elemen #$index sudah tidak ditemukan di layar aktif. Panggil observe_screen ulang."
                    },
                )
        }

        val q = query?.trim().orEmpty()
        if (q.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Isi target text, index, atau koordinat x/y untuk tekan lama.")
        }
        val best = findBestMatchingNodeAcrossWindows(q)
            ?: return JSONObject().put("ok", false).put("error", "Elemen \"$q\" tidak ditemukan.")
        val label = best.text?.toString()?.takeIf { it.isNotBlank() } ?: best.contentDescription?.toString().orEmpty()

        val (screenW, screenH) = screenDimensions()
        var target: AccessibilityNodeInfo? = best
        var up = 0
        while (target != null && up < 5) {
            val candRect = Rect()
            target.getBoundsInScreen(candRect)
            if (up > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH, target.isScrollable)) {
                break
            }
            if (target.isLongClickable) {
                val targetRect = if (candRect.width() > 0 && candRect.height() > 0) candRect else Rect().also { best.getBoundsInScreen(it) }
                val cx = targetRect.centerX().coerceIn(0, (screenW - 1).coerceAtLeast(0))
                val cy = targetRect.centerY().coerceIn(0, (screenH - 1).coerceAtLeast(0))
                cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
                cursorOverlayController?.moveToAndAwait(cx.toFloat(), cy.toFloat(), awaitArrival = true, actionLabel = "")
                cursorOverlayController?.startLongPressHalo(cx.toFloat(), cy.toFloat(), bounded, actionLabel = "Tahan")
                val actionOk = target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                cursorOverlayController?.finishLongPressHalo()
                if (actionOk) {
                    val (lx, ly) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)
                    return JSONObject()
                        .put("ok", true)
                        .put("matched", label)
                        .put("method", "action_long_click")
                        .put("x", lx)
                        .put("y", ly)
                        .put("px", cx)
                        .put("py", cy)
                }
            }
            target = target.parent
            up += 1
        }
        val rect = Rect()
        best.getBoundsInScreen(rect)
        return tapPixel(rect.centerX(), rect.centerY(), durationMs = bounded)
            .put("matched", label)
            .put("method", "gesture_long_press_exact")
            .put("durationMs", bounded)
    }

    open suspend fun doubleTapAt(
        x: Double? = null,
        y: Double? = null,
        px: Double? = null,
        py: Double? = null,
        coordSpace: String? = null,
    ): JSONObject {
        val metrics = resolveActiveDisplayMetrics()
        val screenW = metrics.widthPx.coerceAtLeast(320)
        val screenH = metrics.heightPx.coerceAtLeast(320)
        val (frameW, frameH) = activeFrameDimensions()
        val resolved = LiveGeometryGuard.resolvePointToPixel(
            x = x,
            y = y,
            px = px,
            py = py,
            coordSpaceRaw = coordSpace,
            screenW = screenW,
            screenH = screenH,
            frameW = frameW,
            frameH = frameH,
        ) ?: return JSONObject()
            .put("ok", false)
            .put("error", "Koordinat x/y atau px/py wajib diisi.")

        if (resolved.frameOrientationMismatch) {
            return JSONObject()
                .put("ok", false)
                .put("orientationMismatch", true)
                .put("coordSpaceUsed", resolved.coordSpace.wireName)
                .put(
                    "error",
                    "Orientasi frame (${frameW}x$frameH) tidak sesuai orientasi layar aktif (${screenW}x$screenH). Panggil observe_screen ulang sebelum double-tap.",
                )
        }
        if (resolved.frameDimensionsMissing) {
            return JSONObject()
                .put("ok", false)
                .put("frameDimensionsMissing", true)
                .put("coordSpaceUsed", resolved.coordSpace.wireName)
                .put(
                    "error",
                    "Dimensi frame tangkapan belum tersedia untuk coord_space='frame_pixel'. Gunakan x/y ternormalisasi (0..1000, coord_space='normalized').",
                )
        }

        val origin = cursorOverlayController?.getOverlayOriginPx() ?: (0 to 0)
        cursorOverlayController?.showTargetDebugOverlay(
            px = resolved.px.toFloat(),
            py = resolved.py.toFloat(),
            targetRect = null,
            label = "2× ${resolved.px},${resolved.py}",
        )
        cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
        cursorOverlayController?.moveToAndAwait(resolved.px.toFloat(), resolved.py.toFloat(), awaitArrival = true, actionLabel = "")
        val path1 = Path().apply { moveTo(resolved.px.toFloat(), resolved.py.toFloat()) }
        val path2 = Path().apply { moveTo(resolved.px.toFloat(), resolved.py.toFloat()) }
        val stroke1 = GestureDescription.StrokeDescription(path1, 0L, 60L)
        val stroke2 = GestureDescription.StrokeDescription(path2, 130L, 60L)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke1)
            .addStroke(stroke2)
            .build()
        val ok = dispatchGestureAsync(gesture)
        if (ok) {
            cursorOverlayController?.triggerTapRipple(resolved.px.toFloat(), resolved.py.toFloat(), doubleTap = true, actionLabel = "2× Ketuk")
        }
        LiveDeviceControlBridge.recordCoordinateLog(
            LiveCoordinateLogEntry(
                timestampMs = System.currentTimeMillis(),
                tool = "double_tap",
                coordSpace = resolved.coordSpace.wireName,
                rawPx = resolved.px,
                rawPy = resolved.py,
                finalPx = resolved.px,
                finalPy = resolved.py,
                snapped = false,
                dx = 0,
                dy = 0,
                tappedElement = findBestNodeAtPixel(resolved.px, resolved.py),
                overlayMode = LiveDeviceControlBridge.cursorOverlayMode.value,
                overlayOriginX = origin.first,
                overlayOriginY = origin.second,
                orientation = metrics.orientation,
                frameW = frameW,
                frameH = frameH,
            ),
        )
        val explicitSpace = LiveGeometryGuard.parseCoordSpace(coordSpace)
        val coordSpaceWarning = if (
            resolved.coordSpace == LiveGeometryGuard.CoordSpace.PIXEL &&
            explicitSpace != LiveGeometryGuard.CoordSpace.PIXEL &&
            px != null && py != null &&
            LiveGeometryGuard.isLikelyNormalizedCoordPassedAsPixel(resolved.px, resolved.py, screenW, screenH)
        ) {
            "Koordinat (${resolved.px},${resolved.py}) tampak seperti nilai normalized (0..1000) yang dikirim ke px/py tanpa coord_space='normalized'."
        } else {
            null
        }
        return JSONObject()
            .put("ok", ok)
            .put("x", resolved.xNorm)
            .put("y", resolved.yNorm)
            .put("px", resolved.px)
            .put("py", resolved.py)
            .put("screenWidthPx", screenW)
            .put("screenHeightPx", screenH)
            .put("orientation", metrics.orientation)
            .put("rotationDegrees", metrics.rotationDegrees)
            .put("coordSpaceUsed", resolved.coordSpace.wireName)
            .put("overlayOriginPx", "${origin.first},${origin.second}")
            .apply {
                if (!coordSpaceWarning.isNullOrBlank()) put("coordSpaceWarning", coordSpaceWarning)
                if (!ok) put("error", "Double tap dibatalkan oleh sistem.")
            }
    }

    suspend fun doubleTapNormalized(xNorm: Double, yNorm: Double): JSONObject {
        return doubleTapAt(
            x = xNorm,
            y = yNorm,
            coordSpace = LiveGeometryGuard.CoordSpace.NORMALIZED.wireName,
        )
    }

    open suspend fun dragGesture(
        startX: Double,
        startY: Double,
        endX: Double,
        endY: Double,
        durationMs: Long = 350L,
    ): JSONObject {
        return dragGestureCalibrated(
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            durationMs = durationMs,
            coordSpace = LiveGeometryGuard.CoordSpace.NORMALIZED.wireName,
        )
    }

    open suspend fun dragGestureCalibrated(
        startX: Double? = null,
        startY: Double? = null,
        endX: Double? = null,
        endY: Double? = null,
        startPx: Double? = null,
        startPy: Double? = null,
        endPx: Double? = null,
        endPy: Double? = null,
        coordSpace: String? = null,
        durationMs: Long = 350L,
    ): JSONObject {
        val metrics = resolveActiveDisplayMetrics()
        val screenW = metrics.widthPx.coerceAtLeast(320)
        val screenH = metrics.heightPx.coerceAtLeast(320)
        val (frameW, frameH) = activeFrameDimensions()
        val effectiveCoordSpace = coordSpace?.trim()?.takeIf { it.isNotEmpty() } ?: run {
            val hasAnyPx = (startPx != null && !startPx.isNaN() && startPy != null && !startPy.isNaN()) ||
                (endPx != null && !endPx.isNaN() && endPy != null && !endPy.isNaN())
            val anyExceedsNorm = listOfNotNull(startX, startY, endX, endY, startPx, startPy, endPx, endPy)
                .any { !it.isNaN() && it > 1000.0 }
            if (hasAnyPx || anyExceedsNorm) LiveGeometryGuard.CoordSpace.PIXEL.wireName else null
        }
        val resolvedStart = LiveGeometryGuard.resolvePointToPixel(
            x = startX,
            y = startY,
            px = startPx,
            py = startPy,
            coordSpaceRaw = effectiveCoordSpace,
            screenW = screenW,
            screenH = screenH,
            frameW = frameW,
            frameH = frameH,
        )
        val resolvedEnd = LiveGeometryGuard.resolvePointToPixel(
            x = endX,
            y = endY,
            px = endPx,
            py = endPy,
            coordSpaceRaw = effectiveCoordSpace,
            screenW = screenW,
            screenH = screenH,
            frameW = frameW,
            frameH = frameH,
        )
        if (resolvedStart == null || resolvedEnd == null) {
            return JSONObject()
                .put("ok", false)
                .put("error", "Koordinat awal dan akhir drag wajib diisi.")
        }
        if (resolvedStart.frameOrientationMismatch || resolvedEnd.frameOrientationMismatch) {
            return JSONObject()
                .put("ok", false)
                .put("orientationMismatch", true)
                .put(
                    "error",
                    "Orientasi frame (${frameW}x$frameH) tidak sesuai orientasi layar aktif (${screenW}x$screenH). Panggil observe_screen ulang sebelum menggeser.",
                )
        }
        if (resolvedStart.frameDimensionsMissing || resolvedEnd.frameDimensionsMissing) {
            return JSONObject()
                .put("ok", false)
                .put("frameDimensionsMissing", true)
                .put("coordSpaceUsed", resolvedStart.coordSpace.wireName)
                .put(
                    "error",
                    "Dimensi frame tangkapan belum tersedia untuk coord_space='frame_pixel'. Gunakan start_x/start_y/end_x/end_y ternormalisasi (0..1000, coord_space='normalized').",
                )
        }

        val origin = cursorOverlayController?.getOverlayOriginPx() ?: (0 to 0)
        val boundedMs = durationMs.coerceIn(120L, 1_500L)
        cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
        cursorOverlayController?.moveToAndAwait(resolvedStart.px.toFloat(), resolvedStart.py.toFloat(), awaitArrival = true, actionLabel = "")
        cursorOverlayController?.animateDragAlong(
            startPx = resolvedStart.px.toFloat(),
            startPy = resolvedStart.py.toFloat(),
            endPx = resolvedEnd.px.toFloat(),
            endPy = resolvedEnd.py.toFloat(),
            durationMs = boundedMs,
            actionLabel = "Geser",
        )
        val path = Path().apply {
            moveTo(resolvedStart.px.toFloat(), resolvedStart.py.toFloat())
            lineTo(resolvedEnd.px.toFloat(), resolvedEnd.py.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, boundedMs)
        val ok = try {
            dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke).build())
        } finally {
            cursorOverlayController?.finishDrag(resolvedEnd.px.toFloat(), resolvedEnd.py.toFloat())
        }
        LiveDeviceControlBridge.recordCoordinateLog(
            LiveCoordinateLogEntry(
                timestampMs = System.currentTimeMillis(),
                tool = "drag_swipe",
                coordSpace = resolvedStart.coordSpace.wireName,
                rawPx = resolvedStart.px,
                rawPy = resolvedStart.py,
                finalPx = resolvedEnd.px,
                finalPy = resolvedEnd.py,
                snapped = false,
                dx = resolvedEnd.px - resolvedStart.px,
                dy = resolvedEnd.py - resolvedStart.py,
                tappedElement = findBestNodeAtPixel(resolvedStart.px, resolvedStart.py),
                overlayMode = LiveDeviceControlBridge.cursorOverlayMode.value,
                overlayOriginX = origin.first,
                overlayOriginY = origin.second,
                orientation = metrics.orientation,
                frameW = frameW,
                frameH = frameH,
            ),
        )
        return JSONObject()
            .put("ok", ok)
            .put("from", JSONArray().put(resolvedStart.xNorm).put(resolvedStart.yNorm))
            .put("to", JSONArray().put(resolvedEnd.xNorm).put(resolvedEnd.yNorm))
            .put("fromPx", JSONArray().put(resolvedStart.px).put(resolvedStart.py))
            .put("toPx", JSONArray().put(resolvedEnd.px).put(resolvedEnd.py))
            .put("screenWidthPx", screenW)
            .put("screenHeightPx", screenH)
            .put("orientation", metrics.orientation)
            .put("rotationDegrees", metrics.rotationDegrees)
            .put("coordSpaceUsed", resolvedStart.coordSpace.wireName)
            .put("durationMs", boundedMs)
            .apply { if (!ok) put("error", "Gesture geser gagal dijalankan sistem.") }
    }

    /**
     * Executes a validated sequence of actions (`tap`, `double_tap`, `long_press`, `drag`, `wait`)
     * in one round-trip with strict per-action safety checkpoints (privacy screen, foreground app
     * switch, display orientation change, and coroutine cancellation).
     */
    open suspend fun executeActionBatch(
        actionsRaw: JSONArray?,
        defaultCoordSpace: String? = null,
        defaultDelayMs: Long = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.DEFAULT_BATCH_DELAY_MS,
        defaultSnapToNode: Boolean = false,
        delayFn: suspend (Long) -> Unit = { delay(it) },
    ): JSONObject {
        val parse = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.parseBatchActions(
            actionsRaw = actionsRaw,
            defaultCoordSpace = defaultCoordSpace,
            defaultDelayMs = defaultDelayMs,
            defaultSnapToNode = defaultSnapToNode,
        )
        if (parse is com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.BatchParseResult.Invalid) {
            return JSONObject()
                .put("ok", false)
                .put("executedCount", 0)
                .put("totalCount", actionsRaw?.length() ?: 0)
                .put("error", parse.error)
        }
        val actions = (parse as com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.BatchParseResult.Valid).actions
        val initialMetrics = resolveActiveDisplayMetrics()
        val initialOrientation = initialMetrics.orientation
        val initialPkg = getCurrentForegroundPackage().trim()
        if (com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(initialPkg)) {
            return JSONObject()
                .put("ok", false)
                .put("abortedBySensitiveScreen", true)
                .put("executedCount", 0)
                .put("totalCount", actions.size)
                .put("stoppedAtIndex", 0)
                .put("error", "Batch dihentikan karena layar sensitif sedang aktif.")
        }

        var executedCount = 0
        var abortedBySensitive = false
        var abortedByAppSwitch = false
        var orientationChanged = false
        var stoppedAtIndex = -1
        var stopError: String? = null
        val stepErrors = JSONArray()

        for ((idx, action) in actions.withIndex()) {
            currentCoroutineContext().ensureActive()

            val curPkg = getCurrentForegroundPackage().trim()
            if (com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(curPkg)) {
                abortedBySensitive = true
                stoppedAtIndex = idx
                stopError = "Batch dihentikan di aksi #$idx karena layar sensitif aktif ($curPkg)."
                break
            }
            if (initialPkg.isNotBlank() && curPkg.isNotBlank() && !curPkg.equals(initialPkg, ignoreCase = true)) {
                abortedByAppSwitch = true
                stoppedAtIndex = idx
                stopError = "Batch dihentikan di aksi #$idx karena aplikasi berpindah dari $initialPkg ke $curPkg."
                break
            }
            val curMetrics = resolveActiveDisplayMetrics()
            if (curMetrics.orientation != initialOrientation) {
                orientationChanged = true
                stoppedAtIndex = idx
                stopError = "Batch dihentikan di aksi #$idx karena orientasi layar berubah ($initialOrientation -> ${curMetrics.orientation})."
                break
            }

            LiveDeviceControlBridge.markAiGestureDispatch(1_200L)
            val outcome = when (action.type) {
                com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.BatchActionType.WAIT -> {
                    if (action.waitMs > 0L) delayFn(action.waitMs)
                    JSONObject().put("ok", true)
                }
                com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.BatchActionType.TAP -> tapAtWithOptions(
                    x = action.x,
                    y = action.y,
                    px = action.px,
                    py = action.py,
                    coordSpace = action.coordSpace,
                    durationMs = action.durationMs ?: com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.DEFAULT_TAP_DURATION_MS,
                    snapToNode = action.snapToNode,
                )
                com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.BatchActionType.DOUBLE_TAP -> doubleTapAt(
                    x = action.x,
                    y = action.y,
                    px = action.px,
                    py = action.py,
                    coordSpace = action.coordSpace,
                )
                com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.BatchActionType.LONG_PRESS -> tapAtWithOptions(
                    x = action.x,
                    y = action.y,
                    px = action.px,
                    py = action.py,
                    coordSpace = action.coordSpace,
                    durationMs = action.durationMs ?: com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.DEFAULT_LONG_PRESS_DURATION_MS,
                    snapToNode = action.snapToNode,
                )
                com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.BatchActionType.DRAG -> dragGestureCalibrated(
                    startX = action.x,
                    startY = action.y,
                    endX = action.endX,
                    endY = action.endY,
                    startPx = action.px,
                    startPy = action.py,
                    endPx = action.endPx,
                    endPy = action.endPy,
                    coordSpace = action.coordSpace,
                    durationMs = action.durationMs ?: com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.DEFAULT_DRAG_DURATION_MS,
                )
            }

            if (!outcome.optBoolean("ok", false)) {
                stoppedAtIndex = idx
                val errMsg = outcome.optString("error").ifBlank { "Aksi ${action.type.wireName} pada indeks $idx gagal dijalankan." }
                stopError = errMsg
                stepErrors.put(JSONObject().put("index", idx).put("type", action.type.wireName).put("error", errMsg))
                if (outcome.optBoolean("orientationMismatch", false)) orientationChanged = true
                break
            }
            executedCount += 1
            if (idx < actions.lastIndex && action.delayAfterMs > 0L) {
                delayFn(action.delayAfterMs)
            }
        }

        val allSucceeded = executedCount == actions.size && stopError == null
        return JSONObject()
            .put("ok", allSucceeded)
            .put("executedCount", executedCount)
            .put("totalCount", actions.size)
            .put("partial", executedCount in 1 until actions.size)
            .put("abortedBySensitiveScreen", abortedBySensitive)
            .put("abortedByUserAppSwitch", abortedByAppSwitch)
            .put("orientationMismatch", orientationChanged)
            .put("orientation", initialOrientation)
            .put("screenWidthPx", initialMetrics.widthPx)
            .put("screenHeightPx", initialMetrics.heightPx)
            .apply {
                if (stoppedAtIndex >= 0) put("stoppedAtIndex", stoppedAtIndex)
                if (!stopError.isNullOrBlank()) put("error", stopError)
                if (stepErrors.length() > 0) put("stepErrors", stepErrors)
            }
    }

    /**
     * Draws one or more multi-point polylines/curves on the active screen via chunked
     * `GestureDescription.StrokeDescription` chains (`continueStroke`), strictly bypassing node
     * snapping and clamping points inside `targetRegion` when provided.
     */
    open suspend fun drawStrokes(
        strokesRaw: JSONArray?,
        targetRegionObj: JSONObject? = null,
        coordSpace: String? = null,
        defaultStrokeDurationMs: Long = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.DEFAULT_STROKE_DURATION_MS,
        pauseBetweenStrokesMs: Long = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.DEFAULT_PAUSE_BETWEEN_STROKES_MS,
        smooth: Boolean = true,
        delayFn: suspend (Long) -> Unit = { delay(it) },
    ): JSONObject {
        val strokeParse = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.parseStrokes(
            strokesRaw = strokesRaw,
            defaultDurationMs = defaultStrokeDurationMs,
        )
        if (strokeParse is com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.StrokeParseResult.Invalid) {
            return JSONObject()
                .put("ok", false)
                .put("strokesCompleted", 0)
                .put("totalStrokes", strokesRaw?.length() ?: 0)
                .put("error", strokeParse.error)
        }
        val strokes = (strokeParse as com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.StrokeParseResult.Valid).strokes

        val initialMetrics = resolveActiveDisplayMetrics()
        val screenW = initialMetrics.widthPx.coerceAtLeast(320)
        val screenH = initialMetrics.heightPx.coerceAtLeast(320)
        val initialOrientation = initialMetrics.orientation
        val (frameW, frameH) = activeFrameDimensions()
        val initialPkg = getCurrentForegroundPackage().trim()

        if (com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(initialPkg)) {
            return JSONObject()
                .put("ok", false)
                .put("abortedBySensitiveScreen", true)
                .put("strokesCompleted", 0)
                .put("totalStrokes", strokes.size)
                .put("stoppedAtStrokeIndex", 0)
                .put("error", "Menggambar dihentikan karena layar sensitif sedang aktif.")
        }

        val regionParse = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.parseTargetRegion(targetRegionObj)
        val regionPx = when (regionParse) {
            is com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.RegionParseResult.Absent -> null
            is com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.RegionParseResult.Invalid -> {
                return JSONObject()
                    .put("ok", false)
                    .put("strokesCompleted", 0)
                    .put("totalStrokes", strokes.size)
                    .put("error", regionParse.error)
            }
            is com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.RegionParseResult.Valid -> {
                val (resolvedRegion, err) = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.resolveTargetRegionToPx(
                    region = regionParse.region,
                    screenW = screenW,
                    screenH = screenH,
                    frameW = frameW,
                    frameH = frameH,
                )
                if (resolvedRegion == null) {
                    return JSONObject()
                        .put("ok", false)
                        .put("strokesCompleted", 0)
                        .put("totalStrokes", strokes.size)
                        .put("error", err ?: "target_region tidak valid.")
                }
                resolvedRegion
            }
        }

        val resolvedStrokesPx = ArrayList<Pair<List<Pair<Float, Float>>, Long>>(strokes.size)
        for ((sIdx, strokeSpec) in strokes.withIndex()) {
            val ptsPx = ArrayList<Pair<Float, Float>>(strokeSpec.points.size)
            for (pt in strokeSpec.points) {
                val resolvedPt = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.resolveStrokePointToPixel(
                    point = pt,
                    regionPx = regionPx,
                    coordSpaceRaw = coordSpace,
                    screenW = screenW,
                    screenH = screenH,
                    frameW = frameW,
                    frameH = frameH,
                )
                if (!resolvedPt.ok) {
                    return JSONObject()
                        .put("ok", false)
                        .put("strokesCompleted", 0)
                        .put("totalStrokes", strokes.size)
                        .put("orientationMismatch", resolvedPt.orientationMismatch)
                        .put("frameDimensionsMissing", resolvedPt.frameDimensionsMissing)
                        .put("stoppedAtStrokeIndex", sIdx)
                        .put("error", resolvedPt.error ?: "Titik pada stroke #$sIdx tidak valid.")
                }
                ptsPx.add(resolvedPt.px to resolvedPt.py)
            }
            resolvedStrokesPx.add(ptsPx to strokeSpec.durationMs)
        }

        val boundedPauseMs = pauseBetweenStrokesMs.coerceIn(0L, com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.MAX_PAUSE_BETWEEN_STROKES_MS)
        val origin = cursorOverlayController?.getOverlayOriginPx() ?: (0 to 0)
        var strokesCompleted = 0
        var totalChunksDispatched = 0
        var abortedBySensitive = false
        var abortedByAppSwitch = false
        var orientationChanged = false
        var stoppedAtStrokeIndex = -1
        var stoppedAtChunkIndex = -1
        var stopError: String? = null

        for ((sIdx, pair) in resolvedStrokesPx.withIndex()) {
            val (pointsPx, strokeDurationMs) = pair
            val chunks = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.chunkStrokePixels(
                pointsPx = pointsPx,
                totalDurationMs = strokeDurationMs,
                strokeIndex = sIdx,
            )
            if (chunks.isEmpty()) continue

            val firstPt = pointsPx.first()
            cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
            cursorOverlayController?.moveToAndAwait(firstPt.first, firstPt.second, awaitArrival = true, actionLabel = "")

            var prevStrokeDesc: GestureDescription.StrokeDescription? = null
            var strokeSucceeded = true

            try {
                for (chunk in chunks) {
                    currentCoroutineContext().ensureActive()

                    val curPkg = getCurrentForegroundPackage().trim()
                    if (com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(curPkg)) {
                        abortedBySensitive = true
                        stoppedAtStrokeIndex = sIdx
                        stoppedAtChunkIndex = chunk.chunkIndex
                        stopError = "Menggambar dihentikan di stroke #$sIdx karena layar sensitif aktif ($curPkg)."
                        strokeSucceeded = false
                        break
                    }
                    if (initialPkg.isNotBlank() && curPkg.isNotBlank() && !curPkg.equals(initialPkg, ignoreCase = true)) {
                        abortedByAppSwitch = true
                        stoppedAtStrokeIndex = sIdx
                        stoppedAtChunkIndex = chunk.chunkIndex
                        stopError = "Menggambar dihentikan di stroke #$sIdx karena aplikasi berpindah dari $initialPkg ke $curPkg."
                        strokeSucceeded = false
                        break
                    }
                    val curMetrics = resolveActiveDisplayMetrics()
                    if (curMetrics.orientation != initialOrientation) {
                        orientationChanged = true
                        stoppedAtStrokeIndex = sIdx
                        stoppedAtChunkIndex = chunk.chunkIndex
                        stopError = "Menggambar dihentikan di stroke #$sIdx karena orientasi layar berubah ($initialOrientation -> ${curMetrics.orientation})."
                        strokeSucceeded = false
                        break
                    }

                    val chunkStart = chunk.pointsPx.first()
                    val chunkEnd = chunk.pointsPx.last()
                    val path = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.buildGesturePath(
                        pointsPx = chunk.pointsPx,
                        smooth = smooth,
                    )
                    val strokeDesc = if (prevStrokeDesc != null && prevStrokeDesc.willContinue()) {
                        runCatching {
                            prevStrokeDesc.continueStroke(path, 0L, chunk.durationMs, chunk.willContinue)
                        }.getOrElse {
                            GestureDescription.StrokeDescription(path, 0L, chunk.durationMs, chunk.willContinue)
                        }
                    } else {
                        GestureDescription.StrokeDescription(path, 0L, chunk.durationMs, chunk.willContinue)
                    }

                    LiveDeviceControlBridge.markAiGestureDispatch(chunk.durationMs + 900L)
                    cursorOverlayController?.animateDragAlong(
                        startPx = chunkStart.first,
                        startPy = chunkStart.second,
                        endPx = chunkEnd.first,
                        endPy = chunkEnd.second,
                        durationMs = chunk.durationMs,
                        actionLabel = "Gambar",
                    )

                    val ok = dispatchGestureAsync(GestureDescription.Builder().addStroke(strokeDesc).build())
                    if (!ok) {
                        stoppedAtStrokeIndex = sIdx
                        stoppedAtChunkIndex = chunk.chunkIndex
                        stopError = "Gesture stroke #$sIdx (chunk #${chunk.chunkIndex}) ditolak atau dibatalkan oleh sistem."
                        strokeSucceeded = false
                        break
                    }
                    prevStrokeDesc = strokeDesc
                    totalChunksDispatched += 1
                }
            } finally {
                val endPt = pointsPx.last()
                cursorOverlayController?.finishDrag(endPt.first, endPt.second)
            }

            if (!strokeSucceeded) break

            strokesCompleted += 1
            LiveDeviceControlBridge.recordCoordinateLog(
                LiveCoordinateLogEntry(
                    timestampMs = System.currentTimeMillis(),
                    tool = "draw_strokes",
                    coordSpace = if (regionPx != null) "target_region_normalized" else (coordSpace ?: LiveGeometryGuard.CoordSpace.NORMALIZED.wireName),
                    rawPx = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.roundCoord(pointsPx.first().first),
                    rawPy = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.roundCoord(pointsPx.first().second),
                    finalPx = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.roundCoord(pointsPx.last().first),
                    finalPy = com.adamstudio.workspace.harness.live.LiveCanvasAndBatchPlanner.roundCoord(pointsPx.last().second),
                    snapped = false,
                    dx = 0,
                    dy = 0,
                    tappedElement = "",
                    overlayMode = LiveDeviceControlBridge.cursorOverlayMode.value,
                    overlayOriginX = origin.first,
                    overlayOriginY = origin.second,
                    orientation = initialOrientation,
                    frameW = frameW,
                    frameH = frameH,
                ),
            )
            if (sIdx < resolvedStrokesPx.lastIndex && boundedPauseMs > 0L) {
                delayFn(boundedPauseMs)
            }
        }

        val allSucceeded = strokesCompleted == strokes.size && stopError == null
        return JSONObject()
            .put("ok", allSucceeded)
            .put("strokesCompleted", strokesCompleted)
            .put("totalStrokes", strokes.size)
            .put("chunksDispatched", totalChunksDispatched)
            .put("partial", strokesCompleted in 1 until strokes.size)
            .put("snapped", false)
            .put("smooth", smooth)
            .put("abortedBySensitiveScreen", abortedBySensitive)
            .put("abortedByUserAppSwitch", abortedByAppSwitch)
            .put("orientationMismatch", orientationChanged)
            .put("orientation", initialOrientation)
            .put("screenWidthPx", screenW)
            .put("screenHeightPx", screenH)
            .apply {
                if (regionPx != null) {
                    put(
                        "targetRegionPx",
                        JSONObject()
                            .put("left", regionPx.leftPx.toInt())
                            .put("top", regionPx.topPx.toInt())
                            .put("right", regionPx.rightPx.toInt())
                            .put("bottom", regionPx.bottomPx.toInt()),
                    )
                }
                if (stoppedAtStrokeIndex >= 0) put("stoppedAtStrokeIndex", stoppedAtStrokeIndex)
                if (stoppedAtChunkIndex >= 0) put("stoppedAtChunkIndex", stoppedAtChunkIndex)
                if (!stopError.isNullOrBlank()) put("error", stopError)
            }
    }

    open suspend fun swipeDirection(direction: String, amount: String = "medium"): JSONObject {
        return swipeDirectionAdaptive(direction = direction, amount = amount, escalationLevel = 0)
    }

    open suspend fun swipeDirectionAdaptive(
        direction: String,
        amount: String = "medium",
        escalationLevel: Int = 0,
    ): JSONObject {
        val cleanDir = direction.trim().lowercase()
        val cleanAmt = amount.trim().lowercase().ifBlank { "medium" }
        val metrics = resolveActiveDisplayMetrics()
        val screenW = metrics.widthPx.coerceAtLeast(320)
        val screenH = metrics.heightPx.coerceAtLeast(320)
        val bestMatch = findBestScrollableNodeWithAxis(cleanDir)
        val targetScrollable = bestMatch.node
        val detectedAxis = bestMatch.axis
        val axisMatched = detectedAxis.isBlank() || LiveGeometryGuard.axisMatchesDirection(detectedAxis, cleanDir)
        val rawRect = targetScrollable?.let { Rect().also { r -> it.getBoundsInScreen(r) } }
        val nodeClassName = targetScrollable?.className?.toString()?.substringAfterLast('.').orEmpty()
        val nodeViewId = targetScrollable?.viewIdResourceName?.substringAfter(":id/", "").orEmpty()
        val isWheelPicker = targetScrollable != null && LiveGeometryGuard.isWheelPickerContainer(
            className = nodeClassName,
            viewId = nodeViewId,
            rect = rawRect,
            screenW = screenW,
            screenH = screenH,
        )
        val targetRect = rawRect?.takeIf { r ->
            if (isWheelPicker) {
                r.width() >= (screenW * 0.08f) && r.height() >= (screenH * 0.08f)
            } else {
                r.width() >= (screenW * 0.14f) && r.height() >= (screenH * 0.10f)
            }
        }
        val isWebViewScrollable = targetScrollable != null && (
            isNodeInsideWebView(targetScrollable) ||
                LiveGeometryGuard.isWebViewContainerClass(targetScrollable.className?.toString().orEmpty()) ||
                hasSingleWebViewDescendant(targetScrollable)
            )
        val hasDominantChild = !isWebViewScrollable &&
            targetScrollable != null &&
            hasSingleDominantVisibleChild(targetScrollable, rawRect)
        val collectionRowCount = targetScrollable?.let {
            runCatching { it.collectionInfo?.rowCount ?: -1 }.getOrDefault(-1)
        } ?: -1
        val isVerticalPager = targetScrollable != null && !isWheelPicker && LiveGeometryGuard.isVerticalPagerContainer(
            className = nodeClassName,
            viewId = nodeViewId,
            rect = rawRect,
            screenW = screenW,
            screenH = screenH,
            scrollAxis = detectedAxis,
            hasDominantChild = hasDominantChild,
            collectionRowCount = collectionRowCount,
            inWebView = isWebViewScrollable,
        )
        val containerKind = when {
            isWheelPicker -> LiveGeometryGuard.ScrollContainerKind.WHEEL_PICKER
            isVerticalPager -> LiveGeometryGuard.ScrollContainerKind.VERTICAL_PAGER
            detectedAxis == LiveGeometryGuard.SCROLL_AXIS_HORIZONTAL -> LiveGeometryGuard.ScrollContainerKind.CAROUSEL
            else -> LiveGeometryGuard.ScrollContainerKind.LIST
        }
        val profile = LiveGeometryGuard.computeAdaptiveScrollProfile(
            amount = cleanAmt,
            containerKind = containerKind,
            escalationLevel = escalationLevel,
        )
        val coords = if (targetRect != null && axisMatched) {
            LiveGeometryGuard.computeSwipeCoordsInBounds(
                direction = cleanDir,
                amount = cleanAmt,
                containerRect = targetRect,
                screenW = screenW,
                screenH = screenH,
                compactWheelMode = isWheelPicker,
                fractionOverride = profile.travelFraction,
            )
        } else {
            LiveGeometryGuard.computeSwipeCoordsInBounds(
                direction = cleanDir,
                amount = cleanAmt,
                containerRect = Rect(0, 0, screenW, screenH),
                screenW = screenW,
                screenH = screenH,
                compactWheelMode = false,
                fractionOverride = profile.travelFraction,
            )
        } ?: return JSONObject()
            .put("ok", false)
            .put("error", "Arah tidak valid: gunakan up, down, left, atau right.")

        val timing = profile.timing
        cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
        cursorOverlayController?.moveToAndAwait(coords[0], coords[1], awaitArrival = true, actionLabel = "")
        cursorOverlayController?.animateDragAlong(
            startPx = coords[0],
            startPy = coords[1],
            endPx = coords[2],
            endPy = coords[3],
            durationMs = timing.moveDurationMs.coerceAtLeast(120L),
            actionLabel = "Gulir",
        )
        val beforeScrollSig = captureQuickScreenSignature()
        val gestureOk = try {
            dispatchHumanScrollGesture(coords, timing, useSingleStroke = profile.useSingleStroke)
        } finally {
            cursorOverlayController?.finishDrag(coords[2], coords[3])
        }
        if (gestureOk) {
            return JSONObject()
                .put("ok", true)
                .put("direction", cleanDir)
                .put("amount", cleanAmt)
                .put("escalationLevel", escalationLevel)
                .put("containerKind", containerKind.name.lowercase())
                .put("durationMs", timing.totalDurationMs)
                .put("containerScoped", targetRect != null && axisMatched)
                .put("orientation", metrics.orientation)
                .put("method", if (profile.useSingleStroke) "adaptive_momentum_scroll" else "human_gesture_scroll")
                .apply {
                    if (detectedAxis.isNotBlank()) put("detectedContainerAxis", detectedAxis)
                    if (!axisMatched && detectedAxis.isNotBlank()) {
                        val expectedDirs = if (detectedAxis == LiveGeometryGuard.SCROLL_AXIS_HORIZONTAL) "left/right" else "up/down"
                        put("axisWarning", "Container aktif bersumbu '$detectedAxis'; disarankan arah $expectedDirs.")
                    }
                }
        }

        // Before falling back to ACTION_SCROLL after a timed-out/cancelled gesture callback,
        // verify whether the screen actually scrolled already so we never double-scroll.
        if (beforeScrollSig.isNotEmpty()) {
            var afterScrollSig = captureQuickScreenSignature()
            if (afterScrollSig == beforeScrollSig) {
                delay(120L)
                afterScrollSig = captureQuickScreenSignature()
            }
            if (afterScrollSig.isNotEmpty() && afterScrollSig != beforeScrollSig) {
                return JSONObject()
                    .put("ok", true)
                    .put("direction", cleanDir)
                    .put("amount", cleanAmt)
                    .put("escalationLevel", escalationLevel)
                    .put("containerKind", containerKind.name.lowercase())
                    .put("durationMs", timing.totalDurationMs)
                    .put("containerScoped", targetRect != null && axisMatched)
                    .put("orientation", metrics.orientation)
                    .put("screenChanged", true)
                    .put("method", "human_gesture_scroll_verified_change")
                    .apply { if (detectedAxis.isNotBlank()) put("detectedContainerAxis", detectedAxis) }
            }
        }

        // Fallback: invoke native Accessibility scroll action matching requested direction.
        val scrollable = targetScrollable ?: findLargestScrollableNode()
        if (scrollable != null) {
            val actionOk = performDirectionalAccessibilityScroll(scrollable, cleanDir)
            if (actionOk) {
                return JSONObject()
                    .put("ok", true)
                    .put("direction", cleanDir)
                    .put("amount", cleanAmt)
                    .put("orientation", metrics.orientation)
                    .put("method", "action_scroll")
                    .apply { if (detectedAxis.isNotBlank()) put("detectedContainerAxis", detectedAxis) }
            }
        }

        return JSONObject()
            .put("ok", false)
            .put("direction", cleanDir)
            .put("error", "Gesture scroll gagal dijalankan.")
    }

    open suspend fun scrollUntilFound(
        query: String,
        direction: String = "down",
        amount: String = "medium",
        maxScrolls: Int = 24,
        tapIfFound: Boolean = false,
    ): JSONObject {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Parameter query wajib diisi.")
        }
        val cleanDir = direction.trim().lowercase().ifBlank { "down" }
        val cleanAmt = amount.trim().lowercase().ifBlank { "medium" }
        val boundedMax = maxScrolls.coerceIn(1, 50)

        var prevDigest = ""
        var stagnantSteps = 0
        var scrollsPerformed = 0
        var lastPkg = ""
        var lastOrientation = ""
        var lastMatch: IndexedScreenNode? = null

        for (step in 0..boundedMax) {
            val dump = dumpScreenElements(HARD_MAX_ELEMENTS)
            if (!dump.optBoolean("ok", false)) {
                return JSONObject()
                    .put("ok", false)
                    .put("scrollsPerformed", scrollsPerformed)
                    .put("error", dump.optString("error", "Gagal membaca layar saat menggulir."))
            }
            lastPkg = dump.optString("package")
            lastOrientation = dump.optString("orientation")
            val nodes = getSnapshotNodes()
            val match = com.adamstudio.workspace.harness.live.LiveWatchRuleEngine.findMatchingNode(
                rawQuery = cleanQuery,
                nodes = nodes,
                requireActionable = false,
            )
            if (match != null) {
                lastMatch = match
                break
            }

            val digest = nodes.joinToString("|") { n -> "${n.text}:${n.desc}:${n.xNorm}:${n.yNorm}:${n.rect.left}:${n.rect.top}:${n.checked}" }
            if (step > 0 && digest == prevDigest) {
                stagnantSteps += 1
                if (stagnantSteps >= 3) {
                    return JSONObject()
                        .put("ok", true)
                        .put("found", false)
                        .put("reachedEndOfList", true)
                        .put("query", cleanQuery)
                        .put("package", lastPkg)
                        .put("scrollsPerformed", scrollsPerformed)
                        .put("stagnantEscalations", stagnantSteps)
                        .put("visibleCount", nodes.size)
                }
            } else {
                stagnantSteps = 0
            }
            prevDigest = digest

            if (step == boundedMax) break

            val adaptiveAmt = when {
                stagnantSteps >= 2 -> "large"
                stagnantSteps == 1 && cleanAmt == "small" -> "medium"
                else -> cleanAmt
            }
            val swipeRes = if (stagnantSteps > 0) {
                swipeDirectionAdaptive(cleanDir, adaptiveAmt, escalationLevel = stagnantSteps)
            } else {
                swipeDirection(cleanDir, adaptiveAmt)
            }
            if (!swipeRes.optBoolean("ok", false)) {
                return JSONObject()
                    .put("ok", false)
                    .put("found", false)
                    .put("query", cleanQuery)
                    .put("scrollsPerformed", scrollsPerformed)
                    .put("error", swipeRes.optString("error", "Gagal menggulir layar."))
            }
            scrollsPerformed += 1
            delay(180L)
        }

        val initialFound = lastMatch
        if (initialFound != null) {
            var found: IndexedScreenNode = initialFound
            var tapRes: JSONObject? = null
            if (tapIfFound) {
                // If target rests right behind top toolbar or bottom nav bar after scrolling, nudge gently into view.
                val isHorizontal = cleanDir == "left" || cleanDir == "right"
                val outOfSafeBand = if (isHorizontal) {
                    found.xNorm < 90 || found.xNorm > 910
                } else {
                    found.yNorm < 110 || found.yNorm > 890
                }
                if (scrollsPerformed > 0 && outOfSafeBand) {
                    val nudgeDir = if (isHorizontal) {
                        if (found.xNorm < 90) "left" else "right"
                    } else {
                        if (found.yNorm < 110) "up" else "down"
                    }
                    val nudge = swipeDirection(nudgeDir, "small")
                    if (nudge.optBoolean("ok", false)) {
                        delay(160L)
                        val refreshedDump = dumpScreenElements(HARD_MAX_ELEMENTS)
                        if (refreshedDump.optBoolean("ok", false)) {
                            com.adamstudio.workspace.harness.live.LiveWatchRuleEngine.findMatchingNode(
                                rawQuery = cleanQuery,
                                nodes = getSnapshotNodes(),
                                requireActionable = false,
                            )?.let { found = it }
                        }
                    }
                }
                tapRes = tapScreenNode(found)
            }
            val matchedText = found.text.ifBlank { found.desc.ifBlank { found.bestLabel } }
            val tapOk = tapRes?.optBoolean("ok", false) == true
            val overallOk = !tapIfFound || tapOk
            return JSONObject()
                .put("ok", overallOk)
                .put("found", true)
                .put("stoppedAtTarget", true)
                .put("query", cleanQuery)
                .put("package", lastPkg)
                .put("orientation", lastOrientation)
                .put("scrollsPerformed", scrollsPerformed)
                .put("matchedIndex", found.index)
                .put("matchedText", matchedText)
                .put("foundPixelX", found.px)
                .put("foundPixelY", found.py)
                .put(
                    "foundPixelBounds",
                    JSONArray().put(found.rect.left).put(found.rect.top).put(found.rect.right).put(found.rect.bottom),
                )
                .put("matchedBounds", JSONArray().put(found.xNorm).put(found.yNorm))
                .put("targetDistanceFromCenterNorm", abs(found.yNorm - 500) + abs(found.xNorm - 500))
                .apply {
                    if (tapIfFound) {
                        put("tapped", tapOk)
                        tapRes?.optString("method")?.takeIf { it.isNotBlank() }?.let { put("tapMethod", it) }
                        if (!tapOk) {
                            put("error", tapRes?.optString("error")?.ifBlank { null } ?: "Elemen ditemukan tetapi ketukan gagal.")
                        }
                    }
                }
        }

        return JSONObject()
            .put("ok", true)
            .put("found", false)
            .put("reachedEndOfList", false)
            .put("query", cleanQuery)
            .put("package", lastPkg)
            .put("scrollsPerformed", scrollsPerformed)
    }

    open suspend fun waitAndTap(
        query: String,
        timeoutMs: Long = 6_000L,
        pollIntervalMs: Long = 450L,
    ): JSONObject {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Parameter query wajib diisi.")
        }
        val boundedTimeout = timeoutMs.coerceIn(500L, 15_000L)
        val boundedPoll = pollIntervalMs.coerceIn(250L, 1_500L)
        val startMs = System.currentTimeMillis()
        var attempts = 0
        val looksLikeSkipAd = com.adamstudio.workspace.harness.live.LiveWatchRuleEngine.isSkipAdQuery(cleanQuery)

        while (true) {
            attempts += 1
            val dump = dumpScreenElements(HARD_MAX_ELEMENTS)
            if (dump.optBoolean("ok", false)) {
                val nodes = getSnapshotNodes()
                val match = if (looksLikeSkipAd) {
                    com.adamstudio.workspace.harness.live.LiveWatchRuleEngine.findActionableSkipAdNode(nodes)
                        ?: com.adamstudio.workspace.harness.live.LiveWatchRuleEngine.findMatchingNode(cleanQuery, nodes, requireActionable = true)
                } else {
                    com.adamstudio.workspace.harness.live.LiveWatchRuleEngine.findMatchingNode(cleanQuery, nodes, requireActionable = true)
                }
                if (match != null) {
                    val tapRes = tapScreenNode(match)
                    val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                    if (tapRes.optBoolean("ok", false)) {
                        return tapRes
                            .put("waitedMs", elapsed)
                            .put("attempts", attempts)
                    }
                }
            }
            val elapsedNow = System.currentTimeMillis() - startMs
            if (elapsedNow >= boundedTimeout) {
                return JSONObject()
                    .put("ok", false)
                    .put("timedOut", true)
                    .put("query", cleanQuery)
                    .put("waitedMs", elapsedNow)
                    .put("attempts", attempts)
                    .put("error", "Elemen \"$cleanQuery\" belum muncul/aktif setelah menunggu ${elapsedNow}ms.")
            }
            delay(boundedPoll)
        }
    }

    open suspend fun typeTextIntoField(
        text: String,
        clearExisting: Boolean = false,
        pressEnter: Boolean = false,
        targetIndex: Int? = null,
    ): JSONObject {
        var snapshotHint = ""
        var clickedWrapper = false
        val target: AccessibilityNodeInfo? = when {
            targetIndex != null -> {
                val snap = lastIndexedNodes[targetIndex]
                if (snap != null) {
                    snapshotHint = when {
                        snap.hint.isNotBlank() -> snap.hint
                        !snap.editable && isGenericPlaceholderPhrase(normalizePlaceholderComparable(snap.text)) -> snap.text
                        else -> ""
                    }
                    val live = findLiveNodeMatching(snap)
                    val avoidOmnibox = snap.inWebView || snap.zone == LiveGeometryGuard.ZONE_WEBVIEW_CONTENT
                    if (live != null && !live.isEditable) {
                        // Tap to focus container/search bar, then adaptively poll for the spawned EditText (SPA/WebView friendly).
                        clickedWrapper = live.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        var polledEditable: AccessibilityNodeInfo? = null
                        if (clickedWrapper) {
                            var waited = 0L
                            while (waited < 450L) {
                                delay(50L)
                                waited += 50L
                                polledEditable = findFocusedOrFirstEditableAcrossWindows(avoidOmnibox = avoidOmnibox)
                                if (polledEditable != null) break
                            }
                        }
                        polledEditable ?: findFocusedOrFirstEditableAcrossWindows(avoidOmnibox = avoidOmnibox)
                    } else {
                        live?.takeIf { it.isEditable } ?: findFocusedOrFirstEditableAcrossWindows(avoidOmnibox = avoidOmnibox)
                    }
                } else {
                    null
                }
            }
            else -> findFocusedOrFirstEditableAcrossWindows()
        }

        if (target == null) {
            return JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    if (targetIndex != null) {
                        "Kolom input untuk index $targetIndex tidak ditemukan. Panggil observe_screen lagi."
                    } else {
                        "Tidak ada kolom input teks yang aktif/editable di layar."
                    },
                )
        }

        val fieldRect = Rect().also { target.getBoundsInScreen(it) }
        if (fieldRect.width() > 0 && fieldRect.height() > 0) {
            cursorOverlayController?.pulseActionWake(LiveDeviceControlBridge.liveSessionActive.value, actionLabel = "")
            cursorOverlayController?.moveToAndAwait(
                fieldRect.centerX().toFloat(),
                fieldRect.centerY().toFloat(),
                awaitArrival = true,
                actionLabel = "",
            )
        }
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!clickedWrapper) {
            val clickedField = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (clickedField) {
                if (fieldRect.width() > 0 && fieldRect.height() > 0) {
                    cursorOverlayController?.triggerTapRipple(fieldRect.centerX().toFloat(), fieldRect.centerY().toFloat(), doubleTap = false, actionLabel = "Ketik")
                }
                delay(60L)
            }
        }
        runCatching { target.refresh() }

        val currentText = if (clearExisting) {
            ""
        } else {
            resolveEffectiveFieldText(target, snapshotHint = snapshotHint)
        }

        val valueToSet = if (clearExisting || currentText.isEmpty()) text else "$currentText$text"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, valueToSet)
        }
        var setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        var method = "action_set_text"

        // Fallback: copy to clipboard + select existing buffer (including fake placeholders) + ACTION_PASTE.
        // Never copy password/PIN field values into the shared system clipboard, mark clips sensitive on API 33+,
        // and clear/restore the temporary clip immediately after paste finishes.
        if (!setOk) {
            val isPasswordField = runCatching { target.isPassword }.getOrDefault(false)
            if (!isPasswordField) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (cm != null) {
                    val previousClip = runCatching { cm.primaryClip }.getOrNull()
                    var wroteTempClip = false
                    runCatching {
                        runCatching { target.refresh() }
                        val rawLen = target.text?.length ?: 0
                        val tempClip = ClipData.newPlainText("adam_live_input", valueToSet).apply {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                description.extras = (description.extras ?: android.os.PersistableBundle()).apply {
                                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                            }
                        }
                        cm.setPrimaryClip(tempClip)
                        wroteTempClip = true
                        if (rawLen > 0) {
                            // Since valueToSet already holds the full target string (either replacement or currentText + text),
                            // select the entire buffer so placeholders are replaced and real text is never duplicated.
                            target.performAction(
                                AccessibilityNodeInfo.ACTION_SET_SELECTION,
                                Bundle().apply {
                                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, rawLen)
                                },
                            )
                        }
                        setOk = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                        if (setOk) method = "clipboard_paste"
                    }
                    if (wroteTempClip) {
                        if (setOk) {
                            delay(80L)
                        }
                        runCatching {
                            if (previousClip != null && previousClip.itemCount > 0) {
                                cm.setPrimaryClip(previousClip)
                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                cm.clearPrimaryClip()
                            } else {
                                cm.setPrimaryClip(ClipData.newPlainText("", ""))
                            }
                        }
                    }
                }
            }
        }

        var enterTriggered = false
        var enterUnsupportedOnApi = false
        if (pressEnter && setOk) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                enterTriggered = target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } else {
                enterUnsupportedOnApi = true
            }
        }

        return JSONObject()
            .put("ok", setOk)
            .put("method", method)
            .put("typedLength", text.length)
            .put("enterPressed", enterTriggered)
            .apply {
                if (enterUnsupportedOnApi) {
                    put("enterUnsupportedOnApi", true)
                    put("warning", "Tombol Enter otomatis butuh Android 11+. Ketuk tombol kirim/cari di layar jika diperlukan.")
                }
                if (!setOk) put("error", "Gagal mengisi teks ke kolom input (baik setText maupun paste).")
            }
    }

    fun pressKeyAction(keyRaw: String): JSONObject {
        val key = keyRaw.trim().lowercase()
        val focused = findFocusedOrFirstEditableAcrossWindows()
        var enterUnsupportedOnApi = false
        val ok = when (key) {
            "enter", "search", "go", "done", "send" -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    enterUnsupportedOnApi = true
                    false
                } else if (focused != null) {
                    focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                } else {
                    false
                }
            }
            "backspace", "delete_char" -> {
                if (focused != null) {
                    runCatching { focused.refresh() }
                    val cur = resolveEffectiveFieldText(focused)
                    if (cur.isNotEmpty()) {
                        val updated = cur.dropLast(1)
                        focused.performAction(
                            AccessibilityNodeInfo.ACTION_SET_TEXT,
                            Bundle().apply {
                                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
                            },
                        )
                    } else {
                        true
                    }
                } else {
                    false
                }
            }
            "dismiss_keyboard", "hide_keyboard" -> {
                if (isKeyboardOpen()) performGlobalAction(GLOBAL_ACTION_BACK)
                else focused?.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS) ?: true
            }
            "copy" -> focused?.performAction(AccessibilityNodeInfo.ACTION_COPY) ?: false
            "paste" -> focused?.performAction(AccessibilityNodeInfo.ACTION_PASTE) ?: false
            "cut" -> focused?.performAction(AccessibilityNodeInfo.ACTION_CUT) ?: false
            "select_all" -> {
                if (focused != null) {
                    runCatching { focused.refresh() }
                    val len = resolveEffectiveFieldText(focused).length
                    if (len == 0) {
                        true
                    } else {
                        focused.performAction(
                            AccessibilityNodeInfo.ACTION_SET_SELECTION,
                            Bundle().apply {
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
                            },
                        )
                    }
                } else {
                    false
                }
            }
            else -> return JSONObject()
                .put("ok", false)
                .put("error", "Tombol '$keyRaw' tidak dikenal. Gunakan enter, search, go, done, backspace, dismiss_keyboard, copy, paste, cut, atau select_all.")
        }

        return JSONObject()
            .put("ok", ok)
            .put("key", key)
            .apply {
                if (enterUnsupportedOnApi) {
                    put("enterUnsupportedOnApi", true)
                    put("error", "Tombol '$key' tidak didukung Android di bawah versi 11 (API 30). Ketuk tombol kirim/cari di layar.")
                } else if (!ok) {
                    put("error", "Sistem/kolom aktif tidak merespons tombol '$key'.")
                }
            }
    }

    open suspend fun executeGlobalActionSuspend(action: String): JSONObject {
        val clean = action.trim().lowercase()
        return when (clean) {
            "close_app", "close_current_app", "tutup_aplikasi" -> executeCloseAppInRecents()
            "clear_recents", "close_all_apps", "tutup_semua_aplikasi", "hapus_semua" -> executeClearAllRecents()
            "home" -> executeHomeWithVerification()
            else -> executeGlobalAction(action)
        }
    }

    private suspend fun executeHomeWithVerification(): JSONObject {
        val ok = dispatchSystemGlobalAction(GLOBAL_ACTION_HOME)
        if (!ok) {
            return JSONObject()
                .put("ok", false)
                .put("verified", false)
                .put("taskState", "FAILED")
                .put("action", "home")
                .put("error", "Aksi global gagal dijalankan sistem.")
        }
        val launcherPkgs = resolveHomeLauncherPackages()
        var currentPkg = ""
        var verified = false
        for (attempt in 0 until 7) {
            currentPkg = getCurrentForegroundPackage().orEmpty()
            if (currentPkg.isNotBlank() && launcherPkgs.any { it.equals(currentPkg, ignoreCase = true) }) {
                verified = true
                break
            }
            if (attempt < 6) delay(80L)
        }
        return JSONObject()
            .put("ok", true)
            .put("verified", verified)
            .put("taskState", if (verified) "COMPLETED" else "ACTION_SENT")
            .put("action", "home")
            .apply {
                if (currentPkg.isNotBlank()) put("foregroundPackage", currentPkg)
                if (!verified) put("note", "Perintah Beranda sudah dikirim; pastikan layar sudah berpindah ke launcher.")
            }
    }

    private fun resolveHomeLauncherPackages(): Set<String> {
        val ctx = runCatching { applicationContext }.getOrNull()
            ?: LiveDeviceControlBridge.fallbackAppContext
            ?: return emptySet()
        val pm = ctx.packageManager ?: return emptySet()
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(homeIntent, android.content.pm.PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(homeIntent, 0)
            }
        }.getOrNull().orEmpty()
        return resolved.mapNotNull { it.activityInfo?.packageName?.takeIf { p -> p.isNotBlank() } }.toSet()
    }

    open fun dispatchSystemGlobalAction(actionCode: Int): Boolean = performGlobalAction(actionCode)

    open fun executeGlobalAction(action: String): JSONObject {
        val clean = action.trim().lowercase()
        val code = when (clean) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents", "recent", "overview" -> GLOBAL_ACTION_RECENTS
            "notifications", "notif" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "settings_panel" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog", "power" -> GLOBAL_ACTION_POWER_DIALOG
            "lock_screen", "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                GLOBAL_ACTION_LOCK_SCREEN
            } else {
                return JSONObject().put("ok", false).put("verified", false).put("taskState", "FAILED").put("error", "Kunci layar butuh Android 9+.")
            }
            "take_screenshot", "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                GLOBAL_ACTION_TAKE_SCREENSHOT
            } else {
                return JSONObject().put("ok", false).put("verified", false).put("taskState", "FAILED").put("error", "Tangkapan layar butuh Android 9+.")
            }
            "split_screen", "split" -> GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            else -> return JSONObject()
                .put("ok", false)
                .put("verified", false)
                .put("taskState", "FAILED")
                .put(
                    "error",
                    "Aksi tidak dikenal: gunakan back, home, recents, close_app, clear_recents, notifications, quick_settings, split_screen, power_dialog, lock_screen, atau take_screenshot.",
                )
        }
        val ok = dispatchSystemGlobalAction(code)
        return JSONObject()
            .put("ok", ok)
            .put("verified", ok)
            .put("taskState", if (ok) "COMPLETED" else "FAILED")
            .put("action", clean)
            .apply { if (!ok) put("error", "Aksi global gagal dijalankan sistem.") }
    }

    private suspend fun executeCloseAppInRecents(): JSONObject {
        val beforePkg = getCurrentForegroundPackage()
        val ownPkg = runCatching { packageName }.getOrNull()
            ?: LiveDeviceControlBridge.fallbackAppContext?.packageName
            .orEmpty()
        if (beforePkg.equals(ownPkg, ignoreCase = true)) {
            dispatchSystemGlobalAction(GLOBAL_ACTION_HOME)
            delay(320L)
            return JSONObject()
                .put("ok", true)
                .put("verified", true)
                .put("action", "close_app")
                .put("method", "home_protect_live_host")
                .put("closedPackage", beforePkg)
                .put("message", "${LiveConfigRegistry.appName} sedang menjalankan sesi Live sehingga dialihkan ke Beranda tanpa mematikan layanan Live.")
        }
        val openedRecents = dispatchSystemGlobalAction(GLOBAL_ACTION_RECENTS)
        if (!openedRecents) {
            return JSONObject()
                .put("ok", false)
                .put("verified", false)
                .put("action", "close_app")
                .put("error", "Sistem gagal membuka tampilan Recent Apps.")
        }
        // Adaptive wait for Recent Apps overlay instead of fixed 620ms sleep.
        var waitedOpen = 0L
        while (waitedOpen < 560L) {
            delay(80L)
            waitedOpen += 80L
            val cur = getCurrentForegroundPackage()
            if (cur.isNotBlank() && !cur.equals(beforePkg, ignoreCase = true)) break
        }
        dumpScreenElements(HARD_MAX_ELEMENTS)
        val nodes = getSnapshotNodes()
        val beforeToken = beforePkg.substringAfterLast('.').lowercase()
        val nonDismissLabels = LiveConfigRegistry.lexiconConfig.nonDismissLabels
        val targetCard = nodes.firstOrNull { n ->
            val lbl = "${n.text} ${n.desc}".lowercase()
            beforeToken.length >= 3 &&
                lbl.contains(beforeToken) &&
                n.xNorm in 150..850 &&
                n.yNorm in 180..760 &&
                nonDismissLabels.none { tok -> lbl.contains(tok) }
        } ?: nodes.firstOrNull { n ->
            val lbl = "${n.text} ${n.desc}".lowercase()
            n.xNorm in 220..780 &&
                n.yNorm in 240..720 &&
                nonDismissLabels.none { tok -> lbl.contains(tok) }
        }
        val cardCenterX = targetCard?.xNorm?.toDouble() ?: 500.0
        val cardStartY = targetCard?.yNorm?.toDouble()?.coerceIn(420.0, 660.0) ?: 580.0
        var dismissRes = dragGesture(
            startX = cardCenterX,
            startY = cardStartY,
            endX = cardCenterX,
            endY = 85.0,
            durationMs = 240L,
        )
        delay(260L)
        var afterDump = dumpScreenElements(45)
        var afterPkg = afterDump.optString("package")
        var stillSameForeground = beforePkg.isNotBlank() && afterPkg.equals(beforePkg, ignoreCase = true)

        if (dismissRes.optBoolean("ok", false) && stillSameForeground) {
            dismissRes = dragGesture(
                startX = 500.0,
                startY = 620.0,
                endX = 500.0,
                endY = 60.0,
                durationMs = 250L,
            )
            delay(280L)
            afterDump = dumpScreenElements(45)
            afterPkg = afterDump.optString("package")
            stillSameForeground = beforePkg.isNotBlank() && afterPkg.equals(beforePkg, ignoreCase = true)
        }

        val gestureOk = dismissRes.optBoolean("ok", false)
        val ok = gestureOk && !stillSameForeground
        val verified = ok && (beforePkg.isBlank() || (afterPkg.isNotBlank() && !afterPkg.equals(beforePkg, ignoreCase = true)))
        return JSONObject()
            .put("ok", ok)
            .put("verified", verified)
            .put("action", "close_app")
            .put("closedPackage", beforePkg)
            .put("method", "recents_swipe_dismiss")
            .apply {
                if (!gestureOk) {
                    put("error", dismissRes.optString("error", "Gagal menggeser kartu aplikasi di Recents."))
                } else if (stillSameForeground) {
                    put("error", "Geser Recents tidak menutup $beforePkg; aplikasi tersebut masih aktif di layar.")
                }
                if (afterDump.optBoolean("ok", false)) {
                    put("afterPackage", afterPkg)
                }
            }
    }

    private suspend fun executeClearAllRecents(): JSONObject {
        val beforePkg = getCurrentForegroundPackage()
        val openedRecents = dispatchSystemGlobalAction(GLOBAL_ACTION_RECENTS)
        if (!openedRecents) {
            return JSONObject()
                .put("ok", false)
                .put("verified", false)
                .put("action", "clear_recents")
                .put("error", "Sistem gagal membuka tampilan Recent Apps.")
        }
        var waitedOpen = 0L
        while (waitedOpen < 560L) {
            delay(80L)
            waitedOpen += 80L
            val cur = getCurrentForegroundPackage()
            if (cur.isNotBlank() && !cur.equals(beforePkg, ignoreCase = true)) break
        }
        val clearQueries = LiveConfigRegistry.lexiconConfig.clearQueries
        for (attempt in 0..2) {
            dumpScreenElements(HARD_MAX_ELEMENTS)
            val nodes = getSnapshotNodes()
            val clearNode = clearQueries.firstNotNullOfOrNull { q ->
                com.adamstudio.workspace.harness.live.LiveWatchRuleEngine.findMatchingNode(
                    rawQuery = q,
                    nodes = nodes,
                    requireActionable = false,
                )
            } ?: nodes.firstOrNull { n ->
                val vid = n.viewId.lowercase()
                vid.contains("clear_all") || vid.contains("dismiss_all") || vid.contains("clear_recents")
            }
            if (clearNode != null) {
                val tapRes = tapScreenNode(clearNode)
                delay(260L)
                val tapOk = tapRes.optBoolean("ok", false)
                val afterDump = if (tapOk) dumpScreenElements(30) else null
                return JSONObject()
                    .put("ok", tapOk)
                    .put("verified", tapOk)
                    .put("action", "clear_recents")
                    .put("method", "recents_clear_all_button")
                    .put("matched", clearNode.bestLabel)
                    .apply {
                        if (afterDump != null && afterDump.optBoolean("ok", false)) {
                            put("afterPackage", afterDump.optString("package"))
                        }
                        if (!tapOk) {
                            put("error", tapRes.optString("error", "Gagal mengetuk tombol Hapus Semua di Recents."))
                        }
                    }
            }
            if (attempt < 2) {
                // On Pixel / AOSP Recents, "Clear all" sits at the far left end of the horizontal stack.
                swipeDirection("right", "large")
                delay(240L)
            }
        }
        return JSONObject()
            .put("ok", false)
            .put("verified", false)
            .put("action", "clear_recents")
            .put("error", "Tombol Hapus Semua / Clear all tidak ditemukan otomatis di Recents; periksa screenAfter dan ketuk ikon tutup secara visual.")
    }

    open fun extractScreenDigest(maxItems: Int = 50): JSONObject {
        val safeMax = maxItems.coerceIn(10, 120)
        val roots = collectCandidateRoots()
        if (roots.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Tidak ada jendela layar aktif yang terbaca.")
        }
        val pkg = getCurrentForegroundPackage()
        if (com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(pkg)) {
            return JSONObject()
                .put("ok", true)
                .put("package", pkg)
                .put("privacyRedacted", true)
                .put("items", JSONArray())
                .put("digestText", "Layar aplikasi sensitif ($pkg) disembunyikan demi privasi.")
        }

        val lines = LinkedHashSet<String>()
        val itemsArr = JSONArray()

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_TREE_DEPTH || itemsArr.length() >= safeMax) return
            if (runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                val isPassword = runCatching { node.isPassword }.getOrDefault(false)
                val resolved = resolveNodeTextAndHint(node)
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val text = if (isPassword) com.adamstudio.workspace.harness.live.LivePrivacyGuard.MASKED_PASSWORD_TEXT else resolved.text
                val candidate = text.ifBlank { desc }.trim()
                if (candidate.isNotBlank() && lines.add(candidate.lowercase())) {
                    val item = JSONObject()
                        .put("text", candidate.take(360))
                        .put("clickable", node.isClickable)
                        .put("editable", node.isEditable)
                    itemsArr.put(item)
                }
            }
            for (i in 0 until node.childCount) {
                if (itemsArr.length() >= safeMax) break
                scan(node.getChild(i), depth + 1)
            }
        }

        for ((root, _) in roots) {
            if (itemsArr.length() >= safeMax) break
            scan(root, 0)
        }

        val digestText = buildString {
            for (i in 0 until itemsArr.length()) {
                val obj = itemsArr.optJSONObject(i) ?: continue
                if (i > 0) append('\n')
                append("- ").append(obj.optString("text"))
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("package", pkg)
            .put("itemCount", itemsArr.length())
            .put("items", itemsArr)
            .put("digestText", digestText.take(6_000))
    }

    internal fun collectConciseNodeLabel(node: AccessibilityNodeInfo, maxDepth: Int = 2): String {
        val resolved = resolveNodeTextAndHint(node)
        val ownLabel = resolved.text.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: resolved.hint.takeIf { it.isNotBlank() }
            .orEmpty()
        if (ownLabel.isNotBlank()) return ownLabel.take(60)
        if (maxDepth <= 0) return ""
        val parts = mutableListOf<String>()
        fun walk(cur: AccessibilityNodeInfo?, depth: Int) {
            if (cur == null || depth > maxDepth || parts.size >= 2) return
            val childResolved = resolveNodeTextAndHint(cur)
            val txt = childResolved.text.takeIf { it.isNotBlank() }
                ?: cur.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
                .orEmpty()
            if (txt.isNotBlank() && parts.none { it.equals(txt, ignoreCase = true) }) {
                parts.add(txt.take(40))
            }
            for (i in 0 until cur.childCount) {
                walk(cur.getChild(i), depth + 1)
                if (parts.size >= 2) break
            }
        }
        for (i in 0 until node.childCount) {
            walk(node.getChild(i), 1)
            if (parts.size >= 2) break
        }
        return parts.joinToString(" ").take(60)
    }

    private data class PixelHitInfo(
        val label: String = "",
        val zone: String = "",
        val inWebView: Boolean = false,
        val rect: Rect? = null,
    )

    private fun findBestHitAtPixel(px: Int, py: Int): PixelHitInfo {
        val roots = collectCandidateRoots()
        val (_, screenH) = screenDimensions()
        var bestLabel = ""
        var smallestArea = Long.MAX_VALUE
        var bestClickableLabel = ""
        var smallestClickableArea = Long.MAX_VALUE
        var bestZone = ""
        var bestInWebView = false
        var bestRect: Rect? = null
        var bestStructArea = Long.MAX_VALUE
        var hasOmniboxInTree = false
        var omniboxRect: Rect? = null

        data class RawPixelHit(
            val rect: Rect,
            val viewId: String,
            val inWebView: Boolean,
            val inDialog: Boolean,
            val isOmnibox: Boolean,
            val area: Long,
        )
        val rawStructuralHits = mutableListOf<RawPixelHit>()

        fun scan(
            node: AccessibilityNodeInfo?,
            depth: Int,
            ancestorInWebView: Boolean,
            ancestorInDialog: Boolean,
        ) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            if (!runCatching { node.isVisibleToUser }.getOrDefault(true)) return
            val rawClass = node.className?.toString().orEmpty()
            val curInWebView = ancestorInWebView || LiveGeometryGuard.isWebViewContainerClass(rawClass)
            val rawViewId = node.viewIdResourceName?.toString().orEmpty()
            val shortId = rawViewId.substringAfter(":id/", rawViewId.substringAfterLast('/'))
            val roleHint = runCatching {
                node.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString().orEmpty()
            }.getOrDefault("")
            val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { node.paneTitle?.toString().orEmpty() }.getOrDefault("")
            } else ""
            val curInDialog = ancestorInDialog || LiveGeometryGuard.isModalOrDrawerContainer(
                className = rawClass,
                viewId = shortId,
                roleHint = roleHint,
                paneTitle = paneTitle,
            )
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val resolved = resolveNodeTextAndHint(node)
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val inputType = runCatching { node.inputType }.getOrDefault(0)
            val isUriInput = (inputType and android.text.InputType.TYPE_MASK_VARIATION) ==
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            val isOmnibox = !curInWebView && LiveGeometryGuard.isBrowserOmniboxNode(
                viewId = shortId,
                hint = resolved.hint,
                text = resolved.text,
                desc = desc,
                rect = rect,
                screenH = screenH,
                isUriInput = isUriInput,
            )
            if (isOmnibox) {
                hasOmniboxInTree = true
                if (omniboxRect == null && rect.width() > 0 && rect.height() > 0) {
                    omniboxRect = Rect(rect)
                }
            }
            if (rect.contains(px, py)) {
                val area = rect.width().toLong().coerceAtLeast(1L) * rect.height().toLong().coerceAtLeast(1L)
                rawStructuralHits.add(
                    RawPixelHit(
                        rect = Rect(rect),
                        viewId = shortId,
                        inWebView = curInWebView,
                        inDialog = curInDialog,
                        isOmnibox = isOmnibox,
                        area = area,
                    ),
                )
                val label = resolved.text.ifBlank { desc }.ifBlank { resolved.hint }
                if (label.isNotBlank() && area < smallestArea) {
                    smallestArea = area
                    bestLabel = label.take(60)
                }
                if (node.isClickable && area < smallestClickableArea) {
                    val clickableLabel = collectConciseNodeLabel(node)
                    if (clickableLabel.isNotBlank()) {
                        smallestClickableArea = area
                        bestClickableLabel = clickableLabel
                    }
                }
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1, curInWebView, curInDialog)
            }
        }

        for ((root, rootType) in roots) {
            val isOverlayRoot = rootType == "popup" || rootType == "dialog"
            scan(root, 0, ancestorInWebView = false, ancestorInDialog = isOverlayRoot)
        }
        // Pass 2: resolve exact structural zone using the discovered omniboxRect.
        for (hit in rawStructuralHits) {
            val z = when {
                hit.isOmnibox -> LiveGeometryGuard.ZONE_OMNIBOX
                hit.inDialog -> LiveGeometryGuard.ZONE_MENU_POPUP
                hit.inWebView -> LiveGeometryGuard.ZONE_WEBVIEW_CONTENT
                LiveGeometryGuard.isBrowserChromeNode(
                    viewId = hit.viewId,
                    rect = hit.rect,
                    screenH = screenH,
                    hasOmniboxInWindow = hasOmniboxInTree,
                    inWebView = false,
                    omniboxRect = omniboxRect,
                ) -> LiveGeometryGuard.ZONE_BROWSER_CHROME
                hit.rect.bottom <= (screenH * 0.14f) -> LiveGeometryGuard.ZONE_TOP_BAR
                hit.rect.top >= (screenH * 0.88f) -> LiveGeometryGuard.ZONE_BOTTOM_BAR
                else -> LiveGeometryGuard.ZONE_CONTENT
            }
            val effectiveArea = if (z != LiveGeometryGuard.ZONE_CONTENT) hit.area else hit.area + 10_000_000_000L
            if (effectiveArea < bestStructArea) {
                bestStructArea = effectiveArea
                bestZone = z
                bestInWebView = hit.inWebView
                bestRect = hit.rect
            }
        }
        return PixelHitInfo(
            label = bestLabel.ifBlank { bestClickableLabel },
            zone = bestZone,
            inWebView = bestInWebView,
            rect = bestRect,
        )
    }

    private fun findBestNodeAtPixel(px: Int, py: Int): String = findBestHitAtPixel(px, py).label

    protected open fun collectClickableCandidates(
        screenW: Int,
        screenH: Int,
    ): List<LiveGeometryGuard.ClickableCandidate> {
        val candidates = mutableListOf<LiveGeometryGuard.ClickableCandidate>()
        val roots = collectCandidateRoots()
        val statusBarMinY = (screenH * 0.045f).toInt().coerceAtLeast(36)
        val screenArea = screenW.toLong().coerceAtLeast(1L) * screenH.toLong().coerceAtLeast(1L)
        val hasAppRoot = roots.any { it.second == "app" }
        val layerBoxes = mutableListOf<LiveGeometryGuard.ZOrderLayerBox>()
        data class ScannedClickable(
            val rect: Rect,
            val label: String,
            val domOrder: Int,
            val inDialogOrDrawer: Boolean,
            val windowPriority: Int,
            val viewId: String,
            val inWebView: Boolean,
            val isOmnibox: Boolean,
        )
        val scanned = mutableListOf<ScannedClickable>()
        var domCounter = 0
        var hasOmniboxInTree = false
        var omniboxRect: Rect? = null

        if (roots.isNotEmpty()) {
            fun scan(
                node: AccessibilityNodeInfo?,
                depth: Int,
                winType: String,
                windowIsPopupOrDialog: Boolean,
                ancestorInDialog: Boolean,
                ancestorInWebView: Boolean,
                windowPriority: Int,
            ) {
                if (node == null || depth > MAX_TREE_DEPTH) return
                if (!runCatching { node.isVisibleToUser }.getOrDefault(true)) return
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val myDomOrder = ++domCounter
                val rawClass = node.className?.toString().orEmpty()
                val curInWebView = ancestorInWebView || LiveGeometryGuard.isWebViewContainerClass(rawClass)
                val shortId = node.viewIdResourceName?.toString().orEmpty()
                    .substringAfter(":id/", "")
                val roleHint = runCatching {
                    node.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString().orEmpty()
                }.getOrDefault("")
                val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    runCatching { node.paneTitle?.toString().orEmpty() }.getOrDefault("")
                } else {
                    ""
                }
                val isOwnDialog = LiveGeometryGuard.isModalOrDrawerContainer(
                    className = rawClass,
                    viewId = shortId,
                    roleHint = roleHint,
                    paneTitle = paneTitle,
                )
                val curInDialog = ancestorInDialog || windowIsPopupOrDialog || isOwnDialog
                val nodeArea = rect.width().coerceAtLeast(0).toLong() * rect.height().coerceAtLeast(0).toLong()
                if (isOwnDialog && winType == "app" && depth > 0 && nodeArea in ((screenArea * 2L) / 100L)..screenArea) {
                    layerBoxes.add(
                        LiveGeometryGuard.ZOrderLayerBox(
                            rect = Rect(rect),
                            domOrder = myDomOrder,
                            inDialogOrDrawer = true,
                            blocksClicks = true,
                            windowPriority = windowPriority,
                        ),
                    )
                }
                val resolved = resolveNodeTextAndHint(node)
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val inputType = runCatching { node.inputType }.getOrDefault(0)
                val isUriInput = (inputType and android.text.InputType.TYPE_MASK_VARIATION) ==
                    android.text.InputType.TYPE_TEXT_VARIATION_URI
                val isOmnibox = !curInWebView && LiveGeometryGuard.isBrowserOmniboxNode(
                    viewId = shortId,
                    hint = resolved.hint,
                    text = resolved.text,
                    desc = desc,
                    rect = rect,
                    screenH = screenH,
                    isUriInput = isUriInput,
                )
                if (isOmnibox) {
                    hasOmniboxInTree = true
                    if (omniboxRect == null && rect.width() > 0 && rect.height() > 0) {
                        omniboxRect = Rect(rect)
                    }
                }
                val inStatusBar = winType == "system" && hasAppRoot &&
                    LiveGeometryGuard.isInsideStatusBarStrip(rect, statusBarMinY)
                if (!inStatusBar && node.isClickable && rect.width() > 0 && rect.height() > 0) {
                    val label = collectConciseNodeLabel(node)
                    scanned.add(
                        ScannedClickable(
                            rect = Rect(rect),
                            label = label,
                            domOrder = myDomOrder,
                            inDialogOrDrawer = curInDialog,
                            windowPriority = windowPriority,
                            viewId = shortId,
                            inWebView = curInWebView,
                            isOmnibox = isOmnibox,
                        ),
                    )
                }
                for (i in 0 until node.childCount) {
                    scan(
                        node = node.getChild(i),
                        depth = depth + 1,
                        winType = winType,
                        windowIsPopupOrDialog = windowIsPopupOrDialog,
                        ancestorInDialog = curInDialog,
                        ancestorInWebView = curInWebView,
                        windowPriority = windowPriority,
                    )
                }
            }
            val totalRoots = roots.size
            for ((idx, pair) in roots.withIndex()) {
                val (root, winType) = pair
                val rootRect = Rect().also { root.getBoundsInScreen(it) }
                val winArea = rootRect.width().coerceAtLeast(0).toLong() * rootRect.height().coerceAtLeast(0).toLong()
                val isPopup = (winType == "popup" || winType == "dialog") ||
                    (winType == "app" && totalRoots > 1 && winArea in ((screenArea * 2L) / 100L)..((screenArea * 78L) / 100L))
                val windowPriority = totalRoots - idx
                if (isPopup) {
                    layerBoxes.add(
                        LiveGeometryGuard.ZOrderLayerBox(
                            rect = rootRect,
                            domOrder = Int.MAX_VALUE / 2 + windowPriority,
                            inDialogOrDrawer = true,
                            blocksClicks = true,
                            windowPriority = windowPriority,
                            isWindowBackdrop = true,
                        ),
                    )
                }
                scan(
                    node = root,
                    depth = 0,
                    winType = winType,
                    windowIsPopupOrDialog = isPopup,
                    ancestorInDialog = isPopup,
                    ancestorInWebView = false,
                    windowPriority = windowPriority,
                )
            }
        }
        val visibleCandidates = if (layerBoxes.isNotEmpty()) {
            scanned.filterNot { item ->
                LiveGeometryGuard.isPointOccludedByHigherLayer(
                    px = item.rect.centerX(),
                    py = item.rect.centerY(),
                    candidateDomOrder = item.domOrder,
                    candidateInDialog = item.inDialogOrDrawer,
                    candidateWindowPriority = item.windowPriority,
                    layers = layerBoxes,
                )
            }.ifEmpty { scanned }
        } else {
            scanned
        }
        visibleCandidates.forEach { item ->
            val zone = when {
                item.isOmnibox -> LiveGeometryGuard.ZONE_OMNIBOX
                item.inDialogOrDrawer -> LiveGeometryGuard.ZONE_MENU_POPUP
                item.inWebView -> LiveGeometryGuard.ZONE_WEBVIEW_CONTENT
                LiveGeometryGuard.isBrowserChromeNode(
                    viewId = item.viewId,
                    rect = item.rect,
                    screenH = screenH,
                    hasOmniboxInWindow = hasOmniboxInTree,
                    inWebView = false,
                    omniboxRect = omniboxRect,
                ) -> LiveGeometryGuard.ZONE_BROWSER_CHROME
                item.rect.bottom <= (screenH * 0.14f) -> LiveGeometryGuard.ZONE_TOP_BAR
                item.rect.top >= (screenH * 0.88f) -> LiveGeometryGuard.ZONE_BOTTOM_BAR
                else -> LiveGeometryGuard.ZONE_CONTENT
            }
            candidates.add(
                LiveGeometryGuard.ClickableCandidate(
                    rect = item.rect,
                    label = item.label,
                    zone = zone,
                    inWebView = item.inWebView,
                ),
            )
        }
        if (candidates.isEmpty() && lastIndexedNodes.isNotEmpty()) {
            val currentPkg = currentPrimaryAppPackage()
            for (node in lastIndexedNodes.values) {
                if (!node.clickable) continue
                if (isSnapshotStale(node, currentPkg, screenW, screenH)) continue
                if (node.rect.width() > 0 && node.rect.height() > 0) {
                    candidates.add(
                        LiveGeometryGuard.ClickableCandidate(
                            rect = Rect(node.rect),
                            label = node.bestLabel.take(60),
                            zone = node.zone,
                            inWebView = node.inWebView,
                        ),
                    )
                }
            }
        }
        return candidates
    }

    private fun hasMultipleClickableChildren(container: AccessibilityNodeInfo): Boolean {
        var clickableCount = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 3 || clickableCount >= 2) return
            if (!runCatching { node.isVisibleToUser }.getOrDefault(true)) return
            if (depth > 0 && runCatching { node.isClickable }.getOrDefault(false)) {
                clickableCount += 1
                if (clickableCount >= 2) return
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
                if (clickableCount >= 2) return
            }
        }
        walk(container, 0)
        return clickableCount >= 2
    }

    /**
     * When ancestor climbing jumps from a non-clickable matched child onto a larger parent card/row
     * (or a container hosting multiple interactive children), keep the child rect for physical gesture
     * coordinates so WebView/fallback taps hit the matched control itself instead of the parent's center.
     */
    internal fun resolvePhysicalTapRect(
        liveRect: Rect,
        firstClickableRect: Rect?,
        firstClickable: AccessibilityNodeInfo?,
        depthUp: Int,
    ): Rect {
        val parentRect = firstClickableRect ?: return liveRect
        val liveValid = liveRect.width() > 4 && liveRect.height() > 4
        if (depthUp > 0 && liveValid) {
            val substantiallyLarger = parentRect.width() > (liveRect.width() * 1.4f) ||
                parentRect.height() > (liveRect.height() * 1.4f)
            val multiControlParent = firstClickable != null && hasMultipleClickableChildren(firstClickable)
            if (substantiallyLarger || multiControlParent) {
                return liveRect
            }
        }
        return parentRect
    }

    private fun isAncestorOrSame(target: AccessibilityNodeInfo, potentialAncestor: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = target
        var steps = 0
        while (cur != null && steps < 32) {
            if (cur === potentialAncestor || cur == potentialAncestor) return true
            cur = runCatching { cur.parent }.getOrNull()
            steps += 1
        }
        return false
    }

    private fun collectHigherLayerOccluders(
        targetNode: AccessibilityNodeInfo,
        targetRect: Rect,
        screenW: Int,
        screenH: Int,
    ): List<Rect> {
        if (targetRect.width() <= 0 || targetRect.height() <= 0) return emptyList()
        val roots = collectCandidateRoots()
        if (roots.isEmpty()) return emptyList()
        val screenArea = screenW.toLong().coerceAtLeast(1L) * screenH.toLong().coerceAtLeast(1L)
        data class LayerEntry(
            val node: AccessibilityNodeInfo,
            val rect: Rect,
            val domOrder: Int,
            val windowPriority: Int,
        )
        val layers = mutableListOf<LayerEntry>()
        var domCounter = 0
        var targetDomOrder = -1
        var targetWindowPriority = -1
        var targetInDialog = false

        fun scan(
            node: AccessibilityNodeInfo?,
            depth: Int,
            windowIsPopupOrDialog: Boolean,
            ancestorInDialog: Boolean,
            windowPriority: Int,
            isSystemWindow: Boolean,
        ) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            val myDomOrder = ++domCounter
            val cls = node.className?.toString().orEmpty()
            val rawViewId = node.viewIdResourceName?.toString().orEmpty()
            val shortId = rawViewId.substringAfter(":id/", rawViewId.substringAfterLast('/'))
            val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { node.paneTitle?.toString().orEmpty() }.getOrDefault("")
            } else {
                ""
            }
            val roleHint = runCatching {
                node.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString().orEmpty()
            }.getOrDefault("")
            val nodeRect = Rect().also { node.getBoundsInScreen(it) }
            val nodeArea = nodeRect.width().coerceAtLeast(0).toLong() * nodeRect.height().coerceAtLeast(0).toLong()
            val isOwnDialog = LiveGeometryGuard.isModalOrDrawerContainer(
                className = cls,
                viewId = shortId,
                roleHint = roleHint,
                paneTitle = paneTitle,
            )
            val curInDialog = ancestorInDialog || windowIsPopupOrDialog || isOwnDialog
            if (targetDomOrder < 0 && (node === targetNode || node == targetNode)) {
                targetDomOrder = myDomOrder
                targetWindowPriority = windowPriority
                targetInDialog = curInDialog
            }
            if (isOwnDialog && !isSystemWindow && depth > 0 && nodeArea in ((screenArea * 2L) / 100L)..screenArea) {
                layers.add(LayerEntry(node, nodeRect, myDomOrder, windowPriority))
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1, windowIsPopupOrDialog, curInDialog, windowPriority, isSystemWindow)
            }
        }

        val totalRoots = roots.size
        for ((idx, pair) in roots.withIndex()) {
            val (root, winType) = pair
            val rootRect = Rect().also { root.getBoundsInScreen(it) }
            val winArea = rootRect.width().coerceAtLeast(0).toLong() * rootRect.height().coerceAtLeast(0).toLong()
            val isPopup = (winType == "popup" || winType == "dialog" || (winType == "app" && totalRoots > 1)) &&
                winArea in ((screenArea * 2L) / 100L)..((screenArea * 78L) / 100L)
            val windowPriority = totalRoots - idx
            if (isPopup) {
                layers.add(LayerEntry(root, rootRect, Int.MAX_VALUE / 2 + windowPriority, windowPriority))
            }
            scan(root, 0, isPopup, isPopup, windowPriority, winType == "system")
        }

        if (layers.isEmpty()) return emptyList()
        return layers.mapNotNull { layer ->
            if (!Rect.intersects(layer.rect, targetRect)) return@mapNotNull null
            if (isAncestorOrSame(targetNode, layer.node)) return@mapNotNull null
            val higherWindow = targetWindowPriority >= 0 && layer.windowPriority > targetWindowPriority
            val higherSiblingOverlay = targetWindowPriority == layer.windowPriority &&
                !targetInDialog &&
                targetDomOrder >= 0 &&
                layer.domOrder > targetDomOrder
            if (higherWindow || higherSiblingOverlay) layer.rect else null
        }
    }

    internal fun findLiveNodeMatching(snapshot: IndexedScreenNode): AccessibilityNodeInfo? {
        val roots = collectCandidateRoots()
        val (screenW, screenH) = screenDimensions()
        val screenArea = screenW.toLong().coerceAtLeast(1L) * screenH.toLong().coerceAtLeast(1L)
        data class LiveCandidate(
            val node: AccessibilityNodeInfo,
            val score: Int,
            val rect: Rect,
            val domOrder: Int,
            val inDialogOrDrawer: Boolean,
            val windowPriority: Int,
        )
        val candidates = mutableListOf<LiveCandidate>()
        val layerBoxes = mutableListOf<LiveGeometryGuard.ZOrderLayerBox>()
        var domCounter = 0
        val targetCx = snapshot.rect.centerX()
        val targetCy = snapshot.rect.centerY()
        val hasIdentity = snapshot.viewId.isNotEmpty() || snapshot.text.isNotEmpty() ||
            snapshot.desc.isNotEmpty() || snapshot.hint.isNotEmpty()
        val snapWasFullScreen = LiveGeometryGuard.isFullScreenContainer(snapshot.rect, screenW, screenH)
        // Modest DPI-aware tolerance for semantically verified buttons that shift slightly during video playback.
        val maxDist = if (hasIdentity) maxOf(64, (minOf(screenW, screenH) * 0.08).toInt()) else 64
        val enforcePackageMatch = snapshot.windowType == "app" && snapshot.packageName.isNotBlank()

        fun scan(
            node: AccessibilityNodeInfo?,
            depth: Int,
            winType: String,
            windowIsPopupOrDialog: Boolean,
            ancestorInDialog: Boolean,
            windowPriority: Int,
            isSystemWindow: Boolean,
        ) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            if (!runCatching { node.isVisibleToUser }.getOrDefault(true)) return
            val myDomOrder = ++domCounter
            val nodeClassRaw = node.className?.toString().orEmpty()
            val rawViewId = node.viewIdResourceName?.toString().orEmpty()
            val shortId = rawViewId.substringAfter(":id/", rawViewId.substringAfterLast('/'))
            val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { node.paneTitle?.toString().orEmpty() }.getOrDefault("")
            } else {
                ""
            }
            val roleHint = runCatching {
                node.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString().orEmpty()
            }.getOrDefault("")
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val nodeArea = rect.width().coerceAtLeast(0).toLong() * rect.height().coerceAtLeast(0).toLong()
            val isOwnDialogContainer = LiveGeometryGuard.isModalOrDrawerContainer(
                className = nodeClassRaw,
                viewId = shortId,
                roleHint = roleHint,
                paneTitle = paneTitle,
            )
            val curInDialog = ancestorInDialog || windowIsPopupOrDialog || isOwnDialogContainer
            if (isOwnDialogContainer && !isSystemWindow && depth > 0 && nodeArea in ((screenArea * 2L) / 100L)..screenArea) {
                layerBoxes.add(
                    LiveGeometryGuard.ZOrderLayerBox(
                        rect = Rect(rect),
                        domOrder = myDomOrder,
                        inDialogOrDrawer = true,
                        blocksClicks = true,
                        windowPriority = windowPriority,
                    ),
                )
            }

            val nodePkg = node.packageName?.toString().orEmpty()
            val pkgMatches = !enforcePackageMatch ||
                winType != "app" ||
                nodePkg.isBlank() ||
                nodePkg.equals(snapshot.packageName, ignoreCase = true)

            val onScreen = rect.width() > 4 && rect.height() > 4 &&
                rect.right > 0 && rect.bottom > 0 &&
                rect.left < screenW && rect.top < screenH
            val dist = abs(rect.centerX() - targetCx) + abs(rect.centerY() - targetCy)
            if (pkgMatches && onScreen && dist <= maxDist && (snapWasFullScreen || !LiveGeometryGuard.isFullScreenContainer(rect, screenW, screenH))) {
                val resolved = resolveNodeTextAndHint(node, snapshotHint = snapshot.hint)
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val viewIdMatch = snapshot.viewId.isNotEmpty() && shortId == snapshot.viewId
                val semanticMatch = LiveElementMatcher.matchesSnapshotIdentity(
                    snapshot = snapshot,
                    liveText = resolved.text,
                    liveDesc = desc,
                    liveViewId = shortId,
                    liveHint = resolved.hint,
                )

                // Reject unrelated nodes occupying the same coordinates after a scroll/navigation.
                if (hasIdentity && !semanticMatch) {
                    for (i in 0 until node.childCount) {
                        scan(node.getChild(i), depth + 1, winType, windowIsPopupOrDialog, curInDialog, windowPriority, isSystemWindow)
                    }
                    return
                }

                var score = 0
                if (dist <= 12) score += 40 else score += 18
                if (viewIdMatch && semanticMatch) score += 50
                if (semanticMatch) score += 42
                if (snapshot.editable && node.isEditable) score += 20
                if (snapshot.clickable && node.isClickable) score += 10
                val threshold = if (hasIdentity) 50 else 40
                if (score >= threshold) {
                    candidates.add(LiveCandidate(node, score, Rect(rect), myDomOrder, curInDialog, windowPriority))
                }
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1, winType, windowIsPopupOrDialog, curInDialog, windowPriority, isSystemWindow)
            }
        }

        val totalRoots = roots.size
        for ((idx, pair) in roots.withIndex()) {
            val (root, winType) = pair
            val rootRect = Rect().also { root.getBoundsInScreen(it) }
            val winArea = rootRect.width().coerceAtLeast(0).toLong() * rootRect.height().coerceAtLeast(0).toLong()
            val isPopup = (winType == "popup" || winType == "dialog" || (winType == "app" && totalRoots > 1)) &&
                winArea in ((screenArea * 2L) / 100L)..((screenArea * 78L) / 100L)
            val windowPriority = totalRoots - idx
            if (isPopup) {
                layerBoxes.add(
                    LiveGeometryGuard.ZOrderLayerBox(
                        rect = rootRect,
                        domOrder = Int.MAX_VALUE / 2 + windowPriority,
                        inDialogOrDrawer = true,
                        blocksClicks = true,
                        windowPriority = windowPriority,
                        isWindowBackdrop = true,
                    ),
                )
            }
            scan(root, 0, winType, isPopup, isPopup, windowPriority, winType == "system")
        }
        val unoccluded = if (layerBoxes.isNotEmpty()) {
            candidates.filterNot { cand ->
                LiveGeometryGuard.isPointOccludedByHigherLayer(
                    px = cand.rect.centerX(),
                    py = cand.rect.centerY(),
                    candidateDomOrder = cand.domOrder,
                    candidateInDialog = cand.inDialogOrDrawer,
                    candidateWindowPriority = cand.windowPriority,
                    layers = layerBoxes,
                )
            }
        } else {
            candidates
        }
        return unoccluded.maxWithOrNull(compareBy<LiveCandidate> { it.score }.thenBy { -it.domOrder })?.node
    }

    private data class MatchedNodeResult(
        val node: AccessibilityNodeInfo,
        val zone: String,
        val inWebView: Boolean,
        val rect: Rect,
    )

    internal fun findBestMatchingNodeAcrossWindows(
        cleanQuery: String,
        scope: String = "auto",
        userIntent: String = "",
    ): AccessibilityNodeInfo? = findBestMatchingNodeDetailsAcrossWindows(cleanQuery, scope, userIntent)?.node

    private fun findBestMatchingNodeDetailsAcrossWindows(
        cleanQuery: String,
        scope: String = "auto",
        userIntent: String = "",
    ): MatchedNodeResult? {
        val roots = collectCandidateRoots()
        val (screenW, screenH) = screenDimensions()
        val statusBarMinY = resolveStatusBarHeightPx()
        val hasAppRoot = roots.any { it.second == "app" }
        data class RawMatchNode(
            val node: AccessibilityNodeInfo,
            val text: String,
            val desc: String,
            val hint: String,
            val rawViewId: String,
            val shortId: String,
            val rect: Rect,
            val clickable: Boolean,
            val editable: Boolean,
            val inWebView: Boolean,
            val isOmnibox: Boolean,
            val initialZone: String,
            val domOrder: Int,
            val inDialogOrDrawer: Boolean,
            val windowPriority: Int,
            val isSystemWindow: Boolean,
        )
        val rawNodes = mutableListOf<RawMatchNode>()
        val layerBoxes = mutableListOf<LiveGeometryGuard.ZOrderLayerBox>()
        var domCounter = 0
        var hasOmniboxInTree = false
        var omniboxRect: Rect? = null
        var hasWebContentInTree = false
        var activePageHost = ""
        val screenArea = screenW.toLong() * screenH.toLong()

        fun scan(
            node: AccessibilityNodeInfo?,
            depth: Int,
            ancestorInWebView: Boolean,
            windowIsPopupOrDialog: Boolean,
            ancestorInDialog: Boolean,
            windowPriority: Int,
            isSystemWindow: Boolean,
        ) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            val nodeClassRaw = node.className?.toString().orEmpty()
            val curInWebView = ancestorInWebView || LiveGeometryGuard.isWebViewContainerClass(nodeClassRaw)
            if (curInWebView) hasWebContentInTree = true

            val rawViewId = node.viewIdResourceName?.toString().orEmpty()
            val shortId = rawViewId.substringAfter(":id/", rawViewId.substringAfterLast('/'))
            val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { node.paneTitle?.toString().orEmpty() }.getOrDefault("")
            } else {
                ""
            }
            val roleHint = runCatching {
                node.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString().orEmpty()
            }.getOrDefault("")

            val nodeRect = Rect().also { node.getBoundsInScreen(it) }
            val nodeArea = nodeRect.width().coerceAtLeast(0).toLong() * nodeRect.height().coerceAtLeast(0).toLong()
            val myDomOrder = ++domCounter
            val isOwnDialogContainer = LiveGeometryGuard.isModalOrDrawerContainer(
                className = nodeClassRaw,
                viewId = shortId,
                roleHint = roleHint,
                paneTitle = paneTitle,
            )
            val curInDialog = ancestorInDialog || windowIsPopupOrDialog || isOwnDialogContainer
            if (isOwnDialogContainer && !isSystemWindow && depth > 0 && nodeArea in ((screenArea * 2L) / 100L)..screenArea) {
                layerBoxes.add(
                    LiveGeometryGuard.ZOrderLayerBox(
                        rect = nodeRect,
                        domOrder = myDomOrder,
                        inDialogOrDrawer = true,
                        blocksClicks = true,
                        windowPriority = windowPriority,
                    ),
                )
            }

            if (runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                val onScreen = nodeRect.width() > 4 && nodeRect.height() > 4 &&
                    nodeRect.right > 0 && nodeRect.bottom > 0 &&
                    nodeRect.left < screenW && nodeRect.top < screenH
                val inStatusBar = isSystemWindow && hasAppRoot && LiveGeometryGuard.isInsideStatusBarStrip(nodeRect, statusBarMinY)
                if (onScreen && !inStatusBar) {
                    val resolved = resolveNodeTextAndHint(node)
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    val inputType = runCatching { node.inputType }.getOrDefault(0)
                    val isUriInput = (inputType and android.text.InputType.TYPE_MASK_VARIATION) ==
                        android.text.InputType.TYPE_TEXT_VARIATION_URI
                    val isOmnibox = !curInWebView && LiveGeometryGuard.isBrowserOmniboxNode(
                        viewId = shortId,
                        hint = resolved.hint,
                        text = resolved.text,
                        desc = desc,
                        rect = nodeRect,
                        screenH = screenH,
                        isUriInput = isUriInput,
                    )
                    if (isOmnibox) {
                        hasOmniboxInTree = true
                        if (omniboxRect == null) {
                            omniboxRect = Rect(nodeRect)
                        }
                        if (activePageHost.isEmpty()) {
                            activePageHost = LiveGeometryGuard.extractHostFromOmniboxText(resolved.text)
                        }
                    }
                    val zone = when {
                        isOmnibox -> LiveGeometryGuard.ZONE_OMNIBOX
                        curInWebView -> LiveGeometryGuard.ZONE_WEBVIEW_CONTENT
                        curInDialog -> LiveGeometryGuard.ZONE_MENU_POPUP
                        else -> LiveGeometryGuard.ZONE_CONTENT
                    }
                    rawNodes.add(
                        RawMatchNode(
                            node = node,
                            text = resolved.text,
                            desc = desc,
                            hint = resolved.hint,
                            rawViewId = rawViewId,
                            shortId = shortId,
                            rect = nodeRect,
                            clickable = node.isClickable,
                            editable = node.isEditable,
                            inWebView = curInWebView,
                            isOmnibox = isOmnibox,
                            initialZone = zone,
                            domOrder = myDomOrder,
                            inDialogOrDrawer = curInDialog,
                            windowPriority = windowPriority,
                            isSystemWindow = isSystemWindow,
                        ),
                    )
                }
            }
            for (i in 0 until node.childCount) {
                scan(
                    node = node.getChild(i),
                    depth = depth + 1,
                    ancestorInWebView = curInWebView,
                    windowIsPopupOrDialog = windowIsPopupOrDialog,
                    ancestorInDialog = curInDialog,
                    windowPriority = windowPriority,
                    isSystemWindow = isSystemWindow,
                )
            }
        }

        val totalRoots = roots.size
        for ((idx, pair) in roots.withIndex()) {
            val (root, winType) = pair
            val rootRect = Rect().also { root.getBoundsInScreen(it) }
            val winArea = rootRect.width().coerceAtLeast(0).toLong() * rootRect.height().coerceAtLeast(0).toLong()
            val isPopup = (winType == "popup" || winType == "dialog" || (winType == "app" && totalRoots > 1)) &&
                winArea in ((screenArea * 2L) / 100L)..((screenArea * 78L) / 100L)
            val windowPriority = totalRoots - idx
            if (isPopup) {
                layerBoxes.add(
                    LiveGeometryGuard.ZOrderLayerBox(
                        rect = rootRect,
                        domOrder = Int.MAX_VALUE / 2 + windowPriority,
                        inDialogOrDrawer = true,
                        blocksClicks = true,
                        windowPriority = windowPriority,
                        isWindowBackdrop = true,
                    ),
                )
            }
            scan(
                node = root,
                depth = 0,
                ancestorInWebView = false,
                windowIsPopupOrDialog = isPopup,
                ancestorInDialog = isPopup,
                windowPriority = windowPriority,
                isSystemWindow = (winType == "system"),
            )
        }

        // Universal Scope-Based Content-First Policy (NO per-button hardcoded word lists!):
        val parsedScope = LiveGeometryGuard.parseUiScope(scope)
        val combinedIntent = listOf(userIntent.trim(), cleanQuery.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        val hasWebContext = hasWebContentInTree || activePageHost.isNotEmpty()
        val effectiveScope = LiveGeometryGuard.resolveEffectiveScope(
            requestedScope = parsedScope,
            userIntent = combinedIntent,
            hasBrowserChrome = hasOmniboxInTree,
            hasWebContent = hasWebContext,
            hasActiveOverlay = false,
        )
        val avoidChrome = effectiveScope == LiveGeometryGuard.UiScope.CONTENT
        val preferChrome = effectiveScope == LiveGeometryGuard.UiScope.CHROME

        data class MatchCandidate(
            val node: AccessibilityNodeInfo,
            val zone: String,
            val inWebView: Boolean,
            val rect: Rect,
            val score: Int,
            val clickable: Boolean,
            val notOccluded: Boolean,
            val inDialogOrDrawer: Boolean,
            val domOrder: Int,
            val area: Long,
        )
        val scored = rawNodes
            .mapNotNull { item ->
                val resolvedZone = if (
                    !item.inWebView &&
                    !item.isOmnibox &&
                    item.initialZone != LiveGeometryGuard.ZONE_MENU_POPUP &&
                    LiveGeometryGuard.isBrowserChromeNode(
                        viewId = item.shortId,
                        rect = item.rect,
                        screenH = screenH,
                        hasOmniboxInWindow = hasOmniboxInTree,
                        inWebView = false,
                        omniboxRect = omniboxRect,
                    )
                ) {
                    LiveGeometryGuard.ZONE_BROWSER_CHROME
                } else {
                    item.initialZone
                }
                val score = LiveElementMatcher.scoreCandidate(
                    query = cleanQuery,
                    text = item.text,
                    desc = item.desc,
                    hint = item.hint,
                    viewId = item.rawViewId,
                    clickable = item.clickable,
                    editable = item.editable,
                    rect = item.rect,
                    screenW = screenW,
                    screenH = screenH,
                    zone = resolvedZone,
                    inWebView = item.inWebView,
                    avoidBrowserChrome = avoidChrome,
                    preferWebContent = avoidChrome,
                    preferBrowserChrome = preferChrome,
                )
                if (score > 0) {
                    val occluded = LiveGeometryGuard.isPointOccludedByHigherLayer(
                        px = item.rect.centerX(),
                        py = item.rect.centerY(),
                        candidateDomOrder = item.domOrder,
                        candidateInDialog = item.inDialogOrDrawer,
                        candidateWindowPriority = item.windowPriority,
                        layers = layerBoxes,
                    )
                    val area = item.rect.width().toLong() * item.rect.height().toLong()
                    MatchCandidate(
                        node = item.node,
                        zone = resolvedZone,
                        inWebView = item.inWebView,
                        rect = item.rect,
                        score = score,
                        clickable = item.clickable,
                        notOccluded = !occluded,
                        inDialogOrDrawer = item.inDialogOrDrawer,
                        domOrder = item.domOrder,
                        area = area,
                    )
                } else {
                    null
                }
            }
        // Structural scope elimination:
        // - Active foreground overlay matches win FIRST when auto/overlay (e.g., popup after clicking `...`).
        // - Otherwise in CONTENT scope, eliminate browser chrome/omnibox candidates whenever a web/non-chrome
        //   match exists so duplicate icons (Share, ⋮/..., ←/<) never flip to the browser toolbar.
        val unoccludedOverlayMatches = scored.filter {
            it.notOccluded && (it.inDialogOrDrawer || LiveGeometryGuard.isOverlayZone(it.zone))
        }
        val unoccludedNonOverlayMatches = scored.filter {
            it.notOccluded && !it.inDialogOrDrawer && !LiveGeometryGuard.isOverlayZone(it.zone)
        }
        val bestOverlayScore = unoccludedOverlayMatches.maxOfOrNull { it.score } ?: Int.MIN_VALUE
        val bestNonOverlayScore = unoccludedNonOverlayMatches.maxOfOrNull { it.score } ?: Int.MIN_VALUE
        val overlayIsCompetitive = unoccludedOverlayMatches.isNotEmpty() &&
            (unoccludedNonOverlayMatches.isEmpty() || bestOverlayScore >= bestNonOverlayScore - 8)
        val scopedCandidates = when {
            effectiveScope == LiveGeometryGuard.UiScope.OVERLAY ->
                unoccludedOverlayMatches.ifEmpty {
                    val webFallback = scored.filter { it.notOccluded && LiveGeometryGuard.isWebContentNode(it.zone, it.inWebView) }
                    if (hasOmniboxInTree && hasWebContext && webFallback.isNotEmpty()) webFallback else scored
                }
            parsedScope == LiveGeometryGuard.UiScope.AUTO &&
                effectiveScope != LiveGeometryGuard.UiScope.CHROME &&
                overlayIsCompetitive ->
                unoccludedOverlayMatches
            effectiveScope == LiveGeometryGuard.UiScope.CONTENT -> {
                val webMatches = scored.filter { it.notOccluded && LiveGeometryGuard.isWebContentNode(it.zone, it.inWebView) }
                val nonChromeMatches = scored.filter { it.notOccluded && !LiveGeometryGuard.isBrowserChromeOrOmniboxZone(it.zone) }
                when {
                    webMatches.isNotEmpty() -> webMatches
                    nonChromeMatches.isNotEmpty() -> nonChromeMatches
                    else -> scored
                }
            }
            effectiveScope == LiveGeometryGuard.UiScope.CHROME -> {
                val chromeMatches = scored.filter { it.notOccluded && LiveGeometryGuard.isBrowserChromeOrOmniboxZone(it.zone) }
                chromeMatches.ifEmpty { scored }
            }
            else -> scored
        }
        val winner = scopedCandidates.maxWithOrNull(
            compareBy<MatchCandidate> { it.notOccluded }
                .thenBy { it.score }
                .thenBy { it.inDialogOrDrawer }
                .thenBy { it.clickable }
                .thenBy { -it.domOrder }
                .thenBy { -it.area },
        ) ?: return null
        return MatchedNodeResult(
            node = winner.node,
            zone = winner.zone,
            inWebView = winner.inWebView,
            rect = winner.rect,
        )
    }

    private fun findFocusedOrFirstEditableAcrossWindows(avoidOmnibox: Boolean = false): AccessibilityNodeInfo? {
        val roots = collectCandidateRoots()
        val (_, screenH) = screenDimensions()
        var firstVisible: AccessibilityNodeInfo? = null
        var firstPreferred: AccessibilityNodeInfo? = null

        fun scan(node: AccessibilityNodeInfo?, depth: Int, ancestorInWebView: Boolean): AccessibilityNodeInfo? {
            if (node == null || depth > MAX_TREE_DEPTH) return null
            val curInWebView = ancestorInWebView ||
                LiveGeometryGuard.isWebViewContainerClass(node.className?.toString().orEmpty())
            if (node.isEditable && runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                val rect = Rect().also { node.getBoundsInScreen(it) }
                val shortId = node.viewIdResourceName?.substringAfter(":id/", "").orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString().orEmpty() else ""
                val inputType = runCatching { node.inputType }.getOrDefault(0)
                val isUri = (inputType and android.text.InputType.TYPE_MASK_VARIATION) ==
                    android.text.InputType.TYPE_TEXT_VARIATION_URI
                val isOmnibox = !curInWebView && LiveGeometryGuard.isBrowserOmniboxNode(
                    viewId = shortId,
                    hint = hint,
                    text = node.text?.toString().orEmpty(),
                    desc = node.contentDescription?.toString().orEmpty(),
                    rect = rect,
                    screenH = screenH,
                    isUriInput = isUri,
                )
                if (avoidOmnibox && isOmnibox) {
                    // Never hijack webpage search into browser URL/omnibox bar.
                } else {
                    if (node.isFocused) return node
                    if (curInWebView && firstPreferred == null) firstPreferred = node
                    if (firstVisible == null) firstVisible = node
                }
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1, curInWebView)?.let { return it }
            }
            return null
        }

        for ((root, _) in roots) {
            scan(root, 0, ancestorInWebView = false)?.let { return it }
        }
        return firstPreferred ?: firstVisible
    }

    private fun hasSingleWebViewDescendant(
        container: AccessibilityNodeInfo,
        maxDepth: Int = 3,
    ): Boolean {
        fun visit(node: AccessibilityNodeInfo?, depth: Int): Boolean {
            if (node == null || depth > maxDepth) return false
            val cls = node.className?.toString().orEmpty()
            if (LiveGeometryGuard.isWebViewContainerClass(cls)) return true
            val limit = minOf(node.childCount, 4)
            for (i in 0 until limit) {
                if (visit(node.getChild(i), depth + 1)) return true
            }
            return false
        }
        return visit(container, 0)
    }

    private fun hasSingleDominantVisibleChild(
        container: AccessibilityNodeInfo,
        containerRect: Rect?,
    ): Boolean {
        val cRect = containerRect ?: return false
        val cHeight = cRect.height()
        if (cHeight <= 0) return false
        val childCount = container.childCount
        if (childCount == 0) return false
        var dominantCount = 0
        val temp = Rect()
        val limit = minOf(childCount, 8)
        for (i in 0 until limit) {
            val child = container.getChild(i) ?: continue
            if (!runCatching { child.isVisibleToUser }.getOrDefault(true)) continue
            if (LiveGeometryGuard.isWebViewContainerClass(child.className?.toString().orEmpty())) {
                return false
            }
            child.getBoundsInScreen(temp)
            if (temp.height() >= (cHeight * 0.58f).toInt() && temp.width() >= (cRect.width() * 0.72f).toInt()) {
                dominantCount += 1
            }
        }
        return dominantCount == 1
    }

    private data class ScrollableCandidate(
        val node: AccessibilityNodeInfo?,
        val axis: String,
    )

    private fun performDirectionalAccessibilityScroll(
        node: AccessibilityNodeInfo,
        direction: String,
    ): Boolean {
        val actionId = when (direction) {
            "down" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
            "up" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
            "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
            "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
            else -> return false
        }
        LiveDeviceControlBridge.markAiGestureDispatch(700L)
        if (node.performAction(actionId)) return true
        val fallbackId = when (direction) {
            "down", "right" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "up", "left" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> return false
        }
        LiveDeviceControlBridge.markAiGestureDispatch(700L)
        return node.performAction(fallbackId)
    }

    private fun findBestScrollableNode(direction: String): AccessibilityNodeInfo? {
        return findBestScrollableNodeWithAxis(direction).node
    }

    private fun findBestScrollableNodeWithAxis(direction: String): ScrollableCandidate {
        val roots = collectCandidateRoots()
        val (screenW, screenH) = screenDimensions()
        val horizontal = direction == "left" || direction == "right"
        var best: Triple<AccessibilityNodeInfo, String, Long>? = null

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            if (node.isScrollable && runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val area = rect.width().coerceAtLeast(0).toLong() * rect.height().coerceAtLeast(0).toLong()
                val className = node.className?.toString()?.substringAfterLast('.').orEmpty()
                val viewId = node.viewIdResourceName?.substringAfter(":id/", "").orEmpty()
                val isWheel = LiveGeometryGuard.isWheelPickerContainer(className, viewId, rect, screenW, screenH)
                val isReasonableContainer = if (isWheel) {
                    rect.width() >= (screenW * 0.08f) && rect.height() >= (screenH * 0.08f)
                } else {
                    rect.width() >= (screenW * 0.14f) && rect.height() >= (screenH * 0.10f)
                }
                if (isReasonableContainer) {
                    val actionIds = runCatching { node.actionList.map { it.id } }.getOrDefault(emptyList())
                    val axis = LiveGeometryGuard.detectScrollAxis(
                        actionIds = actionIds,
                        className = className,
                        rect = rect,
                        screenH = screenH,
                    )
                    val weightedScore = LiveGeometryGuard.scoreScrollableCandidateForDirection(
                        direction = direction,
                        axis = axis,
                        rect = rect,
                        screenW = screenW,
                        screenH = screenH,
                    )
                    if (weightedScore != null && (best == null || weightedScore > best!!.third)) {
                        best = Triple(node, axis, weightedScore)
                    }
                }
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1)
            }
        }

        for ((root, _) in roots) {
            scan(root, 0)
        }
        return ScrollableCandidate(node = best?.first, axis = best?.second.orEmpty())
    }

    private fun findSingleDescendantCheckableState(row: AccessibilityNodeInfo): Boolean? {
        var foundState: Boolean? = null
        var count = 0
        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 4 || count > 1) return
            if (node !== row && node.isCheckable && runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                foundState = node.isChecked
                count += 1
                return
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1)
                if (count > 1) return
            }
        }
        scan(row, 0)
        return if (count == 1) foundState else null
    }

    private fun findLargestScrollableNode(): AccessibilityNodeInfo? {
        val roots = collectCandidateRoots()
        var best: Pair<AccessibilityNodeInfo, Int>? = null

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            if (node.isScrollable && runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val area = rect.width().coerceAtLeast(0) * rect.height().coerceAtLeast(0)
                if (best == null || area > best!!.second) {
                    best = node to area
                }
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1)
            }
        }

        for ((root, _) in roots) {
            scan(root, 0)
        }
        return best?.first
    }

    /**
     * Silent Android 11+ screenshot fallback used by the closed-loop UI Navigator only when
     * the live MediaProjection stream is unavailable. Scales cleanly to [maxEdgePx] and recycles
     * all native buffers to avoid memory pressure.
     */
    open suspend fun captureHighResRetryJpeg(maxEdgePx: Int = 1_024): ByteArray? {
        return captureScreenshotJpeg(
            maxEdgePx = maxEdgePx.coerceIn(768, 1_280),
            jpegQuality = 74,
        )
    }

    open suspend fun captureScreenshotJpeg(
        maxEdgePx: Int = com.adamstudio.workspace.data.model.LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
        jpegQuality: Int = 72,
    ): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val fgPkg = getCurrentForegroundPackage()
        if (com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(fgPkg)) {
            return null
        }
        return kotlinx.coroutines.withTimeoutOrNull(600L) {
            suspendCancellableCoroutine { cont ->
            runCatching {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    getScreenshotExecutor(),
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            var hwBitmap: Bitmap? = null
                            var softBitmap: Bitmap? = null
                            var scaledBitmap: Bitmap? = null
                            val bytes = try {
                                val hwBuffer = screenshot.hardwareBuffer
                                try {
                                    hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    softBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                    val src = softBitmap
                                    if (src != null) {
                                        val longest = max(src.width, src.height)
                                        scaledBitmap = if (longest > maxEdgePx && maxEdgePx > 0) {
                                            val scale = maxEdgePx.toDouble() / longest.toDouble()
                                            val w = (src.width * scale).roundToInt().coerceAtLeast(2)
                                            val h = (src.height * scale).roundToInt().coerceAtLeast(2)
                                            Bitmap.createScaledBitmap(src, w, h, true)
                                        } else {
                                            src
                                        }
                                        lastScreenshotFrameW = scaledBitmap.width
                                        lastScreenshotFrameH = scaledBitmap.height
                                        val out = ByteArrayOutputStream(32 * 1024)
                                        if (scaledBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(40, 90), out)) {
                                            out.toByteArray()
                                        } else {
                                            null
                                        }
                                    } else {
                                        null
                                    }
                                } finally {
                                    runCatching { hwBuffer.close() }
                                }
                            } catch (_: Throwable) {
                                null
                            } finally {
                                if (scaledBitmap != null && scaledBitmap !== softBitmap) {
                                    runCatching { scaledBitmap.recycle() }
                                }
                                softBitmap?.let { runCatching { it.recycle() } }
                                hwBitmap?.let { runCatching { it.recycle() } }
                            }
                            if (cont.isActive) cont.resume(bytes)
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    },
                )
            }.onFailure {
                if (cont.isActive) cont.resume(null)
            }
        }
        }
    }

    private suspend fun dispatchTapWithSingleRetry(
        x: Float,
        y: Float,
        durationMs: Long,
        precomputedBeforeSig: String? = null,
    ): Boolean {
        val beforeSig = precomputedBeforeSig ?: captureQuickScreenSignature()
        val stroke1 = GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, durationMs)
        if (dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke1).build())) {
            return true
        }
        // Only retry once after a cancel if the screen signature did NOT change (prevents accidental double-tap
        // when the OS already delivered ACTION_DOWN during a redraw/navigation transition or async spinner).
        delay(70L)
        val afterSig = captureQuickScreenSignature()
        if (beforeSig.isNotEmpty() && afterSig.isNotEmpty() && afterSig != beforeSig) {
            return true
        }
        val stroke2 = GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, durationMs.coerceAtLeast(100L))
        return dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke2).build())
    }

    internal open suspend fun dispatchHumanScrollGesture(
        coords: FloatArray,
        timing: LiveGeometryGuard.ScrollGestureTiming,
        useSingleStroke: Boolean = false,
        chainedTimeoutOverrideMs: Long? = null,
    ): Boolean {
        val sx = coords[0]
        val sy = coords[1]
        val ex = coords[2]
        val ey = coords[3]
        val movePath = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        // Single continuous stroke preserves natural velocity for wheel/picker/carousel momentum & avoids continueStroke gaps.
        if (useSingleStroke || timing.endHoldMs <= 0L) {
            val singleStroke = GestureDescription.StrokeDescription(movePath, 0L, timing.moveDurationMs.coerceAtLeast(120L))
            return dispatchGestureAsync(GestureDescription.Builder().addStroke(singleStroke).build())
        }
        val moveStroke = GestureDescription.StrokeDescription(movePath, 0L, timing.moveDurationMs, true)
        val holdPath = Path().apply { moveTo(ex, ey) }
        val holdStroke = runCatching {
            moveStroke.continueStroke(holdPath, 0L, timing.endHoldMs, false)
        }.getOrNull()

        if (holdStroke == null) {
            val simpleStroke = GestureDescription.StrokeDescription(movePath, 0L, timing.totalDurationMs)
            return dispatchGestureAsync(GestureDescription.Builder().addStroke(simpleStroke).build())
        }

        val chainedTimeoutMs = (chainedTimeoutOverrideMs
            ?: (timing.totalDurationMs + timing.endHoldMs + 1_500L).coerceIn(2_500L, 6_000L))
            .coerceAtLeast(100L)
        val chainedOk = withTimeoutOrNull(chainedTimeoutMs) {
            suspendCancellableCoroutine { cont ->
                val dispatchBlock = {
                    if (cont.isActive) {
                        LiveDeviceControlBridge.markAiGestureDispatch(timing.totalDurationMs + timing.endHoldMs + 900L)
                        val dispatchedMove = runCatching {
                            dispatchGesture(
                                GestureDescription.Builder().addStroke(moveStroke).build(),
                                object : GestureResultCallback() {
                                    override fun onCompleted(gestureDescription: GestureDescription?) {
                                        if (!cont.isActive) return
                                        LiveDeviceControlBridge.markAiGestureDispatch(timing.endHoldMs + 750L)
                                        val dispatchedHold = runCatching {
                                            dispatchGesture(
                                                GestureDescription.Builder().addStroke(holdStroke).build(),
                                                object : GestureResultCallback() {
                                                    override fun onCompleted(holdDesc: GestureDescription?) {
                                                        LiveDeviceControlBridge.markAiGestureDispatch(650L)
                                                        if (cont.isActive) cont.resume(true)
                                                    }

                                                    override fun onCancelled(holdDesc: GestureDescription?) {
                                                        LiveDeviceControlBridge.markAiGestureDispatch(650L)
                                                        // Travel stroke already completed; do not fail whole scroll.
                                                        if (cont.isActive) cont.resume(true)
                                                    }
                                                },
                                                mainHandler,
                                            )
                                        }.getOrDefault(false)
                                        if (!dispatchedHold && cont.isActive) {
                                            cont.resume(true)
                                        }
                                    }

                                    override fun onCancelled(gestureDescription: GestureDescription?) {
                                        LiveDeviceControlBridge.markAiGestureDispatch(650L)
                                        if (cont.isActive) cont.resume(false)
                                    }
                                },
                                mainHandler,
                            )
                        }.getOrDefault(false)
                        if (!dispatchedMove && cont.isActive) {
                            cont.resume(false)
                        }
                    }
                }
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    dispatchBlock()
                } else {
                    mainHandler.post(dispatchBlock)
                }
            }
        }
        when (chainedOk) {
            true -> return true
            null -> {
                // OS dropped the gesture callback; return false cleanly so swipeDirectionAdaptive
                // falls back to Accessibility ACTION_SCROLL without issuing a duplicate stroke.
                android.util.Log.w(
                    "LiveDeviceControl",
                    "dispatchHumanScrollGesture timed out after ${chainedTimeoutMs}ms waiting for GestureResultCallback.",
                )
                return false
            }
            false -> {
                val fallbackStroke = GestureDescription.StrokeDescription(movePath, 0L, timing.totalDurationMs)
                return dispatchGestureAsync(GestureDescription.Builder().addStroke(fallbackStroke).build())
            }
        }
    }

    internal open suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
        val maxEndMs = (0 until gesture.strokeCount).maxOfOrNull { idx ->
            val st = gesture.getStroke(idx)
            st.startTime + st.duration
        } ?: 200L
        val timeoutMs = (maxEndMs + 1_500L).coerceIn(2_000L, 6_000L)
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val dispatchBlock = {
                    LiveDeviceControlBridge.markAiGestureDispatch(1_200L)
                    val dispatched = runCatching {
                        dispatchGesture(
                            gesture,
                            object : GestureResultCallback() {
                                override fun onCompleted(gestureDescription: GestureDescription?) {
                                    LiveDeviceControlBridge.markAiGestureDispatch(650L)
                                    if (cont.isActive) cont.resume(true)
                                }

                                override fun onCancelled(gestureDescription: GestureDescription?) {
                                    LiveDeviceControlBridge.markAiGestureDispatch(650L)
                                    if (cont.isActive) cont.resume(false)
                                }
                            },
                            mainHandler,
                        )
                    }.getOrDefault(false)
                    if (!dispatched && cont.isActive) {
                        cont.resume(false)
                    }
                }
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    dispatchBlock()
                } else {
                    mainHandler.post(dispatchBlock)
                }
            }
        } ?: false
    }

    companion object {
        val DEFAULT_MAX_ELEMENTS: Int
            get() = LiveConfigRegistry.tuning.defaultMaxElements
        val HARD_MAX_ELEMENTS: Int
            get() = LiveConfigRegistry.tuning.hardMaxElements
        private val INTERNAL_SCAN_LIMIT: Int
            get() = LiveConfigRegistry.tuning.internalScanLimit
        private val MAX_TREE_DEPTH: Int
            get() = LiveConfigRegistry.tuning.maxTreeDepth

        fun isSnapshotStale(
            snapshot: IndexedScreenNode,
            currentPrimaryPackage: String,
            currentScreenW: Int,
            currentScreenH: Int,
        ): Boolean = LiveGeometryGuard.isSnapshotStale(snapshot, currentPrimaryPackage, currentScreenW, currentScreenH)

        internal fun resolveEffectivePrivacyPause(
            eventPackage: String,
            eventIsSensitive: Boolean,
            primaryAppPackage: String,
            primaryAppIsSensitive: Boolean,
            ownPackage: String,
            currentlyPaused: Boolean,
        ): Boolean {
            if (eventIsSensitive) return true
            if (primaryAppPackage.isNotBlank() && primaryAppIsSensitive) return true
            val isTransientOverlay = eventPackage.equals("com.android.systemui", ignoreCase = true) ||
                eventPackage.contains("inputmethod", ignoreCase = true) ||
                eventPackage.contains("keyboard", ignoreCase = true) ||
                eventPackage.contains("gboard", ignoreCase = true) ||
                (ownPackage.isNotBlank() && eventPackage.equals(ownPackage, ignoreCase = true))
            if (currentlyPaused && primaryAppPackage.isBlank() && isTransientOverlay) return true
            return false
        }

        fun shouldSkipOverlayWindow(
            windowPackage: String,
            ownPackage: String,
            windowType: Int,
            isFocused: Boolean,
            isActive: Boolean,
            totalWindows: Int,
        ): Boolean {
            if (windowType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) return true
            if (windowPackage.equals(ownPackage, ignoreCase = true) &&
                windowType == AccessibilityWindowInfo.TYPE_SYSTEM
            ) {
                return true
            }
            if (windowPackage.equals(ownPackage, ignoreCase = true) &&
                windowType != AccessibilityWindowInfo.TYPE_APPLICATION &&
                totalWindows > 1
            ) {
                return true
            }
            if (windowPackage.equals(ownPackage, ignoreCase = true) &&
                !isFocused &&
                !isActive &&
                totalWindows > 1
            ) {
                return true
            }
            return false
        }

        fun buildDedupKey(
            text: String,
            desc: String,
            hint: String,
            viewId: String,
            xNorm: Int,
            yNorm: Int,
            editable: Boolean,
            scrollable: Boolean,
        ): String {
            // Tight 5-unit grid merges duplicate nested wrappers at the same spot without swallowing neighboring icons/digits.
            val bx = xNorm / 5
            val by = yNorm / 5
            return "${text.lowercase()}|${desc.lowercase()}|${hint.lowercase()}|$viewId|$bx,$by|$editable|$scrollable"
        }

        fun computeSwipeCoords(
            direction: String,
            amount: String,
            screenW: Int,
            screenH: Int,
        ): FloatArray? = LiveGeometryGuard.computeSwipeCoords(direction, amount, screenW, screenH)

        data class ResolvedFieldTextAndHint(
            val text: String,
            val hint: String,
        )

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val GENERIC_PLACEHOLDER_PHRASES: Set<String>
            get() = LiveConfigRegistry.lexiconConfig.genericPlaceholderPhrases
                .map { it.lowercase() }
                .toSet()
        private val SEARCH_VIEW_ID_TOKENS: List<String>
            get() = LiveConfigRegistry.lexiconConfig.searchInputTokens

        fun normalizePlaceholderComparable(raw: String): String {
            return raw
                .replace('\u00A0', ' ')
                .replace('\u2007', ' ')
                .replace('\u202F', ' ')
                .replace("\u2026", "...")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .trimEnd('.')
                .trim()
                .lowercase()
        }

        fun isGenericPlaceholderPhrase(normalized: String): Boolean {
            return normalized.isNotEmpty() && normalized in GENERIC_PLACEHOLDER_PHRASES
        }

        fun isSearchLikeViewId(viewId: String): Boolean {
            val short = viewId.substringAfter(":id/", viewId.substringAfterLast('/')).lowercase()
            return short.isNotEmpty() && SEARCH_VIEW_ID_TOKENS.any { it in short }
        }

        /**
         * Distinguishes real user-entered text from placeholder/hint text leaked through `node.text`
         * by Android framework hints, custom EditTexts, Compose, Flutter, React Native, or WebViews.
         * Non-editable buttons/labels are preserved untouched unless `isShowingHintText` is explicitly true.
         */
        fun resolveEffectiveTextAndHint(
            rawText: String,
            hintText: String = "",
            isShowingHintText: Boolean = false,
            isEditable: Boolean = false,
            contentDescription: String = "",
            snapshotHint: String = "",
            viewId: String = "",
        ): ResolvedFieldTextAndHint {
            val trimmedText = rawText.trim()
            val trimmedHint = hintText.trim()
            val trimmedSnapshotHint = snapshotHint.trim()
            val trimmedDesc = contentDescription.trim()

            if (trimmedText.isEmpty()) {
                return ResolvedFieldTextAndHint(text = "", hint = trimmedHint.ifBlank { trimmedSnapshotHint })
            }

            if (isShowingHintText) {
                return ResolvedFieldTextAndHint(text = "", hint = trimmedHint.ifBlank { trimmedText })
            }

            if (!isEditable) {
                return ResolvedFieldTextAndHint(text = trimmedText, hint = trimmedHint)
            }

            val normText = normalizePlaceholderComparable(trimmedText)
            val normHint = normalizePlaceholderComparable(trimmedHint)
            val normSnapHint = normalizePlaceholderComparable(trimmedSnapshotHint)
            val normDesc = normalizePlaceholderComparable(trimmedDesc)

            val matchesHint = normHint.isNotEmpty() && normText == normHint
            val matchesSnapHint = normSnapHint.isNotEmpty() && normText == normSnapHint
            val matchesGenericDesc = normDesc.isNotEmpty() && normText == normDesc && isGenericPlaceholderPhrase(normText)
            val matchesSearchViewIdFakeHint = normHint.isEmpty() &&
                isSearchLikeViewId(viewId) &&
                isGenericPlaceholderPhrase(normText)

            return if (matchesHint || matchesSnapHint || matchesGenericDesc || matchesSearchViewIdFakeHint) {
                ResolvedFieldTextAndHint(
                    text = "",
                    hint = trimmedHint.ifBlank { trimmedSnapshotHint.ifBlank { trimmedText } },
                )
            } else {
                ResolvedFieldTextAndHint(text = trimmedText, hint = trimmedHint)
            }
        }

        fun resolveEffectiveFieldText(
            rawText: String,
            hintText: String = "",
            isShowingHintText: Boolean = false,
            contentDescription: String = "",
            snapshotHint: String = "",
            viewId: String = "",
        ): String {
            val resolved = resolveEffectiveTextAndHint(
                rawText = rawText,
                hintText = hintText,
                isShowingHintText = isShowingHintText,
                isEditable = true,
                contentDescription = contentDescription,
                snapshotHint = snapshotHint,
                viewId = viewId,
            )
            return if (resolved.text.isEmpty()) "" else rawText
        }

        internal fun resolveNodeTextAndHint(
            node: AccessibilityNodeInfo,
            snapshotHint: String = "",
        ): ResolvedFieldTextAndHint {
            val rawText = node.text?.toString().orEmpty()
            val rawHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString().orEmpty()
            } else {
                ""
            }
            val isShowingHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { node.isShowingHintText }.getOrDefault(false)
            } else {
                false
            }
            return resolveEffectiveTextAndHint(
                rawText = rawText,
                hintText = rawHint,
                isShowingHintText = isShowingHint,
                isEditable = node.isEditable,
                contentDescription = node.contentDescription?.toString().orEmpty(),
                snapshotHint = snapshotHint,
                viewId = node.viewIdResourceName?.toString().orEmpty(),
            )
        }

        internal fun resolveEffectiveFieldText(
            node: AccessibilityNodeInfo,
            snapshotHint: String = "",
        ): String {
            val rawText = node.text?.toString().orEmpty()
            val rawHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString().orEmpty()
            } else {
                ""
            }
            val isShowingHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { node.isShowingHintText }.getOrDefault(false)
            } else {
                false
            }
            return resolveEffectiveFieldText(
                rawText = rawText,
                hintText = rawHint,
                isShowingHintText = isShowingHint,
                contentDescription = node.contentDescription?.toString().orEmpty(),
                snapshotHint = snapshotHint,
                viewId = node.viewIdResourceName?.toString().orEmpty(),
            )
        }
    }
}
