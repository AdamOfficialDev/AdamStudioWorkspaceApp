package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.JarvisMemoryStore
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.JarvisRoutineStep
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.singleturn.SingleTurnAiService
import com.adamstudio.workspace.harness.web.GeminiWebResearchTools
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/**
 * Execution engine for J.A.R.V.I.S.'s 5 specialized Live sub-agents:
 * 1. UI Navigator (`delegate_ui_mission`)
 * 2. Research Intel (`delegate_web_research`)
 * 3. Workspace Architect (`delegate_workspace_task`)
 * 4. Personal Memory (`jarvis_memory`)
 * 5. Routine Automation (`jarvis_routine`)
 */
internal object LiveSubAgentEngine {

    const val DEFAULT_UI_MAX_STEPS = 16
    const val HARD_MAX_UI_STEPS = 48
    const val HIGH_RES_RETRY_EDGE_PX = 1_024
    const val VISUAL_DISAMBIGUATION_MAX_TOKENS = 768
    const val BATCH_OR_CANVAS_MAX_TOKENS = 2_048
    internal const val FRESH_FRAME_WAIT_TIMEOUT_MS = 110L
    internal const val APP_TRANSITION_FRAME_WAIT_TIMEOUT_MS = 280L
    private const val MAX_PLANNER_ATTEMPTS_PER_STEP = 3

    private val UI_NAVIGATOR_ALLOWED_TOOLS = setOf(
        "observe_screen",
        "extract_screen_digest",
        "tap_mark",
        "tap_node",
        "tap_element",
        "tap_screen",
        "long_press",
        "double_tap",
        "swipe_scroll",
        "drag_swipe",
        "execute_action_batch",
        "draw_strokes",
        "type_text",
        "press_key",
        "global_action",
        "scroll_until_found",
        "wait_and_tap",
        "search_in_app",
        "open_app",
        "wait_ms",
    )

    suspend fun runUiNavigatorMission(
        goalRaw: String,
        maxStepsRaw: Int,
        startAppRaw: String,
        runtime: LiveHarnessRuntime,
        openAppHandler: suspend (String) -> LiveActionExecutionResult,
        executeStepFn: suspend (toolName: String, argsJson: String) -> LiveActionExecutionResult,
    ): LiveActionExecutionResult {
        val goal = goalRaw.trim()
        if (goal.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Misi UI kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter goal wajib diisi."),
            )
        }
        val svc = runtime.accessibilityProvider()
            ?: return LiveActionExecutionResult(
                summaryLabel = "Butuh izin Aksesibilitas",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("permissionMissing", "ACCESSIBILITY")
                    .put("error", "Sub-agent UI Navigator membutuhkan Layanan Aksesibilitas aktif."),
            )

        val initialMaxSteps = maxStepsRaw.coerceIn(1, HARD_MAX_UI_STEPS)
        var effectiveMaxSteps = initialMaxSteps
        var progressExtensionsUsed = 0
        val history = JSONArray()
        val failedActionsInPkg = LinkedHashSet<String>()
        var lastPkg = ""
        val isExhaustiveOrVisualGoal = isExhaustiveOrVisualChangeGoal(goal)
        var prevScreenFingerprint = ""
        var prevVisualFrameHash = 0
        var unchangedScreenStreak = 0
        var visionFramesSent = 0

        var completed = false
        var finalSummary = ""
        var finalVerification = ""
        var abortedBySensitive = false
        var abortedByUserAppSwitch = false
        var stepsExecuted = 0
        var consecutiveFailures = 0
        var consecutiveVerifierRejections = 0
        var consecutiveInvalidTools = 0
        var lastStepOk: Boolean? = null
        var lastStepBlockedByIntentGuard = false
        var lastActionEffectDetected: Boolean? = null
        var lastPlannedTool = ""
        val missionBackIntent = LiveBackActionBudget.parseBackIntent(goal)
        val missionMaxBackCount = missionBackIntent.maxAllowed
        val isRootReturnMission = missionBackIntent.mode == LiveBackActionBudget.BackIntentMode.RETURN_TO_APP_ROOT
        var originAppPkg = ""
        var missionBackUsed = 0
        var lastCurrentNodes: List<com.adamstudio.workspace.service.IndexedScreenNode> = emptyList()

        LiveDeviceControlBridge.setUiMissionActive(true)
        try {
            var frameSeqBeforeLaunch = -1L
            var needsPostLaunchFreshFrame = false
            val cleanStartApp = startAppRaw.trim()
            if (cleanStartApp.isNotEmpty()) {
                val prevPkgBeforeLaunch = runCatching { runtime.foregroundPackageProvider?.invoke().orEmpty() }.getOrDefault("")
                frameSeqBeforeLaunch = runCatching { runtime.frameSeqProvider?.invoke() ?: -1L }.getOrDefault(-1L)
                LiveDeviceControlBridge.markAiGestureDispatch(1_200L)
                val openRes = openAppHandler(cleanStartApp)
                val openedOk = openRes.responseJson.optBoolean("ok", false)
                val targetPkg = openRes.responseJson.optString("packageName").trim()
                history.put(
                    JSONObject()
                        .put("step", 0)
                        .put("tool", "open_app")
                        .put("args", JSONObject().put("app_name", cleanStartApp))
                        .put("ok", openedOk)
                        .put("summary", openRes.summaryLabel),
                )
                if (!openedOk) {
                    val openErr = openRes.responseJson.optString("error")
                        .ifBlank { "Gagal membuka $cleanStartApp sebelum menjalankan misi UI." }
                    return LiveActionExecutionResult(
                        summaryLabel = "Gagal membuka $cleanStartApp",
                        responseJson = JSONObject()
                            .put("ok", false)
                            .put("completed", false)
                            .put("taskState", "FAILED")
                            .put("goal", goal)
                            .put("stepsExecuted", 0)
                            .put("effectiveMaxSteps", effectiveMaxSteps)
                            .put("progressExtensionsUsed", 0)
                            .put("visionFramesSent", 0)
                            .put("history", history)
                            .put("error", openErr),
                    )
                }
                runtime.onUiMissionProgress?.invoke("UI · Membuka $cleanStartApp…")
                val openAlreadyVerified = openRes.responseJson.optBoolean("verified", false)
                if (!openAlreadyVerified) {
                    // Adaptive launch polling only when open_app hasn't already verified the target package
                    // in foreground (avoids duplicating open_app's own up-to-3.5s launch poll).
                    var waitedLaunchMs = 0L
                    val maxLaunchWaitMs = 1_800L
                    val launchPollMs = 40L
                    while (waitedLaunchMs < maxLaunchWaitMs) {
                        currentCoroutineContext().ensureActive()
                        val nowPkg = runCatching { runtime.foregroundPackageProvider?.invoke().orEmpty() }.getOrDefault("")
                        val reachedTarget = targetPkg.isNotBlank() && nowPkg.equals(targetPkg, ignoreCase = true)
                        val leftOldPkg = targetPkg.isBlank() &&
                            prevPkgBeforeLaunch.isNotBlank() &&
                            nowPkg.isNotBlank() &&
                            !nowPkg.equals(prevPkgBeforeLaunch, ignoreCase = true)
                        if (reachedTarget || leftOldPkg) {
                            break
                        }
                        runtime.settleDelayFn(launchPollMs)
                        waitedLaunchMs += launchPollMs
                    }
                }
                runtime.requestImmediateFrame()
                lastPlannedTool = "open_app"
                needsPostLaunchFreshFrame = true
            }

            var step = 1
            while (step <= effectiveMaxSteps) {
                currentCoroutineContext().ensureActive()
                runtime.onUiMissionProgress?.invoke("UI $step/$effectiveMaxSteps · Membaca layar…")

                val knownFgPkg = runCatching { runtime.foregroundPackageProvider?.invoke().orEmpty() }.getOrDefault("")
                if (LivePrivacyGuard.isSensitivePackage(knownFgPkg)) {
                    abortedBySensitive = true
                    finalSummary = "Misi UI dihentikan otomatis karena memasuki aplikasi sensitif ($knownFgPkg)."
                    break
                }

                // Parallel pre-step capture cuts real-world per-step latency significantly when screenshot fallback is needed.
                // Capture the frame concurrently ONLY when the foreground package is already known non-sensitive;
                // otherwise wait for dumpScreenElements to confirm privacy BEFORE touching the screen/frame provider.
                val useHighResRetryFrame = lastStepOk == false ||
                    lastActionEffectDetected == false ||
                    unchangedScreenStreak > 0
                val wantsFreshVisualFrame = useHighResRetryFrame ||
                    LiveSetOfMarkAnnotator.hasVisualOrOrdinalIntent(goal) ||
                    lastPlannedTool in setOf("swipe_scroll", "drag_swipe", "execute_action_batch", "draw_strokes", "scroll_until_found", "tap_mark", "tap_node", "tap_screen", "open_app")
                val frameSeqBeforeStep = if (needsPostLaunchFreshFrame && frameSeqBeforeLaunch >= 0L) {
                    frameSeqBeforeLaunch
                } else {
                    runCatching { runtime.frameSeqProvider?.invoke() ?: -1L }.getOrDefault(-1L)
                }
                val isAppTransitionStep = needsPostLaunchFreshFrame || lastPlannedTool == "open_app"
                val waitTimeoutMs = if (isAppTransitionStep) {
                    APP_TRANSITION_FRAME_WAIT_TIMEOUT_MS
                } else {
                    FRESH_FRAME_WAIT_TIMEOUT_MS
                }
                val fetchFrame: suspend () -> ByteArray? = {
                    val result = if (wantsFreshVisualFrame && runtime.freshFrameProvider != null) {
                        runtime.freshFrameProvider.invoke(
                            frameSeqBeforeStep,
                            waitTimeoutMs,
                            HIGH_RES_RETRY_EDGE_PX,
                            LiveSetOfMarkAnnotator.DEFAULT_ANNOTATED_JPEG_QUALITY,
                        )?.takeIf { it.isNotEmpty() }
                            ?: runtime.latestFrameJpegProvider?.invoke()?.takeIf { it.isNotEmpty() }
                    } else if (useHighResRetryFrame) {
                        runtime.retryHighResFrameProvider?.invoke(HIGH_RES_RETRY_EDGE_PX)
                            ?.takeIf { it.isNotEmpty() }
                            ?: runtime.latestFrameJpegProvider?.invoke()?.takeIf { it.isNotEmpty() }
                    } else {
                        runtime.latestFrameJpegProvider?.invoke()?.takeIf { it.isNotEmpty() }
                    }
                    needsPostLaunchFreshFrame = false
                    result
                }
                val canCaptureFrameConcurrently = knownFgPkg.isNotBlank()
                val (dump, digest, concurrentFrame) = coroutineScope {
                    val isRealService = svc.javaClass == LiveDeviceControlService::class.java
                    val combinedDeferred = if (isRealService) {
                        async(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                svc.dumpScreenElementsAndDigest(maxElements = 90, maxDigestItems = 32)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                JSONObject().put("ok", false).put("error", e.message ?: "dump gagal") to JSONObject().put("ok", false)
                            }
                        }
                    } else {
                        null
                    }
                    val dumpDeferred = if (!isRealService) {
                        async(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                svc.dumpScreenElements(maxElements = 90)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                JSONObject().put("ok", false).put("error", e.message ?: "dump gagal")
                            }
                        }
                    } else {
                        null
                    }
                    val digestDeferred = if (!isRealService) {
                        async(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                svc.extractScreenDigest(maxItems = 32)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                JSONObject().put("ok", false)
                            }
                        }
                    } else {
                        null
                    }
                    val frameDeferred = if (canCaptureFrameConcurrently) {
                        async(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                fetchFrame()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    } else {
                        null
                    }
                    val (d, dig) = combinedDeferred?.await() ?: (dumpDeferred!!.await() to digestDeferred!!.await())
                    Triple(d, dig, frameDeferred?.await())
                }
                val fgPkg = dump.optString("package").ifBlank { knownFgPkg }

