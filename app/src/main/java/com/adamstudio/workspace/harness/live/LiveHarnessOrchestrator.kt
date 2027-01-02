package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveFailureKind
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDeviceSystemTools
import com.adamstudio.workspace.service.LiveNotificationBridge
import com.adamstudio.workspace.service.LivePersonalSenseTools
import com.adamstudio.workspace.service.LiveScreenShareBridge
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Modular execution engine for the Gemini Live Agent Harness.
 *
 * Responsibilities:
 * - Dispatches every tool call registered in [LiveToolRegistry] to the owning Android handler.
 * - Executes **auto-re-observe recovery** once when a UI tap misses due to live video updates
 *   (e.g. TikTok/Reels playing while comment counts tick or Accessibility refreshes), strictly
 *   staying within the same foreground app package.
 * - Runs snappy post-action settle delays, triggers an immediate MediaProjection frame, and
 *   injects a compact `screenAfter` snapshot into every mutating tool response.
 */
internal class LiveHarnessOrchestrator(
    private val runtime: LiveHarnessRuntime,
    private val openAppHandler: suspend (String) -> LiveActionExecutionResult,
    private val listAppsHandler: (String) -> LiveActionExecutionResult,
    private val openUrlHandler: (String) -> LiveActionExecutionResult,
    private val openUrlWithBrowserHandler: ((String, String) -> LiveActionExecutionResult)? = null,
) {
    private val tapGuardLock = Any()
    private var lastTapUtteranceNorm: String = ""
    private var lastTapLabelNorm: String = ""
    private var lastTapScope: String = ""
    private var lastTapPackage: String = ""
    private var lastTapScreenHash: Long = 0L
    private var lastTapPx: Int? = null
    private var lastTapPy: Int? = null
    private var lastTapAtMs: Long = 0L

    private fun resolveActiveTapContext(): Pair<String, Long> {
        val svc = runtime.accessibilityProvider() ?: return "" to 0L
        val pkg = runCatching { svc.getCurrentForegroundPackage() }.getOrDefault("")
        val nodes = runCatching { svc.getSnapshotNodes() }.getOrDefault(emptyList())
        if (pkg.isBlank() || nodes.isEmpty()) return pkg to 0L
        val entry = LiveNavigationMemory.analyzeScreen(pkg, nodes, 0L)
        return pkg to entry.screenHash
    }

    private fun resolveProximityRadiusPx(): Int {
        val density = runCatching { runtime.context?.resources?.displayMetrics?.density ?: 0f }.getOrDefault(0f)
        val effectiveDensity = if (density > 0.5f) density else 2.0f
        return (DUPLICATE_SINGLE_TAP_RADIUS_DP * effectiveDensity).roundToInt().coerceIn(32, 128)
    }

    private fun checkDuplicateSingleTap(
        effectiveIntent: String,
        targetLabel: String,
        tapPx: Int?,
        tapPy: Int?,
        scope: String = "auto",
        nowMs: Long = System.currentTimeMillis(),
    ): LiveActionExecutionResult? {
        val normIntent = LiveFastCommandRouter.normalizeUtterance(effectiveIntent)
        if (normIntent.isEmpty()) return null
        if (LiveFastCommandRouter.isCompoundUtterance(normIntent)) return null
        if (LiveActionIntentGuard.hasExplicitDoubleTapIntent(effectiveIntent)) return null
        if (isExplicitRetryOrRepeatUtterance(normIntent)) return null
        if (LiveBackActionBudget.parseBackIntent(effectiveIntent).mode == LiveBackActionBudget.BackIntentMode.RETURN_TO_APP_ROOT) {
            return null
        }

        val normLabel = LiveElementMatcher.normalizeDynamicText(targetLabel)
        val normScope = scope.trim().lowercase().ifEmpty { "auto" }
        val (curPkg, curScreenHash) = resolveActiveTapContext()
        val radiusPx = resolveProximityRadiusPx()
        val blocked = synchronized(tapGuardLock) {
            if (lastTapAtMs <= 0L || (nowMs - lastTapAtMs) > DUPLICATE_SINGLE_TAP_WINDOW_MS) {
                return@synchronized false
            }
            if (lastTapUtteranceNorm != normIntent) return@synchronized false
            if (lastTapScope.isNotEmpty() && lastTapScope != normScope) return@synchronized false
            if (lastTapPackage.isNotEmpty() && curPkg.isNotEmpty() && !lastTapPackage.equals(curPkg, ignoreCase = true)) {
                return@synchronized false
            }
            if (lastTapScreenHash != 0L && curScreenHash != 0L && lastTapScreenHash != curScreenHash) {
                return@synchronized false
            }
            val sameLabel = normLabel.isNotEmpty() && lastTapLabelNorm.isNotEmpty() && normLabel == lastTapLabelNorm
            val hasBothCoords = tapPx != null && tapPy != null && lastTapPx != null && lastTapPy != null
            if (hasBothCoords) {
                kotlin.math.abs(tapPx - lastTapPx!!) <= radiusPx &&
                    kotlin.math.abs(tapPy - lastTapPy!!) <= radiusPx
            } else {
                sameLabel
            }
        }
        if (!blocked) return null
        return LiveActionExecutionResult(
            summaryLabel = "Tap ganda dicegah",
            responseJson = JSONObject()
                .put("ok", false)
                .put("blockedByIntentGuard", true)
                .put("duplicateTapBlocked", true)
                .put("category", "DUPLICATE_SINGLE_TAP")
                .put("matchedLabel", targetLabel)
                .put(
                    "error",
                    "BLOCKED_DUPLICATE_SINGLE_TAP: Target '$targetLabel' baru saja diketuk untuk perintah yang sama. Dilarang mengetuk dua kali tanpa perintah eksplisit — biarkan kursor diam di titik terakhir.",
                ),
        )
    }

    private fun recordSuccessfulSingleTap(
        effectiveIntent: String,
        targetLabel: String,
        tapPx: Int?,
        tapPy: Int?,
        scope: String = "auto",
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val normIntent = LiveFastCommandRouter.normalizeUtterance(effectiveIntent)
        if (normIntent.isEmpty()) return
        val (curPkg, curScreenHash) = resolveActiveTapContext()
        synchronized(tapGuardLock) {
            lastTapUtteranceNorm = normIntent
            lastTapLabelNorm = LiveElementMatcher.normalizeDynamicText(targetLabel)
            lastTapScope = scope.trim().lowercase().ifEmpty { "auto" }
            lastTapPackage = curPkg
            lastTapScreenHash = curScreenHash
            lastTapPx = tapPx
            lastTapPy = tapPy
            lastTapAtMs = nowMs
        }
    }

    private fun isExplicitRetryOrRepeatUtterance(norm: String): Boolean {
        return RETRY_REPEAT_TOKENS.any { token ->
            LiveElementMatcher.containsWholePhrase(norm, token)
        }
    }

    suspend fun executeStep(name: String, argsJson: String): LiveHarnessStepOutcome {
        return executeStepInternal(name, argsJson, skipPostObserve = false, intentOverride = "", fromSubAgent = false)
    }

    /**
     * Zero-settle, zero-post-observe execution path for local fast-path commands
     * so action dispatch returns immediately (< 50-100 ms target).
     */
    internal suspend fun executeStepFast(name: String, argsJson: String): LiveHarnessStepOutcome {
        return executeStepInternal(name, argsJson, skipPostObserve = true, intentOverride = "", fromSubAgent = false)
    }

    internal suspend fun executeSubStep(
        name: String,
        argsJson: String,
        intentOverride: String = "",
    ): LiveActionExecutionResult {
        return executeStepInternal(
            name = name,
            argsJson = argsJson,
            skipPostObserve = true,
            intentOverride = intentOverride,
            fromSubAgent = true,
        ).result
    }

    private fun resolveEffectiveIntent(intentOverride: String, fromSubAgent: Boolean = false): String {
        val cleanOverride = intentOverride.trim()
        val liveUtterance = runtime.activeUserUtteranceProvider?.invoke().orEmpty().trim()
        if (fromSubAgent && cleanOverride.isNotEmpty()) {
            val normLive = LiveFastCommandRouter.normalizeUtterance(liveUtterance)
            if (liveUtterance.isEmpty() || LiveActionIntentGuard.isComplaintOrMetaFeedbackUtterance(normLive)) {
                return cleanOverride
            }
        }
        return if (liveUtterance.isNotEmpty()) liveUtterance else cleanOverride
    }

    private fun buildBlockedIntentResult(
        decision: LiveActionIntentGuard.GuardDecision,
    ): LiveActionExecutionResult {
        val label = if (decision.wrongTargetBlocked) {
            "Salah target dicegah"
        } else {
            "Aksi di luar perintah dicegah"
        }
        return LiveActionExecutionResult(
            summaryLabel = label,
            responseJson = JSONObject()
                .put("ok", false)
                .put("blockedByIntentGuard", true)
                .put("category", decision.category)
                .put("matchedLabel", decision.matchedLabel)
                .put("error", decision.reason)
                .apply {
                    if (decision.wrongTargetBlocked) {
                        put("wrongTargetBlocked", true)
                    }
                    if (decision.suggestedNodeIndex != null) {
                        put("suggestedNodeIndex", decision.suggestedNodeIndex)
                    }
                    if (decision.suggestedLabel.isNotBlank()) {
                        put("suggestedLabel", decision.suggestedLabel)
                    }
                    if (decision.requiresVisualSubAgent) {
                        put("requiresVisualSubAgent", true)
                    }
                },
        )
    }

    private suspend fun executeStepInternal(
        name: String,
        argsJson: String,
        skipPostObserve: Boolean,
        intentOverride: String,
        fromSubAgent: Boolean = false,
    ): LiveHarnessStepOutcome {
        val args = runCatching {
            if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
        }.getOrDefault(JSONObject())
        val effectiveIntent = resolveEffectiveIntent(intentOverride, fromSubAgent = fromSubAgent)

        val descriptor = LiveToolRegistry.resolve(name)
            ?: return LiveHarnessStepOutcome(
                result = LiveActionExecutionResult(
                    summaryLabel = "Tool tidak dikenal",
                    responseJson = JSONObject().put("ok", false).put("error", "Tool '$name' tidak didukung."),
                ),
            )

        val canonical = descriptor.name
        val shouldTrackUiEffect = !skipPostObserve &&
            descriptor.kind == LiveToolKind.UI_MUTATION &&
            canonical != "delegate_ui_mission"
        val shouldTrackForegroundSwitch = !skipPostObserve &&
            (shouldTrackUiEffect || descriptor.kind == LiveToolKind.APP_SWITCH)
        val preSvc = if (shouldTrackForegroundSwitch) runtime.accessibilityProvider() else null
        val preUiSignature = if (shouldTrackUiEffect) preSvc?.let { captureLightUiSignature(it) } else null
        val preForegroundPkg = preUiSignature?.first?.takeIf { it.isNotBlank() }
            ?: if (shouldTrackForegroundSwitch) {
                runCatching { preSvc?.getCurrentForegroundPackage() }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: runtime.foregroundPackageProvider?.invoke().orEmpty()
            } else {
                ""
            }

        var retried = false
        var recoveryNote: String? = null

        var result = when (canonical) {
            "observe_screen" -> withAccessibility("Membaca layar…") { svc ->
                svc.dumpScreenElements(
                    args.optInt("max_elements", LiveDeviceControlService.DEFAULT_MAX_ELEMENTS)
                        .coerceIn(10, LiveDeviceControlService.HARD_MAX_ELEMENTS),
                )
            }
            "tap_node" -> {
                if (!args.has("index") || args.isNull("index")) {
                    LiveActionExecutionResult(
                        summaryLabel = "Tap node gagal",
                        responseJson = JSONObject().put("ok", false).put("error", "Parameter index wajib diisi."),
                    )
                } else {
                    val idx = args.optInt("index", -1)
                    val scope = args.optString("scope").trim().ifEmpty { "auto" }
                    val attempt = executeTapNodeWithRecovery(idx, effectiveIntent, scope = scope)
                    retried = attempt.retried
                    recoveryNote = attempt.recoveryNote
                    attempt.result
                }
            }
            "tap_element" -> {
                val query = args.optString("text")
                val scope = args.optString("scope").trim().ifEmpty { "auto" }
                val attempt = executeTapElementWithRecovery(query, effectiveIntent, scope = scope)
                retried = attempt.retried
                recoveryNote = attempt.recoveryNote
                attempt.result
            }
            "tap_screen" -> {
                val x = if (args.has("x") && !args.isNull("x")) args.optDouble("x", Double.NaN).takeIf { !it.isNaN() } else null
                val y = if (args.has("y") && !args.isNull("y")) args.optDouble("y", Double.NaN).takeIf { !it.isNaN() } else null
                val px = if (args.has("px") && !args.isNull("px")) args.optDouble("px", Double.NaN).takeIf { !it.isNaN() } else null
                val py = if (args.has("py") && !args.isNull("py")) args.optDouble("py", Double.NaN).takeIf { !it.isNaN() } else null
                val coordSpace = args.optString("coord_space").trim().takeIf { it.isNotEmpty() }
                val scope = args.optString("scope").trim().ifEmpty { "auto" }
                val snapToNode = if (args.has("snap_to_node") && !args.isNull("snap_to_node")) {
                    args.optBoolean("snap_to_node", true)
                } else {
                    true
                }
                if ((px == null || py == null) && (x == null || y == null)) {
                    LiveActionExecutionResult(
                        summaryLabel = "Tap gagal",
                        responseJson = JSONObject().put("ok", false).put("error", "Koordinat px/py atau x/y wajib diisi."),
                    )
                } else {
                    val labelX = (px ?: x!!).roundToInt()
                    val labelY = (py ?: y!!).roundToInt()
                    val svc = runtime.accessibilityProvider()
                    if (svc == null) {
                        accessibilityMissingResult()
                    } else {
                        val peek = runCatching {
                            svc.peekTapTarget(x = x, y = y, px = px, py = py, coordSpace = coordSpace)
                        }.getOrNull()
                        val guardBlocked = if (peek != null && peek.resolved && !peek.orientationMismatch && !peek.frameDimensionsMissing) {
                            val intentDecision = if (effectiveIntent.isNotEmpty() && peek.hitLabel.isNotBlank()) {
                                LiveActionIntentGuard.evaluateTapIntent(
                                    targetLabel = peek.hitLabel,
                                    userIntent = effectiveIntent,
                                )
                            } else {
                                LiveActionIntentGuard.GuardDecision.ALLOW
                            }
                            if (intentDecision.blocked) {
                                buildBlockedIntentResult(intentDecision)
                            } else {
                                val nodes = runCatching { svc.getSnapshotNodes() }.getOrDefault(emptyList())
                                val accuracyDecision = LiveActionIntentGuard.evaluateTargetAccuracy(
                                    hitLabel = peek.hitLabel,
                                    userIntent = effectiveIntent.ifBlank { peek.hitLabel },
                                    screenNodes = nodes,
                                    isCoordinateTap = true,
                                    tapPx = peek.px,
                                    tapPy = peek.py,
                                    screenW = peek.screenW,
                                    screenH = peek.screenH,
                                    hitZone = peek.zone,
                                    hitInWebView = peek.inWebView,
                                    requestedScope = scope,
                                    allowRawVisualCoordinateTap = fromSubAgent,
                                )
                                if (accuracyDecision.blocked) buildBlockedIntentResult(accuracyDecision) else null
                            }
                        } else {
                            null
                        }
                        val dupBlocked = checkDuplicateSingleTap(
                            effectiveIntent = effectiveIntent,
                            targetLabel = peek?.hitLabel.orEmpty(),
                            tapPx = peek?.px ?: px?.roundToInt(),
                            tapPy = peek?.py ?: py?.roundToInt(),
                            scope = scope,
                        )
                        if (dupBlocked != null) {
                            dupBlocked
                        } else {
                            guardBlocked ?: withAccessibility("Tap ($labelX, $labelY)") { activeSvc ->
                                val canReusePeek = snapToNode &&
                                    peek != null &&
                                    peek.resolved &&
                                    !peek.orientationMismatch &&
                                    !peek.frameDimensionsMissing &&
                                    !hasCustomTapAtOverride(activeSvc)
                                if (canReusePeek) {
                                    activeSvc.tapAtWithOptions(
                                        px = peek!!.px.toDouble(),
                                        py = peek.py.toDouble(),
                                        coordSpace = "pixel",
                                        snapToNode = false,
                                    ).put("coordSpaceUsed", peek.coordSpaceUsed)
                                        .put("snapped", peek.snapped)
                                        .put("snapToNode", true)
                                } else if (snapToNode) {
                                    activeSvc.tapAt(
                                        x = x,
                                        y = y,
                                        px = px,
                                        py = py,
                                        coordSpace = coordSpace,
                                    )
                                } else {
                                    activeSvc.tapAtWithOptions(
                                        x = x,
                                        y = y,
                                        px = px,
                                        py = py,
                                        coordSpace = coordSpace,
                                        snapToNode = false,
                                    )
                                }
                            }.also { tapOutcome ->
                                if (tapOutcome.responseJson.optBoolean("ok", false)) {
                                    recordSuccessfulSingleTap(
                                        effectiveIntent = effectiveIntent,
                                        targetLabel = peek?.hitLabel.orEmpty(),
                                        tapPx = peek?.px ?: px?.roundToInt(),
                                        tapPy = peek?.py ?: py?.roundToInt(),
                                        scope = scope,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            "long_press" -> {
                val durationMs = args.optLong("duration_ms", 700L)
                val idx = if (args.has("index") && !args.isNull("index")) args.optInt("index") else null
                val text = args.optString("text").takeIf { it.isNotBlank() }
                val x = if (args.has("x") && !args.isNull("x")) args.optDouble("x", Double.NaN).takeIf { !it.isNaN() } else null
                val y = if (args.has("y") && !args.isNull("y")) args.optDouble("y", Double.NaN).takeIf { !it.isNaN() } else null
                val px = if (args.has("px") && !args.isNull("px")) args.optDouble("px", Double.NaN).takeIf { !it.isNaN() } else null
                val py = if (args.has("py") && !args.isNull("py")) args.optDouble("py", Double.NaN).takeIf { !it.isNaN() } else null
                val coordSpace = args.optString("coord_space").trim().takeIf { it.isNotEmpty() }
                when {
                    idx != null -> withAccessibility("Tahan #$idx") { svc ->
                        svc.longPressElement(index = idx, durationMs = durationMs)
                    }
                    text != null -> withAccessibility("Tahan \"$text\"") { svc ->
                        svc.longPressElement(query = text, durationMs = durationMs)
                    }
                    (px != null && py != null) || (x != null && y != null) -> {
                        val labelX = (px ?: x!!).roundToInt()
                        val labelY = (py ?: y!!).roundToInt()
                        withAccessibility("Tahan ($labelX, $labelY)") { svc ->
                            svc.longPressAt(x = x, y = y, px = px, py = py, coordSpace = coordSpace, durationMs = durationMs)
                        }
                    }
                    else -> LiveActionExecutionResult(
                        summaryLabel = "Tahan gagal",
                        responseJson = JSONObject().put("ok", false).put("error", "Isi index, text, atau koordinat px/py atau x/y."),
                    )
                }
            }
            "double_tap" -> {
                if (effectiveIntent.isNotBlank() && !LiveActionIntentGuard.hasExplicitDoubleTapIntent(effectiveIntent)) {
                    LiveActionExecutionResult(
                        summaryLabel = "Double tap diblokir",
                        responseJson = JSONObject()
                            .put("ok", false)
                            .put("blockedByIntentGuard", true)
                            .put(
                                "error",
                                "BLOCKED_BY_INTENT_GUARD: Aksi double_tap diblokir karena pengguna tidak meminta ketuk dua kali (perintah pengguna: \"$effectiveIntent\"). Gunakan single tap (tap_node / tap_element) atau berhenti di posisi kursor saat ini.",
                            ),
                    )
                } else {
                    val x = if (args.has("x") && !args.isNull("x")) args.optDouble("x", Double.NaN).takeIf { !it.isNaN() } else null
                    val y = if (args.has("y") && !args.isNull("y")) args.optDouble("y", Double.NaN).takeIf { !it.isNaN() } else null
                    val px = if (args.has("px") && !args.isNull("px")) args.optDouble("px", Double.NaN).takeIf { !it.isNaN() } else null
                    val py = if (args.has("py") && !args.isNull("py")) args.optDouble("py", Double.NaN).takeIf { !it.isNaN() } else null
                    val coordSpace = args.optString("coord_space").trim().takeIf { it.isNotEmpty() }
                    if ((px == null || py == null) && (x == null || y == null)) {
                        LiveActionExecutionResult(
                            summaryLabel = "Double tap gagal",
                            responseJson = JSONObject().put("ok", false).put("error", "Koordinat px/py atau x/y wajib diisi."),
                        )
                    } else {
                        val labelX = (px ?: x!!).roundToInt()
                        val labelY = (py ?: y!!).roundToInt()
                        withAccessibility("Ketuk 2× ($labelX, $labelY)") { svc ->
                            svc.doubleTapAt(x = x, y = y, px = px, py = py, coordSpace = coordSpace)
                        }
                    }
                }
            }
            "swipe_scroll" -> {
                val dir = args.optString("direction", "down")
                val amount = args.optString("amount", "medium")
                withAccessibility("Scroll $dir") { svc ->
                    svc.swipeDirection(dir, amount)
                }
            }
            "drag_swipe" -> {
                val sx = if (args.has("start_x") && !args.isNull("start_x")) args.optDouble("start_x", Double.NaN).takeIf { !it.isNaN() } else null
                val sy = if (args.has("start_y") && !args.isNull("start_y")) args.optDouble("start_y", Double.NaN).takeIf { !it.isNaN() } else null
                val ex = if (args.has("end_x") && !args.isNull("end_x")) args.optDouble("end_x", Double.NaN).takeIf { !it.isNaN() } else null
                val ey = if (args.has("end_y") && !args.isNull("end_y")) args.optDouble("end_y", Double.NaN).takeIf { !it.isNaN() } else null
                val spx = if (args.has("start_px") && !args.isNull("start_px")) args.optDouble("start_px", Double.NaN).takeIf { !it.isNaN() } else null
                val spy = if (args.has("start_py") && !args.isNull("start_py")) args.optDouble("start_py", Double.NaN).takeIf { !it.isNaN() } else null
                val epx = if (args.has("end_px") && !args.isNull("end_px")) args.optDouble("end_px", Double.NaN).takeIf { !it.isNaN() } else null
                val epy = if (args.has("end_py") && !args.isNull("end_py")) args.optDouble("end_py", Double.NaN).takeIf { !it.isNaN() } else null
                val coordSpace = args.optString("coord_space").trim().takeIf { it.isNotEmpty() }
                val dur = args.optLong("duration_ms", 350L)
                val hasStart = (spx != null && spy != null) || (sx != null && sy != null)
                val hasEnd = (epx != null && epy != null) || (ex != null && ey != null)
                val hasAnyPxArgs = (spx != null && spy != null) || (epx != null && epy != null)
                if (!hasStart || !hasEnd) {
                    LiveActionExecutionResult(
                        summaryLabel = "Geser gagal",
                        responseJson = JSONObject().put("ok", false).put("error", "start_px/start_py/end_px/end_py atau start_x/start_y/end_x/end_y wajib diisi."),
                    )
                } else {
                    withAccessibility("Geser layar") { svc ->
                        val exceedsNorm = listOfNotNull(sx, sy, ex, ey).any { it > 1000.0 }
                        if (hasAnyPxArgs || coordSpace != null || exceedsNorm) {
                            svc.dragGestureCalibrated(
                                startX = sx,
                                startY = sy,
                                endX = ex,
                                endY = ey,
                                startPx = spx,
                                startPy = spy,
                                endPx = epx,
                                endPy = epy,
                                coordSpace = coordSpace,
                                durationMs = dur,
                            )
                        } else {
                            svc.dragGesture(sx!!, sy!!, ex!!, ey!!, dur)
                        }
                    }
                }
            }
            "execute_action_batch" -> {
                val actionsArr = LiveCanvasAndBatchPlanner.parseJsonArrayArg(
                    rawArray = args.optJSONArray("actions"),
                    rawString = args.optString("actions_json").takeIf { it.isNotBlank() },
                )
                val defaultCoordSpace = args.optString("coord_space").trim().takeIf { it.isNotEmpty() }
                val defaultDelayMs = if (args.has("default_delay_ms") && !args.isNull("default_delay_ms")) {
                    args.optLong("default_delay_ms", LiveCanvasAndBatchPlanner.DEFAULT_BATCH_DELAY_MS)
                } else {
                    LiveCanvasAndBatchPlanner.DEFAULT_BATCH_DELAY_MS
                }
                val snapToNode = if (args.has("snap_to_node") && !args.isNull("snap_to_node")) {
                    args.optBoolean("snap_to_node", false)
                } else {
                    false
                }
                if (actionsArr == null) {
                    LiveActionExecutionResult(
                        summaryLabel = "Batch gagal",
                        responseJson = JSONObject()
                            .put("ok", false)
                            .put("executedCount", 0)
                            .put("error", "Parameter actions / actions_json wajib berupa JSON array yang valid."),
                    )
                } else {
                    withAccessibility("Batch ${actionsArr.length()} aksi") { svc ->
                        svc.executeActionBatch(
                            actionsRaw = actionsArr,
                            defaultCoordSpace = defaultCoordSpace,
                            defaultDelayMs = defaultDelayMs,
                            defaultSnapToNode = snapToNode,
                        )
                    }
                }
            }
            "draw_strokes" -> {
                val strokesArr = LiveCanvasAndBatchPlanner.parseJsonArrayArg(
                    rawArray = args.optJSONArray("strokes"),
                    rawString = args.optString("strokes_json").takeIf { it.isNotBlank() },
                )
                val rawRegionStr = args.optString("target_region_json").takeIf { it.isNotBlank() }
                val regionObj = LiveCanvasAndBatchPlanner.parseJsonObjectArg(
                    rawObject = args.optJSONObject("target_region"),
                    rawString = rawRegionStr,
                )
                val coordSpace = args.optString("coord_space").trim().takeIf { it.isNotEmpty() }
                val strokeDurationMs = if (args.has("stroke_duration_ms") && !args.isNull("stroke_duration_ms")) {
                    args.optLong("stroke_duration_ms", LiveCanvasAndBatchPlanner.DEFAULT_STROKE_DURATION_MS)
                } else {
                    LiveCanvasAndBatchPlanner.DEFAULT_STROKE_DURATION_MS
                }
                val pauseMs = if (args.has("pause_between_strokes_ms") && !args.isNull("pause_between_strokes_ms")) {
                    args.optLong("pause_between_strokes_ms", LiveCanvasAndBatchPlanner.DEFAULT_PAUSE_BETWEEN_STROKES_MS)
                } else {
                    LiveCanvasAndBatchPlanner.DEFAULT_PAUSE_BETWEEN_STROKES_MS
                }
                val smooth = if (args.has("smooth") && !args.isNull("smooth")) {
                    args.optBoolean("smooth", true)
                } else {
                    true
                }
                if (rawRegionStr != null && regionObj == null) {
                    LiveActionExecutionResult(
                        summaryLabel = "Gambar gagal",
                        responseJson = JSONObject()
                            .put("ok", false)
                            .put("strokesCompleted", 0)
                            .put("error", "Parameter target_region_json bukan objek JSON yang valid."),
                    )
                } else if (strokesArr == null) {
                    LiveActionExecutionResult(
                        summaryLabel = "Gambar gagal",
                        responseJson = JSONObject()
                            .put("ok", false)
                            .put("strokesCompleted", 0)
                            .put("error", "Parameter strokes / strokes_json wajib berupa JSON array yang valid."),
                    )
                } else {
                    withAccessibility("Gambar ${strokesArr.length()} stroke") { svc ->
                        svc.drawStrokes(
                            strokesRaw = strokesArr,
                            targetRegionObj = regionObj,
                            coordSpace = coordSpace,
                            defaultStrokeDurationMs = strokeDurationMs,
                            pauseBetweenStrokesMs = pauseMs,
                            smooth = smooth,
                        )
                    }
                }
            }
            "type_text" -> {
                val text = args.optString("text")
                val clear = args.optBoolean("clear_existing", false)
                val enter = args.optBoolean("press_enter", false)
                val targetIndex = if (args.has("target_index") && !args.isNull("target_index")) {
                    args.optInt("target_index")
                } else {
                    null
                }
                withAccessibility("Mengetik \"${text.take(22)}\"") { svc ->
                    svc.typeTextIntoField(
                        text = text,
                        clearExisting = clear,
                        pressEnter = enter,
                        targetIndex = targetIndex,
                    )
                }
            }
            "press_key" -> {
                val key = args.optString("key")
                withAccessibility("Tombol $key") { svc ->
                    svc.pressKeyAction(key)
                }
            }
            "global_action" -> {
                val act = args.optString("action")
                maybeBlockHomeForAppRoot(act) ?: withAccessibility("Aksi $act") { svc ->
                    svc.executeGlobalActionSuspend(act)
                }
            }
            "wait_ms" -> handleWaitMs(args.optLong("ms", 800L))
            "open_app" -> {
                val appName = args.optString("app_name")
                val explicitSystem = args.optBoolean("is_system_explicit", false)
                val res = maybeBlockAmbiguousSettingsExit(
                    requestedTarget = appName,
                    isSettingsTool = false,
                    explicitSystem = explicitSystem,
                ) ?: openAppHandler(appName)
                if (res.responseJson.optBoolean("ok", false)) {
                    val destPkg = res.responseJson.optString("package")
                        .ifBlank { res.responseJson.optString("foregroundPackage") }
                    recordOriginIfLeavingThirdParty(preForegroundPkg, destPkg, "open_app:$appName")
                }
                if (res.responseJson.optBoolean("ok", false) && !res.responseJson.has("note")) {
                    val verified = res.responseJson.optBoolean("verified", true)
                    res.responseJson.put(
                        "note",
                        if (verified) {
                            "Aplikasi terverifikasi terbuka di layar depan. Jika pengguna hanya menyuruh membuka aplikasi, tugas selesai; gunakan delegate_ui_mission hanya jika pengguna meminta aksi lanjutan di dalamnya."
                        } else {
                            "Intent buka aplikasi dikirim, tetapi belum terverifikasi berpindah ke layar depan. Periksa foregroundPackage / screenAfter sebelum mengatakan selesai."
                        },
                    )
                }
                res
            }
            "list_apps" -> listAppsHandler(args.optString("query"))
            "open_url" -> {
                val url = args.optString("url")
                val browser = args.optString("browser")
                if (browser.isNotBlank() && openUrlWithBrowserHandler != null) {
                    openUrlWithBrowserHandler.invoke(url, browser)
                } else {
                    openUrlHandler(url)
                }
            }
            "open_settings" -> {
                val page = args.optString("page", "main")
                val packageName = args.optString("package_name")
                val explicitSystem = args.optBoolean("is_system_explicit", false)
                val res = maybeBlockAmbiguousSettingsExit(
                    requestedTarget = page,
                    isSettingsTool = true,
                    explicitSystem = explicitSystem,
                ) ?: LiveDeviceSystemTools.openSettings(runtime.context, page, packageNameRaw = packageName)
                if (res.responseJson.optBoolean("ok", false)) {
                    val destPkg = res.responseJson.optString("package")
                        .ifBlank { res.responseJson.optString("foregroundPackage") }
                        .ifBlank { "com.android.settings" }
                    recordOriginIfLeavingThirdParty(preForegroundPkg, destPkg, "open_settings:$page")
                }
                if (res.responseJson.optBoolean("ok", false) && !res.responseJson.has("note")) {
                    res.responseJson.put(
                        "note",
                        "Halaman Pengaturan Android dibuka. Gunakan delegate_ui_mission hanya jika pengguna juga meminta mengubah opsi di dalamnya.",
                    )
                }
                res
            }
            "share_text" -> LiveDeviceSystemTools.shareText(
                context = runtime.context,
                text = args.optString("text"),
                title = args.optString("title", "Bagikan"),
            )
            "dial_number" -> LiveDeviceSystemTools.dialNumber(runtime.context, args.optString("phone_number"))
            "set_alarm" -> LiveDeviceSystemTools.setAlarm(
                context = runtime.context,
                hour = args.optInt("hour", -1),
                minute = args.optInt("minute", -1),
                label = args.optString("label"),
            )
            "set_timer" -> LiveDeviceSystemTools.setTimer(
                context = runtime.context,
                seconds = args.optInt("seconds", -1),
                label = args.optString("label"),
            )
            "get_device_state" -> LiveDeviceSystemTools.getDeviceState(runtime.context)
            "media_control" -> LiveDeviceSystemTools.mediaControl(runtime.context, args.optString("action"))
            "adjust_volume" -> LiveDeviceSystemTools.adjustVolume(
                context = runtime.context,
                streamRaw = args.optString("stream", "media"),
                actionRaw = args.optString("action"),
                percent = if (args.has("percent") && !args.isNull("percent")) args.optInt("percent") else null,
            )
            "set_flashlight" -> LiveDeviceSystemTools.setFlashlight(runtime.context, args.optBoolean("enabled", true))
            "clipboard_action" -> LiveDeviceSystemTools.clipboardAction(
                context = runtime.context,
                actionRaw = args.optString("action"),
                text = args.optString("text"),
            )
            "scroll_until_found" -> {
                val query = args.optString("query")
                val direction = args.optString("direction", "down")
                val amount = args.optString("amount", "medium")
                val maxScrolls = args.optInt("max_scrolls", 12)
                val tapIfFound = args.optBoolean("tap_if_found", false)
                val blockedDecision = if (tapIfFound && effectiveIntent.isNotEmpty()) {
                    val intentDec = LiveActionIntentGuard.evaluateTapIntent(targetLabel = query, userIntent = effectiveIntent)
                    if (intentDec.blocked) {
                        intentDec
                    } else {
                        val svcNow = runtime.accessibilityProvider()
                        if (svcNow != null) {
                            LiveActionIntentGuard.evaluateTargetAccuracy(
                                hitLabel = query,
                                userIntent = effectiveIntent,
                                screenNodes = runCatching { svcNow.getSnapshotNodes() }.getOrDefault(emptyList()),
                                isCoordinateTap = false,
                            )
                        } else {
                            LiveActionIntentGuard.GuardDecision.ALLOW
                        }
                    }
                } else {
                    LiveActionIntentGuard.GuardDecision.ALLOW
                }
                if (blockedDecision.blocked) {
                    buildBlockedIntentResult(blockedDecision)
                } else {
                    val res = withAccessibility("Cari \"$query\"") { svc ->
                        svc.scrollUntilFound(
                            query = query,
                            direction = direction,
                            amount = amount,
                            maxScrolls = maxScrolls,
                            tapIfFound = tapIfFound,
                        )
                    }
                    if (!res.responseJson.optBoolean("found", false) &&
                        !res.responseJson.optBoolean("reachedEndOfList", false) &&
                        !res.responseJson.has("note")
                    ) {
                        res.responseJson.put(
                            "note",
                            "Target belum ditemukan dalam batas scroll saat ini dan daftar belum mencapai ujung. Lanjutkan scroll_until_found atau delegate_ui_mission jika masih dicari.",
                        )
                    }
                    res
                }
            }
            "wait_and_tap" -> {
                val waitQuery = args.optString("query")
                val blockedDecision = if (effectiveIntent.isNotEmpty()) {
                    val intentDec = LiveActionIntentGuard.evaluateTapIntent(targetLabel = waitQuery, userIntent = effectiveIntent)
                    if (intentDec.blocked) {
                        intentDec
                    } else {
                        val svcNow = runtime.accessibilityProvider()
                        if (svcNow != null) {
                            LiveActionIntentGuard.evaluateTargetAccuracy(
                                hitLabel = waitQuery,
                                userIntent = effectiveIntent,
                                screenNodes = runCatching { svcNow.getSnapshotNodes() }.getOrDefault(emptyList()),
                                isCoordinateTap = false,
                            )
                        } else {
                            LiveActionIntentGuard.GuardDecision.ALLOW
                        }
                    }
                } else {
                    LiveActionIntentGuard.GuardDecision.ALLOW
                }
                if (blockedDecision.blocked) {
                    buildBlockedIntentResult(blockedDecision)
                } else {
                    handleWaitAndTap(
                        query = waitQuery,
                        timeoutMs = args.optLong("timeout_ms", 6_000L),
                        pollMs = args.optLong("poll_interval_ms", 450L),
                    )
                }
            }
            "watch_screen_rule" -> handleWatchScreenRule(args)
            "list_watch_rules" -> handleListWatchRules()
            "clear_watch_rules" -> handleClearWatchRules(args)
            "set_ringer_mode" -> LiveDeviceSystemTools.setRingerMode(runtime.context, args.optString("mode"))
            "set_brightness" -> LiveDeviceSystemTools.setBrightness(
                context = runtime.context,
                percent = if (args.has("percent") && !args.isNull("percent")) args.optInt("percent") else null,
                auto = if (args.has("auto") && !args.isNull("auto")) args.optBoolean("auto") else null,
            )
            "vibrate_pattern" -> LiveDeviceSystemTools.vibratePattern(runtime.context, args.optString("pattern", "short"))
            "open_quick_panel" -> {
                val res = LiveDeviceSystemTools.openQuickPanel(runtime.context, args.optString("panel", "internet"))
                if (res.responseJson.optBoolean("ok", false) && !res.responseJson.has("note")) {
                    res.responseJson.put(
                        "note",
                        "Panel cepat Android dibuka. Jika pengguna meminta menyalakan/mematikan/memilih sesuatu di panel, lanjutkan sekarang dengan delegate_ui_mission(goal=..., max_steps=16).",
                    )
                }
                res
            }
            "extract_screen_digest" -> withAccessibility("Meringkas teks layar…") { svc ->
                svc.extractScreenDigest(args.optInt("max_items", 50).coerceIn(10, 120))
            }
            "highlight_screen_area" -> {
                val style = args.optString("style", "circle")
                val px = if (args.has("px") && !args.isNull("px")) args.optDouble("px", Double.NaN).takeIf { !it.isNaN() } else null
                val py = if (args.has("py") && !args.isNull("py")) args.optDouble("py", Double.NaN).takeIf { !it.isNaN() } else null
                val x = if (args.has("x") && !args.isNull("x")) args.optDouble("x", Double.NaN).takeIf { !it.isNaN() } else null
                val y = if (args.has("y") && !args.isNull("y")) args.optDouble("y", Double.NaN).takeIf { !it.isNaN() } else null
                val wPx = if (args.has("width_px") && !args.isNull("width_px")) args.optDouble("width_px", Double.NaN).takeIf { !it.isNaN() } else null
                val hPx = if (args.has("height_px") && !args.isNull("height_px")) args.optDouble("height_px", Double.NaN).takeIf { !it.isNaN() } else null
                val endPx = if (args.has("end_px") && !args.isNull("end_px")) args.optDouble("end_px", Double.NaN).takeIf { !it.isNaN() } else null
                val endPy = if (args.has("end_py") && !args.isNull("end_py")) args.optDouble("end_py", Double.NaN).takeIf { !it.isNaN() } else null
                val coordSpace = args.optString("coord_space").trim().takeIf { it.isNotEmpty() }
                val target = args.optString("target").trim().takeIf { it.isNotEmpty() }
                val index = if (args.has("index") && !args.isNull("index")) args.optInt("index") else null
                val label = args.optString("label")
                val color = args.optString("color", "sky")
                val durationMs = args.optLong("duration_ms", 3_200L)
                val summary = if (style.equals("clear", ignoreCase = true)) "Hapus anotasi layar" else "Sorot layar"
                withAccessibility(summary) { svc ->
                    svc.showScreenAnnotation(
                        style = style,
                        px = px,
                        py = py,
                        xNorm = x,
                        yNorm = y,
                        widthPx = wPx,
                        heightPx = hPx,
                        endPx = endPx,
                        endPy = endPy,
                        coordSpace = coordSpace,
                        label = label,
                        colorKey = color,
                        durationMs = durationMs,
                        target = target,
                        index = index,
                    )
                }
            }
            "search_in_app" -> handleSearchInApp(
                appNameRaw = args.optString("app_name"),
                queryRaw = args.optString("query"),
                submit = args.optBoolean("submit", true),
                scopeRaw = args.optString("scope", "auto"),
            )
            "get_notifications" -> handleGetNotifications(args)
            "reply_notification" -> handleReplyNotification(args)
            "dismiss_notification" -> handleDismissNotification(args)
            "find_contact" -> withPersonalSensesCheck("Cari Kontak") {
                LivePersonalSenseTools.findContacts(
                    context = runtime.context,
                    queryRaw = args.optString("query"),
                    limit = args.optInt("limit", 10),
                )
            }
            "get_upcoming_events" -> withPersonalSensesCheck("Agenda Kalender") {
                LivePersonalSenseTools.getUpcomingEvents(
                    context = runtime.context,
                    daysAhead = args.optInt("days_ahead", 7),
                    limit = args.optInt("limit", 12),
                )
            }
            "create_calendar_event" -> withPersonalSensesCheck("Buat Agenda") {
                LivePersonalSenseTools.createCalendarEvent(
                    context = runtime.context,
                    title = args.optString("title"),
                    startOffsetMinutes = args.optInt("start_offset_minutes", 60),
                    durationMinutes = args.optInt("duration_minutes", 60),
                    location = args.optString("location"),
                    description = args.optString("description"),
                )
            }
            "get_current_location" -> withPersonalSensesCheck("Lokasi GPS") {
                LivePersonalSenseTools.getCurrentLocation(runtime.context)
            }
            "navigate_maps" -> withPersonalSensesCheck("Navigasi Maps") {
                LivePersonalSenseTools.navigateMaps(
                    context = runtime.context,
                    destinationRaw = args.optString("destination"),
                    modeRaw = args.optString("mode", "driving"),
                )
            }
            "capture_camera_look" -> handleCaptureCameraLook(args)
            "delegate_ui_mission" -> {
                val missionGoal = args.optString("goal")
                LiveSubAgentEngine.runUiNavigatorMission(
                    goalRaw = missionGoal,
                    maxStepsRaw = args.optInt("max_steps", LiveSubAgentEngine.DEFAULT_UI_MAX_STEPS),
                    startAppRaw = args.optString("start_app"),
                    runtime = runtime,
                    openAppHandler = openAppHandler,
                    executeStepFn = { subTool, subArgs ->
                        executeSubStep(subTool, subArgs, intentOverride = missionGoal)
                    },
                )
            }
            "delegate_web_research" -> LiveSubAgentEngine.runResearchIntel(
                actionRaw = args.optString("action"),
                queryOrUrlRaw = args.optString("query_or_url"),
                maxChars = args.optInt("max_chars", 6_000),
                offsetChars = args.optInt("offset_chars", 0),
                runtime = runtime,
            )
            "delegate_workspace_task" -> LiveSubAgentEngine.runWorkspaceArchitect(args, runtime)
            "jarvis_memory" -> LiveSubAgentEngine.runPersonalMemoryAction(args, runtime)
            "jarvis_routine" -> LiveSubAgentEngine.runJarvisRoutineAction(
                args = args,
                runtime = runtime,
                executeStepFn = { subTool, subArgs ->
                    val nestedOrchestrator = LiveHarnessOrchestrator(
                        runtime = runtime.copy(isInsideRoutineExecution = true),
                        openAppHandler = openAppHandler,
                        listAppsHandler = listAppsHandler,
                        openUrlHandler = openUrlHandler,
                        openUrlWithBrowserHandler = openUrlWithBrowserHandler,
                    )
                    nestedOrchestrator.executeStep(subTool, subArgs).result
                },
            )
            else -> LiveActionExecutionResult(
                summaryLabel = "Tool tidak dikenal",
                responseJson = JSONObject().put("ok", false).put("error", "Tool '$name' tidak didukung."),
            )
        }

        if (retried && recoveryNote != null) {
            result.responseJson.put("harnessRecovered", true)
            result.responseJson.put("recoveryNote", recoveryNote)
        }

        val settleMs = descriptor.settleDelayMs
        if (!skipPostObserve && settleMs > 0L && result.responseJson.optBoolean("ok", false)) {
            val alreadyVerifiedSwitch = descriptor.kind == LiveToolKind.APP_SWITCH &&
                result.responseJson.optBoolean("verified", false)
            val svcForSettle = runtime.accessibilityProvider()
            var snapshot: JSONObject? = null
            if (alreadyVerifiedSwitch) {
                runtime.requestImmediateFrame()
                snapshot = runtime.snapshotProvider?.invoke(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS)
                    ?: svcForSettle?.let { svc ->
                        runCatching { svc.dumpScreenElements(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS) }.getOrNull()
                    }
            } else if (svcForSettle == null) {
                runtime.settleDelayFn(settleMs)
                runtime.requestImmediateFrame()
                snapshot = runtime.snapshotProvider?.invoke(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS)
            } else {
                var waitedMs = 0L
                val pollStepMs = 12L
                val useLightSig = runtime.snapshotProvider == null &&
                    descriptor.kind != LiveToolKind.APP_SWITCH &&
                    shouldTrackUiEffect
                val initialLightSig = if (useLightSig) {
                    runCatching { svcForSettle.captureLightUiSignature() }.getOrDefault("")
                } else {
                    ""
                }
                while (waitedMs < settleMs) {
                    val chunk = minOf(pollStepMs, settleMs - waitedMs)
                    runtime.settleDelayFn(chunk)
                    waitedMs += chunk
                    val curPkg = runCatching { svcForSettle.getCurrentForegroundPackage() }.getOrDefault("")
                    val pkgChanged = preForegroundPkg.isNotBlank() &&
                        curPkg.isNotBlank() &&
                        !preForegroundPkg.equals(curPkg, ignoreCase = true)
                    if (pkgChanged) {
                        break
                    }
                    if (descriptor.kind != LiveToolKind.APP_SWITCH && shouldTrackUiEffect && preUiSignature != null && preUiSignature.third > 0) {
                        if (useLightSig && initialLightSig.isNotEmpty()) {
                            val curLightSig = runCatching { svcForSettle.captureLightUiSignature() }.getOrDefault("")
                            if (curLightSig.isNotEmpty() && curLightSig == initialLightSig) {
                                continue
                            }
                        }
                        val candidate = runtime.snapshotProvider?.invoke(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS)
                            ?: runCatching { svcForSettle.dumpScreenElements(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS) }.getOrNull()
                        if (candidate != null && candidate.optBoolean("ok", false)) {
                            snapshot = candidate
                            val sig = computeSignatureFromSnapshot(compactSnapshot(candidate))
                            if (preUiSignature.second != sig.first || preUiSignature.third != sig.second) {
                                break
                            }
                        }
                    }
                }
                runtime.requestImmediateFrame()
                if (snapshot == null) {
                    snapshot = runtime.snapshotProvider?.invoke(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS)
                        ?: runCatching { svcForSettle.dumpScreenElements(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS) }.getOrNull()
                }
            }
            if (snapshot != null && snapshot.optBoolean("ok", false)) {
                val compacted = compactSnapshot(snapshot)
                result.responseJson.put("screenAfter", compacted)
                if (shouldTrackUiEffect && preUiSignature != null && preUiSignature.third > 0) {
                    val postSig = computeSignatureFromSnapshot(compacted)
                    val postPkg = compacted.optString("package").ifBlank {
                        runtime.foregroundPackageProvider?.invoke().orEmpty()
                    }
                    val preOri = result.responseJson.optString("orientation")
                    val postOri = compacted.optString("orientation")
                    val orientationChanged = preOri.isNotBlank() &&
                        postOri.isNotBlank() &&
                        !preOri.equals(postOri, ignoreCase = true)
                    val fgChanged = preForegroundPkg.isNotBlank() &&
                        postPkg.isNotBlank() &&
                        !preForegroundPkg.equals(postPkg, ignoreCase = true)
                    val uiChanged = fgChanged || orientationChanged || preUiSignature.second != postSig.first || preUiSignature.third != postSig.second
                    if (!result.responseJson.has("foregroundChanged")) {
                        result.responseJson.put("foregroundChanged", fgChanged)
                    }
                    if (!result.responseJson.has("actionEffectDetected")) {
                        result.responseJson.put("actionEffectDetected", uiChanged)
                    }
                    if (orientationChanged && !result.responseJson.has("orientationChanged")) {
                        result.responseJson.put("orientationChanged", true)
                    }
                    val effectMissing = !result.responseJson.optBoolean("actionEffectDetected", true)
                    if ((effectMissing || orientationChanged) && !result.responseJson.has("needsReobserve")) {
                        result.responseJson.put("needsReobserve", true)
                    }
                }
            }
        }
        if (result.responseJson.optBoolean("orientationMismatch", false) && !result.responseJson.has("needsReobserve")) {
            result.responseJson.put("needsReobserve", true)
        }
        val currentSeq = LiveScreenShareBridge.telemetry.currentFrameSeq()
        if (currentSeq > 0L && !result.responseJson.has("frameSeq")) {
            result.responseJson.put("frameSeq", currentSeq)
            val ageMs = LiveScreenShareBridge.telemetry.currentFrameAgeMs()
            if (ageMs >= 0L) result.responseJson.put("frameAgeMs", ageMs)
        }
        return LiveHarnessStepOutcome(
            result = result,
            retried = retried,
            recoveryNote = recoveryNote,
        )
    }

    private fun captureLightUiSignature(svc: LiveDeviceControlService): Triple<String, Int, Int> {
        val pkg = runCatching { svc.getCurrentForegroundPackage() }.getOrDefault("")
        val nodes = runCatching { svc.getSnapshotNodes() }.getOrDefault(emptyList())
        if (nodes.isEmpty()) return Triple(pkg, 0, 0)
        var hash = 17
        val limit = minOf(nodes.size, 40)
        for (i in 0 until limit) {
            val n = nodes[i]
            hash = 31 * hash + n.text.hashCode()
            hash = 31 * hash + n.desc.hashCode()
            hash = 31 * hash + (if (n.checked) 1 else 0)
            hash = 31 * hash + n.px
            hash = 31 * hash + n.py
        }
        return Triple(pkg, hash, nodes.size)
    }

    private fun computeSignatureFromSnapshot(snapshot: JSONObject): Pair<Int, Int> {
        val elements = snapshot.optJSONArray("elements") ?: return 0 to 0
        var hash = 17
        val limit = minOf(elements.length(), 40)
        for (i in 0 until limit) {
            val el = elements.optJSONObject(i) ?: continue
            hash = 31 * hash + el.optString("text").hashCode()
            hash = 31 * hash + el.optString("desc").hashCode()
            hash = 31 * hash + (if (el.optBoolean("checked", false)) 1 else 0)
            hash = 31 * hash + el.optInt("px", el.optInt("x", 0))
            hash = 31 * hash + el.optInt("py", el.optInt("y", 0))
        }
        return hash to snapshot.optInt("elementCount", elements.length())
    }

    private suspend fun executeTapNodeWithRecovery(
        index: Int,
        effectiveIntent: String = "",
        scope: String = "auto",
    ): LiveHarnessStepOutcome {
        val svc = runtime.accessibilityProvider()
            ?: return LiveHarnessStepOutcome(accessibilityMissingResult())

        val prevSnapshot = svc.getSnapshotNode(index)
        if (prevSnapshot != null) {
            val targetLabel = prevSnapshot.bestLabel
            if (effectiveIntent.isNotEmpty() && targetLabel.isNotBlank()) {
                val intentDecision = LiveActionIntentGuard.evaluateTapIntent(
                    targetLabel = targetLabel,
                    userIntent = effectiveIntent,
                )
                if (intentDecision.blocked) {
                    return LiveHarnessStepOutcome(result = buildBlockedIntentResult(intentDecision))
                }
            }
            val accuracyDecision = LiveActionIntentGuard.evaluateTargetAccuracy(
                hitLabel = targetLabel,
                userIntent = effectiveIntent.ifBlank { targetLabel },
                screenNodes = runCatching { svc.getSnapshotNodes() }.getOrDefault(emptyList()),
                isCoordinateTap = false,
                hitIndex = index,
                tapPx = prevSnapshot.px,
                tapPy = prevSnapshot.py,
                screenW = prevSnapshot.observedScreenW,
                screenH = prevSnapshot.observedScreenH,
                hitZone = prevSnapshot.zone,
                hitInWebView = prevSnapshot.inWebView,
                requestedScope = scope,
            )
            if (accuracyDecision.blocked) {
                return LiveHarnessStepOutcome(result = buildBlockedIntentResult(accuracyDecision))
            }
            val dupBlocked = checkDuplicateSingleTap(
                effectiveIntent = effectiveIntent,
                targetLabel = targetLabel,
                tapPx = prevSnapshot.px,
                tapPy = prevSnapshot.py,
                scope = scope,
            )
            if (dupBlocked != null) {
                return LiveHarnessStepOutcome(result = dupBlocked)
            }
        }
        val firstRes = runCatching { svc.tapNodeByIndex(index) }.getOrElse { err ->
            JSONObject().put("ok", false).put("error", err.message ?: "Gagal mengetuk elemen.")
        }
        if (firstRes.optBoolean("ok", false)) {
            recordSuccessfulSingleTap(
                effectiveIntent = effectiveIntent,
                targetLabel = prevSnapshot?.bestLabel ?: firstRes.optString("matched"),
                tapPx = prevSnapshot?.px,
                tapPy = prevSnapshot?.py,
                scope = scope,
            )
            return LiveHarnessStepOutcome(
                result = LiveActionExecutionResult(summaryLabel = "Tap elemen #$index", responseJson = firstRes),
            )
        }

        // Only attempt semantic auto-recovery if we know the element's label AND the app did NOT switch away.
        val labelToFind = prevSnapshot?.bestLabel.orEmpty()
        val switchedApp = firstRes.optBoolean("appSwitched", false) ||
            firstRes.optString("failureKind") == LiveFailureKind.APP_SWITCHED.name
        if (labelToFind.isNotBlank() && !switchedApp) {
            runtime.settleDelayFn(160L)
            val freshDump = runCatching { svc.dumpScreenElements(LiveDeviceControlService.DEFAULT_MAX_ELEMENTS) }.getOrNull()
            if (freshDump != null && freshDump.optBoolean("ok", false)) {
                val freshNodes = svc.getSnapshotNodes()
                val samePackage = prevSnapshot?.packageName.isNullOrBlank() ||
                    freshDump.optString("package").equals(prevSnapshot?.packageName, ignoreCase = true)
                if (samePackage) {
                    val parsedScope = LiveGeometryGuard.parseUiScope(scope)
                    val avoidChrome = parsedScope == LiveGeometryGuard.UiScope.CONTENT ||
                        (parsedScope == LiveGeometryGuard.UiScope.AUTO &&
                            (prevSnapshot?.inWebView == true || prevSnapshot?.zone == LiveGeometryGuard.ZONE_WEBVIEW_CONTENT))
                    val preferChrome = parsedScope == LiveGeometryGuard.UiScope.CHROME ||
                        (parsedScope == LiveGeometryGuard.UiScope.AUTO &&
                            LiveGeometryGuard.isBrowserChromeOrOmniboxZone(prevSnapshot?.zone.orEmpty()))
                    val recoveredIdx = LiveElementMatcher.findBestRecoveryNodeIndex(
                        targetQuery = labelToFind,
                        nodes = freshNodes,
                        preferredViewId = prevSnapshot?.viewId.orEmpty(),
                        avoidBrowserChrome = avoidChrome,
                        preferBrowserChrome = preferChrome,
                    )
                    if (recoveredIdx != null) {
                        val recoveredNode = freshNodes.firstOrNull { it.index == recoveredIdx }
                        if (recoveredNode != null) {
                            if (effectiveIntent.isNotEmpty() && recoveredNode.bestLabel.isNotBlank()) {
                                val retryDecision = LiveActionIntentGuard.evaluateTapIntent(
                                    targetLabel = recoveredNode.bestLabel,
                                    userIntent = effectiveIntent,
                                )
                                if (retryDecision.blocked) {
                                    return LiveHarnessStepOutcome(result = buildBlockedIntentResult(retryDecision))
                                }
                            }
                            val retryAccDecision = LiveActionIntentGuard.evaluateTargetAccuracy(
                                hitLabel = recoveredNode.bestLabel,
                                userIntent = effectiveIntent.ifBlank { recoveredNode.bestLabel },
                                screenNodes = freshNodes,
                                isCoordinateTap = false,
                                hitIndex = recoveredIdx,
                                tapPx = recoveredNode.px,
                                tapPy = recoveredNode.py,
                                screenW = recoveredNode.observedScreenW,
                                screenH = recoveredNode.observedScreenH,
                                hitZone = recoveredNode.zone,
                                hitInWebView = recoveredNode.inWebView,
                                requestedScope = scope,
                            )
                            if (retryAccDecision.blocked) {
                                return LiveHarnessStepOutcome(result = buildBlockedIntentResult(retryAccDecision))
                            }
                        }
                        val retryRes = runCatching { svc.tapNodeByIndex(recoveredIdx) }.getOrElse { err ->
                            JSONObject().put("ok", false).put("error", err.message ?: "Retry tap gagal.")
                        }
                        if (retryRes.optBoolean("ok", false)) {
                            val recoveredMatch = retryRes.optString("matched")
                                .ifBlank { recoveredNode?.bestLabel.orEmpty() }
                                .ifBlank { labelToFind }
                            recordSuccessfulSingleTap(
                                effectiveIntent = effectiveIntent,
                                targetLabel = recoveredMatch,
                                tapPx = recoveredNode?.px ?: prevSnapshot?.px,
                                tapPy = recoveredNode?.py ?: prevSnapshot?.py,
                                scope = scope,
                            )
                            return LiveHarnessStepOutcome(
                                result = LiveActionExecutionResult(
                                    summaryLabel = "Tap \"$labelToFind\"",
                                    responseJson = retryRes,
                                ),
                                retried = true,
                                recoveryNote = "reobserved_index_$recoveredIdx",
                            )
                        }
                    }
                }
            }
        }

        return LiveHarnessStepOutcome(
            result = LiveActionExecutionResult(summaryLabel = "Tap #$index gagal", responseJson = firstRes),
        )
    }

    private suspend fun executeTapElementWithRecovery(
        query: String,
        effectiveIntent: String = "",
        scope: String = "auto",
    ): LiveHarnessStepOutcome {
        val svc = runtime.accessibilityProvider()
            ?: return LiveHarnessStepOutcome(accessibilityMissingResult())

        val previewInfo = runCatching {
            svc.peekBestMatchingNodeInfo(query, scope = scope, userIntent = effectiveIntent)
        }.getOrNull()
        val labelToCheck = previewInfo?.label.orEmpty()
            .ifBlank {
                if (previewInfo == null && svc.javaClass != LiveDeviceControlService::class.java) {
                    runCatching { svc.peekBestMatchingNodeLabel(query) }.getOrNull().orEmpty()
                } else ""
            }
            .ifBlank { query }
        if (labelToCheck.isNotBlank()) {
            if (effectiveIntent.isNotEmpty()) {
                val intentDecision = LiveActionIntentGuard.evaluateTapIntent(
                    targetLabel = labelToCheck,
                    userIntent = effectiveIntent,
                )
                if (intentDecision.blocked) {
                    return LiveHarnessStepOutcome(result = buildBlockedIntentResult(intentDecision))
                }
            }
            val accuracyDecision = LiveActionIntentGuard.evaluateTargetAccuracy(
                hitLabel = labelToCheck,
                userIntent = effectiveIntent.ifBlank { query },
                screenNodes = runCatching { svc.getSnapshotNodes() }.getOrDefault(emptyList()),
                isCoordinateTap = false,
                tapPx = previewInfo?.rect?.centerX(),
                tapPy = previewInfo?.rect?.centerY(),
                screenW = previewInfo?.screenW ?: 0,
                screenH = previewInfo?.screenH ?: 0,
                hitZone = previewInfo?.zone.orEmpty(),
                hitInWebView = previewInfo?.inWebView == true,
                requestedScope = scope,
            )
            if (accuracyDecision.blocked) {
                return LiveHarnessStepOutcome(result = buildBlockedIntentResult(accuracyDecision))
            }
        }

        val dupBlocked = checkDuplicateSingleTap(
            effectiveIntent = effectiveIntent,
            targetLabel = labelToCheck,
            tapPx = previewInfo?.rect?.centerX(),
            tapPy = previewInfo?.rect?.centerY(),
            scope = scope,
        )
        if (dupBlocked != null) {
            return LiveHarnessStepOutcome(result = dupBlocked)
        }

        val firstRes = runCatching { svc.tapElementByText(query, scope = scope, userIntent = effectiveIntent) }.getOrElse { err ->
            JSONObject().put("ok", false).put("error", err.message ?: "Gagal mengetuk elemen.")
        }
        if (firstRes.optBoolean("ok", false)) {
            val matched = firstRes.optString("matched").ifBlank { query }
            recordSuccessfulSingleTap(
                effectiveIntent = effectiveIntent,
                targetLabel = matched,
                tapPx = previewInfo?.rect?.centerX(),
                tapPy = previewInfo?.rect?.centerY(),
                scope = scope,
            )
            return LiveHarnessStepOutcome(
                result = LiveActionExecutionResult(summaryLabel = "Tap \"$matched\"", responseJson = firstRes),
            )
        }

        // Playing videos / animations often momentarily hide or rebuild controls; retry once after brief settle.
        if (query.trim().isNotEmpty()) {
            runtime.settleDelayFn(180L)
            val retryInfo = runCatching {
                svc.peekBestMatchingNodeInfo(query, scope = scope, userIntent = effectiveIntent)
            }.getOrNull()
            val retryLabel = retryInfo?.label.orEmpty()
                .ifBlank {
                    if (retryInfo == null && svc.javaClass != LiveDeviceControlService::class.java) {
                        runCatching { svc.peekBestMatchingNodeLabel(query) }.getOrNull().orEmpty()
                    } else ""
                }
                .ifBlank { query }
            if (effectiveIntent.isNotEmpty()) {
                val retryIntentDecision = LiveActionIntentGuard.evaluateTapIntent(retryLabel, effectiveIntent)
                if (retryIntentDecision.blocked) {
                    return LiveHarnessStepOutcome(result = buildBlockedIntentResult(retryIntentDecision))
                }
            }
            val retryAccDecision = LiveActionIntentGuard.evaluateTargetAccuracy(
                hitLabel = retryLabel,
                userIntent = effectiveIntent.ifBlank { query },
                screenNodes = runCatching { svc.getSnapshotNodes() }.getOrDefault(emptyList()),
                isCoordinateTap = false,
                tapPx = retryInfo?.rect?.centerX(),
                tapPy = retryInfo?.rect?.centerY(),
                screenW = retryInfo?.screenW ?: 0,
                screenH = retryInfo?.screenH ?: 0,
                hitZone = retryInfo?.zone.orEmpty(),
                hitInWebView = retryInfo?.inWebView == true,
                requestedScope = scope,
            )
            if (retryAccDecision.blocked) {
                return LiveHarnessStepOutcome(result = buildBlockedIntentResult(retryAccDecision))
            }
            val retryRes = runCatching { svc.tapElementByText(query, scope = scope, userIntent = effectiveIntent) }.getOrElse { err ->
                JSONObject().put("ok", false).put("error", err.message ?: "Retry tap elemen gagal.")
            }
            if (retryRes.optBoolean("ok", false)) {
                val matched = retryRes.optString("matched").ifBlank { query }
                recordSuccessfulSingleTap(
                    effectiveIntent = effectiveIntent,
                    targetLabel = matched,
                    tapPx = retryInfo?.rect?.centerX(),
                    tapPy = retryInfo?.rect?.centerY(),
                    scope = scope,
                )
                return LiveHarnessStepOutcome(
                    result = LiveActionExecutionResult(summaryLabel = "Tap \"$matched\"", responseJson = retryRes),
                    retried = true,
                    recoveryNote = "retry_semantic_after_refresh",
                )
            }
            return LiveHarnessStepOutcome(
                result = LiveActionExecutionResult(summaryLabel = "Tap \"$query\" gagal", responseJson = retryRes),
            )
        }

        return LiveHarnessStepOutcome(
            result = LiveActionExecutionResult(summaryLabel = "Tap \"$query\" gagal", responseJson = firstRes),
        )
    }

    private suspend fun handleWaitMs(rawMs: Long): LiveActionExecutionResult {
        val bounded = rawMs.coerceIn(100L, 3_000L)
        runtime.settleDelayFn(bounded)
        runtime.requestImmediateFrame()
        return LiveActionExecutionResult(
            summaryLabel = "Menunggu ${bounded}ms",
            responseJson = JSONObject().put("ok", true).put("waitedMs", bounded),
        )
    }

    private suspend fun handleWatchScreenRule(args: JSONObject): LiveActionExecutionResult {
        val engine = runtime.watchRuleEngine
            ?: return LiveActionExecutionResult(
                summaryLabel = "Pemantau layar tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "LiveWatchRuleEngine belum terpasang."),
            )
        val rawType = args.optString("rule_type").trim().lowercase()
        val ruleType = when (rawType) {
            "auto_skip_ads", "skip_ads", "skip_ad" -> LiveWatchRuleType.AUTO_SKIP_ADS
            "tap_on_appear" -> LiveWatchRuleType.TAP_ON_APPEAR
            "notify_on_appear" -> LiveWatchRuleType.NOTIFY_ON_APPEAR
            else -> return LiveActionExecutionResult(
                summaryLabel = "Jenis pantauan tidak valid",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "rule_type harus auto_skip_ads, tap_on_appear, atau notify_on_appear."),
            )
        }
        val query = args.optString("query").trim()
        if ((ruleType == LiveWatchRuleType.TAP_ON_APPEAR || ruleType == LiveWatchRuleType.NOTIFY_ON_APPEAR) && query.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Query pantauan kosong",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Parameter query wajib diisi untuk $rawType."),
            )
        }
        val targetPackage = args.optString("target_package").trim()
        val oneShot = if (args.has("one_shot") && !args.isNull("one_shot")) {
            args.optBoolean("one_shot", false)
        } else {
            false
        }
        val rule = engine.addOrUpdateRule(
            type = ruleType,
            query = query,
            targetPackage = targetPackage,
            oneShot = oneShot,
        )
        runtime.onWatchRulesChanged?.invoke()

        var immediateTriggered = false
        var immediateLabel = ""
        var immediateTapOk = false
        val svc = runtime.accessibilityProvider()
        if (svc != null) {
            val (fgPkg, nodes) = runCatching {
                svc.collectWatcherSnapshot(LiveDeviceControlService.HARD_MAX_ELEMENTS)
            }.getOrDefault("" to emptyList())
            val match = engine.evaluate(fgPkg, nodes)
            if (match != null && match.rule.id == rule.id) {
                immediateLabel = match.matchedLabel
                if (match.shouldTap) {
                    val tapRes = runCatching { svc.tapScreenNode(match.matchedNode) }.getOrNull()
                    if (tapRes?.optBoolean("ok", false) == true) {
                        engine.markTriggered(rule.id)
                        runtime.onWatchRulesChanged?.invoke()
                        runtime.requestImmediateFrame()
                        immediateTriggered = true
                        immediateTapOk = true
                    }
                } else {
                    engine.markTriggered(rule.id)
                    runtime.onWatchRulesChanged?.invoke()
                    immediateTriggered = true
                }
            }
        }

        val label = when (ruleType) {
            LiveWatchRuleType.AUTO_SKIP_ADS -> if (immediateTapOk) "Auto-Skip aktif & lewati iklan" else "Auto-Skip iklan aktif"
            LiveWatchRuleType.TAP_ON_APPEAR -> "Pantau tap \"${query.take(18)}\""
            LiveWatchRuleType.NOTIFY_ON_APPEAR -> "Pantau teks \"${query.take(18)}\""
        }
        return LiveActionExecutionResult(
            summaryLabel = label,
            responseJson = JSONObject()
                .put("ok", true)
                .put("rule", rule.toJson())
                .put("activeCount", engine.activeRules().size)
                .put("activeSummary", engine.activeSummaryLabel())
                .put("watchingContinuously", !rule.oneShot)
                .put("immediateTriggered", immediateTriggered)
                .apply {
                    if (immediateLabel.isNotBlank()) put("matchedLabel", immediateLabel)
                    if (immediateTapOk) put("tappedNow", true)
                },
        )
    }

    private suspend fun handleWaitAndTap(
        query: String,
        timeoutMs: Long,
        pollMs: Long,
    ): LiveActionExecutionResult {
        val svc = runtime.accessibilityProvider() ?: return accessibilityMissingResult()
        val isSkipAd = LiveWatchRuleEngine.isSkipAdQuery(query)
        val engine = runtime.watchRuleEngine
        var persistentRule: LiveWatchRule? = null
        if (isSkipAd && engine != null) {
            persistentRule = engine.addOrUpdateRule(
                type = LiveWatchRuleType.AUTO_SKIP_ADS,
                query = "",
                targetPackage = "",
                oneShot = false,
            )
            runtime.onWatchRulesChanged?.invoke()
        }
        val effectiveTimeout = if (isSkipAd) timeoutMs.coerceIn(500L, 6_000L) else timeoutMs
        val res = runCatching {
            svc.waitAndTap(
                query = query,
                timeoutMs = effectiveTimeout,
                pollIntervalMs = pollMs,
            )
        }.getOrElse { err ->
            JSONObject().put("ok", false).put("error", err.message ?: "Gagal menjalankan aksi perangkat.")
        }
        val ok = res.optBoolean("ok", false)
        if (persistentRule != null && engine != null) {
            if (ok) {
                engine.markTriggered(persistentRule.id)
                runtime.onWatchRulesChanged?.invoke()
            }
            res.put("autoWatchInstalled", true)
            res.put("watchingContinuously", true)
            res.put("watchRuleId", persistentRule.id)
            res.put("activeSummary", engine.activeSummaryLabel())
            if (!ok && res.optBoolean("timedOut", false)) {
                res.put(
                    "message",
                    "Tombol skip belum aktif saat ini, tetapi pemantau latar belakang Auto-Skip Iklan tetap aktif terus-menerus dan akan otomatis mengetuknya begitu tombol muncul.",
                )
            }
        }
        val summary = when {
            ok && isSkipAd -> "Auto-Skip aktif & lewati iklan"
            persistentRule != null && res.optBoolean("timedOut", false) -> "Auto-Skip iklan terus memantau"
            else -> "Tunggu & tap \"$query\""
        }
        return LiveActionExecutionResult(summaryLabel = summary, responseJson = res)
    }

    private fun handleListWatchRules(): LiveActionExecutionResult {
        val engine = runtime.watchRuleEngine
            ?: return LiveActionExecutionResult(
                summaryLabel = "Pemantau tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "LiveWatchRuleEngine belum terpasang."),
            )
        val active = engine.activeRules()
        return LiveActionExecutionResult(
            summaryLabel = if (active.isEmpty()) "Tidak ada pantauan" else "${active.size} pantauan aktif",
            responseJson = JSONObject()
                .put("ok", true)
                .put("count", active.size)
                .put("summary", engine.activeSummaryLabel())
                .put("rules", engine.toRulesJsonArray()),
        )
    }

    private fun handleClearWatchRules(args: JSONObject): LiveActionExecutionResult {
        val engine = runtime.watchRuleEngine
            ?: return LiveActionExecutionResult(
                summaryLabel = "Pemantau tidak tersedia",
                responseJson = JSONObject().put("ok", false).put("error", "LiveWatchRuleEngine belum terpasang."),
            )
        val ruleId = args.optString("rule_id").trim()
        if (ruleId.isNotEmpty()) {
            val removed = engine.removeRule(ruleId)
            runtime.onWatchRulesChanged?.invoke()
            return LiveActionExecutionResult(
                summaryLabel = if (removed) "Hapus pantauan #$ruleId" else "Pantauan tidak ditemukan",
                responseJson = JSONObject()
                    .put("ok", removed)
                    .put("ruleId", ruleId)
                    .put("remaining", engine.activeRules().size)
                    .apply {
                        if (!removed) put("error", "Aturan '$ruleId' tidak ditemukan.")
                    },
            )
        }
        val cleared = engine.clearAll()
        runtime.onWatchRulesChanged?.invoke()
        return LiveActionExecutionResult(
            summaryLabel = if (cleared > 0) "Hentikan $cleared pantauan" else "Pantauan sudah kosong",
            responseJson = JSONObject()
                .put("ok", true)
                .put("clearedCount", cleared)
                .put("remaining", 0),
        )
    }

    private suspend fun withAccessibility(
        label: String,
        block: suspend (LiveDeviceControlService) -> JSONObject,
    ): LiveActionExecutionResult {
        val svc = runtime.accessibilityProvider() ?: return accessibilityMissingResult()
        val res = runCatching { block(svc) }.getOrElse { err ->
            JSONObject().put("ok", false).put("error", err.message ?: "Gagal menjalankan aksi perangkat.")
        }
        return LiveActionExecutionResult(summaryLabel = label, responseJson = res)
    }

    private suspend fun handleSearchInApp(
        appNameRaw: String,
        queryRaw: String,
        submit: Boolean,
        scopeRaw: String = "auto",
    ): LiveActionExecutionResult {
        val query = queryRaw.trim()
        if (query.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Kata kunci pencarian kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter query wajib diisi."),
            )
        }
        val scope = scopeRaw.trim().lowercase().ifBlank { "auto" }
        val appName = appNameRaw.trim()
        val svc = runtime.accessibilityProvider()
        if (appName.isNotEmpty()) {
            val openRes = openAppHandler(appName)
            if (!openRes.responseJson.optBoolean("ok", false)) {
                return openRes
            }
            val alreadyVerified = openRes.responseJson.optBoolean("verified", false)
            if (svc == null) {
                if (!alreadyVerified) runtime.settleDelayFn(240L)
            } else {
                val maxLaunchWait = if (alreadyVerified) 120L else 260L
                var waitedMs = 0L
                while (waitedMs < maxLaunchWait) {
                    runCatching { svc.dumpScreenElements(65) }
                    if (findSearchInputNodeIndex(svc, scope = scope, query = query) != null) break
                    val chunk = minOf(24L, maxLaunchWait - waitedMs)
                    runtime.settleDelayFn(chunk)
                    waitedMs += chunk
                }
            }
        }

        val activeSvc = svc ?: return accessibilityMissingResult()
        if (appName.isEmpty()) {
            runCatching { activeSvc.dumpScreenElements(65) }
        }
        val currentNodes = activeSvc.getSnapshotNodes()
        val avoidChrome = shouldAvoidBrowserChromeForSearch(currentNodes, scope = scope, query = query)
        var targetEditIndex = findSearchInputNodeIndex(activeSvc, scope = scope, query = query)
        if (targetEditIndex == null) {
            val tapSearch = if (avoidChrome) {
                val triggerIdx = findInPageSearchTriggerIndex(currentNodes)
                if (triggerIdx != null) {
                    runCatching { activeSvc.tapNodeByIndex(triggerIdx) }.getOrNull()
                } else {
                    runCatching { activeSvc.tapElementByText("search") }.getOrNull()
                }
            } else {
                runCatching { activeSvc.tapElementByText("search") }.getOrNull()
            }
            if (tapSearch?.optBoolean("ok", false) == true) {
                var waitedMs = 0L
                while (waitedMs < 240L) {
                    runtime.settleDelayFn(24L)
                    waitedMs += 24L
                    runCatching { activeSvc.dumpScreenElements(65) }
                    targetEditIndex = findSearchInputNodeIndex(activeSvc, scope = scope, query = query)
                    if (targetEditIndex != null) break
                }
            }
        }

        // Strict guard: when searching on a browser webpage (auto or in_page), never fall back blindly to typing into the URL bar.
        if (avoidChrome && targetEditIndex == null) {
            return LiveActionExecutionResult(
                summaryLabel = "Kolom cari di halaman tidak ditemukan",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("scopeUsed", "in_page")
                    .put("avoidedBrowserOmnibox", true)
                    .put("error", "Kolom pencarian di dalam halaman web tidak ditemukan. Gunakan observe_screen untuk mengetuk ikon/kolom cari halaman terlebih dahulu, atau gunakan scope='browser_url' jika memang ingin mencari lewat URL bar browser."),
            )
        }

        val preSubmitSig = captureLightUiSignature(activeSvc)
        val typeRes = runCatching {
            activeSvc.typeTextIntoField(
                text = query,
                clearExisting = true,
                pressEnter = submit,
                targetIndex = targetEditIndex,
            )
        }.getOrElse { err ->
            JSONObject().put("ok", false).put("error", err.message ?: "Gagal mengetik pencarian.")
        }
        if (!typeRes.optBoolean("ok", false)) {
            return LiveActionExecutionResult(
                summaryLabel = "Cari \"$query\" gagal",
                responseJson = typeRes,
            )
        }
        if (submit) {
            var waitedMs = 0L
            while (waitedMs < 180L) {
                runtime.settleDelayFn(24L)
                waitedMs += 24L
                val afterDump = runCatching { activeSvc.dumpScreenElements(65) }.getOrNull()
                if (afterDump != null && afterDump.optBoolean("ok", false)) {
                    val postSig = computeSignatureFromSnapshot(compactSnapshot(afterDump))
                    if (preSubmitSig.third == 0 || preSubmitSig.second != postSig.first || preSubmitSig.third != postSig.second) {
                        break
                    }
                }
            }
        }
        val digest = runCatching { activeSvc.extractScreenDigest(25) }.getOrNull()
        val combined = JSONObject(typeRes.toString())
            .put("query", query)
            .put("scopeUsed", if (avoidChrome) "in_page" else if (scope == "browser_url") "browser_url" else "auto")
            .apply {
                if (avoidChrome) put("avoidedBrowserOmnibox", true)
                if (appName.isNotEmpty()) put("appName", appName)
                if (digest != null && digest.optBoolean("ok", false)) {
                    put("digestText", digest.optString("digestText").take(LiveConfigRegistry.tuning.orchestratorDigestMaxChars))
                }
            }
        return LiveActionExecutionResult(
            summaryLabel = if (appName.isNotEmpty()) "Cari \"$query\" di $appName" else "Cari \"$query\"",
            responseJson = combined,
        )
    }

    private fun findSearchInputNodeIndex(
        svc: LiveDeviceControlService,
        scope: String = "auto",
        query: String = "",
    ): Int? = selectSearchInputNodeIndex(
        nodes = svc.getSnapshotNodes(),
        scope = scope,
        query = query,
    )

    private fun checkNotificationsToggle(): LiveActionExecutionResult? {
        val snap = runtime.liveSettingsSnapshotProvider?.invoke() ?: return null
        if (!snap.notificationAccessEnabled) {
            return LiveActionExecutionResult(
                summaryLabel = "Akses Notifikasi nonaktif",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "liveNotificationAccessEnabled")
                    .put("error", "Akses & Baca Notifikasi dimatikan oleh ${LiveConfigRegistry.userName} di Pengaturan Live."),
            )
        }
        return null
    }

    private fun handleGetNotifications(args: JSONObject): LiveActionExecutionResult {
        checkNotificationsToggle()?.let { return it }
        val ctx = runtime.context
        val filter = args.optString("package_filter")
        val limit = args.optInt("limit", LiveConfigRegistry.tuning.orchestratorNotifDefaultLimit)
            .coerceIn(1, LiveConfigRegistry.tuning.orchestratorNotifMaxLimit)
        val cachedItems = LiveNotificationBridge.getActiveNotifications(ctx, filter, limit)
        if (ctx != null && LiveNotificationBridge.activeService == null) {
            val status = LiveNotificationBridge.ensureBoundStatus(ctx)
            if (status == com.adamstudio.workspace.service.NotificationListenerStatus.DISABLED) {
                LiveNotificationBridge.clearSnapshotCache()
                return LiveNotificationBridge.serviceNotConnectedResult("Butuh izin Notifikasi", ctx)
            }
            if (status == com.adamstudio.workspace.service.NotificationListenerStatus.ENABLED_BUT_DISCONNECTED && cachedItems.isEmpty()) {
                return LiveNotificationBridge.serviceNotConnectedResult("Layanan notifikasi terputus", ctx)
            }
            if (status == com.adamstudio.workspace.service.NotificationListenerStatus.ENABLED_BUT_DISCONNECTED) {
                val arr = JSONArray()
                cachedItems.forEach { arr.put(it.toJson()) }
                return LiveActionExecutionResult(
                    summaryLabel = "${cachedItems.size} notifikasi (cache, menyambung ulang)",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("count", cachedItems.size)
                        .put("listenerStatus", status.name)
                        .put("listenerDisconnected", true)
                        .put("rebindRequested", true)
                        .put("notifications", arr),
                )
            }
        }
        val arr = JSONArray()
        cachedItems.forEach { arr.put(it.toJson()) }
        return LiveActionExecutionResult(
            summaryLabel = "${cachedItems.size} notifikasi aktif",
            responseJson = JSONObject()
                .put("ok", true)
                .put("count", cachedItems.size)
                .put("notifications", arr),
        )
    }

    private fun handleReplyNotification(args: JSONObject): LiveActionExecutionResult {
        checkNotificationsToggle()?.let { return it }
        return LiveNotificationBridge.replyToNotification(
            key = args.optString("notification_key"),
            message = args.optString("message"),
            context = runtime.context,
        )
    }

    private fun handleDismissNotification(args: JSONObject): LiveActionExecutionResult {
        checkNotificationsToggle()?.let { return it }
        return LiveNotificationBridge.dismissNotification(
            keyOrAll = args.optString("notification_key"),
            context = runtime.context,
        )
    }

    private suspend inline fun withPersonalSensesCheck(
        featureLabel: String,
        block: () -> LiveActionExecutionResult,
    ): LiveActionExecutionResult {
        val snap = runtime.liveSettingsSnapshotProvider?.invoke()
        if (snap != null && !snap.personalSensesEnabled) {
            return LiveActionExecutionResult(
                summaryLabel = "$featureLabel nonaktif",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "livePersonalSensesEnabled")
                    .put("error", "Akses Panca Indera Pribadi (Kontak, Kalender, Lokasi) dimatikan di Pengaturan Live."),
            )
        }
        return block()
    }

    private suspend fun handleCaptureCameraLook(args: JSONObject): LiveActionExecutionResult {
        val snap = runtime.liveSettingsSnapshotProvider?.invoke()
        if (snap != null && !snap.cameraLookEnabled) {
            return LiveActionExecutionResult(
                summaryLabel = "Kamera ${LiveConfigRegistry.assistantName} nonaktif",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "liveCameraLookEnabled")
                    .put("error", "Kamera Fisik ${LiveConfigRegistry.assistantName} dimatikan di Pengaturan Live."),
            )
        }
        val hRuntime = runtime.harnessRuntimeProvider?.invoke()
        return LivePersonalSenseTools.captureCameraLook(
            context = runtime.context,
            lensRaw = args.optString("lens", "back"),
            promptRaw = args.optString("prompt"),
            settings = runtime.settingsProvider?.invoke(),
            keyPoolManager = hRuntime?.keyPoolManager,
            httpClient = hRuntime?.quickClient ?: runtime.httpClient,
        )
    }

    private fun accessibilityMissingResult(): LiveActionExecutionResult = LiveActionExecutionResult(
        summaryLabel = "Butuh izin Aksesibilitas",
        responseJson = JSONObject()
            .put("ok", false)
            .put(
                "error",
                "Layanan Aksesibilitas '${LiveConfigRegistry.appName} · Kontrol Live' belum diaktifkan. " +
                    "Beri tahu pengguna untuk mengaktifkannya di Pengaturan Aksesibilitas atau tombol Kontrol Perangkat.",
            ),
    )

    internal fun maybeBlockAmbiguousSettingsExit(
        requestedTarget: String,
        isSettingsTool: Boolean,
        explicitSystem: Boolean,
    ): LiveActionExecutionResult? {
        val liveUtterance = runtime.activeUserUtteranceProvider?.invoke().orEmpty().trim()
        val effectiveExplicitSystem = explicitSystem && (
            liveUtterance.isBlank() || hasExplicitSystemSettingsIntent(liveUtterance)
        )
        if (effectiveExplicitSystem) return null
        val ambiguous = if (isSettingsTool) {
            isAmbiguousSettingsPage(requestedTarget)
        } else {
            isAmbiguousSettingsAppName(requestedTarget)
        }
        if (!ambiguous) return null

        val fgPkg = runtime.foregroundPackageProvider?.invoke()?.trim().orEmpty()
            .ifBlank { runtime.accessibilityProvider()?.getCurrentForegroundPackage().orEmpty() }
        val ownPkg = runtime.context?.packageName.orEmpty()
        val launchers = runtime.launcherPackagesProvider?.invoke().orEmpty()
        val dynamicSystemSettings = querySystemSettingsPackages(runtime.context)
        if (!isThirdPartyForegroundApp(fgPkg, ownPkg, launchers, dynamicSystemSettings)) return null

        val json = JSONObject()
            .put("ok", false)
            .put("blockedByContext", true)
            .put("foregroundPackage", fgPkg)
            .put("error", buildInAppSettingsGuidance(fgPkg, runtime.context))

        val snapshot = runtime.snapshotProvider?.invoke(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS)
            ?: runtime.accessibilityProvider()?.let { svc ->
                runCatching { svc.dumpScreenElements(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS) }.getOrNull()
            }
        if (snapshot != null && snapshot.optBoolean("ok", false)) {
            json.put("screenAfter", compactSnapshot(snapshot))
        }

        return LiveActionExecutionResult(
            summaryLabel = "Tetap di aplikasi aktif (Settings in-app)",
            responseJson = json,
        )
    }

    private fun recordOriginIfLeavingThirdParty(
        fromPkg: String,
        toPkg: String,
        reason: String,
    ) {
        if (fromPkg.isBlank() || fromPkg.equals(toPkg, ignoreCase = true)) return
        val ownPkg = runtime.context?.packageName.orEmpty()
        val launchers = runtime.launcherPackagesProvider?.invoke().orEmpty()
        val dynamicSystemSettings = querySystemSettingsPackages(runtime.context)
        if (isThirdPartyForegroundApp(fromPkg, ownPkg, launchers, dynamicSystemSettings)) {
            runtime.navigationMemory?.recordAppTransition(
                fromPackage = fromPkg,
                toPackage = toPkg,
                reason = reason,
            )
        }
    }

    internal fun maybeBlockHomeForAppRoot(actionRaw: String): LiveActionExecutionResult? {
        if (!actionRaw.trim().equals("home", ignoreCase = true)) return null
        val liveUtterance = runtime.activeUserUtteranceProvider?.invoke().orEmpty().trim()
        if (liveUtterance.isBlank()) return null
        if (hasExplicitOsHomeIntent(liveUtterance)) return null
        val backIntent = LiveBackActionBudget.parseBackIntent(liveUtterance)
        if (backIntent.mode != LiveBackActionBudget.BackIntentMode.RETURN_TO_APP_ROOT) return null

        val fgPkg = runtime.foregroundPackageProvider?.invoke()?.trim().orEmpty()
            .ifBlank { runtime.accessibilityProvider()?.getCurrentForegroundPackage().orEmpty() }
        val ownPkg = runtime.context?.packageName.orEmpty()
        val launchers = runtime.launcherPackagesProvider?.invoke().orEmpty()
        val dynamicSystemSettings = querySystemSettingsPackages(runtime.context)
        if (!isThirdPartyForegroundApp(fgPkg, ownPkg, launchers, dynamicSystemSettings)) return null

        return LiveActionExecutionResult(
            summaryLabel = "Home dicegah (kembali ke root app)",
            responseJson = JSONObject()
                .put("ok", false)
                .put("blockedByContext", true)
                .put("category", "home_blocked_for_app_root")
                .put("foregroundPackage", fgPkg)
                .put(
                    "error",
                    "BLOCKED_BY_CONTEXT: Pengguna meminta kembali ke halaman awal/utama DI DALAM aplikasi ($fgPkg), bukan keluar ke Home Screen/Launcher Android! " +
                        "DILARANG memakai global_action('home'). Ketuk tab Beranda/Home/Utama di aplikasi atau gunakan global_action('back') / delegate_ui_mission.",
                ),
        )
    }

    companion object {
        private val AMBIGUOUS_SETTINGS_NAMES = setOf(
            "setting",
            "settingan",
            "settings",
            "pengaturan",
            "setelan",
            "setelan aplikasi",
            "pengaturan aplikasi",
            "app settings",
            "account settings",
            "pengaturan akun",
            "buka setting",
            "buka settingan",
            "buka setelan",
            "buka pengaturan",
            "klik setting",
            "klik settingan",
            "klik setelan",
            "klik pengaturan",
            "menu setting",
            "menu settingan",
            "halaman setting",
            "halaman settingan",
        )
        private val AMBIGUOUS_SETTINGS_PAGES = setOf(
            "",
            "main",
            "setting",
            "settingan",
            "settings",
            "pengaturan",
            "setelan",
            "umum",
            "general",
            "privacy",
            "privasi",
            "security",
            "keamanan",
            "notifications",
            "notification",
            "notif",
            "notifikasi",
            "account",
            "accounts",
            "akun",
            "storage",
            "penyimpanan",
            "data",
            "language",
            "bahasa",
            "chat",
            "chats",
            "display",
            "tampilan",
            "theme",
            "tema",
            "sound",
            "suara",
            "audio",
        )

        private val SYSTEM_SETTINGS_INTENT_MARKERS = listOf(
            "pengaturan hp", "pengaturan android", "pengaturan sistem", "pengaturan ponsel", "pengaturan perangkat",
            "setelan hp", "setelan android", "setelan sistem", "setelan ponsel", "setelan perangkat",
            "setting hp", "setting android", "setting sistem", "settingan hp", "settingan android", "settingan sistem",
            "settings hp", "settings android", "android settings", "system settings", "phone settings", "device settings",
            "hp", "android", "sistem", "system", "ponsel", "device", "phone",
        )

        private val OS_HOME_INTENT_MARKERS = listOf(
            "home screen", "homescreen", "layar utama hp", "halaman utama hp", "beranda hp",
            "launcher", "desktop", "keluar ke home", "keluar aplikasi", "tutup ke home",
            "hp", "ponsel", "android", "perangkat", "device", "phone",
        )

        private val INTENT_NEGATION_TOKENS = setOf(
            "bukan", "jangan", "tidak", "gak", "nggak", "ndak", "not", "no", "dont", "don't",
        )

        private fun hasUnnegatedMarker(norm: String, markers: List<String>): Boolean {
            if (norm.isEmpty()) return false
            val words = norm.split(' ').filter { it.isNotBlank() }
            return markers.any { marker ->
                val markerWords = marker.split(' ').filter { it.isNotBlank() }
                if (markerWords.isEmpty()) return@any false
                var foundUnnegated = false
                for (i in 0..(words.size - markerWords.size)) {
                    if (words.subList(i, i + markerWords.size) == markerWords) {
                        val lookbackStart = (i - 5).coerceAtLeast(0)
                        val negated = (lookbackStart until i).any { words[it] in INTENT_NEGATION_TOKENS }
                        if (!negated) {
                            foundUnnegated = true
                            break
                        }
                    }
                }
                foundUnnegated
            }
        }

        fun hasExplicitOsHomeIntent(userUtterance: String): Boolean {
            val norm = LiveElementMatcher.normalizeDynamicText(userUtterance)
            return hasUnnegatedMarker(norm, OS_HOME_INTENT_MARKERS)
        }

        /**
         * Verifies whether a live user utterance genuinely asked for Android OS/system Settings
         * (preventing LLM-hallucinated `is_system_explicit=true` from escaping WhatsApp/TikTok/etc.).
         */
        fun hasExplicitSystemSettingsIntent(userUtterance: String): Boolean {
            val norm = LiveElementMatcher.normalizeDynamicText(userUtterance)
            return hasUnnegatedMarker(norm, SYSTEM_SETTINGS_INTENT_MARKERS)
        }
        private val SYSTEM_SETTINGS_PACKAGES: Set<String>
            get() = LiveConfigRegistry.appCatalogConfig.systemSettingsPackagesFallback
                .map { it.lowercase() }
                .toSet()

        private val SEARCH_INPUT_TOKENS: Set<String>
            get() = LiveConfigRegistry.lexiconConfig.searchInputTokens
                .map { it.lowercase() }
                .toSet()

        internal fun querySystemSettingsPackages(context: android.content.Context?): Set<String> {
            val ctx = context ?: return emptySet()
            val pm = ctx.packageManager ?: return emptySet()
            val intent = android.content.Intent(android.provider.Settings.ACTION_SETTINGS)
            val resolved = runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(intent, android.content.pm.PackageManager.ResolveInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(intent, 0)
                }
            }.getOrNull().orEmpty()
            return resolved.mapNotNull { it.activityInfo?.packageName?.takeIf { p -> p.isNotBlank() } }.toSet()
        }

        internal fun isBrowserWebpageScreen(nodes: List<com.adamstudio.workspace.service.IndexedScreenNode>): Boolean {
            if (nodes.isEmpty()) return false
            val omnibox = nodes.firstOrNull { node ->
                node.zone == LiveGeometryGuard.ZONE_OMNIBOX ||
                    LiveGeometryGuard.isBrowserOmniboxNode(
                        viewId = node.viewId,
                        hint = node.hint,
                        text = node.text,
                        desc = node.desc,
                        rect = node.rect,
                        screenH = node.observedScreenH,
                        isUriInput = node.isUriInput,
                    )
            } ?: return false
            val hasWebContent = nodes.any { it.inWebView || it.zone == LiveGeometryGuard.ZONE_WEBVIEW_CONTENT }
            val hasActiveHost = LiveGeometryGuard.extractHostFromOmniboxText(omnibox.text).isNotEmpty()
            return hasWebContent || hasActiveHost
        }

        internal fun shouldAvoidBrowserChromeForSearch(
            nodes: List<com.adamstudio.workspace.service.IndexedScreenNode>,
            scope: String = "auto",
            query: String = "",
        ): Boolean {
            return when (scope.trim().lowercase()) {
                "browser_url", "omnibox", "url" -> false
                "in_page", "page", "website", "web" -> true
                else -> {
                    val looksLikeUrlOrDomain = query.trim().startsWith("http://", ignoreCase = true) ||
                        query.trim().startsWith("https://", ignoreCase = true) ||
                        LiveGeometryGuard.extractHostFromOmniboxText(query).isNotEmpty()
                    !looksLikeUrlOrDomain && isBrowserWebpageScreen(nodes)
                }
            }
        }

        internal fun selectSearchInputNodeIndex(
            nodes: List<com.adamstudio.workspace.service.IndexedScreenNode>,
            scope: String = "auto",
            query: String = "",
        ): Int? {
            if (nodes.isEmpty()) return null
            val cleanScope = scope.trim().lowercase()
            if (cleanScope == "browser_url" || cleanScope == "omnibox" || cleanScope == "url") {
                return nodes.firstOrNull { node ->
                    node.zone == LiveGeometryGuard.ZONE_OMNIBOX ||
                        LiveGeometryGuard.isBrowserOmniboxNode(
                            viewId = node.viewId,
                            hint = node.hint,
                            text = node.text,
                            desc = node.desc,
                            rect = node.rect,
                            screenH = node.observedScreenH,
                            isUriInput = node.isUriInput,
                        )
                }?.index
            }

            val avoidChrome = shouldAvoidBrowserChromeForSearch(nodes, scope = cleanScope, query = query)
            val eligible = if (avoidChrome) {
                nodes.filterNot { node ->
                    node.zone == LiveGeometryGuard.ZONE_OMNIBOX ||
                        node.zone == LiveGeometryGuard.ZONE_BROWSER_CHROME ||
                        LiveGeometryGuard.isBrowserOmniboxNode(
                            viewId = node.viewId,
                            hint = node.hint,
                            text = node.text,
                            desc = node.desc,
                            rect = node.rect,
                            screenH = node.observedScreenH,
                            isUriInput = node.isUriInput,
                        )
                }
            } else {
                nodes
            }

            val editables = eligible.filter { it.editable }
            if (editables.isEmpty()) return null

            fun matchesSearchMeta(node: com.adamstudio.workspace.service.IndexedScreenNode): Boolean {
                return SEARCH_INPUT_TOKENS.any { tok ->
                    node.viewId.contains(tok, ignoreCase = true) ||
                        node.hint.contains(tok, ignoreCase = true) ||
                        node.desc.contains(tok, ignoreCase = true) ||
                        node.text.contains(tok, ignoreCase = true)
                }
            }

            val bestMatch = editables.map { node ->
                val hasSearchMeta = matchesSearchMeta(node)
                var score = 0
                if (hasSearchMeta) score += 60
                if (avoidChrome && (node.inWebView || node.zone == LiveGeometryGuard.ZONE_WEBVIEW_CONTENT)) score += 40
                if (node.zone == LiveGeometryGuard.ZONE_DIALOG || node.zone == LiveGeometryGuard.ZONE_MENU_POPUP) score += 10
                Triple(node, hasSearchMeta, score)
            }.maxByOrNull { it.third } ?: return null

            // On a browser webpage, if no editable explicitly looks like a search box and a dedicated
            // non-editable search trigger exists, return null so the caller taps the search trigger instead
            // of typing the search query into an unrelated input (e.g. email/comment box).
            if (avoidChrome && !bestMatch.second && findInPageSearchTriggerIndex(eligible.filterNot { it.editable }) != null) {
                return null
            }
            return bestMatch.first.index
        }

        internal fun findInPageSearchTriggerIndex(
            nodes: List<com.adamstudio.workspace.service.IndexedScreenNode>,
        ): Int? {
            return nodes
                .filterNot { node ->
                    node.zone == LiveGeometryGuard.ZONE_OMNIBOX ||
                        node.zone == LiveGeometryGuard.ZONE_BROWSER_CHROME ||
                        LiveGeometryGuard.isBrowserOmniboxNode(
                            viewId = node.viewId,
                            hint = node.hint,
                            text = node.text,
                            desc = node.desc,
                            rect = node.rect,
                            screenH = node.observedScreenH,
                            isUriInput = node.isUriInput,
                        )
                }
                .mapNotNull { node ->
                    val score = LiveElementMatcher.scoreCandidate(
                        query = "search",
                        text = node.text,
                        desc = node.desc,
                        hint = node.hint,
                        viewId = node.viewId,
                        clickable = node.clickable,
                        editable = node.editable,
                        rect = node.rect,
                        screenW = node.observedScreenW.coerceAtLeast(360),
                        screenH = node.observedScreenH.coerceAtLeast(640),
                        zone = node.zone,
                        inWebView = node.inWebView,
                        avoidBrowserChrome = true,
                        preferWebContent = true,
                    )
                    if (score >= 55) node to score else null
                }
                .maxByOrNull { it.second }
                ?.first
                ?.index
        }

        fun isAmbiguousSettingsAppName(raw: String): Boolean {
            return raw.trim().lowercase() in AMBIGUOUS_SETTINGS_NAMES
        }

        fun isAmbiguousSettingsPage(raw: String): Boolean {
            return raw.trim().lowercase() in AMBIGUOUS_SETTINGS_PAGES
        }

        fun isThirdPartyForegroundApp(
            foregroundPkg: String,
            ownPkg: String,
            launcherPkgs: Set<String> = emptySet(),
            extraSystemSettingsPkgs: Set<String> = emptySet(),
        ): Boolean {
            val pkg = foregroundPkg.trim().lowercase()
            if (pkg.isEmpty()) return false
            if (ownPkg.isNotBlank() && pkg == ownPkg.trim().lowercase()) return false
            if (pkg in SYSTEM_SETTINGS_PACKAGES) return false
            if (extraSystemSettingsPkgs.any { it.trim().equals(pkg, ignoreCase = true) }) return false
            if (LiveGeometryGuard.isSystemStatusBarPackage(pkg)) return false
            if (launcherPkgs.any { it.trim().equals(pkg, ignoreCase = true) }) return false
            if (launcherPkgs.isEmpty() && LiveConfigRegistry.appCatalogConfig.launcherPackageTokens.any { it.isNotBlank() && pkg.contains(it, ignoreCase = true) }) return false
            return true
        }

        private fun resolveDisplayAppLabel(context: android.content.Context?, foregroundPkg: String): String {
            if (context != null) {
                val installedLabel = runCatching {
                    val info = context.packageManager.getApplicationInfo(foregroundPkg, 0)
                    context.packageManager.getApplicationLabel(info)?.toString()?.trim()
                }.getOrNull()
                if (!installedLabel.isNullOrBlank() && !installedLabel.equals(foregroundPkg, ignoreCase = true)) {
                    return installedLabel
                }
            }
            return LiveConfigRegistry.appCatalogConfig.knownDisplayLabels.entries
                .firstOrNull { it.key.equals(foregroundPkg, ignoreCase = true) }
                ?.value
                ?: foregroundPkg
        }

        private fun buildInAppSettingsGuidance(foregroundPkg: String, context: android.content.Context? = null): String {
            val appLabel = resolveDisplayAppLabel(context, foregroundPkg)
            val labelClause = if (appLabel.equals(foregroundPkg, ignoreCase = true)) {
                "'$foregroundPkg'"
            } else {
                "$appLabel ('$foregroundPkg')"
            }
            return "Pengguna sedang berada di dalam aplikasi aktif $labelClause. " +
                "Saat pengguna bilang 'buka setting/setelan/pengaturan' di dalam aplikasi apa pun, maksudnya pengaturan DI DALAM aplikasi tersebut — JANGAN keluar ke Pengaturan Android. " +
                "Pola navigasi universal: periksa elemen di layar (screenAfter di bawah), lalu cari tombol Profil/Akun/Saya, ikon roda gigi (⚙), atau menu lainnya (⋮ / ☰) untuk membuka Settings / Setelan / Pengaturan internal aplikasi. " +
                "Panggil open_settings(page='main', is_system_explicit=true) HANYA jika pengguna secara eksplisit meminta Pengaturan HP/Android."
        }

        fun compactSnapshot(full: JSONObject): JSONObject {
            return JSONObject().apply {
                put("package", full.optString("package"))
                put("keyboardOpen", full.optBoolean("keyboardOpen", false))
                put("coordinateSpace", full.optString("coordinateSpace", "real_display_0_1000"))
                if (full.optBoolean("pixelCoordinatesSupported", false)) {
                    put("pixelCoordinatesSupported", true)
                }
                if (full.optBoolean("isBrowser", false)) {
                    put("isBrowser", true)
                }
                if (full.optBoolean("hasWebContent", false)) {
                    put("hasWebContent", true)
                }
                val pageHost = full.optString("activePageHost")
                if (pageHost.isNotBlank()) {
                    put("activePageHost", pageHost)
                }
                val sw = full.optInt("screenWidthPx", full.optInt("screenWidth", 0))
                val sh = full.optInt("screenHeightPx", full.optInt("screenHeight", 0))
                if (sw > 0 && sh > 0) {
                    put("screenWidthPx", sw)
                    put("screenHeightPx", sh)
                }
                val orient = full.optString("orientation")
                if (orient.isNotBlank()) put("orientation", orient)
                if (full.has("rotationDegrees")) put("rotationDegrees", full.optInt("rotationDegrees", 0))
                val fw = full.optInt("frameWidthPx", 0)
                val fh = full.optInt("frameHeightPx", 0)
                if (fw > 0 && fh > 0) {
                    put("frameWidthPx", fw)
                    put("frameHeightPx", fh)
                }
                if (full.has("cursorPx") && full.has("cursorPy")) {
                    put("cursorPx", full.optInt("cursorPx", 0))
                    put("cursorPy", full.optInt("cursorPy", 0))
                }
                if (full.has("cursorX") && full.has("cursorY")) {
                    put("cursorX", full.optInt("cursorX", 0))
                    put("cursorY", full.optInt("cursorY", 0))
                }
                put("elementCount", full.optInt("elementCount", 0))
                full.optJSONArray("titles")?.let { put("titles", it) }
                full.optJSONArray("scrollContainers")?.let { put("scrollContainers", it) }
                full.optJSONArray("elements")?.let { put("elements", it) }
            }
        }

        /**
         * Serializes a screen snapshot within [maxChars] WITHOUT slicing JSON mid-element,
         * keeping header metadata, scrollContainers, and as many complete interactive elements
         * (including bottom-right FABs / action buttons) as fit inside the budget.
         */
        fun compactSnapshotSafe(full: JSONObject, maxChars: Int = 12_000): JSONObject {
            val base = compactSnapshot(full)
            val elements = base.optJSONArray("elements") ?: return base
            if (base.toString().length <= maxChars) return base

            // Rank complete elements so actionable controls (especially short CTA buttons like "Simpan"/"Save")
            // survive truncation ahead of long passive pin alt-text/caption nodes.
            val indexed = ArrayList<Pair<Int, JSONObject>>(elements.length())
            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                indexed.add(i to el)
            }
            val prioritized = indexed.sortedWith(
                compareBy<Pair<Int, JSONObject>> { (_, el) ->
                    val label = el.optString("text").ifBlank { el.optString("desc") }.trim()
                    val normLabel = LiveElementMatcher.normalizeDynamicText(label)
                    val isCtaKeyword = normLabel.isNotEmpty() &&
                        LiveConfigRegistry.lexiconConfig.ctaPriorityKeywords
                            .any { kw -> LiveElementMatcher.containsWholePhrase(normLabel, kw) }
                    val isActionable = el.optBoolean("clickable", false) ||
                        el.optBoolean("editable", false) ||
                        el.optBoolean("longClickable", false) ||
                        el.has("checked")
                    val zone = el.optString("zone")
                    when {
                        zone == LiveGeometryGuard.ZONE_MENU_POPUP || zone == LiveGeometryGuard.ZONE_DIALOG -> 0
                        isCtaKeyword && isActionable -> 0
                        isCtaKeyword -> 1
                        isActionable && label.length in 1..28 -> 1
                        isActionable -> 2
                        el.optBoolean("scrollable", false) -> 2
                        else -> 3
                    }
                }.thenBy { (origIdx, _) -> origIdx },
            )

            val selected = ArrayList<Pair<Int, JSONObject>>()
            val trimmed = JSONArray()
            val wrapper = JSONObject(base.toString()).put("elements", trimmed)
            // Reserve space for `"elementsTruncated":true` so final length respects maxChars.
            var currentLen = wrapper.toString().length + 28
            var truncated = false
            for (pair in prioritized) {
                val elLen = pair.second.toString().length + 1
                if (currentLen + elLen > maxChars) {
                    truncated = true
                    continue
                }
                selected.add(pair)
                currentLen += elLen
            }
            // Restore original DOM/priority index order for the surviving elements.
            selected.sortBy { it.first }
            selected.forEach { trimmed.put(it.second) }
            if (truncated || trimmed.length() < elements.length()) {
                wrapper.put("elementsTruncated", true)
            }
            return wrapper
        }

        internal const val DUPLICATE_SINGLE_TAP_WINDOW_MS = 2_500L
        internal const val DUPLICATE_SINGLE_TAP_RADIUS_DP = 24f
        internal const val DUPLICATE_SINGLE_TAP_RADIUS_PX = 48
        private val RETRY_REPEAT_TOKENS = listOf(
            "ulangi", "ulang", "coba lagi", "klik lagi", "tap lagi", "ketuk lagi",
            "retry", "try again", "tap again", "click again", "lagi", "sekali lagi",
        )
        private fun hasCustomTapAtOverride(svc: LiveDeviceControlService): Boolean {
            if (svc.javaClass == LiveDeviceControlService::class.java) return false
            return runCatching {
                svc.javaClass.methods.any {
                    it.name == "tapAt" && it.declaringClass != LiveDeviceControlService::class.java
                }
            }.getOrDefault(false)
        }
    }
}
