package com.adamstudio.workspace.harness.core

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.harness.tools.McpToolBinding
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.domain.HarnessSpecAuditGuard
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import com.adamstudio.workspace.harness.automation.syncWorkspaceWriteThroughToVm
import com.adamstudio.workspace.harness.guards.AgentDoomLoopTracker
import com.adamstudio.workspace.harness.guards.AgentWorkingScratchpad
import com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
import com.adamstudio.workspace.harness.guards.DoomLoopAction
import com.adamstudio.workspace.harness.guards.DoomLoopDecision
import com.adamstudio.workspace.harness.guards.GranularReadCacheHelper
import com.adamstudio.workspace.harness.guards.isActionAwareMutatingToolCall
import com.adamstudio.workspace.harness.subagent.GeminiSubAgentRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.coroutineContext

internal data class SegmentPrep(
    val fc: FunctionCallItem,
    val trace: ToolTraceItem,
    val startedAt: Long,
    val preDoom: DoomLoopDecision,
    val cacheKey: String,
    val cachedJson: JSONObject?,
)

internal data class RoundToolExecutionState(
    var currentWorkspace: VirtualWorkspace?,
    var clarificationEmitted: Boolean = false,
    var hitDoomLoopAbort: String? = null,
    var lastVerifyFailureHint: String? = null,
    var lastVerifyFailureSource: String? = null,
    var qaPairSeq: Int = 0,
    var qaCheckSeq: Int = 0,
)

internal object SegmentPartitioner {

    fun extractWorkerScopePaths(args: JSONObject): List<String> {
        val arr = args.optJSONArray("scopePaths") ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            WorkspaceEngine.normalizeWorkspacePath(arr.optString(it)).takeIf { p -> p.isNotBlank() }
        }
    }

    fun workerScopesOverlap(a: List<String>, b: List<String>): Boolean {
        if (a.isEmpty() || b.isEmpty()) return true
        return a.any { sa ->
            b.any { sb ->
                val na = sa.trimEnd('/')
                val nb = sb.trimEnd('/')
                na == nb || na.startsWith("$nb/") || nb.startsWith("$na/")
            }
        }
    }

    fun partition(
        calls: List<FunctionCallItem>,
        mcpBindings: List<McpToolBinding> = emptyList(),
    ): List<Pair<SegmentKind, List<FunctionCallItem>>> {
        val segments = mutableListOf<Pair<SegmentKind, List<FunctionCallItem>>>()
        for (fc in calls) {
            val isWorkerDelegate = fc.name == "delegate_subagent" &&
                fc.args.optString("role").equals("worker_implementer", ignoreCase = true)
            val isParallelRead = HarnessToolRegistry.isParallelizableReadOnlyToolCall(fc.name, fc.args, mcpBindings) && !isWorkerDelegate
            val lastSeg = segments.lastOrNull()
            when {
                isParallelRead && lastSeg != null && lastSeg.first == SegmentKind.READ_PARALLEL -> {
                    segments[segments.lastIndex] = SegmentKind.READ_PARALLEL to (lastSeg.second + fc)
                }
                isParallelRead -> {
                    segments.add(SegmentKind.READ_PARALLEL to listOf(fc))
                }
                isWorkerDelegate && lastSeg != null && lastSeg.first == SegmentKind.WORKER_PARALLEL -> {
                    val candidateScope = extractWorkerScopePaths(fc.args)
                    val overlapsExisting = lastSeg.second.any { prevFc ->
                        workerScopesOverlap(extractWorkerScopePaths(prevFc.args), candidateScope)
                    }
                    if (!overlapsExisting) {
                        segments[segments.lastIndex] = SegmentKind.WORKER_PARALLEL to (lastSeg.second + fc)
                    } else {
                        segments.add(SegmentKind.SEQUENTIAL to listOf(fc))
                    }
                }
                isWorkerDelegate -> {
                    segments.add(SegmentKind.WORKER_PARALLEL to listOf(fc))
                }
                else -> {
                    segments.add(SegmentKind.SEQUENTIAL to listOf(fc))
                }
            }
        }
        return segments
    }
}