                if (LivePrivacyGuard.isSensitivePackage(fgPkg)) {
                    runtime.navigationMemory?.clearPackage(fgPkg)
                    abortedBySensitive = true
                    finalSummary = "Misi UI dihentikan otomatis karena memasuki aplikasi sensitif ($fgPkg)."
                    break
                }
                val currentNodesNow = runCatching { svc.getSnapshotNodes() }.getOrDefault(emptyList())
                lastCurrentNodes = currentNodesNow
                if (fgPkg.isNotBlank() && currentNodesNow.isNotEmpty()) {
                    runtime.navigationMemory?.recordScreen(fgPkg, currentNodesNow)
                }
                if (isRootReturnMission) {
                    val lowerFgCheck = fgPkg.lowercase()
                    val dynamicLaunchersCheck = runtime.launcherPackagesProvider?.invoke().orEmpty()
                    val isLauncherNow = dynamicLaunchersCheck.any { it.equals(fgPkg, ignoreCase = true) } ||
                        LiveConfigRegistry.appCatalogConfig.launcherPackageTokens.any { it.isNotBlank() && lowerFgCheck.contains(it, ignoreCase = true) }
                    if (originAppPkg.isEmpty() && fgPkg.isNotBlank() && !isLauncherNow) {
                        originAppPkg = fgPkg
                    }
                    if (LiveNavigationMemory.isExitConfirmDialog(currentNodesNow)) {
                        finalSummary = "Dialog konfirmasi keluar aplikasi terdeteksi; dihentikan agar tidak keluar dari aplikasi."
                        break
                    }
                    if (originAppPkg.isNotBlank() && missionBackUsed > 0 && isLauncherNow && !fgPkg.equals(originAppPkg, ignoreCase = true)) {
                        abortedByUserAppSwitch = true
                        finalSummary = "Dihentikan di batas launcher agar tidak keluar dari $originAppPkg."
                        break
                    }
                }

