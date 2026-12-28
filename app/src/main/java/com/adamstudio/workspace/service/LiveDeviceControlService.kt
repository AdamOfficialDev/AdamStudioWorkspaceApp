package com.adamstudio.workspace.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.abs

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

object LiveDeviceControlBridge {
    @Volatile
    internal var activeService: LiveDeviceControlService? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    internal fun setService(service: LiveDeviceControlService?) {
        activeService = service
        _isConnected.value = service != null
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
class LiveDeviceControlService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lastIndexedNodes = ConcurrentHashMap<Int, IndexedScreenNode>()

    @Volatile
    private var lastObservedPackage: String = ""

    private val lastFrameTriggerMs = java.util.concurrent.atomic.AtomicLong(0L)

    override fun onServiceConnected() {
        super.onServiceConnected()
        LiveDeviceControlBridge.setService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Zero passive recording or keylogging: only pause screen share on sensitive apps and hint immediate frame refreshes.
        if (event == null || !LiveScreenShareBridge.isScreenSharing.value) return
        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val eventPkg = event.packageName?.toString().orEmpty()
            if (eventPkg.isNotBlank()) {
                val isSensitive = com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(eventPkg)
                LiveScreenShareBridge.setPrivacyPaused(isSensitive)
                if (isSensitive) return
            }
        }
        if (LiveScreenShareBridge.isPrivacyPaused.value) return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }
        val minGapMs = if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) 150L else 350L
        val now = System.currentTimeMillis()
        val prev = lastFrameTriggerMs.get()
        if (now - prev >= minGapMs && lastFrameTriggerMs.compareAndSet(prev, now)) {
            LiveScreenShareBridge.requestImmediateFrame()
        }
    }

    override fun onInterrupt() {
        // Nothing queued passively.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        lastIndexedNodes.clear()
        LiveDeviceControlBridge.setService(null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        lastIndexedNodes.clear()
        LiveDeviceControlBridge.setService(null)
        super.onDestroy()
    }

    fun getSnapshotNode(index: Int): IndexedScreenNode? = lastIndexedNodes[index]

    fun getSnapshotNodes(): List<IndexedScreenNode> = lastIndexedNodes.values.sortedBy { it.index }

    private fun screenDimensions(): Pair<Int, Int> {
        val real = LiveDisplayGeometry.resolveRealDisplayMetrics(this)
        return Pair(real.widthPx.coerceAtLeast(360), real.heightPx.coerceAtLeast(640))
    }

    fun getCurrentForegroundPackage(): String = currentPrimaryAppPackage()

    private fun currentPrimaryAppPackage(): String {
        val roots = collectCandidateRoots()
        return roots.firstOrNull { it.second == "app" }?.first?.packageName?.toString().orEmpty()
            .ifBlank { roots.firstOrNull()?.first?.packageName?.toString().orEmpty() }
    }

    private fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> {
        val ownPackage = packageName
        val result = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
        val winList = runCatching { windows }.getOrNull().orEmpty()

        if (winList.isNotEmpty()) {
            // Order: active/focused app windows & dialogs first, then other visible app/system windows.
            val sorted = winList.sortedByDescending { win ->
                val activeBoost = if (win.isActive) 100 else 0
                val focusBoost = if (win.isFocused) 50 else 0
                val typeScore = when (win.type) {
                    AccessibilityWindowInfo.TYPE_APPLICATION -> 30
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD -> 20
                    AccessibilityWindowInfo.TYPE_SYSTEM -> 10
                    else -> 5
                }
                activeBoost + focusBoost + typeScore
            }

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

    fun isKeyboardOpen(): Boolean {
        return runCatching {
            windows.orEmpty().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrDefault(false)
    }

    fun dumpScreenElements(maxElements: Int = DEFAULT_MAX_ELEMENTS): JSONObject {
        val cappedMax = maxElements.coerceIn(10, HARD_MAX_ELEMENTS)
        val roots = collectCandidateRoots()
        if (roots.isEmpty()) {
            return JSONObject()
                .put("ok", false)
                .put("error", "Layar aktif tidak bisa dibaca saat ini.")
        }

        data class DraftEntry(
            val priority: Int,
            val snapshot: IndexedScreenNode,
            val json: JSONObject,
        )

        val (screenW, screenH) = screenDimensions()
        val drafts = mutableListOf<DraftEntry>()
        val seenKeys = HashSet<String>()
        val activeWindowTitles = mutableListOf<String>()

        var primaryPackage = ""

        fun visit(node: AccessibilityNodeInfo?, depth: Int, winType: String, winPkg: String) {
            if (node == null || depth > MAX_TREE_DEPTH || drafts.size >= INTERNAL_SCAN_LIMIT) return
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
            if (!visible) return

            val isPassword = runCatching { node.isPassword }.getOrDefault(false)
            val nodePkg = node.packageName?.toString().orEmpty().ifBlank { winPkg }
            val isSensitiveApp = com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(nodePkg)
            val rawText = node.text?.toString()?.trim().orEmpty()
            val text = when {
                isPassword && rawText.isNotEmpty() -> com.adamstudio.workspace.harness.live.LivePrivacyGuard.MASKED_PASSWORD_TEXT
                isSensitiveApp && rawText.isNotEmpty() -> "[SENSITIVE]"
                else -> rawText
            }
            val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
            val desc = if (isSensitiveApp && rawDesc.isNotEmpty()) "[SENSITIVE]" else rawDesc
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isSensitiveApp) {
                node.hintText?.toString()?.trim().orEmpty()
            } else {
                ""
            }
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

            val rawViewId = node.viewIdResourceName?.toString().orEmpty()
            val shortViewId = rawViewId.substringAfter(":id/", rawViewId.substringAfterLast('/'))
            val className = node.className?.toString()?.substringAfterLast('.').orEmpty()
            val clickable = node.isClickable
            val longClickable = node.isLongClickable
            val editable = node.isEditable
            val scrollable = node.isScrollable
            val checkable = node.isCheckable
            val checked = node.isChecked
            val selected = node.isSelected
            val enabled = node.isEnabled
            val focused = node.isFocused

            val hasSemantics = text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() || stateDesc.isNotEmpty()
            val isInteractive = editable || clickable || longClickable || scrollable || checkable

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
                    val cx = ((clampedLeft + clampedRight) / 2).coerceIn(0, screenW)
                    val cy = ((clampedTop + clampedBottom) / 2).coerceIn(0, screenH)
                    val (xNorm, yNorm) = LiveDisplayGeometry.pixelToNormalizedRounded(cx, cy, screenW, screenH)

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
                        val priority = when {
                            hasSemantics && !isFullScreen -> 0
                            (clickable || editable || longClickable || checkable) && !isFullScreen -> 1
                            scrollable -> 2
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
                        )

                        val (normL, normT) = LiveDisplayGeometry.pixelToNormalizedRounded(clampedLeft, clampedTop, screenW, screenH)
                        val (normR, normB) = LiveDisplayGeometry.pixelToNormalizedRounded(clampedRight, clampedBottom, screenW, screenH)
                        val normBounds = JSONArray()
                            .put(normL)
                            .put(normT)
                            .put(normR)
                            .put(normB)

                        val obj = JSONObject()
                            .put("index", 0)
                            .put("x", xNorm)
                            .put("y", yNorm)
                            .put("bounds", normBounds)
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
                        if (scrollable) obj.put("scrollable", true)
                        if (checkable) obj.put("checked", checked)
                        if (selected) obj.put("selected", true)
                        if (!enabled) obj.put("enabled", false)
                        if (focused) obj.put("focused", true)
                        if (winType != "app") obj.put("window", winType)
                        drafts.add(DraftEntry(priority = priority, snapshot = nodeSnapshot, json = obj))
                    }
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                if (drafts.size >= INTERNAL_SCAN_LIMIT) break
                visit(node.getChild(i), depth + 1, winType, winPkg)
            }
        }

        for ((root, winType) in roots) {
            if (drafts.size >= INTERNAL_SCAN_LIMIT) break
            val pkg = root.packageName?.toString().orEmpty()
            if (primaryPackage.isEmpty() && winType == "app" && pkg.isNotBlank()) {
                primaryPackage = pkg
            }
            visit(root, 0, winType, pkg)
        }
        if (primaryPackage.isEmpty()) {
            primaryPackage = roots.firstOrNull()?.first?.packageName?.toString().orEmpty()
        }

        // Prioritize labeled & compact interactive controls over unlabeled/full-screen wrappers so
        // fast-moving feeds (TikTok/Reels/Shorts) never crowd out right-rail or bottom-bar buttons.
        val prioritized = drafts
            .sortedBy { it.priority }
            .take(cappedMax)

        val collectedNodes = ArrayList<IndexedScreenNode>(prioritized.size)
        val collectedJson = ArrayList<JSONObject>(prioritized.size)
        prioritized.forEachIndexed { idx, entry ->
            collectedNodes.add(entry.snapshot.copy(index = idx))
            entry.json.put("index", idx)
            collectedJson.add(entry.json)
        }

        lastIndexedNodes.clear()
        collectedNodes.forEach { lastIndexedNodes[it.index] = it }
        lastObservedPackage = primaryPackage

        val arr = JSONArray()
        collectedJson.forEach { arr.put(it) }

        val sensitiveForeground = com.adamstudio.workspace.harness.live.LivePrivacyGuard.isSensitivePackage(primaryPackage) ||
            collectedJson.any { it.optBoolean("sensitiveScreen", false) }
        if (LiveScreenShareBridge.isScreenSharing.value) {
            LiveScreenShareBridge.setPrivacyPaused(sensitiveForeground)
        }

        return JSONObject()
            .put("ok", true)
            .put("package", primaryPackage)
            .put("sensitiveScreen", sensitiveForeground)
            .put("windowCount", roots.size)
            .put("keyboardOpen", isKeyboardOpen())
            .put("coordinateSpace", "real_display_0_1000")
            .put("screenWidth", screenW)
            .put("screenHeight", screenH)
            .apply {
                if (activeWindowTitles.isNotEmpty() && !sensitiveForeground) {
                    put("titles", JSONArray(activeWindowTitles))
                }
            }
            .put("elementCount", collectedJson.size)
            .put("elements", arr)
    }

    suspend fun tapPixel(px: Int, py: Int, durationMs: Long = 80L): JSONObject {
        val (screenW, screenH) = screenDimensions()
        val safePx = px.coerceIn(0, (screenW - 1).coerceAtLeast(0))
        val safePy = py.coerceIn(0, (screenH - 1).coerceAtLeast(0))
        val (xNorm, yNorm) = LiveDisplayGeometry.pixelToNormalizedRounded(safePx, safePy, screenW, screenH)
        val hitLabel = findBestNodeAtPixel(safePx, safePy)
        val ok = dispatchTapWithSingleRetry(safePx.toFloat(), safePy.toFloat(), durationMs.coerceIn(40L, 2_000L))
        return JSONObject()
            .put("ok", ok)
            .put("x", xNorm)
            .put("y", yNorm)
            .put("px", safePx)
            .put("py", safePy)
            .put("screenWidth", screenW)
            .put("screenHeight", screenH)
            .apply {
                if (hitLabel.isNotBlank()) put("tappedElement", hitLabel)
                if (!ok) put("error", "Gesture tap ditolak atau dibatalkan oleh sistem.")
            }
    }

    suspend fun tapNormalized(xNorm: Double, yNorm: Double, durationMs: Long = 80L): JSONObject {
        val (screenW, screenH) = screenDimensions()
        val (px, py) = LiveDeviceActionExecutor.normalizedToPixel(xNorm, yNorm, screenW, screenH)
        return tapPixel(px, py, durationMs)
    }

    suspend fun tapNodeByIndex(index: Int): JSONObject {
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
                .put(
                    "error",
                    "Layar sudah berubah (${snapshot.packageName} -> $currentPkg atau resolusi berubah). Panggil observe_screen ulang sebelum mengetuk.",
                )
        }

        // Try direct ACTION_CLICK on node or compact clickable ancestor (never climb into a full-screen
        // video player surface, which would pause playing videos like TikTok/Reels instead of tapping the icon).
        val liveMatch = findLiveNodeMatching(snapshot)
        if (liveMatch != null) {
            val snapWasFullScreen = LiveGeometryGuard.isFullScreenContainer(snapshot.rect, screenW, screenH)
            var clickableNode: AccessibilityNodeInfo? = liveMatch
            var depthUp = 0
            while (clickableNode != null && depthUp < 6) {
                val candRect = Rect()
                clickableNode.getBoundsInScreen(candRect)
                if (depthUp > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH)) {
                    break
                }
                if (depthUp == 0 && !snapWasFullScreen && LiveGeometryGuard.isFullScreenContainer(candRect, screenW, screenH)) {
                    break
                }
                if (clickableNode.isClickable && clickableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    val cx = candRect.centerX().coerceIn(0, (screenW - 1).coerceAtLeast(0))
                    val cy = candRect.centerY().coerceIn(0, (screenH - 1).coerceAtLeast(0))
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
                clickableNode = clickableNode.parent
                depthUp += 1
            }

            // Verified node is still on screen — tap its CURRENT exact pixel center.
            val liveRect = Rect()
            liveMatch.getBoundsInScreen(liveRect)
            if (liveRect.width() > 0 && liveRect.height() > 0) {
                return tapPixel(liveRect.centerX(), liveRect.centerY())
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

    suspend fun tapElementByText(query: String): JSONObject {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Teks elemen kosong.")
        }
        val best = findBestMatchingNodeAcrossWindows(cleanQuery)
            ?: return JSONObject()
                .put("ok", false)
                .put("error", "Elemen \"$cleanQuery\" tidak ditemukan di layar aktif.")

        val matchedLabel = best.text?.toString()?.takeIf { it.isNotBlank() }
            ?: best.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) best.hintText?.toString().orEmpty() else ""

        // Try direct ACTION_CLICK on node or compact clickable ancestor; never climb into a
        // full-screen video player container (prevents pausing playing TikTok/Reels videos).
        val (screenW, screenH) = screenDimensions()
        var clickableNode: AccessibilityNodeInfo? = best
        var depthUp = 0
        while (clickableNode != null && depthUp < 6) {
            val candRect = Rect()
            clickableNode.getBoundsInScreen(candRect)
            if (depthUp > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH)) {
                break
            }
            if (clickableNode.isClickable) {
                if (clickableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return JSONObject()
                        .put("ok", true)
                        .put("matched", matchedLabel)
                        .put("method", "action_click")
                }
                break
            }
            clickableNode = clickableNode.parent
            depthUp += 1
        }

        val rect = Rect()
        best.getBoundsInScreen(rect)
        return tapPixel(rect.centerX(), rect.centerY())
            .put("matched", matchedLabel)
            .put("method", "gesture_tap_exact")
    }

    suspend fun longPressNormalized(xNorm: Double, yNorm: Double, durationMs: Long = 700L): JSONObject {
        val bounded = durationMs.coerceIn(450L, 2_000L)
        return tapNormalized(xNorm, yNorm, durationMs = bounded).put("durationMs", bounded)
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
                    .put("error", "Layar sudah berubah (${snapshot.packageName} -> $currentPkg). Panggil observe_screen ulang.")
            }
            val liveMatch = findLiveNodeMatching(snapshot)
            if (liveMatch != null) {
                var target: AccessibilityNodeInfo? = liveMatch
                var up = 0
                while (target != null && up < 5) {
                    val candRect = Rect()
                    target.getBoundsInScreen(candRect)
                    if (up > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH)) {
                        break
                    }
                    if (target.isLongClickable && target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                        return JSONObject()
                            .put("ok", true)
                            .put("index", index)
                            .put("matched", snapshot.bestLabel)
                            .put("method", "action_long_click")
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
            if (up > 0 && !LiveGeometryGuard.shouldClimbToParentForClick(candRect, screenW, screenH)) {
                break
            }
            if (target.isLongClickable && target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                return JSONObject().put("ok", true).put("matched", label).put("method", "action_long_click")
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

    suspend fun doubleTapNormalized(xNorm: Double, yNorm: Double): JSONObject {
        val (screenW, screenH) = screenDimensions()
        val (px, py) = LiveDeviceActionExecutor.normalizedToPixel(xNorm, yNorm, screenW, screenH)
        val path1 = Path().apply { moveTo(px.toFloat(), py.toFloat()) }
        val path2 = Path().apply { moveTo(px.toFloat(), py.toFloat()) }
        val stroke1 = GestureDescription.StrokeDescription(path1, 0L, 60L)
        val stroke2 = GestureDescription.StrokeDescription(path2, 130L, 60L)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke1)
            .addStroke(stroke2)
            .build()
        val ok = dispatchGestureAsync(gesture)
        return JSONObject()
            .put("ok", ok)
            .put("x", xNorm.toInt().coerceIn(0, 1000))
            .put("y", yNorm.toInt().coerceIn(0, 1000))
            .apply { if (!ok) put("error", "Double tap dibatalkan oleh sistem.") }
    }

    suspend fun dragGesture(
        startX: Double,
        startY: Double,
        endX: Double,
        endY: Double,
        durationMs: Long = 350L,
    ): JSONObject {
        val (screenW, screenH) = screenDimensions()
        val (sx, sy) = LiveDeviceActionExecutor.normalizedToPixel(startX, startY, screenW, screenH)
        val (ex, ey) = LiveDeviceActionExecutor.normalizedToPixel(endX, endY, screenW, screenH)
        val boundedMs = durationMs.coerceIn(120L, 1_500L)
        val path = Path().apply {
            moveTo(sx.toFloat(), sy.toFloat())
            lineTo(ex.toFloat(), ey.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, boundedMs)
        val ok = dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke).build())
        return JSONObject()
            .put("ok", ok)
            .put("from", JSONArray().put(startX.toInt().coerceIn(0, 1000)).put(startY.toInt().coerceIn(0, 1000)))
            .put("to", JSONArray().put(endX.toInt().coerceIn(0, 1000)).put(endY.toInt().coerceIn(0, 1000)))
            .put("durationMs", boundedMs)
            .apply { if (!ok) put("error", "Gesture geser gagal dijalankan sistem.") }
    }

    suspend fun swipeDirection(direction: String, amount: String = "medium"): JSONObject {
        val cleanDir = direction.trim().lowercase()
        val cleanAmt = amount.trim().lowercase().ifBlank { "medium" }
        val (screenW, screenH) = screenDimensions()
        val coords = computeSwipeCoords(cleanDir, cleanAmt, screenW, screenH)
            ?: return JSONObject()
                .put("ok", false)
                .put("error", "Arah tidak valid: gunakan up, down, left, atau right.")

        val durationMs = when (cleanAmt) {
            "small" -> 220L
            "large" -> 380L
            else -> 280L
        }

        val path = Path().apply {
            moveTo(coords[0], coords[1])
            lineTo(coords[2], coords[3])
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gestureOk = dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke).build())
        if (gestureOk) {
            return JSONObject()
                .put("ok", true)
                .put("direction", cleanDir)
                .put("amount", cleanAmt)
                .put("method", "gesture_swipe")
        }

        // Fallback: invoke native Accessibility scroll action on the largest visible scrollable container.
        if (cleanDir == "down" || cleanDir == "up") {
            val scrollable = findLargestScrollableNode()
            if (scrollable != null) {
                val actionId = if (cleanDir == "down") {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
                if (scrollable.performAction(actionId)) {
                    return JSONObject()
                        .put("ok", true)
                        .put("direction", cleanDir)
                        .put("amount", cleanAmt)
                        .put("method", "action_scroll")
                }
            }
        }

        return JSONObject()
            .put("ok", false)
            .put("direction", cleanDir)
            .put("error", "Gesture scroll gagal dijalankan.")
    }

    suspend fun typeTextIntoField(
        text: String,
        clearExisting: Boolean = false,
        pressEnter: Boolean = false,
        targetIndex: Int? = null,
    ): JSONObject {
        val target: AccessibilityNodeInfo? = when {
            targetIndex != null -> {
                val snap = lastIndexedNodes[targetIndex]
                if (snap != null) {
                    val live = findLiveNodeMatching(snap)
                    if (live != null && !live.isEditable) {
                        // Tap to focus container/search bar and re-check editable focus
                        live.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    live?.takeIf { it.isEditable } ?: findFocusedOrFirstEditableAcrossWindows()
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

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        val currentText = if (clearExisting) {
            ""
        } else {
            val current = target.text?.toString().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                target.hintText?.toString().orEmpty()
            } else {
                ""
            }
            if (current.isNotEmpty() && current != hint) current else ""
        }

        val valueToSet = if (clearExisting || currentText.isEmpty()) text else "$currentText$text"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, valueToSet)
        }
        var setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        var method = "action_set_text"

        // Fallback: copy to clipboard + ACTION_PASTE (essential for WebViews / custom editors).
        if (!setOk) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null) {
                runCatching {
                    cm.setPrimaryClip(ClipData.newPlainText("adam_live_input", valueToSet))
                    if (clearExisting) {
                        target.performAction(
                            AccessibilityNodeInfo.ACTION_SET_SELECTION,
                            Bundle().apply {
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                                putInt(
                                    AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT,
                                    (target.text?.length ?: 0),
                                )
                            },
                        )
                    }
                    setOk = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    if (setOk) method = "clipboard_paste"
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
                    val cur = focused.text?.toString().orEmpty()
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
                    val len = focused.text?.length ?: 0
                    focused.performAction(
                        AccessibilityNodeInfo.ACTION_SET_SELECTION,
                        Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
                        },
                    )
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

    fun executeGlobalAction(action: String): JSONObject {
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
                return JSONObject().put("ok", false).put("error", "Kunci layar butuh Android 9+.")
            }
            "take_screenshot", "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                GLOBAL_ACTION_TAKE_SCREENSHOT
            } else {
                return JSONObject().put("ok", false).put("error", "Tangkapan layar butuh Android 9+.")
            }
            else -> return JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    "Aksi tidak dikenal: gunakan back, home, recents, notifications, quick_settings, power_dialog, lock_screen, atau take_screenshot.",
                )
        }
        val ok = performGlobalAction(code)
        return JSONObject()
            .put("ok", ok)
            .put("action", clean)
            .apply { if (!ok) put("error", "Aksi global gagal dijalankan sistem.") }
    }

    private fun findBestNodeAtPixel(px: Int, py: Int): String {
        val roots = collectCandidateRoots()
        var bestLabel = ""
        var smallestArea = Long.MAX_VALUE

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            if (!runCatching { node.isVisibleToUser }.getOrDefault(true)) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.contains(px, py)) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val label = text.ifBlank { desc }
                val area = rect.width().toLong().coerceAtLeast(1L) * rect.height().toLong().coerceAtLeast(1L)
                if (label.isNotBlank() && area < smallestArea) {
                    smallestArea = area
                    bestLabel = label.take(60)
                }
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1)
            }
        }

        for ((root, _) in roots) {
            scan(root, 0)
        }
        return bestLabel
    }

    private fun findLiveNodeMatching(snapshot: IndexedScreenNode): AccessibilityNodeInfo? {
        val roots = collectCandidateRoots()
        val (screenW, screenH) = screenDimensions()
        var best: Pair<AccessibilityNodeInfo, Int>? = null
        val targetCx = snapshot.rect.centerX()
        val targetCy = snapshot.rect.centerY()
        val hasIdentity = snapshot.viewId.isNotEmpty() || snapshot.text.isNotEmpty() || snapshot.desc.isNotEmpty()
        val snapWasFullScreen = LiveGeometryGuard.isFullScreenContainer(snapshot.rect, screenW, screenH)
        // Modest DPI-aware tolerance for semantically verified buttons that shift slightly during video playback.
        val maxDist = if (hasIdentity) maxOf(64, (minOf(screenW, screenH) * 0.08).toInt()) else 64

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            if (!runCatching { node.isVisibleToUser }.getOrDefault(true)) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val onScreen = rect.width() > 4 && rect.height() > 4 &&
                rect.right > 0 && rect.bottom > 0 &&
                rect.left < screenW && rect.top < screenH
            val dist = abs(rect.centerX() - targetCx) + abs(rect.centerY() - targetCy)
            if (onScreen && dist <= maxDist && (snapWasFullScreen || !LiveGeometryGuard.isFullScreenContainer(rect, screenW, screenH))) {
                val rawViewId = node.viewIdResourceName?.toString().orEmpty()
                val shortId = rawViewId.substringAfter(":id/", rawViewId.substringAfterLast('/'))
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val viewIdMatch = snapshot.viewId.isNotEmpty() && shortId == snapshot.viewId
                val semanticMatch = LiveElementMatcher.matchesSnapshotIdentity(
                    snapshot = snapshot,
                    liveText = text,
                    liveDesc = desc,
                    liveViewId = shortId,
                )

                // Reject unrelated nodes occupying the same coordinates after a scroll/navigation.
                if (hasIdentity && !semanticMatch) {
                    for (i in 0 until node.childCount) scan(node.getChild(i), depth + 1)
                    return
                }

                var score = 0
                if (dist <= 12) score += 40 else score += 18
                if (viewIdMatch && semanticMatch) score += 50
                if (semanticMatch) score += 42
                if (snapshot.editable && node.isEditable) score += 20
                if (snapshot.clickable && node.isClickable) score += 10
                val threshold = if (hasIdentity) 50 else 40
                if (score >= threshold && (best == null || score > best!!.second)) {
                    best = node to score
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

    private fun findBestMatchingNodeAcrossWindows(cleanQuery: String): AccessibilityNodeInfo? {
        val roots = collectCandidateRoots()
        val (screenW, screenH) = screenDimensions()
        data class MatchCandidate(
            val node: AccessibilityNodeInfo,
            val score: Int,
            val clickable: Boolean,
            val area: Long,
        )
        val candidates = mutableListOf<MatchCandidate>()

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            if (runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val onScreen = rect.width() > 4 && rect.height() > 4 &&
                    rect.right > 0 && rect.bottom > 0 &&
                    rect.left < screenW && rect.top < screenH
                if (onScreen) {
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        node.hintText?.toString()?.trim().orEmpty()
                    } else {
                        ""
                    }
                    val rawViewId = node.viewIdResourceName?.toString().orEmpty()
                    val score = LiveElementMatcher.scoreCandidate(
                        query = cleanQuery,
                        text = text,
                        desc = desc,
                        hint = hint,
                        viewId = rawViewId,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        rect = rect,
                        screenW = screenW,
                        screenH = screenH,
                    )
                    if (score > 0) {
                        val area = rect.width().toLong() * rect.height().toLong()
                        candidates.add(MatchCandidate(node, score, node.isClickable, area))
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
        return candidates.maxWithOrNull(
            compareBy<MatchCandidate> { it.score }
                .thenBy { it.clickable }
                .thenBy { -it.area },
        )?.node
    }

    private fun findFocusedOrFirstEditableAcrossWindows(): AccessibilityNodeInfo? {
        val roots = collectCandidateRoots()
        var firstVisible: AccessibilityNodeInfo? = null

        fun scan(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > MAX_TREE_DEPTH) return null
            if (node.isEditable && runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                if (node.isFocused) return node
                if (firstVisible == null) firstVisible = node
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1)?.let { return it }
            }
            return null
        }

        for ((root, _) in roots) {
            scan(root, 0)?.let { return it }
        }
        return firstVisible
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

    private suspend fun dispatchTapWithSingleRetry(x: Float, y: Float, durationMs: Long): Boolean {
        val stroke1 = GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, durationMs)
        if (dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke1).build())) {
            return true
        }
        // Playing SurfaceView apps (TikTok/Reels/Shorts) occasionally cancel the first gesture during redraw.
        delay(80L)
        val stroke2 = GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, durationMs.coerceAtLeast(100L))
        return dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke2).build())
    }

    private suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            mainHandler.post {
                val dispatched = runCatching {
                    dispatchGesture(
                        gesture,
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(true)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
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
        }
    }

    companion object {
        const val DEFAULT_MAX_ELEMENTS = 90
        const val HARD_MAX_ELEMENTS = 120
        private const val INTERNAL_SCAN_LIMIT = 400
        private const val MAX_TREE_DEPTH = 24

        fun isSnapshotStale(
            snapshot: IndexedScreenNode,
            currentPrimaryPackage: String,
            currentScreenW: Int,
            currentScreenH: Int,
        ): Boolean = LiveGeometryGuard.isSnapshotStale(snapshot, currentPrimaryPackage, currentScreenW, currentScreenH)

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
            // Coarse grid buckets (12-unit) merge duplicate nested label/icon wrappers at identical coordinates.
            val bx = xNorm / 12
            val by = yNorm / 12
            return "${text.lowercase()}|${desc.lowercase()}|${hint.lowercase()}|$viewId|$bx,$by|$editable|$scrollable"
        }

        fun computeSwipeCoords(
            direction: String,
            amount: String,
            screenW: Int,
            screenH: Int,
        ): FloatArray? = LiveGeometryGuard.computeSwipeCoords(direction, amount, screenW, screenH)
    }
}