internal suspend fun executeSegmentedToolCalls(
    runtime: HarnessRuntime,
    round: Int,
    runTag: String,
    calls: List<FunctionCallItem>,
    state: RoundToolExecutionState,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    mediaAttachments: List<Attachment> = emptyList(),
    settings: AppSettings,
    builderMode: BuilderMode,
    isEmergent: Boolean,
    daytonaActive: Boolean,
    activeModel: String,
    latestUserPrompt: String,
    isResumeTurn: Boolean,
    explicitResetRequested: Boolean,
    checkpointStore: WorkspaceCheckpointStore,
    syncCheckpointsToWorkspace: (VirtualWorkspace?) -> VirtualWorkspace?,
    readCache: HashMap<String, JSONObject>,
    doomLoopTracker: AgentDoomLoopTracker,
    scratchpad: AgentWorkingScratchpad,
    verificationTracker: BehavioralVerificationTracker,
    emitRunJournal: (Int) -> Unit,
    recordFinalizedSubUsage: (TokenUsage) -> Unit,
    remotionRenderCacheDir: File?,
    offlineTtsFallback: (suspend (String) -> ByteArray?)?,
    callbacks: GeminiStreamCallbacks,
    mcpConnectors: List<McpConnectorConfig> = emptyList(),
    mcpToolBindings: List<McpToolBinding> = emptyList(),
    onRequestMcpApproval: (suspend (McpPendingApproval) -> Boolean)? = null,
): JSONArray {
    val responseParts = JSONArray()
    val allowReanimateShellOverride = builderMode == BuilderMode.REANIMATE &&
        isReanimateShellOverrideRequested(latestUserPrompt)
    var pendingVmSync = false
    var pendingSyncWarning: String? = null

    suspend fun flushPendingVmSyncIfNeeded(): String? {
        if (!pendingVmSync || !isEmergent || !daytonaActive) return null
        val wsNow = state.currentWorkspace ?: return null
        pendingVmSync = false
        callbacks.onStatus("Menyinkronkan perubahan ke Daytona VM…")
        val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
            runtime = runtime,
            ws = wsNow,
            settings = settings,
            onStatus = { callbacks.onStatus(it) },
        )
        val syncedCp = syncCheckpointsToWorkspace(syncedWs) ?: syncedWs
        state.currentWorkspace = syncedCp
        callbacks.onWorkspaceChanged(syncedCp)
        if (!vmWarn.isNullOrBlank()) {
            callbacks.onStatus("Peringatan sync VM tertunda: $vmWarn")
            pendingSyncWarning = vmWarn
        }
        return vmWarn
    }

    fun buildResultJsonWithPendingSyncWarn(raw: JSONObject, isCachedInstance: Boolean): JSONObject {
        val warn = pendingSyncWarning ?: return raw
        pendingSyncWarning = null
        val target = if (isCachedInstance) JSONObject(raw.toString()) else raw
        if (!target.has("vmSyncWarning")) {
            target.put("vmSyncWarning", warn)
        }
        return target
    }

    fun appendSkippedClarificationCalls(skippedCalls: List<FunctionCallItem>) {
        for (fc in skippedCalls) {
            val skippedJson = JSONObject()
                .put("ok", false)
                .put("skipped", true)
                .put("summary", "Dilewati karena klarifikasi sudah dikirim")
            callbacks.onToolEvent(
                ToolTraceItem(
                    id = StudioFormatUtils.generateId(),
                    name = fc.name,
                    argsSummary = HarnessToolRegistry.summarizeArgs(fc.name, fc.args, mcpToolBindings),
                    status = "done",
                    resultSummary = "Dilewati setelah klarifikasi",
                    durationMs = 0L,
                ),
            )
            responseParts.put(
                JSONObject().put(
                    "functionResponse",
                    JSONObject()
                        .put("name", fc.name)
                        .put("response", JSONObject().put("result", skippedJson)),
                ),
            )
        }
    }

    val segments = SegmentPartitioner.partition(calls, mcpToolBindings)

    for ((segKind, segCalls) in segments) {
        coroutineContext.ensureActive()
        if (state.clarificationEmitted) {
            appendSkippedClarificationCalls(segCalls)
            continue
        }

        if (segKind == SegmentKind.READ_PARALLEL && segCalls.size >= 2) {
            if (segCalls.any { HarnessToolRegistry.requiresFreshVmBeforeExecution(it.name, it.args) }) {
                flushPendingVmSyncIfNeeded()
            }
            val wsSnapshot = state.currentWorkspace
            val prepItems = segCalls.map { fc ->
                val toolId = StudioFormatUtils.generateId()
                val startedAt = System.currentTimeMillis()
                val initialTrace = ToolTraceItem(
                    id = toolId,
                    name = fc.name,
                    argsSummary = HarnessToolRegistry.summarizeArgs(fc.name, fc.args, mcpToolBindings),
                    status = "running",
                    startedAt = startedAt,
                )
                callbacks.onToolEvent(initialTrace)
                val priorAbort = state.hitDoomLoopAbort
                val preDoom = if (priorAbort != null) {
                    DoomLoopDecision(DoomLoopAction.ABORT, priorAbort)
                } else {
                    doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
                }
                val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
                val cachedJson = if (preDoom.action == DoomLoopAction.ALLOW && HarnessToolRegistry.isCacheableReadOnlyTool(fc.name, fc.args)) {
                    readCache[cacheKey]
                } else {
                    null
                }
                SegmentPrep(fc, initialTrace, startedAt, preDoom, cacheKey, cachedJson)
            }

            val batchOutputs: List<AgentToolResult> = coroutineScope {
                prepItems.map { item ->
                    async(Dispatchers.IO) {
                        when (item.preDoom.action) {
                            DoomLoopAction.ABORT -> AgentToolResult(
                                false,
                                JSONObject()
                                    .put("ok", false)
                                    .put("doomLoopAborted", true)
                                    .put("error", item.preDoom.reason)
                                    .put("summary", "Doom-loop dihentikan"),
                            )
                            DoomLoopAction.FORCE_PIVOT -> {
                                callbacks.onStatus("Mencegah pengulangan identik pada `${item.fc.name}`…")
                                AgentToolResult(
                                    false,
                                    JSONObject()
                                        .put("ok", false)
                                        .put("doomLoopBlocked", true)
                                        .put("error", item.preDoom.reason)
                                        .put("summary", "Wajib ubah pendekatan"),
                                )
                            }
                            DoomLoopAction.ALLOW -> {
                                if (item.cachedJson != null) {
                                    AgentToolResult(true, item.cachedJson)
                                } else {
                                    HarnessToolRegistry.executeTool(
                                        name = item.fc.name,
                                        args = item.fc.args,
                                        ctx = HarnessToolContext(
                                            runtime = runtime,
                                            workspace = wsSnapshot,
                                            githubProject = githubProject,
                                            attachmentFiles = attachmentFiles,
                                            mediaAttachments = mediaAttachments,
                                            settings = settings,
                                            latestUserPrompt = latestUserPrompt,
                                            isResumeTurn = isResumeTurn,
                                            explicitResetRequested = explicitResetRequested,
                                            qaComparisonGroupOverride = null,
                                            preferredModel = activeModel,
                                            checkpointStore = checkpointStore,
                                            vmBuildPassed = verificationTracker.vmBuildPassedInRun,
                                            builderMode = builderMode,
                                            allowReanimateShellOverride = allowReanimateShellOverride,
                                            onUsage = recordFinalizedSubUsage,
                                            onWorkspaceUpdate = { /* Read-only batch never mutates workspace */ },
                                            onClarification = {},
                                            onPlan = {},
                                            onStatus = { msg -> callbacks.onStatus(msg) },
                                            onToolEvent = { subTrace -> callbacks.onToolEvent(subTrace) },
                                            mcpConnectors = mcpConnectors,
                                            mcpToolBindings = mcpToolBindings,
                                            onRequestMcpApproval = onRequestMcpApproval,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
            coroutineContext.ensureActive()

            prepItems.forEachIndexed { idx, item ->
                val fc = item.fc
                val execOutput = batchOutputs[idx]
                if (item.preDoom.action == DoomLoopAction.ABORT && state.hitDoomLoopAbort == null) {
                    state.hitDoomLoopAbort = item.preDoom.reason
                } else if (item.preDoom.action == DoomLoopAction.ALLOW) {
                    val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOutput.ok)
                    if (postDoom.action == DoomLoopAction.FORCE_PIVOT) {
                        execOutput.json.put("harnessWarning", postDoom.reason)
                        callbacks.onStatus("Mencegah pengulangan gagal — mengarahkan agent ganti strategi…")
                    } else if (postDoom.action == DoomLoopAction.ABORT) {
                        execOutput.json.put("harnessWarning", postDoom.reason)
                        state.hitDoomLoopAbort = postDoom.reason
                    }
                }

                if (HarnessToolRegistry.isCacheableReadOnlyTool(fc.name, fc.args) && execOutput.ok) {
                    readCache[item.cacheKey] = execOutput.json
                }
                scratchpad.recordToolOutcome(fc.name, fc.args, execOutput, state.currentWorkspace)
                verificationTracker.recordToolOutcome(fc.name, fc.args, execOutput, DEFAULT_MUTATING_TOOLS)
                if (fc.name == "workspace_self_review" || fc.name == "workspace_verify_project") {
                    updateVerifyFailureHintAfterTool(state, fc.name, fc.args, execOutput, verificationTracker)
                }
                emitRunJournal(round)

                val duration = System.currentTimeMillis() - item.startedAt
                val summaryText = execOutput.json.optString("summary")
                    .ifBlank { if (execOutput.ok) "Selesai" else execOutput.json.optString("error", "Gagal") }
                callbacks.onToolEvent(
                    item.trace.copy(
                        status = if (execOutput.ok) "done" else "error",
                        resultSummary = summaryText.take(140),
                        durationMs = duration,
                    ),
                )

                val resultForModel = buildResultJsonWithPendingSyncWarn(
                    raw = execOutput.json,
                    isCachedInstance = item.cachedJson != null,
                )
                responseParts.put(
                    JSONObject().put(
                        "functionResponse",
                        JSONObject()
                            .put("name", fc.name)
                            .put("response", JSONObject().put("result", resultForModel)),
                    ),
                )
            }
            continue
        }

        if (segKind == SegmentKind.WORKER_PARALLEL && segCalls.size >= 2) {
            flushPendingVmSyncIfNeeded()
            val wsSnapshot = state.currentWorkspace
            val prepItems = segCalls.map { fc ->
                val toolId = StudioFormatUtils.generateId()
                val startedAt = System.currentTimeMillis()
                val initialTrace = ToolTraceItem(
                    id = toolId,
                    name = fc.name,
                    argsSummary = HarnessToolRegistry.summarizeArgs(fc.name, fc.args, mcpToolBindings),
                    status = "running",
                    startedAt = startedAt,
                )
                callbacks.onToolEvent(initialTrace)
                val priorAbort = state.hitDoomLoopAbort
                val preDoom = if (priorAbort != null) {
                    DoomLoopDecision(DoomLoopAction.ABORT, priorAbort)
                } else {
                    doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
                }
                val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
                SegmentPrep(fc, initialTrace, startedAt, preDoom, cacheKey, null)
            }

            val workerWsOutputs = arrayOfNulls<VirtualWorkspace>(prepItems.size)
            val batchOutputs: List<AgentToolResult> = coroutineScope {
                prepItems.mapIndexed { idx, item ->
                    async(Dispatchers.IO) {
                        when (item.preDoom.action) {
                            DoomLoopAction.ABORT -> AgentToolResult(
                                false,
                                JSONObject()
                                    .put("ok", false)
                                    .put("doomLoopAborted", true)
                                    .put("error", item.preDoom.reason)
                                    .put("summary", "Doom-loop dihentikan"),
                            )
                            DoomLoopAction.FORCE_PIVOT -> {
                                callbacks.onStatus("Mencegah pengulangan identik pada `${item.fc.name}`…")
                                AgentToolResult(
                                    false,
                                    JSONObject()
                                        .put("ok", false)
                                        .put("doomLoopBlocked", true)
                                        .put("error", item.preDoom.reason)
                                        .put("summary", "Wajib ubah pendekatan"),
                                )
                            }
                            DoomLoopAction.ALLOW -> HarnessToolRegistry.executeTool(
                                name = item.fc.name,
                                args = item.fc.args,
                                ctx = HarnessToolContext(
                                    runtime = runtime,
                                    workspace = wsSnapshot,
                                    githubProject = githubProject,
                                    attachmentFiles = attachmentFiles,
                                    mediaAttachments = mediaAttachments,
                                    settings = settings,
                                    latestUserPrompt = latestUserPrompt,
                                    isResumeTurn = isResumeTurn,
                                    explicitResetRequested = explicitResetRequested,
                                    qaComparisonGroupOverride = null,
                                    preferredModel = activeModel,
                                    checkpointStore = checkpointStore,
                                    vmBuildPassed = verificationTracker.vmBuildPassedInRun,
                                    isParallelWorker = true,
                                    builderMode = builderMode,
                                    allowReanimateShellOverride = allowReanimateShellOverride,
                                    mcpConnectors = mcpConnectors,
                                    mcpToolBindings = mcpToolBindings,
                                    onRequestMcpApproval = onRequestMcpApproval,
                                    onUsage = recordFinalizedSubUsage,
                                    onWorkspaceUpdate = { nextWs -> workerWsOutputs[idx] = nextWs },
                                    onClarification = {},
                                    onPlan = {},
                                    onStatus = { msg -> callbacks.onStatus(msg) },
                                    onToolEvent = { subTrace -> callbacks.onToolEvent(subTrace) },
                                ),
                            )
                        }
                    }
                }.awaitAll()
            }
            coroutineContext.ensureActive()

            var mergedWs = state.currentWorkspace
            var anyWorkerMutated = false
            var anyWorkerRevertedOnVm = false
            prepItems.forEachIndexed { idx, item ->
                val fc = item.fc
                val execOutput = batchOutputs[idx]
                val wWs = workerWsOutputs[idx]
                if (execOutput.ok && wWs != null && mergedWs != null) {
                    val stagedArr = execOutput.json.optJSONArray("stagedFiles")
                    if (stagedArr != null && stagedArr.length() > 0) {
                        for (sIdx in 0 until stagedArr.length()) {
                            val p = WorkspaceEngine.normalizeWorkspacePath(stagedArr.optString(sIdx))
                            if (p.isBlank()) continue
                            val updatedFile = wWs.files[p]
                            if (updatedFile != null) {
                                mergedWs = WorkspaceEngine.upsertWorkspaceFile(mergedWs!!, p, updatedFile.content)
                                anyWorkerMutated = true
                            } else if (p in wWs.deletedPaths) {
                                mergedWs = WorkspaceEngine.removeWorkspaceFile(mergedWs!!, p)
                                anyWorkerMutated = true
                            }
                        }
                    } else if (execOutput.json.optBoolean("workspaceUpdated", false)) {
                        val scopePaths = SegmentPartitioner.extractWorkerScopePaths(fc.args)
                        wWs.files.forEach { (p, wf) ->
                            if (scopePaths.isEmpty() || GeminiSubAgentRunner.isPathWithinScope(p, scopePaths)) {
                                if (mergedWs?.files?.get(p)?.content != wf.content) {
                                    mergedWs = WorkspaceEngine.upsertWorkspaceFile(mergedWs!!, p, wf.content)
                                    anyWorkerMutated = true
                                }
                            }
                        }
                    }
                }

                if (item.preDoom.action == DoomLoopAction.ABORT && state.hitDoomLoopAbort == null) {
                    state.hitDoomLoopAbort = item.preDoom.reason
                } else if (item.preDoom.action == DoomLoopAction.ALLOW) {
                    val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOutput.ok)
                    if (postDoom.action == DoomLoopAction.FORCE_PIVOT) {
                        execOutput.json.put("harnessWarning", postDoom.reason)
                    } else if (postDoom.action == DoomLoopAction.ABORT) {
                        execOutput.json.put("harnessWarning", postDoom.reason)
                        state.hitDoomLoopAbort = postDoom.reason
                    }
                }

                if (execOutput.ok && (execOutput.json.optInt("stagedFileCount", 0) > 0 || execOutput.json.optBoolean("workspaceUpdated", false))) {
                    val mutatedPaths = GranularReadCacheHelper.extractMutatedPaths(fc.name, fc.args, execOutput)
                    GranularReadCacheHelper.invalidate(readCache, mutatedPaths)
                }

                scratchpad.recordToolOutcome(fc.name, fc.args, execOutput, mergedWs)
                if (builderMode == BuilderMode.HARNESS_BUILDER) {
                    verificationTracker.refreshHarnessWebUi(
                        HarnessSpecAuditGuard.hasDetectedWebUi(
                            files = mergedWs?.files.orEmpty(),
                            vmFileTree = mergedWs?.vmFileTree.orEmpty(),
                            userPrompt = latestUserPrompt,
                        ),
                    )
                }
                verificationTracker.recordToolOutcome(fc.name, fc.args, execOutput, DEFAULT_MUTATING_TOOLS)
                emitRunJournal(round)

                val duration = System.currentTimeMillis() - item.startedAt
                val summaryText = execOutput.json.optString("summary")
                    .ifBlank { if (execOutput.ok) "Selesai" else execOutput.json.optString("error", "Gagal") }
                callbacks.onToolEvent(
                    item.trace.copy(
                        status = if (execOutput.ok) "done" else "error",
                        resultSummary = summaryText.take(140),
                        durationMs = duration,
                    ),
                )

                if (execOutput.json.optBoolean("revertedOutOfScopeOnVm", false)) {
                    anyWorkerRevertedOnVm = true
                }
                val resultForModel = buildResultJsonWithPendingSyncWarn(
                    raw = execOutput.json,
                    isCachedInstance = false,
                )
                responseParts.put(
                    JSONObject().put(
                        "functionResponse",
                        JSONObject()
                            .put("name", fc.name)
                            .put("response", JSONObject().put("result", resultForModel)),
                    ),
                )
            }
            val revertTargetWs = mergedWs
            if (anyWorkerRevertedOnVm && revertTargetWs != null) {
                revertTargetWs.daytonaSandboxId?.takeIf { it.isNotBlank() }?.let { runtime.daytonaClient.syncedFileHashes.remove(it) }
                mergedWs = revertTargetWs.copy(vmBacked = false)
            }
            val updatedWs = mergedWs
            if ((anyWorkerMutated || anyWorkerRevertedOnVm) && updatedWs != null) {
                val syncedCp = syncCheckpointsToWorkspace(updatedWs) ?: updatedWs
                state.currentWorkspace = syncedCp
                callbacks.onWorkspaceChanged(syncedCp)
                pendingVmSync = true
            }
            continue
        }

        for (fc in segCalls) {
            coroutineContext.ensureActive()
            if (state.clarificationEmitted) {
                appendSkippedClarificationCalls(listOf(fc))
                continue
            }
            if (HarnessToolRegistry.requiresFreshVmBeforeExecution(fc.name, fc.args)) {
                flushPendingVmSyncIfNeeded()
            }
            val toolId = StudioFormatUtils.generateId()
            val argsSummary = HarnessToolRegistry.summarizeArgs(fc.name, fc.args, mcpToolBindings)
            var trace = ToolTraceItem(
                id = toolId,
                name = fc.name,
                argsSummary = argsSummary,
                status = "running",
                startedAt = System.currentTimeMillis(),
            )
            callbacks.onToolEvent(trace)

            val prevFilesSnapshot = when (fc.name) {
                "workspace_write_file", "workspace_patch_file" -> {
                    val singlePath = WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                    if (singlePath.isNotBlank()) mapOf(singlePath to state.currentWorkspace?.files?.get(singlePath)?.content) else emptyMap()
                }
                "workspace_write_files", "workspace_patch_files" -> {
                    val singlePath = WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                    val arr = fc.args.optJSONArray("files")
                    buildMap {
                        if (singlePath.isNotBlank()) {
                            put(singlePath, state.currentWorkspace?.files?.get(singlePath)?.content)
                        }
                        if (arr != null) {
                            for (i in 0 until minOf(arr.length(), 16)) {
                                val p = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
                                if (p.isNotBlank()) put(p, state.currentWorkspace?.files?.get(p)?.content)
                            }
                        }
                    }
                }
                else -> emptyMap()
            }

            val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
            val startedAt = System.currentTimeMillis()
            val qaGroupOverride = if (fc.name == "sandbox_capture_screenshot" && fc.args.optString("comparisonGroup").isBlank()) {
                val phase = fc.args.optString("phase", "check").trim().lowercase().ifBlank { "check" }
                val proj = state.currentWorkspace?.projectId?.takeIf { it.isNotBlank() } ?: "app"
                when (phase) {
                    "before" -> {
                        state.qaPairSeq += 1
                        "qa-$proj-$runTag-r${state.qaPairSeq}"
                    }
                    "after" -> {
                        val roundNo = state.qaPairSeq.coerceAtLeast(1)
                        "qa-$proj-$runTag-r$roundNo"
                    }
                    else -> {
                        state.qaCheckSeq += 1
                        "qa-$proj-$runTag-chk${state.qaCheckSeq}"
                    }
                }
            } else {
                null
            }
            val priorAbort = state.hitDoomLoopAbort
            val preDoom = if (priorAbort != null) {
                DoomLoopDecision(DoomLoopAction.ABORT, priorAbort)
            } else {
                doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
            }
            val isCacheableRead = HarnessToolRegistry.isCacheableReadOnlyTool(fc.name, fc.args)
            val shouldDeferVmSync = isEmergent && daytonaActive && HarnessToolRegistry.isDeferrableVmSync(fc.name, fc.args)

            val execOutput: AgentToolResult = when (preDoom.action) {
                DoomLoopAction.ABORT -> {
                    if (state.hitDoomLoopAbort == null) state.hitDoomLoopAbort = preDoom.reason
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("doomLoopAborted", true)
                            .put("error", preDoom.reason)
                            .put("summary", "Doom-loop dihentikan"),
                    )
                }
                DoomLoopAction.FORCE_PIVOT -> {
                    callbacks.onStatus("Mencegah pengulangan identik pada `${fc.name}`…")
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("doomLoopBlocked", true)
                            .put("error", preDoom.reason)
                            .put("summary", "Wajib ubah pendekatan"),
                    )
                }
                DoomLoopAction.ALLOW -> {
                    if (isCacheableRead && readCache.containsKey(cacheKey)) {
                        AgentToolResult(true, readCache[cacheKey]!!)
                    } else {
                        HarnessToolRegistry.executeTool(
                            name = fc.name,
                            args = fc.args,
                            ctx = HarnessToolContext(
                                runtime = runtime,
                                workspace = state.currentWorkspace,
                                githubProject = githubProject,
                                attachmentFiles = attachmentFiles,
                                mediaAttachments = mediaAttachments,
                                settings = settings,
                                latestUserPrompt = latestUserPrompt,
                                isResumeTurn = isResumeTurn,
                                explicitResetRequested = explicitResetRequested,
                                qaComparisonGroupOverride = qaGroupOverride,
                                preferredModel = activeModel,
                                checkpointStore = checkpointStore,
                                vmBuildPassed = verificationTracker.vmBuildPassedInRun,
                                deferVmSync = shouldDeferVmSync,
                                builderMode = builderMode,
                                allowReanimateShellOverride = allowReanimateShellOverride,
                                renderCacheDir = remotionRenderCacheDir,
                                offlineTtsFallback = offlineTtsFallback,
                                mcpConnectors = mcpConnectors,
                                mcpToolBindings = mcpToolBindings,
                                onRequestMcpApproval = onRequestMcpApproval,
                                onMediaFileGenerated = { mime, filePath, fileName, badge, viewport, group, qaRoundLabel, qaMetricsSummary ->
                                    callbacks.onGeneratedMediaFile(
                                        mimeType = mime,
                                        filePath = filePath,
                                        fileName = fileName,
                                        badgeLabel = badge,
                                        viewport = viewport,
                                        comparisonGroup = group,
                                        qaRoundLabel = qaRoundLabel,
                                        qaMetricsSummary = qaMetricsSummary,
                                    )
                                },
                                onUsage = recordFinalizedSubUsage,
                                onWorkspaceUpdate = { nextWs ->
                                    val synced = syncCheckpointsToWorkspace(nextWs) ?: nextWs
                                    state.currentWorkspace = synced
                                    callbacks.onWorkspaceChanged(synced)
                                },
                                onClarification = { clar ->
                                    state.clarificationEmitted = true
                                    callbacks.onClarification(clar)
                                },
                                onPlan = { plan ->
                                    callbacks.onPlan(plan)
                                },
                                onScreenshotCaptured = { mime, b64, fileName, badge, viewport, group ->
                                    callbacks.onGeneratedImage(
                                        mimeType = mime,
                                        base64Data = b64,
                                        fileName = fileName,
                                        badgeLabel = badge,
                                        viewport = viewport,
                                        comparisonGroup = group,
                                    )
                                },
                                onScreenshotCapturedWithMeta = { mime, b64, fileName, badge, viewport, group, qaRoute, qaTarget, qaRoundLabel, qaMetricsSummary ->
                                    callbacks.onGeneratedImage(
                                        mimeType = mime,
                                        base64Data = b64,
                                        fileName = fileName,
                                        badgeLabel = badge,
                                        viewport = viewport,
                                        comparisonGroup = group,
                                        qaRoute = qaRoute,
                                        qaTarget = qaTarget,
                                        qaRoundLabel = qaRoundLabel,
                                        qaMetricsSummary = qaMetricsSummary,
                                    )
                                },
                                onStatus = { msg -> callbacks.onStatus(msg) },
                                onToolEvent = { subTrace -> callbacks.onToolEvent(subTrace) },
                            ),
                        )
                    }
                }
            }
            coroutineContext.ensureActive()

            if (execOutput.json.optBoolean("vmSyncDeferred", false) ||
                execOutput.json.optBoolean("revertedOutOfScopeOnVm", false)
            ) {
                pendingVmSync = true
            }

            if (fc.name in setOf("workspace_snapshot", "workspace_checkpoint", "workspace_verify_project", "workspace_rollback", "workspace_init_project", "sandbox_clone_github")) {
                val synced = syncCheckpointsToWorkspace(state.currentWorkspace)
                if (synced != null && synced != state.currentWorkspace) {
                    state.currentWorkspace = synced
                    callbacks.onWorkspaceChanged(synced)
                }
            }

            if (preDoom.action == DoomLoopAction.ALLOW) {
                val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOutput.ok)
                if (postDoom.action == DoomLoopAction.FORCE_PIVOT) {
                    execOutput.json.put("harnessWarning", postDoom.reason)
                    callbacks.onStatus("Mencegah pengulangan gagal — mengarahkan agent ganti strategi…")
                } else if (postDoom.action == DoomLoopAction.ABORT) {
                    execOutput.json.put("harnessWarning", postDoom.reason)
                    state.hitDoomLoopAbort = postDoom.reason
                }
            }

            scratchpad.recordToolOutcome(fc.name, fc.args, execOutput, state.currentWorkspace)
            if (builderMode == BuilderMode.HARNESS_BUILDER) {
                val wsNow = state.currentWorkspace
                verificationTracker.refreshHarnessWebUi(
                    HarnessSpecAuditGuard.hasDetectedWebUi(
                        files = wsNow?.files.orEmpty(),
                        vmFileTree = wsNow?.vmFileTree.orEmpty(),
                        userPrompt = latestUserPrompt,
                    ),
                )
            }
            verificationTracker.recordToolOutcome(fc.name, fc.args, execOutput, DEFAULT_MUTATING_TOOLS)
            updateVerifyFailureHintAfterTool(state, fc.name, fc.args, execOutput, verificationTracker)
            emitRunJournal(round)

            if (isCacheableRead && execOutput.ok) {
                readCache[cacheKey] = execOutput.json
            }
            val subAgentStaged = fc.name == "delegate_subagent" && (
                execOutput.json.optInt("stagedFileCount", 0) > 0 ||
                    execOutput.json.optBoolean("workspaceUpdated", false)
                )
            val isDynamicMutating = isActionAwareMutatingToolCall(fc.name, fc.args, DEFAULT_MUTATING_TOOLS)
            if (isDynamicMutating || fc.name in setOf("project_memory", "project_memory_update", "generate_web_asset", "generate_remotion_audio", "sandbox_e2e_verify", "sandbox_server", "sandbox_process_control", "sandbox_start_preview") || subAgentStaged) {
                val mutatedPaths = GranularReadCacheHelper.extractMutatedPaths(fc.name, fc.args, execOutput)
                GranularReadCacheHelper.invalidate(readCache, mutatedPaths)
            }

            var diffLinesAgg: List<String>? = null
            var diffAddedAgg = 0
            var diffRemovedAgg = 0
            if (execOutput.ok && prevFilesSnapshot.isNotEmpty()) {
                val combinedDiff = mutableListOf<String>()
                for ((p, prevContent) in prevFilesSnapshot) {
                    val nextContent = state.currentWorkspace?.files?.get(p)?.content
                    if (nextContent != null && nextContent != prevContent) {
                        val d = WorkspaceGitEngine.generateUnifiedFileDiff(
                            path = p,
                            originalText = prevContent.orEmpty(),
                            modifiedText = nextContent,
                            status = if (prevContent == null) "added" else "modified",
                            maxDisplayLines = if (prevFilesSnapshot.size > 1) 24 else 70,
                        )
                        diffAddedAgg += d.addedLines
                        diffRemovedAgg += d.removedLines
                        if (combinedDiff.size < 72 && d.diffLines.isNotEmpty()) {
                            combinedDiff.addAll(d.diffLines.take(72 - combinedDiff.size))
                        }
                    }
                }
                if (combinedDiff.isNotEmpty()) diffLinesAgg = combinedDiff
            }

            val duration = System.currentTimeMillis() - startedAt
            val summaryText = execOutput.json.optString("summary")
                .ifBlank { if (execOutput.ok) "Selesai" else execOutput.json.optString("error", "Gagal") }
            trace = trace.copy(
                status = if (execOutput.ok) "done" else "error",
                resultSummary = summaryText.take(140),
                durationMs = duration,
                diffLines = diffLinesAgg,
                diffAdded = diffAddedAgg,
                diffRemoved = diffRemovedAgg,
            )
            callbacks.onToolEvent(trace)

            val usedCacheHit = preDoom.action == DoomLoopAction.ALLOW && isCacheableRead && readCache.containsKey(cacheKey)
            val resultForModel = buildResultJsonWithPendingSyncWarn(
                raw = execOutput.json,
                isCachedInstance = usedCacheHit,
            )
            responseParts.put(
                JSONObject().put(
                    "functionResponse",
                    JSONObject()
                        .put("name", fc.name)
                        .put("response", JSONObject().put("result", resultForModel)),
                ),
            )
            execOutput.multimodalImages.forEach { img ->
                responseParts.put(JSONObject().put("text", img.caption))
                responseParts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", img.mimeType)
                            .put("data", img.base64Data),
                    ),
                )
            }
        }
    }

    val endFlushWarn = flushPendingVmSyncIfNeeded() ?: pendingSyncWarning
    pendingSyncWarning = null
    if (!endFlushWarn.isNullOrBlank()) {
        var attached = false
        for (i in responseParts.length() - 1 downTo 0) {
            val resObj = responseParts.optJSONObject(i)
                ?.optJSONObject("functionResponse")
                ?.optJSONObject("response")
                ?.optJSONObject("result")
            if (resObj != null && !resObj.has("vmSyncWarning")) {
                val copy = JSONObject(resObj.toString()).put("vmSyncWarning", endFlushWarn)
                responseParts.optJSONObject(i)
                    ?.optJSONObject("functionResponse")
                    ?.optJSONObject("response")
                    ?.put("result", copy)
                attached = true
                break
            }
        }
        if (!attached) {
            responseParts.put(
                JSONObject().put(
                    "text",
                    "[HARNESS WARNING] Sinkronisasi file tertunda ke Daytona VM gagal: $endFlushWarn. File di VM mungkin belum terbaru.",
                ),
            )
        }
    }
    return responseParts
}