                val capturedFrame = if (canCaptureFrameConcurrently) {
                    concurrentFrame
                } else {
                    try {
                        fetchFrame()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                }

            // Stop immediately if the user manually jumped to Home/launcher or switched apps outside the agent's action.
            if (stepsExecuted > 0 &&
                lastPkg.isNotBlank() &&
                fgPkg.isNotBlank() &&
                !fgPkg.equals(lastPkg, ignoreCase = true)
            ) {
                val lowerFg = fgPkg.lowercase()
                val dynamicLaunchers = runtime.launcherPackagesProvider?.invoke().orEmpty()
                val isLauncherSwitch = dynamicLaunchers.any { it.equals(fgPkg, ignoreCase = true) } ||
                    LiveConfigRegistry.appCatalogConfig.launcherPackageTokens.any { it.isNotBlank() && lowerFg.contains(it, ignoreCase = true) }
                val agentTriggeredNavigation = lastPlannedTool in setOf("open_app", "global_action", "search_in_app")
                val isSystemDialog = LiveConfigRegistry.appCatalogConfig.transientSystemPackages.any { tok ->
                    tok.isNotBlank() && (lowerFg == tok.lowercase() || lowerFg.contains(tok, ignoreCase = true))
                }
                if (isLauncherSwitch && !agentTriggeredNavigation) {
                    abortedByUserAppSwitch = true
                    lastPkg = fgPkg
                    finalSummary = "Misi UI dihentikan karena layar berpindah ke beranda ($fgPkg)."
                    break
                }
                if (!agentTriggeredNavigation && !isSystemDialog && lastPlannedTool in setOf("observe_screen", "wait_ms", "extract_screen_digest")) {
                    abortedByUserAppSwitch = true
                    lastPkg = fgPkg
                    finalSummary = "Misi UI dihentikan karena pengguna berpindah aplikasi ke $fgPkg."
                    break
                }
                failedActionsInPkg.clear()
                lastPkg = fgPkg
                prevScreenFingerprint = ""
                unchangedScreenStreak = 0
            } else if (lastPkg.isBlank() && fgPkg.isNotBlank()) {
                lastPkg = fgPkg
            }

            val frameJpeg = if (LivePrivacyGuard.isSensitivePackage(fgPkg)) null else capturedFrame
            val attachedFrameDims = LiveScreenFrameEncoder.readJpegDimensions(frameJpeg)
            if (attachedFrameDims != null) {
                dump.put("frameWidthPx", attachedFrameDims.first)
                    .put("frameHeightPx", attachedFrameDims.second)
            }
            val displayWForSom = dump.optInt("screenWidthPx", dump.optInt("screenWidth", 0))
                .takeIf { it > 0 } ?: (attachedFrameDims?.first ?: 1080)
            val displayHForSom = dump.optInt("screenHeightPx", dump.optInt("screenHeight", 0))
                .takeIf { it > 0 } ?: (attachedFrameDims?.second ?: 2400)
            val isBrowserWithWeb = dump.optBoolean("hasWebContent", false)
            val somPlan = if (frameJpeg != null && frameJpeg.isNotEmpty()) {
                LiveSetOfMarkAnnotator.buildPlan(
                    goal = goal,
                    nodes = lastCurrentNodes,
                    screenW = displayWForSom,
                    screenH = displayHForSom,
                    isBrowserWithWebContent = isBrowserWithWeb,
                    forceActive = useHighResRetryFrame && lastCurrentNodes.isNotEmpty(),
                    hasVisualImage = true,
                )
            } else {
                LiveSetOfMarkAnnotator.SomAnnotationPlan.INACTIVE
            }
            val plannerFrameJpeg = if (somPlan.active && frameJpeg != null) {
                LiveSetOfMarkAnnotator.annotateJpeg(
                    jpegBytes = frameJpeg,
                    plan = somPlan,
                    jpegQuality = LiveSetOfMarkAnnotator.DEFAULT_ANNOTATED_JPEG_QUALITY,
                ) ?: frameJpeg
            } else {
                frameJpeg
            }
            if (plannerFrameJpeg != null) {
                visionFramesSent += 1
            }

            val curFingerprint = computeScreenFingerprint(fgPkg, dump, digest, frameJpeg)
            val curVisualFrameHash = if (isExhaustiveOrVisualGoal && frameJpeg != null && frameJpeg.isNotEmpty()) {
                computeCoarseFrameHash(frameJpeg)
            } else {
                0
            }
            val visualFrameChanged = isExhaustiveOrVisualGoal &&
                curVisualFrameHash != 0 &&
                prevVisualFrameHash != 0 &&
                curVisualFrameHash != prevVisualFrameHash
            if (stepsExecuted > 0 && curFingerprint == prevScreenFingerprint && prevScreenFingerprint.isNotEmpty() && !visualFrameChanged) {
                unchangedScreenStreak += 1
            } else {
                unchangedScreenStreak = 0
            }
            prevScreenFingerprint = curFingerprint
            if (curVisualFrameHash != 0) prevVisualFrameHash = curVisualFrameHash

            var planObj: JSONObject? = null
            var lastPlannerFailure: Throwable? = null
            var parseWarning = ""
            for (attempt in 1..MAX_PLANNER_ATTEMPTS_PER_STEP) {
                currentCoroutineContext().ensureActive()
                if (attempt > 1) {
                    runtime.onUiMissionProgress?.invoke("UI $step/$effectiveMaxSteps · Coba ulang ($attempt/$MAX_PLANNER_ATTEMPTS_PER_STEP)…")
                    runtime.settleDelayFn(350L)
                }
                val navStateSummary = buildString {
                    val memSummary = runtime.navigationMemory?.buildContextSummary(fgPkg).orEmpty()
                    val analyzed = LiveNavigationMemory.analyzeScreen(fgPkg, lastCurrentNodes)
                    val shortcut = if (isRootReturnMission) {
                        LiveNavigationMemory.findRootShortcutNode(lastCurrentNodes, missionBackIntent.targetHint)
                    } else {
                        null
                    }
                    append("mode=${missionBackIntent.mode.name}")
                    if (missionBackIntent.targetHint.isNotBlank()) append(" targetHint=\"${missionBackIntent.targetHint}\"")
                    append(" backUsed=$missionBackUsed/$missionMaxBackCount")
                    append(" atLikelyRoot=${analyzed.looksLikeRoot} hasUpArrow=${analyzed.hasUpArrow}")
                    if (analyzed.primaryTabLabels.isNotEmpty()) {
                        append(" rootTabs=[${analyzed.primaryTabLabels.take(5).joinToString(",")}]")
                    }
                    if (shortcut != null) {
                        append(" rootShortcut=index:${shortcut.index} label:\"${shortcut.bestLabel}\"")
                    }
                    if (memSummary.isNotBlank()) {
                        append(" | $memSummary")
                    }
                }
                val planRaw = requestUiNavigatorPlan(
                    goal = goal,
                    step = step,
                    maxSteps = effectiveMaxSteps,
                    screenDump = dump,
                    screenDigest = digest,
                    history = history,
                    failedSignatures = failedActionsInPkg,
                    unchangedScreenStreak = unchangedScreenStreak,
                    frameJpeg = plannerFrameJpeg,
                    runtime = runtime,
                    parseWarning = parseWarning,
                    navStateSummary = navStateSummary,
                    somPlan = somPlan,
                )
                currentCoroutineContext().ensureActive()
                val failureCause = planRaw.exceptionOrNull()
                if (failureCause is CancellationException) throw failureCause

                val parsed = parseJsonObjectFromLlm(planRaw.getOrNull())
                if (planRaw.isSuccess && parsed != null) {
                    planObj = parsed
                    break
                }
                lastPlannerFailure = failureCause
                parseWarning = if (planRaw.isSuccess && parsed == null) {
                    "Last output was NOT valid JSON. Return STRICT raw JSON only."
                } else {
                    ""
                }
            }

            if (planObj == null) {
                val errMsg = lastPlannerFailure?.message
                    ?: "UI Navigator gagal merencanakan langkah ke-$step setelah $MAX_PLANNER_ATTEMPTS_PER_STEP percobaan."
                return LiveActionExecutionResult(
                    summaryLabel = "UI Navigator gagal",
                    responseJson = JSONObject()
                        .put("ok", false)
                        .put("completed", false)
                        .put("missionIncomplete", true)
                        .put("canContinue", false)
                        .put("goal", goal)
                        .put("stepsExecuted", stepsExecuted)
                        .put("effectiveMaxSteps", effectiveMaxSteps)
                        .put("progressExtensionsUsed", progressExtensionsUsed)
                        .put("visionFramesSent", visionFramesSent)
                        .put("history", history)
                        .put("error", errMsg),
                )
            }

            val isDone = planObj.optBoolean("done", false)
            finalVerification = planObj.optString("verification").trim()
            finalSummary = planObj.optString("summary").trim()
            if (isDone) {
                val claimEvidence = finalVerification.ifBlank {
                    if (stepsExecuted > 0 && lastStepOk == true) finalSummary else ""
                }
                val rejectionReason = verifyCompletionClaim(
                    goal = goal,
                    verification = claimEvidence,
                    stepsExecuted = stepsExecuted,
                    lastStepOk = lastStepOk,
                    screenDump = dump,
                    lastStepBlockedByIntentGuard = lastStepBlockedByIntentGuard,
                )
                if (rejectionReason == null) {
                    completed = true
                    break
                }
                completed = false
                consecutiveVerifierRejections += 1
                history.put(
                    JSONObject()
                        .put("step", step)
                        .put("package", fgPkg)
                        .put("tool", "verifier_check")
                        .put("ok", false)
                        .put("error", "[VERIFIER_REJECTED] $rejectionReason"),
                )
                if (step >= effectiveMaxSteps || consecutiveVerifierRejections >= 3) {
                    finalSummary = rejectionReason
                    break
                }
                step += 1
                continue
            }

            val plannedTool = LiveToolRegistry.resolve(planObj.optString("tool"))?.name ?: planObj.optString("tool").trim()
            if (plannedTool !in UI_NAVIGATOR_ALLOWED_TOOLS) {
                consecutiveInvalidTools += 1
                consecutiveFailures += 1
                history.put(
                    JSONObject()
                        .put("step", step)
                        .put("package", fgPkg)
                        .put("tool", plannedTool)
                        .put("ok", false)
                        .put("error", "Tool '$plannedTool' tidak didukung UI Navigator. Gunakan hanya tool dalam daftar TOOLS."),
                )
                if (consecutiveInvalidTools >= 2 || step >= effectiveMaxSteps) {
                    finalSummary = "Perencana UI memilih tool tidak diizinkan ($plannedTool)."
                    break
                }
                runtime.settleDelayFn(150L)
                step += 1
                continue
            }
            consecutiveInvalidTools = 0

            val plannedArgs = planObj.optJSONObject("args") ?: JSONObject()
            val isBackAction = plannedTool == "global_action" &&
                plannedArgs.optString("action").trim().equals("back", ignoreCase = true)
            if (isBackAction && isRootReturnMission && LiveNavigationMemory.isExitConfirmDialog(lastCurrentNodes)) {
                history.put(
                    JSONObject()
                        .put("step", step)
                        .put("package", fgPkg)
                        .put("tool", plannedTool)
                        .put("args", plannedArgs)
                        .put("ok", false)
                        .put("error", "EXIT_DIALOG_GUARD: Dialog konfirmasi keluar aplikasi terdeteksi; dilarang tekan back lagi."),
                )
                finalSummary = "Dialog konfirmasi keluar aplikasi terdeteksi; dihentikan agar tidak keluar dari aplikasi."
                break
            }
            if (isBackAction && missionBackUsed >= missionMaxBackCount) {
                history.put(
                    JSONObject()
                        .put("step", step)
                        .put("package", fgPkg)
                        .put("tool", plannedTool)
                        .put("args", plannedArgs)
                        .put("ok", false)
                        .put("error", "BACK_BUDGET_EXHAUSTED: Batas pengaman internal langkah kembali ($missionBackUsed/$missionMaxBackCount) tercapai (bukan batasan sistem Android). Laporkan kondisi layar saat ini secara jujur."),
                )
                failedActionsInPkg.add("back_budget_exhausted")
                finalSummary = "Batas pengaman internal tombol kembali ($missionBackUsed/$missionMaxBackCount) tercapai (bukan batasan sistem Android); berhenti agar tidak keluar aplikasi."
                break
            }
            val actionSignature = "$fgPkg|$curFingerprint|$plannedTool|${plannedArgs.toString().take(120)}"
            if (actionSignature in failedActionsInPkg &&
                plannedTool !in setOf("observe_screen", "swipe_scroll", "drag_swipe", "execute_action_batch", "draw_strokes", "scroll_until_found", "wait_ms")
            ) {
                finalSummary = "Menghindari pengulangan aksi gagal yang sama ($plannedTool)."
                break
            }

            var resolvedTool = plannedTool
            var resolvedArgs = plannedArgs
            if (plannedTool == "tap_mark") {
                val markId = plannedArgs.optInt("id", plannedArgs.optInt("mark_id", plannedArgs.optInt("mark", -1)))
                val mark = somPlan.resolveMark(markId)
                if (mark == null) {
                    failedActionsInPkg.add(actionSignature)
                    consecutiveFailures += 1
                    history.put(
                        JSONObject()
                            .put("step", step)
                            .put("package", fgPkg)
                            .put("tool", "tap_mark")
                            .put("args", plannedArgs)
                            .put("ok", false)
                            .put("error", "Mark [$markId] tidak ditemukan di SOM_MARKS saat ini. Pilih ID valid 1..${somPlan.marks.size}."),
                    )
                    if (step >= effectiveMaxSteps || consecutiveFailures >= 3) {
                        finalSummary = "Mark visual [$markId] tidak valid."
                        break
                    }
                    step += 1
                    continue
                }
                // Prefer exact node index tap; fallback to canonical normalized center coordinates if synthetic/unindexed.
                if (mark.nodeIndex >= 0) {
                    resolvedTool = "tap_node"
                    resolvedArgs = JSONObject()
                        .put("index", mark.nodeIndex)
                        .put("scope", if (mark.inWebView) "content" else "auto")
                } else {
                    resolvedTool = "tap_screen"
                    resolvedArgs = JSONObject()
                        .put("x", mark.centerXNorm)
                        .put("y", mark.centerYNorm)
                        .put("coord_space", "normalized")
                        .put("scope", if (mark.inWebView) "content" else "auto")
                }
            }

            val preActionFrameHash = frameJpeg?.contentHashCode() ?: 0
            val preActionFrameSeq = runCatching { runtime.frameSeqProvider?.invoke() }.getOrNull()
            val preActionFrameToken = runCatching { runtime.frameChangeTokenProvider?.invoke() }.getOrNull()
            lastPlannedTool = plannedTool
            runtime.onUiMissionProgress?.invoke("UI $step/$effectiveMaxSteps · ${humanizeSubStep(resolvedTool)}")
            val stepRes = try {
                LiveDeviceControlBridge.markAiGestureDispatch(1_500L)
                if (attachedFrameDims != null) {
                    svc.setMissionFrameDimensionsOverride(attachedFrameDims.first, attachedFrameDims.second)
                } else {
                    svc.clearMissionFrameDimensionsOverride()
                }
                executeStepFn(resolvedTool, resolvedArgs.toString())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LiveActionExecutionResult(
                    summaryLabel = "Gagal $resolvedTool",
                    responseJson = JSONObject().put("ok", false).put("error", e.message ?: "error"),
                )
            } finally {
                svc.clearMissionFrameDimensionsOverride()
                LiveDeviceControlBridge.markAiGestureDispatch(650L)
            }

            stepsExecuted += 1
            consecutiveVerifierRejections = 0
            val stepOk = stepRes.responseJson.optBoolean("ok", false)
            lastStepOk = stepOk
            lastStepBlockedByIntentGuard = stepRes.responseJson.optBoolean("blockedByIntentGuard", false)
            lastActionEffectDetected = when {
                stepRes.responseJson.optBoolean("needsReobserve", false) -> false
                stepRes.responseJson.has("actionEffectDetected") ->
                    stepRes.responseJson.optBoolean("actionEffectDetected", true)
                else -> null
            }
            if (!stepOk) {
                failedActionsInPkg.add(actionSignature)
                consecutiveFailures += 1
            } else {
                if (isBackAction) {
                    missionBackUsed += 1
                }
                consecutiveFailures = 0
            }
            history.put(
                JSONObject()
                    .put("step", step)
                    .put("package", fgPkg)
                    .put("tool", plannedTool)
                    .put("args", plannedArgs)
                    .put("ok", stepOk)
                    .put("summary", stepRes.summaryLabel)
                    .apply {
                        val err = stepRes.responseJson.optString("error")
                        if (!stepOk && err.isNotBlank()) put("error", err.take(180))
                        if (stepRes.responseJson.has("executedCount")) {
                            put("executedCount", stepRes.responseJson.optInt("executedCount"))
                            put("totalCount", stepRes.responseJson.optInt("totalCount"))
                        }
                        if (stepRes.responseJson.has("strokesCompleted")) {
                            put("strokesCompleted", stepRes.responseJson.optInt("strokesCompleted"))
                            put("totalStrokes", stepRes.responseJson.optInt("totalStrokes"))
                        }
                        if (stepRes.responseJson.has("stoppedAtIndex")) {
                            put("stoppedAtIndex", stepRes.responseJson.optInt("stoppedAtIndex"))
                        }
                        if (stepRes.responseJson.has("stoppedAtStrokeIndex")) {
                            put("stoppedAtStrokeIndex", stepRes.responseJson.optInt("stoppedAtStrokeIndex"))
                        }
                    },
            )
            currentCoroutineContext().ensureActive()
            val openAlreadyVerified = plannedTool == "open_app" &&
                stepRes.responseJson.optBoolean("verified", false)
            val maxSettleMs = when {
                openAlreadyVerified -> 45L
                plannedTool == "open_app" -> 150L
                plannedTool == "global_action" -> 80L
                plannedTool == "execute_action_batch" || plannedTool == "draw_strokes" -> 130L
                plannedTool == "swipe_scroll" || plannedTool == "scroll_until_found" || plannedTool == "drag_swipe" -> 80L
                else -> 60L
            }
            val pollSliceMs = 12L
            runtime.requestImmediateFrame()
            var waitedMs = 0L
            while (waitedMs < maxSettleMs) {
                currentCoroutineContext().ensureActive()
                val chunk = minOf(pollSliceMs, maxSettleMs - waitedMs)
                runtime.settleDelayFn(chunk)
                waitedMs += chunk
                val curFg = try {
                    runtime.foregroundPackageProvider?.invoke().orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    ""
                }
                val fgChanged = fgPkg.isNotBlank() && curFg.isNotBlank() && !curFg.equals(fgPkg, ignoreCase = true)
                if (fgChanged) {
                    break
                }
                val hasLightFrameProbe = runtime.frameSeqProvider != null || runtime.frameChangeTokenProvider != null
                if (hasLightFrameProbe) {
                    val seqChanged = if (preActionFrameSeq != null && preActionFrameSeq >= 0L) {
                        val curSeq = try {
                            runtime.frameSeqProvider?.invoke()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            null
                        }
                        curSeq != null && curSeq > preActionFrameSeq
                    } else {
                        false
                    }
                    val tokenChanged = if (preActionFrameToken != null) {
                        val curToken = try {
                            runtime.frameChangeTokenProvider?.invoke()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            null
                        }
                        curToken != null && curToken != 0L && curToken != preActionFrameToken
                    } else {
                        false
                    }
                    if (seqChanged || tokenChanged) {
                        break
                    }
                } else if (runtime.latestFrameJpegProvider != null) {
                    val probe = try {
                        runtime.latestFrameJpegProvider.invoke()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                    if (probe != null && probe.isNotEmpty() && preActionFrameHash != 0 && probe.contentHashCode() != preActionFrameHash) {
                        break
                    }
                } else if (waitedMs >= 40L) {
                    break
                }
            }

            val maxAllowedUnchangedForExtend = if (isExhaustiveOrVisualGoal) 5 else 2
            val extensionStep = if (isExhaustiveOrVisualGoal) 8 else 6
            if (step >= effectiveMaxSteps &&
                !abortedBySensitive &&
                !abortedByUserAppSwitch &&
                stepsExecuted > 0 &&
                unchangedScreenStreak < maxAllowedUnchangedForExtend &&
                consecutiveFailures < 3 &&
                effectiveMaxSteps < HARD_MAX_UI_STEPS
            ) {
                effectiveMaxSteps = (effectiveMaxSteps + extensionStep).coerceAtMost(HARD_MAX_UI_STEPS)
                progressExtensionsUsed += 1
            }
            step += 1
            }
        } finally {
            svc.clearMissionFrameDimensionsOverride()
            LiveDeviceControlBridge.setUiMissionActive(false)
        }