private fun updateVerifyFailureHintAfterTool(
    state: RoundToolExecutionState,
    toolName: String,
    args: JSONObject,
    execOutput: AgentToolResult,
    verificationTracker: BehavioralVerificationTracker,
) {
    if (toolName !in setOf("workspace_self_review", "workspace_verify_project", "sandbox_check_project", "sandbox_e2e_verify")) {
        return
    }
    val ct = args.optString("checkType", "all").trim().lowercase()
    val isStaticOnly = toolName == "workspace_self_review" || (toolName == "workspace_verify_project" && ct == "static")
    val isFullScope = args.optString("command").isBlank() &&
        args.optString("subdir").trim().replace('\\', '/').trimEnd('/').let { it.isEmpty() || it == "." }
    val verifyBlockers = if (toolName == "workspace_self_review" || toolName == "workspace_verify_project") {
        val arr = if (isStaticOnly) {
            execOutput.json.optJSONArray("blockers")
        } else {
            execOutput.json.optJSONObject("selfReview")?.optJSONArray("blockers")
                ?: execOutput.json.optJSONArray("selfReviewBlockers")
        }
        buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotBlank()) add(item)
                    if (size >= 2) break
                }
            }
        }
    } else {
        emptyList()
    }
    val currentSource = state.lastVerifyFailureSource ?: when {
        state.lastVerifyFailureHint?.startsWith("Self-review blocker:") == true -> "self_review"
        else -> null
    }
    if ((execOutput.ok || isStaticOnly) && verifyBlockers.isNotEmpty()) {
        state.lastVerifyFailureHint = "Self-review blocker: ${verifyBlockers.joinToString("; ")}".take(200)
        state.lastVerifyFailureSource = "self_review"
        return
    }
    if (!execOutput.ok) {
        if (!isStaticOnly) {
            state.lastVerifyFailureHint = execOutput.json.optString("summary")
                .ifBlank { execOutput.json.optString("error") }
                .take(200)
                .takeIf { it.isNotBlank() }
            state.lastVerifyFailureSource = when {
                toolName == "sandbox_e2e_verify" -> "e2e"
                ct == "test" || ct == "typecheck" || ct == "lint" -> ct
                else -> "build"
            }
        }
        return
    }
    // execOutput.ok == true && verifyBlockers.isEmpty()
    if (toolName == "sandbox_e2e_verify") {
        val e2eClean = verificationTracker.e2ePassedInRun &&
            (!execOutput.json.optBoolean("browserRan", true) || verificationTracker.browserQaPassedInRun)
        if (!e2eClean) {
            val issueSummary = verificationTracker.lastE2eDomIssuesInRun.takeIf { it.isNotEmpty() }
                ?.let { "E2E issues: ${it.joinToString(", ")}".take(200) }
            if (currentSource == null || currentSource == "e2e") {
                if (issueSummary != null) {
                    state.lastVerifyFailureHint = issueSummary
                    state.lastVerifyFailureSource = "e2e"
                }
            }
            return
        }
    }
    val resolvedSelfReview = (toolName == "workspace_self_review") ||
        (toolName == "workspace_verify_project" && (ct == "static" || ct == "all" || ct.isEmpty()))
    val resolvedBuild = toolName in setOf("workspace_verify_project", "sandbox_check_project") &&
        ct in setOf("all", "build", "") &&
        isFullScope &&
        verificationTracker.staticOrBuildVerified
    val resolvedTypecheckOrLint = toolName in setOf("workspace_verify_project", "sandbox_check_project") &&
        (ct == currentSource || (ct in setOf("all", "") && isFullScope))
    val shouldClearHint = when (currentSource) {
        null -> false
        "self_review" -> resolvedSelfReview
        "build" -> resolvedBuild
        "typecheck", "lint" -> resolvedTypecheckOrLint
        "test" -> toolName in setOf("workspace_verify_project", "sandbox_check_project") && ct == "test" && isFullScope
        "e2e" -> toolName == "sandbox_e2e_verify"
        else -> resolvedBuild
    }
    if (shouldClearHint) {
        state.lastVerifyFailureHint = null
        state.lastVerifyFailureSource = null
    }
}