        currentCoroutineContext().ensureActive()
        val finalSnap = try {
            svc.dumpScreenElements(60)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        // Never report fake success: ok is true ONLY when the planner explicitly verified goal completion.
        val ok = completed && !abortedBySensitive && !abortedByUserAppSwitch
        val canContinue = !ok &&
            !abortedBySensitive &&
            !abortedByUserAppSwitch &&
            stepsExecuted > 0 &&
            consecutiveFailures < 2 &&
            unchangedScreenStreak < 3
        val summary = finalSummary.ifBlank {
            when {
                abortedBySensitive -> "Misi UI dihentikan demi privasi ($lastPkg)."
                abortedByUserAppSwitch -> "Misi UI dihentikan karena layar berpindah ke $lastPkg."
                completed -> "Misi UI terverifikasi selesai dalam $stepsExecuted langkah."
                else -> "Misi UI belum selesai setelah $stepsExecuted/$effectiveMaxSteps langkah."
            }
        }
        return LiveActionExecutionResult(
            summaryLabel = if (ok) "UI Mission selesai" else if (abortedByUserAppSwitch) "Misi dihentikan (pindah layar)" else "UI Mission belum selesai ($stepsExecuted/$effectiveMaxSteps)",
            responseJson = JSONObject()
                .put("ok", ok)
                .put("completed", completed)
                .put("taskState", when {
                    ok -> "COMPLETED"
                    abortedByUserAppSwitch || abortedBySensitive -> "ABORTED"
                    else -> "INCOMPLETE"
                })
                .put("missionIncomplete", !ok && !abortedBySensitive && !abortedByUserAppSwitch)
                .put("canContinue", canContinue)
                .put("abortedBySensitiveScreen", abortedBySensitive)
                .put("abortedByUserAppSwitch", abortedByUserAppSwitch)
                .put("goal", goal)
                .put("stepsExecuted", stepsExecuted)
                .put("effectiveMaxSteps", effectiveMaxSteps)
                .put("progressExtensionsUsed", progressExtensionsUsed)
                .put("visionFramesSent", visionFramesSent)
                .put("verification", finalVerification)
                .put("summary", summary)
                .put("history", history)
                .apply {
                    if (!ok) {
                        put("error", summary)
                        if (canContinue) {
                            put(
                                "continuationHint",
                                "Misi berhenti sementara karena batas langkah. Lanjutkan hanya jika pengguna masih mengharapkan tugas ini diselesaikan.",
                            )
                        }
                    }
                    if (finalSnap != null && finalSnap.optBoolean("ok", false)) {
                        put("screenAfter", LiveHarnessOrchestrator.compactSnapshotSafe(finalSnap, 9_000))
                    }
                },
        )
    }

    /**
     * Independent post-condition check preventing hallucinated `done=true` claims:
     * rejects empty verification, completion immediately after a failed sub-step,
     * failure keywords inside the verification string, or visible Switch/CheckBox
     * states on screen that explicitly contradict a requested ON/OFF goal.
     */
    internal fun verifyCompletionClaim(
        goal: String,
        verification: String,
        stepsExecuted: Int,
        lastStepOk: Boolean?,
        screenDump: JSONObject,
        lastStepBlockedByIntentGuard: Boolean = false,
    ): String? {
        val cleanVerif = verification.trim()
        if (cleanVerif.isEmpty()) {
            return "Klaim selesai ditolak: field 'verification' kosong (wajib menyebut bukti nyata di layar)."
        }
        val lowerVerif = cleanVerif.lowercase()
        val failureMarkers = listOf(
            "belum",
            "gagal",
            "tidak ditemukan",
            "not found",
            "failed",
            "still closed",
            "unable to",
        )
        if (failureMarkers.any { lowerVerif.contains(it) }) {
            return "Klaim selesai ditolak karena verification menunjukkan tugas belum berhasil ('$cleanVerif')."
        }
        if (lastStepOk == false && !lastStepBlockedByIntentGuard) {
            return "Klaim selesai ditolak: langkah terakhir gagal dieksekusi dan belum ada langkah verifikasi pemulihan yang berhasil."
        }
        val contradiction = detectSwitchStateContradiction(goal, screenDump)
        if (contradiction != null) {
            return contradiction
        }
        return null
    }

    private val WANTS_ON_REGEX = Regex("""\b(nyalakan|aktifkan|hidupkan|enable|turn\s+on)\b""")
    private val WANTS_OFF_REGEX = Regex("""\b(matikan|nonaktifkan|disable|turn\s+off)\b""")
    private val SWITCH_GOAL_STOPWORDS = setOf(
        "nyalakan", "aktifkan", "hidupkan", "matikan", "nonaktifkan",
        "enable", "disable", "turn", "switch", "toggle",
        "setting", "settings", "pengaturan", "setelan",
        "buka", "cek", "lihat", "periksa", "tolong", "coba",
        "halaman", "menu", "bagian", "lalu", "kemudian", "terus",
        "status", "kondisi", "apakah", "sudah", "belum", "agar", "supaya",
        "dalam", "dari", "pada", "untuk", "dengan", "yang", "atau",
    )

    private fun normalizeSwitchComparableText(raw: String): String {
        return raw.lowercase()
            .replace("wi-fi", "wifi")
            .replace("e-sim", "esim")
    }

    private fun detectSwitchStateContradiction(goal: String, screenDump: JSONObject): String? {
        val lowerGoal = normalizeSwitchComparableText(goal)
        val wantsOn = WANTS_ON_REGEX.containsMatchIn(lowerGoal)
        val wantsOff = WANTS_OFF_REGEX.containsMatchIn(lowerGoal)
        if (wantsOn == wantsOff) return null

        val elements = screenDump.optJSONArray("elements") ?: return null
        val goalTokens = lowerGoal
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 4 && it !in SWITCH_GOAL_STOPWORDS }
            .toSet()
        if (goalTokens.isEmpty()) return null

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val isToggle = el.optBoolean("checkable", false) ||
                el.optString("class").contains("Switch", ignoreCase = true) ||
                el.optString("class").contains("CheckBox", ignoreCase = true)
            if (!isToggle || !el.has("checked")) continue
            val combinedLabel = normalizeSwitchComparableText("${el.optString("text")} ${el.optString("desc")}")
            if (goalTokens.any { combinedLabel.contains(it) }) {
                val isChecked = el.optBoolean("checked", false)
                if (wantsOn && !isChecked) {
                    return "Klaim selesai ditolak: tombol '$combinedLabel' di layar masih checked=false padahal tujuan meminta aktif/ON."
                }
                if (wantsOff && isChecked) {
                    return "Klaim selesai ditolak: tombol '$combinedLabel' di layar masih checked=true padahal tujuan meminta nonaktif/OFF."
                }
            }
        }
        return null
    }

    /**
     * Computes a structural UI fingerprint based on foreground package, element count,
     * digest text, and element text/desc/bounds/checked state. Intentionally excludes
     * raw video/image frame bytes when Accessibility elements are present so playing
     * videos/animations never mask a failed/stagnant scroll.
     */
    internal fun computeScreenFingerprint(
        fgPkg: String,
        screenDump: JSONObject,
        screenDigest: JSONObject,
        frameJpeg: ByteArray?,
    ): String {
        val digestHash = screenDigest.optString("digestText").hashCode()
        val elements = screenDump.optJSONArray("elements")
        var elHash = 17
        var semanticCount = 0
        if (elements != null) {
            val count = minOf(elements.length(), 80)
            for (i in 0 until count) {
                val el = elements.optJSONObject(i) ?: continue
                val t = el.optString("text")
                val d = el.optString("desc")
                if (t.isNotEmpty() || d.isNotEmpty()) semanticCount += 1
                elHash = 31 * elHash + t.hashCode()
                elHash = 31 * elHash + d.hashCode()
                elHash = 31 * elHash + (if (el.optBoolean("checked", false)) 1 else 0)
                elHash = 31 * elHash + el.optInt("px", 0)
                elHash = 31 * elHash + el.optInt("py", 0)
            }
        }
        val count = screenDump.optInt("elementCount", 0)
        // Fall back to coarse frame hash ONLY when Accessibility returned zero usable elements (e.g. WebView canvas/game).
        val frameHash = if (count == 0 && semanticCount == 0 && frameJpeg != null && frameJpeg.isNotEmpty()) {
            var h = frameJpeg.size
            val stride = (frameJpeg.size / 64).coerceAtLeast(1)
            var i = 0
            while (i < frameJpeg.size) {
                h = h * 31 + frameJpeg[i].toInt()
                i += stride
            }
            h
        } else {
            0
        }
        return "$fgPkg|$count|$digestHash|$elHash|$frameHash"
    }

    private val VISUAL_CYCLE_GOAL_REGEX = Regex(
        """\b(warna|palet|palette|background|latar|tema|theme|font|gaya|style|filter|efek|effect|hitam|putih|merah|biru|hijau|kuning|ungu|oranye|pink|abu|coklat|black|white|red|blue|green|yellow|purple|orange|gray|grey|brown)\b""",
        RegexOption.IGNORE_CASE,
    )

    internal fun isExhaustiveOrVisualChangeGoal(goal: String): Boolean {
        val norm = LiveFastCommandRouter.normalizeUtterance(goal)
        if (norm.isEmpty()) return false
        return LiveProactiveGoalEngine.isFollowThroughOrExhaustiveGoal(norm) ||
            VISUAL_CYCLE_GOAL_REGEX.containsMatchIn(norm)
    }

    private fun computeCoarseFrameHash(frameJpeg: ByteArray): Int {
        var h = frameJpeg.size
        val stride = (frameJpeg.size / 64).coerceAtLeast(1)
        var i = 0
        while (i < frameJpeg.size) {
            h = h * 31 + frameJpeg[i].toInt()
            i += stride
        }
        return h
    }

    private fun humanizeSubStep(tool: String): String = when (tool) {
        "tap_node", "tap_element", "tap_screen" -> "Mengetuk…"
        "drag_swipe" -> "Menggeser…"
        "execute_action_batch" -> "Menjalankan batch…"
        "draw_strokes" -> "Menggambar…"
        "swipe_scroll", "scroll_until_found" -> "Menggulir…"
        "type_text" -> "Mengetik…"
        "press_key" -> "Tombol…"
        "global_action" -> "Navigasi…"
        "open_app" -> "Membuka…"
        "wait_ms", "wait_and_tap" -> "Menunggu…"
        else -> "Aksi…"
    }

    private suspend fun requestUiNavigatorPlan(
        goal: String,
        step: Int,
        maxSteps: Int,
        screenDump: JSONObject,
        screenDigest: JSONObject,
        history: JSONArray,
        failedSignatures: Set<String>,
        unchangedScreenStreak: Int,
        frameJpeg: ByteArray?,
        runtime: LiveHarnessRuntime,
        parseWarning: String = "",
        navStateSummary: String = "",
        somPlan: LiveSetOfMarkAnnotator.SomAnnotationPlan = LiveSetOfMarkAnnotator.SomAnnotationPlan.INACTIVE,
    ): Result<String> {
        val hasImage = frameJpeg != null && frameJpeg.isNotEmpty()
        val compactScreen = if (screenDump.optBoolean("ok", false)) {
            LiveHarnessOrchestrator.compactSnapshotSafe(screenDump, 8_000).toString()
        } else if (hasImage) {
            "${screenDump.toString().take(900)} [VISUAL_ONLY_FALLBACK: Accessibility tree empty — screen is NOT blocked; inspect attached IMAGE and act via normalized 0..1000 coords with snap_to_node=false, execute_action_batch, or draw_strokes.]"
        } else {
            screenDump.toString().take(1_200)
        }
        val recentHistory = JSONArray()
        if (history.length() <= 9) {
            for (i in 0 until history.length()) recentHistory.put(history.get(i))
        } else {
            recentHistory.put(history.get(0))
            for (i in (history.length() - 8) until history.length()) recentHistory.put(history.get(i))
        }
        val digestText = screenDigest.optString("digestText").take(1_600)
        val keyboardOpen = screenDump.optBoolean("keyboardOpen", false)
        val screenW = screenDump.optInt("screenWidthPx", screenDump.optInt("screenWidth", 0))
        val screenH = screenDump.optInt("screenHeightPx", screenDump.optInt("screenHeight", 0))
        val orientation = screenDump.optString("orientation").ifBlank {
            if (screenW > screenH && screenW > 0) "landscape" else "portrait"
        }
        val rotationDeg = screenDump.optInt("rotationDegrees", 0)
        val frameW = screenDump.optInt("frameWidthPx", 0)
        val frameH = screenDump.optInt("frameHeightPx", 0)
        val scrollContainers = screenDump.optJSONArray("scrollContainers")
        val displayLine = buildString {
            if (screenW > 0 && screenH > 0) {
                append("DISPLAY: ${screenW}x${screenH}px | ORIENTATION: $orientation (${rotationDeg}deg)")
            } else {
                append("ORIENTATION: $orientation (${rotationDeg}deg)")
            }
            if (frameW > 0 && frameH > 0) {
                append(" | IMAGE_FRAME: ${frameW}x${frameH}px")
            }
        }
        val surfaceHint = LiveCanvasAndBatchPlanner.classifyDisplaySurfaceHint(screenDump)
        val prompt = buildString {
            appendLine("Fast closed-loop Android OS & GUI Agent. Pick the single best next action.")
            appendLine("GOAL (exact values/times/names/ON-OFF states required): $goal")
            appendLine("STEP: $step/$maxSteps | KEYBOARD_OPEN: $keyboardOpen | IMAGE: ${if (hasImage) "ATTACHED (trust visuals for icons, wheel/roller pickers, radial clocks, current selected value)" else "NONE"}")
            appendLine(displayLine)
            val isBrowserScreen = screenDump.optBoolean("isBrowser", false)
            val hasWebContent = screenDump.optBoolean("hasWebContent", false)
            val activePageHost = screenDump.optString("activePageHost")
            if (isBrowserScreen || hasWebContent || activePageHost.isNotBlank()) {
                appendLine(
                    "BROWSER_CONTEXT: isBrowser=$isBrowserScreen | hasWebContent=$hasWebContent" +
                        if (activePageHost.isNotBlank()) " | activePageHost=$activePageHost" else "",
                )
            }
            if (scrollContainers != null && scrollContainers.length() > 0) {
                appendLine("SCROLL_CONTAINERS: $scrollContainers")
            }
            appendLine(surfaceHint.promptLine)
            appendLine("RULES:")
            appendLine("0) STRICT INTENT, FULL FOLLOW-THROUGH & STOP BOUNDARY: Listen -> execute ALL steps needed to FINISH what GOAL explicitly asks -> then STOP (done=true). (a) Navigation-only goals (e.g. 'buka update available', 'lihat downloads'): return done=true THE INSTANT that page opens; NEVER tap unrequested bulk/commit CTAs ('Update all', 'Delete all', 'Buy', 'Pay', 'Send', 'Post', 'Confirm', 'Incognito'). (b) Explicit mutation/delete/create/send/status goals (e.g. 'hapus status', 'buat status teks ... kirim', 'ganti warna ... hitam'): NEVER stop early at an intermediate menu or in-app confirmation dialog! Complete EVERY required follow-through tap including confirmation buttons ('Hapus', 'Delete', 'OK', 'Ya', 'Yes', 'Confirm', 'Konfirmasi', 'Kirim', 'Send', 'Post') until the final outcome is visibly verified! Inside a browser showing a website (hasWebContent=true or activePageHost non-empty), search INSIDE the webpage (zone='webview_content' / inWebView=true), NOT the URL/omnibox bar, unless GOAL explicitly asks for the browser bar.")
            appendLine("1) done=true ONLY when the exact GOAL is visibly confirmed on screen (e.g., target page opened for navigation goals; status deleted/sent or target color/option visibly matched for mutation goals). Never press Save/OK with wrong/default values, and never stop halfway asking the user to confirm or say 'scroll lagi'/'cari lagi'.")
            appendLine("2) WHEEL / ROLLER PICKERS & STOP-AT-TARGET RULE: DO NOT use generic swipe_scroll on hour/minute/date wheels (it scrolls the outer page!). Use drag_swipe strictly INSIDE that wheel column's pixelBounds (px/py with coord_space='pixel') or bounds (0..1000). Drag UP (start_py > end_py) to advance/increase values, drag DOWN (start_py < end_py) to decrease values. CRITICAL: THE MOMENT your target value (e.g. hour '10' / '10:00' / minute '00' / AM-PM) becomes visible & centered in the selection slot, STOP scrolling that column immediately so you NEVER overshoot! Move directly to the next field or tap Save/OK/Set.")
            appendLine("3) SCROLL AXIS INTELLIGENCE (HORIZONTAL vs VERTICAL) & EXHAUSTIVE SEARCH / COLOR-PALETTE CYCLING: Check scrollAxis in SCROLL_CONTAINERS/ELEMENTS BEFORE scrolling! Use left/right (or horizontal drag_swipe) ONLY on 'horizontal'/'both' containers; up/down ONLY on 'vertical'/'both' containers. When searching for an item/option/color/setting, KEEP searching (use scroll_until_found with higher max_scrolls=24..50, or repeat tap on a color/palette/style cycle button while inspecting the attached IMAGE after EVERY tap!) until the requested target/color is visibly matched — NEVER give up after 1-2 attempts!")
            appendLine("4) EXACT COORDINATES & VISUAL DRAWER FALLBACK (${orientation} ${if (screenW > 0) "${screenW}x${screenH}px" else "display"}): ALWAYS use tap_node(index) or tap_element(text) for ANY labeled button, row, tab, or menu present in ELEMENTS — this guarantees 100% exact center pixel accuracy! NEVER guess tap_screen coordinates for elements already present in ELEMENTS. HOWEVER, if the requested element (e.g., 'Repositories' inside an open GitHub profile drawer/menu) is CLEARLY VISIBLE in the attached live screenshot IMAGE on the topmost layer but MISSING from ELEMENTS (truncated/deep WebView DOM), DO NOT keep scrolling blindly — prefer tap_screen(x=..., y=..., coord_space='normalized') (0..1000), OR pass exact px/py with coord_space='frame_pixel' ONLY for IMAGE_FRAME pixels (never put 0..1000 into px/py, and never reuse portrait coords in landscape!).")
            if (navStateSummary.isNotBlank()) {
                appendLine("NAV_STATE: $navStateSummary")
            }
            appendLine("5) ANDROID SWITCHES, SPINNERS, BROWSER SCOPE, SMART 3-MODE BACK & DIALOGS: Read 'checked':true/false BEFORE tapping Switch/CheckBox controls. If a switch shows a loading spinner or async update (e.g., WhatsApp Read receipts), NEVER tap it a second time — call wait_ms(500) and verify 'checked' actually matches the goal before returning done=true! When a browser displays a website (hasWebContent=true), default scope is ALWAYS 'content' (zone='webview_content'); NEVER tap duplicate browser toolbar icons (zone='browser_chrome'/'omnibox') unless GOAL explicitly asks for the browser shell (then pass scope='chrome'). SMART BACK (see NAV_STATE): SINGLE_STEP = strictly 1x back; EXPLICIT_COUNT = exact requested count; RETURN_TO_APP_ROOT = if rootShortcut is available in primary bottom/top nav tap that shortcut tab directly, otherwise press global_action('back') step-by-step verifying screenAfter until atLikelyRoot=true (or requested root tab visible) and STOP immediately (NEVER leave the app or press through an exit-confirmation dialog). After finishing the goal, STOP immediately and leave the cursor resting at the last clicked coordinate (never tap extra headers or unrelated rows, and NEVER call double_tap without explicit tap/click verb). Use global_action('close_app') to close active app in Recents or global_action('clear_recents') to clear Recents (NEVER 'home' to close!). Accept Android permission dialogs ('Allow'/'Izinkan'/'While using the app') if blocking, AND confirm in-app action dialogs ('Hapus'/'Delete'/'OK'/'Ya'/'Confirm'/'Kirim'/'Send') when they are the direct continuation of the explicit GOAL; if KEYBOARD_OPEN=true hides buttons, call press_key('dismiss_keyboard').")
            appendLine("6) DYNAMIC STRATEGY ROUTING (ZERO HARDCODING — choose strictly from GOAL + SURFACE_HINT): (a) UI_NAVIGATE (default for rich node trees): tap_node/tap_element/swipe_scroll one step at a time. (b) BATCH_SEQUENCE (repetitive multi-cell grids, boards, puzzles, repeated coordinate taps): plan a verified sequence once and execute via execute_action_batch(actions=[...], coord_space='normalized', snap_to_node=false), then verify the fresh frame on the next step (1 batch counts as 1 step). (c) FREEFORM_CANVAS (drawing, sketching, handwriting, vector shapes): define target_region enclosing ONLY the drawable canvas (exclude toolbars!) and execute multi-point polylines via draw_strokes(strokes=[...], target_region={...}, smooth=true|false), then inspect the fresh frame to refine or stop. Always pass snap_to_node=false on tap_screen when hitting exact cells or visual canvas pixels. Empty/sparse Accessibility trees are normal on custom-rendered apps/games — rely on the attached IMAGE and proceed directly instead of claiming blocked.")
            appendLine("7) AUTHORIZED USER-REQUESTED EXECUTION: Single-player games, logic puzzles, brain teasers, quizzes, drawing, and interactive UI testing requested by the user on their own screen are legitimate automation tasks. Execute directly via tools without refusing or lecturing (keep privacy/sensitive-app, CAPTCHA/anti-bot, and credential/payment guardrails intact). TRANSITION SAFETY: NEVER tap top-left back/exit arrows (x<220, y<280 normalized) on a loading/splash/board screen unless GOAL explicitly asks to go back or exit.")
            if (unchangedScreenStreak > 0) {
                appendLine("WARNING: Screen unchanged for $unchangedScreenStreak step(s)! Switch strategy immediately: drag_swipe inside target pixelBounds with longer travel, match correct scrollAxis (left/right vs up/down), dismiss_keyboard, or tap_screen(x,y,coord_space='normalized',snap_to_node=false).")
            }
            if (parseWarning.isNotBlank()) {
                appendLine("FORMAT FIX: $parseWarning")
            }
            appendLine("TOOLS: tap_mark(id), tap_node(index,scope='auto'|'content'|'chrome'|'overlay'), tap_element(text,scope='auto'|'content'|'chrome'|'overlay'), tap_screen(x,y,coord_space='normalized',scope=...,snap_to_node=true|false | px,py,coord_space='pixel'|'frame_pixel'), drag_swipe(start_x,start_y,end_x,end_y,coord_space='normalized',duration_ms | start_px,start_py,end_px,end_py,coord_space='pixel'|'frame_pixel'), execute_action_batch(actions,coord_space='normalized',default_delay_ms=90,snap_to_node=false), draw_strokes(strokes,target_region={left,top,right,bottom,coord_space},coord_space='normalized',stroke_duration_ms=450,pause_between_strokes_ms=80,smooth=true|false), swipe_scroll(direction,amount), type_text(text,target_index,clear_existing,press_enter), long_press, double_tap, press_key(key), global_action(action), scroll_until_found(query,direction,amount,max_scrolls,tap_if_found), wait_and_tap(query,timeout_ms), search_in_app(app_name,query), open_app(app_name), wait_ms(ms).")
            appendLine("HISTORY: $recentHistory")
            if (failedSignatures.isNotEmpty()) {
                appendLine("AVOID FAILED: ${failedSignatures.joinToString("; ")}")
            }
            if (somPlan.active) {
                appendLine(somPlan.formatPromptBlock())
            }
            if (digestText.isNotBlank()) {
                appendLine("TEXT:\n$digestText")
            }
            appendLine("ELEMENTS (px/py + 0..1000):\n$compactScreen")
            appendLine("""STRICT JSON ONLY: {"done":boolean,"verification":"visible state/value","summary":"short status","tool":"tool_name","args":{}}""")
        }

        runtime.uiPlannerWithImage?.let { planner ->
            return planner(prompt, frameJpeg)
        }
        runtime.uiPlanner?.let { planner ->
            return planner(prompt)
        }

        val harnessRuntime = runtime.harnessRuntimeProvider?.invoke()
            ?: return Result.failure(IllegalStateException("Runtime AI belum tersedia untuk UI Navigator."))
        val settings = runtime.settingsProvider?.invoke() ?: AppSettings()
        val plannerModel = ModelCatalog.resolveLiveUiSubAgentModel(
            explicitModel = settings.liveUiSubAgentModel,
            geminiBaseUrl = settings.geminiBaseUrl,
            enableTieredRouting = settings.enableTieredModelRouting,
            fastModelOverride = settings.tieredFastModel,
            reviewModelOverride = settings.tieredWorkerModel,
            fallbackModel = settings.fallbackModel,
        )
        val baseThinking = ModelCatalog.resolveValidThinkingLevel(
            plannerModel,
            settings.liveUiSubAgentThinkingLevel,
        )
        // Promote reasoning depth & token budget automatically ONLY when visual disambiguation
        // is genuinely needed (duplicate generic labels like "Pin", visual/ordinal goal, or retry),
        // keeping routine text/app-launch steps ultra-fast at the user's configured default.
        val hasLabeledReadableNodes = screenDump.optBoolean("ok", false) && run {
            val els = screenDump.optJSONArray("elements")
            if (els == null) {
                false
            } else {
                (0 until els.length()).any { idx ->
                    val el = els.optJSONObject(idx) ?: return@any false
                    el.optString("text").isNotBlank() || el.optString("desc").isNotBlank()
                }
            }
        }
        val isEmptyOrUnlabeledCanvasSurface = hasImage && (
            !screenDump.optBoolean("ok", false) ||
                surfaceHint.nodeCount == 0 ||
                !hasLabeledReadableNodes
            )
        val hasBatchOrDrawHistory = history.length() > 0 &&
            history.optJSONObject(history.length() - 1)?.optString("tool") in setOf("execute_action_batch", "draw_strokes")
        val needsBatchOrCanvasBudget = isEmptyOrUnlabeledCanvasSurface || hasBatchOrDrawHistory
        val needsDeepReasoning = somPlan.needsDeepVisualReasoning || needsBatchOrCanvasBudget
        val effectiveThinking = if (needsDeepReasoning && baseThinking == com.adamstudio.workspace.data.model.ThinkingLevel.OFF) {
            ModelCatalog.resolveValidThinkingLevel(
                plannerModel,
                com.adamstudio.workspace.data.model.ThinkingLevel.LOW,
            )
        } else {
            baseThinking
        }
        val effectiveMaxTokens = when {
            needsBatchOrCanvasBudget -> maxOf(LiveConfigRegistry.tuning.subAgentMaxTokens, BATCH_OR_CANVAS_MAX_TOKENS)
            somPlan.needsDeepVisualReasoning -> maxOf(LiveConfigRegistry.tuning.subAgentMaxTokens, VISUAL_DISAMBIGUATION_MAX_TOKENS)
            else -> LiveConfigRegistry.tuning.subAgentMaxTokens
        }
        return SingleTurnAiService.generateSingleTurnText(
            runtime = harnessRuntime,
            prompt = prompt,
            preferredModel = plannerModel,
            rawApiKeys = settings.apiKey,
            maxTokens = effectiveMaxTokens,
            geminiBaseUrl = settings.geminiBaseUrl,
            inlineImageJpeg = frameJpeg,
            inlineImageMimeType = "image/jpeg",
            thinkingLevel = effectiveThinking,
            callTimeoutMs = LiveConfigRegistry.tuning.subAgentCallTimeoutMs,
            maxKeyAttempts = LiveConfigRegistry.tuning.subAgentMaxKeyAttempts,
        )
    }

    suspend fun runResearchIntel(
        actionRaw: String,
        queryOrUrlRaw: String,
        maxChars: Int,
        offsetChars: Int,
        runtime: LiveHarnessRuntime,
    ): LiveActionExecutionResult {
        val target = queryOrUrlRaw.trim()
        if (target.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Riset web kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter query_or_url wajib diisi."),
            )
        }
        val cleanAction = when (actionRaw.trim().lowercase()) {
            "fetch", "read", "url", "open_read" -> "fetch"
            "search", "web", "google" -> "search"
            else -> if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
                "fetch"
            } else {
                "search"
            }
        }

        val customExecutor = runtime.webResearchExecutor
        val toolResult: AgentToolResult = if (customExecutor != null) {
            customExecutor(cleanAction, target, maxChars, offsetChars)
        } else {
            val harnessRuntime = runtime.harnessRuntimeProvider?.invoke()
                ?: return LiveActionExecutionResult(
                    summaryLabel = "Runtime riset belum siap",
                    responseJson = JSONObject().put("ok", false).put("error", "HarnessRuntime belum tersedia untuk riset web."),
                )
            val settings = runtime.settingsProvider?.invoke() ?: AppSettings()
            if (cleanAction == "fetch") {
                GeminiWebResearchTools.fetchUrlCleanText(
                    rawUrl = target,
                    maxChars = maxChars.coerceIn(
                        LiveConfigRegistry.tuning.subAgentDigestMinChars,
                        LiveConfigRegistry.tuning.subAgentDigestMaxChars,
                    ),
                    offsetChars = offsetChars.coerceAtLeast(0),
                    httpClient = harnessRuntime.quickClient,
                    activeCalls = harnessRuntime.activeCalls,
                )
            } else {
                val searchModel = ModelCatalog.resolveTieredModel(
                    primaryModel = ModelCatalog.DEFAULT_MODEL_ID,
                    task = ModelCatalog.HarnessModelTask.SUBAGENT_EXPLORATION,
                    geminiBaseUrl = settings.geminiBaseUrl,
                    enableTieredRouting = settings.enableTieredModelRouting,
                    fastModelOverride = settings.tieredFastModel,
                    reviewModelOverride = settings.tieredWorkerModel,
                    fallbackModel = settings.fallbackModel,
                )
                GeminiWebResearchTools.searchDocsWithGrounding(
                    query = target,
                    preferredModel = searchModel,
                    settings = settings,
                    keyPoolManager = harnessRuntime.keyPoolManager,
                    httpClient = harnessRuntime.quickClient,
                    activeCalls = harnessRuntime.activeCalls,
                )
            }
        }

        val payload = toolResult.json
        val ok = payload.optBoolean("ok", toolResult.ok)
        if (!ok) {
            return LiveActionExecutionResult(
                summaryLabel = if (cleanAction == "fetch") "Gagal membaca URL" else "Pencarian web gagal",
                responseJson = payload,
            )
        }

        val spokenDigest = if (cleanAction == "fetch") {
            val title = payload.optString("title").orEmpty().trim()
            val content = payload.optString("content").orEmpty().trim()
            val prefix = if (title.isNotEmpty()) "$title: " else ""
            (prefix + content).take(LiveConfigRegistry.tuning.subAgentSpokenDigestLimit)
        } else {
            payload.optString("answer").orEmpty().trim().take(1_600)
        }
        payload.put("action", cleanAction)
        payload.put("spokenDigest", spokenDigest)

        val summary = if (cleanAction == "fetch") {
            "Baca web: ${payload.optString("title").orEmpty().ifBlank { target }.take(28)}"
        } else {
            val sourceCount = payload.optJSONArray("sources")?.length() ?: 0
            "Riset: ${target.take(22)} ($sourceCount sumber)"
        }
        return LiveActionExecutionResult(
            summaryLabel = summary,
            responseJson = payload,
        )
    }

    suspend fun runWorkspaceArchitect(
        args: JSONObject,
        runtime: LiveHarnessRuntime,
    ): LiveActionExecutionResult {
        val snapshot = runtime.liveSettingsSnapshotProvider?.invoke()
        if (snapshot != null && !snapshot.workspaceBridgeEnabled) {
            return LiveActionExecutionResult(
                summaryLabel = "Jembatan Workspace nonaktif",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "liveWorkspaceBridgeEnabled")
                    .put("error", "Jembatan Workspace ${LiveConfigRegistry.appName} dimatikan di Pengaturan Live."),
            )
        }
        val delegate = runtime.workspaceDelegateProvider?.invoke() ?: runtime.workspaceDelegate
            ?: return LiveActionExecutionResult(
                summaryLabel = "Workspace bridge belum terpasang",
                responseJson = JSONObject().put("ok", false).put("error", "LiveWorkspaceDelegate belum terhubung."),
            )

        val action = args.optString("action").trim().lowercase().ifBlank { "status" }
        val projectQuery = args.optString("project_query").trim()
        val resJson = when (action) {
            "status" -> delegate.getWorkspaceStatusJson()
            "list_projects", "list" -> delegate.listProjectsJson(
                query = args.optString("query").ifBlank { projectQuery },
                limit = args.optInt("limit", 12),
            )
            "open_project", "open" -> delegate.openProject(projectQuery)
            "inspect_files", "files" -> delegate.inspectProjectFilesJson(
                projectQuery = projectQuery,
                prefix = args.optString("prefix"),
            )
            "read_file", "read" -> delegate.readProjectFileJson(
                projectQuery = projectQuery,
                filePath = args.optString("file_path"),
                startLine = if (args.has("start_line") && !args.isNull("start_line")) args.optInt("start_line") else null,
                endLine = if (args.has("end_line") && !args.isNull("end_line")) args.optInt("end_line") else null,
            )
            "search_code", "search" -> delegate.searchProjectCodeJson(
                projectQuery = projectQuery,
                searchQuery = args.optString("query"),
            )
            "create_project", "create" -> delegate.createProject(
                title = args.optString("title"),
                builderModeRaw = args.optString("builder_mode", "EMERGENT"),
                initialPrompt = args.optString("prompt"),
                autoStart = args.optBoolean("auto_start", false),
            )
            "send_task", "run_task", "steer" -> delegate.sendTaskToProject(
                projectQuery = projectQuery,
                prompt = args.optString("prompt"),
                openSheet = args.optBoolean("open_sheet", false),
            )
            "create_checkpoint", "checkpoint" -> delegate.createCheckpoint(
                projectQuery = projectQuery,
                label = args.optString("label"),
            )
            "list_checkpoints", "checkpoints" -> delegate.listCheckpointsJson(projectQuery)
            else -> JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    "Action workspace tidak dikenal ('$action'). Gunakan: status, list_projects, open_project, inspect_files, read_file, search_code, create_project, send_task, create_checkpoint, atau list_checkpoints.",
                )
        }

        val ok = resJson.optBoolean("ok", false)
        val label = when {
            !ok -> "Workspace $action gagal"
            action == "create_project" -> "Buat proyek: ${resJson.optString("title").take(22)}"
            action == "send_task" -> "Kirim tugas ke Studio"
            action == "open_project" -> "Buka proyek: ${resJson.optString("title").take(22)}"
            action == "create_checkpoint" -> "Simpan checkpoint"
            else -> "Workspace: $action"
        }
        return LiveActionExecutionResult(summaryLabel = label, responseJson = resJson)
    }

    suspend fun runPersonalMemoryAction(
        args: JSONObject,
        runtime: LiveHarnessRuntime,
    ): LiveActionExecutionResult {
        val snapshot = runtime.liveSettingsSnapshotProvider?.invoke()
        if (snapshot != null && !snapshot.memoryEnabled) {
            return LiveActionExecutionResult(
                summaryLabel = "Memori ${LiveConfigRegistry.assistantName} nonaktif",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "liveMemoryEnabled")
                    .put("error", "Fitur Memori Jangka Panjang ${LiveConfigRegistry.assistantName} dimatikan di Pengaturan Live."),
            )
        }
        val store: JarvisMemoryStore = runtime.memoryStore
            ?: return LiveActionExecutionResult(
                summaryLabel = "Store memori belum siap",
                responseJson = JSONObject().put("ok", false).put("error", "JarvisMemoryStore belum terpasang."),
            )

        val action = args.optString("action").trim().lowercase()
        return when (action) {
            "save", "remember", "set" -> {
                val key = args.optString("key").trim()
                val value = args.optString("value").trim()
                if (key.isEmpty() || value.isEmpty()) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Memori belum lengkap",
                        responseJson = JSONObject().put("ok", false).put("error", "Parameter key dan value wajib diisi."),
                    )
                }
                val category = args.optString("category", "general")
                val entry = store.saveMemory(key, value, category)
                runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = "Ingat: ${entry.key.take(24)}",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("id", entry.id)
                        .put("key", entry.key)
                        .put("value", entry.value)
                        .put("category", entry.category),
                )
            }
            "recall", "search", "get", "list" -> {
                val entries = store.recallMemories(
                    query = args.optString("query").ifBlank { args.optString("key") },
                    category = args.optString("category"),
                )
                val arr = JSONArray()
                entries.forEach { m ->
                    arr.put(
                        JSONObject()
                            .put("id", m.id)
                            .put("key", m.key)
                            .put("value", m.value)
                            .put("category", m.category)
                            .put("updatedAt", m.updatedAt),
                    )
                }
                LiveActionExecutionResult(
                    summaryLabel = "${entries.size} memori ditemukan",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("count", entries.size)
                        .put("memories", arr),
                )
            }
            "forget", "delete", "remove" -> {
                val target = args.optString("key").ifBlank { args.optString("id") }.trim()
                val removed = store.forgetMemory(target)
                if (removed) runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = if (removed) "Hapus memori: ${target.take(22)}" else "Memori tidak ditemukan",
                    responseJson = JSONObject()
                        .put("ok", removed)
                        .put("target", target)
                        .apply { if (!removed) put("error", "Memori '$target' tidak ditemukan.") },
                )
            }
            "clear_all" -> {
                store.clearAll()
                runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = "Semua memori dibersihkan",
                    responseJson = JSONObject().put("ok", true),
                )
            }
            else -> LiveActionExecutionResult(
                summaryLabel = "Aksi memori tidak valid",
                responseJson = JSONObject().put("ok", false).put("error", "Gunakan action: save, recall, forget, atau clear_all."),
            )
        }
    }

    suspend fun runJarvisRoutineAction(
        args: JSONObject,
        runtime: LiveHarnessRuntime,
        executeStepFn: suspend (toolName: String, argsJson: String) -> LiveActionExecutionResult,
    ): LiveActionExecutionResult {
        val snapshot = runtime.liveSettingsSnapshotProvider?.invoke()
        if (snapshot != null && !snapshot.memoryEnabled) {
            return LiveActionExecutionResult(
                summaryLabel = "Rutinitas ${LiveConfigRegistry.assistantName} nonaktif",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("disabledBySetting", "liveMemoryEnabled")
                    .put("error", "Fitur Memori & Rutinitas ${LiveConfigRegistry.assistantName} dimatikan di Pengaturan Live."),
            )
        }
        val store: JarvisMemoryStore = runtime.memoryStore
            ?: return LiveActionExecutionResult(
                summaryLabel = "Store rutinitas belum siap",
                responseJson = JSONObject().put("ok", false).put("error", "JarvisMemoryStore belum terpasang."),
            )

        val action = args.optString("action").trim().lowercase()
        return when (action) {
            "save" -> {
                val name = args.optString("name").trim()
                if (name.isEmpty()) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Nama rutinitas kosong",
                        responseJson = JSONObject().put("ok", false).put("error", "Parameter name wajib diisi."),
                    )
                }
                val parsedSteps = parseRoutineSteps(args.optString("steps_json"))
                if (parsedSteps.isEmpty()) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Langkah rutinitas kosong",
                        responseJson = JSONObject().put("ok", false).put("error", "steps_json wajib berisi array langkah valid [{\"tool\":..., \"args\":{...}}]."),
                    )
                }
                val saved = store.saveRoutine(
                    name = name,
                    description = args.optString("description"),
                    steps = parsedSteps,
                )
                runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = "Simpan rutinitas: ${saved.name.take(20)}",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("id", saved.id)
                        .put("name", saved.name)
                        .put("stepCount", saved.steps.size),
                )
            }
            "list" -> {
                val routines = store.getSnapshot().routines
                val arr = JSONArray()
                routines.forEach { r ->
                    arr.put(
                        JSONObject()
                            .put("id", r.id)
                            .put("name", r.name)
                            .put("description", r.description)
                            .put("stepCount", r.steps.size),
                    )
                }
                LiveActionExecutionResult(
                    summaryLabel = "${routines.size} rutinitas tersimpan",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("count", routines.size)
                        .put("routines", arr),
                )
            }
            "delete", "remove" -> {
                val target = args.optString("name").ifBlank { args.optString("id") }.trim()
                val removed = store.deleteRoutine(target)
                if (removed) runtime.onMemoryStoreChanged?.invoke()
                LiveActionExecutionResult(
                    summaryLabel = if (removed) "Hapus rutinitas" else "Rutinitas tidak ditemukan",
                    responseJson = JSONObject()
                        .put("ok", removed)
                        .put("target", target)
                        .apply { if (!removed) put("error", "Rutinitas '$target' tidak ditemukan.") },
                )
            }
            "run", "execute" -> {
                if (runtime.isInsideRoutineExecution) {
                    return LiveActionExecutionResult(
                        summaryLabel = "Cegah rekursi rutinitas",
                        responseJson = JSONObject().put("ok", false).put("error", "Rutinitas tidak dapat memanggil jarvis_routine secara rekursif."),
                    )
                }
                val target = args.optString("name").ifBlank { args.optString("id") }.trim()
                val routine = store.findRoutine(target)
                    ?: return LiveActionExecutionResult(
                        summaryLabel = "Rutinitas tidak ditemukan",
                        responseJson = JSONObject().put("ok", false).put("error", "Rutinitas '$target' belum tersimpan."),
                    )
                val confirmSensitive = snapshot?.confirmSensitiveActions ?: true
                val resultsArr = JSONArray()
                var completedCount = 0
                var failedReason: String? = null
                for ((idx, step) in routine.steps.take(LiveConfigRegistry.tuning.maxRoutineSteps).withIndex()) {
                    val canonical = LiveToolRegistry.resolve(step.tool)?.name ?: step.tool.trim()
                    if (canonical == "jarvis_routine") {
                        failedReason = "Langkah #$idx memakai jarvis_routine rekursif (diblokir)."
                        break
                    }
                    val stepArgsObj = runCatching {
                        if (step.argsJson.isBlank()) JSONObject() else JSONObject(step.argsJson)
                    }.getOrDefault(JSONObject())
                    val fgPkg = runtime.foregroundPackageProvider?.invoke().orEmpty()
                    if (LivePrivacyGuard.requiresUserApproval(canonical, stepArgsObj, fgPkg, confirmSensitive)) {
                        failedReason = "Langkah #${idx + 1} ($canonical) memerlukan konfirmasi privasi interaktif dan tidak dijalankan otomatis di dalam rutinitas."
                        break
                    }
                    val res = executeStepFn(canonical, stepArgsObj.toString())
                    val stepOk = res.responseJson.optBoolean("ok", false)
                    resultsArr.put(
                        JSONObject()
                            .put("step", idx + 1)
                            .put("tool", canonical)
                            .put("ok", stepOk)
                            .put("summary", res.summaryLabel),
                    )
                    if (!stepOk) {
                        failedReason = res.responseJson.optString("error").ifBlank { res.summaryLabel }
                        break
                    }
                    completedCount += 1
                    runtime.settleDelayFn(LiveConfigRegistry.tuning.subAgentStepSettleMs)
                }
                val allOk = failedReason == null
                LiveActionExecutionResult(
                    summaryLabel = if (allOk) "Rutinitas ${routine.name} selesai" else "Rutinitas berhenti di langkah ${completedCount + 1}",
                    responseJson = JSONObject()
                        .put("ok", allOk)
                        .put("routineName", routine.name)
                        .put("stepsCompleted", completedCount)
                        .put("totalSteps", routine.steps.size)
                        .put("results", resultsArr)
                        .apply { if (failedReason != null) put("error", failedReason) },
                )
            }
            else -> LiveActionExecutionResult(
                summaryLabel = "Aksi rutinitas tidak valid",
                responseJson = JSONObject().put("ok", false).put("error", "Gunakan action: save, list, run, atau delete."),
            )
        }
    }

    internal fun parseRoutineSteps(rawJson: String): List<JarvisRoutineStep> {
        val cleaned = rawJson.trim()
        if (cleaned.isEmpty()) return emptyList()
        val arr = runCatching { JSONArray(cleaned) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<JarvisRoutineStep>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val rawTool = item.optString("tool").trim()
            if (rawTool.isEmpty()) continue
            val canonical = LiveToolRegistry.resolve(rawTool)?.name ?: rawTool
            if (canonical == "jarvis_routine") continue
            val argsStr = when {
                item.optJSONObject("args") != null -> item.optJSONObject("args")!!.toString()
                item.optString("argsJson").isNotBlank() -> item.optString("argsJson")
                else -> "{}"
            }
            out.add(JarvisRoutineStep(tool = canonical, argsJson = argsStr))
            if (out.size >= LiveConfigRegistry.tuning.maxRoutineSteps) break
        }
        return out
    }

    internal fun parseJsonObjectFromLlm(raw: String?): JSONObject? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val stripped = clean
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val direct = runCatching { JSONObject(stripped) }.getOrNull()
        if (direct != null) return direct
        val start = stripped.indexOf('{')
        val end = stripped.lastIndexOf('}')
        if (start >= 0 && end > start) {
            return runCatching { JSONObject(stripped.substring(start, end + 1)) }.getOrNull()
        }
        return null
    }
}
