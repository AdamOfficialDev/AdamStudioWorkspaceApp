package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.EmergentPlanTask
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.automation.buildActivePlanSystemSection as buildActivePlanSystemSectionImpl
import com.adamstudio.workspace.harness.automation.buildPolyglotVmCheckCommand as buildPolyglotVmCheckCommandImpl
import com.adamstudio.workspace.harness.automation.buildVmNpmSyncSnippet as buildVmNpmSyncSnippetImpl
import com.adamstudio.workspace.harness.automation.sanitizeVmSubdir as sanitizeVmSubdirImpl
import com.adamstudio.workspace.harness.automation.mergePlanPreservingProgress as mergePlanPreservingProgressImpl
import com.adamstudio.workspace.harness.core.DEFAULT_MUTATING_TOOLS
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.HarnessToolRegistry
import com.adamstudio.workspace.harness.core.buildCodeIntelDeclarations as buildCodeIntelDeclarationsImpl
import com.adamstudio.workspace.harness.core.buildDaytonaDeclarations as buildDaytonaDeclarationsImpl
import com.adamstudio.workspace.harness.core.buildGitHubDeclarations as buildGitHubDeclarationsImpl
import com.adamstudio.workspace.harness.core.buildSubAgentDeclarations as buildSubAgentDeclarationsImpl
import com.adamstudio.workspace.harness.core.buildWebResearchDeclarations as buildWebResearchDeclarationsImpl
import com.adamstudio.workspace.harness.core.buildWorkspaceDeclarations as buildWorkspaceDeclarationsImpl
import com.adamstudio.workspace.harness.core.summarizeToolArgs as summarizeToolArgsImpl
import com.adamstudio.workspace.harness.guards.isActionAwareMutatingToolCall as isActionAwareMutatingToolCallImpl
import com.adamstudio.workspace.harness.guards.isWorkspaceSnapshotRollback as isWorkspaceSnapshotRollbackImpl
import com.adamstudio.workspace.harness.guards.updateVerifiedStateAfterTool as updateVerifiedStateAfterToolImpl
import com.adamstudio.workspace.harness.prompt.buildCombinedInMemoryFileMap as buildCombinedInMemoryFileMapImpl
import com.adamstudio.workspace.harness.prompt.resolveEmergentToolExposure as resolveEmergentToolExposureImpl
import com.adamstudio.workspace.harness.singleturn.runDemoSseStream as runDemoSseStreamImpl
import com.adamstudio.workspace.harness.singleturn.splitWhitespacePreservingTokens as splitWhitespacePreservingTokensImpl
import com.adamstudio.workspace.harness.subagent.runIsolatedSubAgent as runIsolatedSubAgentImpl
import com.adamstudio.workspace.harness.tools.CodeIntelService
import com.adamstudio.workspace.harness.tools.runSandboxCheckProjectImpl
import com.adamstudio.workspace.harness.tools.runSandboxProcessControlImpl
import com.adamstudio.workspace.harness.tools.runSandboxStartPreviewImpl
import com.adamstudio.workspace.harness.transport.GeminiSseClientStreamSingleRound
import com.adamstudio.workspace.harness.transport.addTokenUsage as addTokenUsageImpl
import com.adamstudio.workspace.harness.transport.buildGeminiContents as buildGeminiContentsImpl
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal typealias AgentMultimodalImage = com.adamstudio.workspace.harness.core.AgentMultimodalImage
internal typealias AgentToolResult = com.adamstudio.workspace.harness.core.AgentToolResult
internal typealias FunctionCallItem = com.adamstudio.workspace.harness.core.FunctionCallItem
internal typealias SingleRoundResult = com.adamstudio.workspace.harness.core.SingleRoundResult
internal typealias AgentDoomLoopTracker = com.adamstudio.workspace.harness.guards.AgentDoomLoopTracker
internal typealias DoomLoopAction = com.adamstudio.workspace.harness.guards.DoomLoopAction
internal typealias DoomLoopDecision = com.adamstudio.workspace.harness.guards.DoomLoopDecision
internal typealias AgentSkillDomain = com.adamstudio.workspace.harness.prompt.AgentSkillDomain
internal typealias AgentSkillRouter = com.adamstudio.workspace.harness.prompt.AgentSkillRouter
internal typealias AgentWorkingScratchpad = com.adamstudio.workspace.harness.guards.AgentWorkingScratchpad
internal typealias BehavioralVerificationTracker = com.adamstudio.workspace.harness.guards.BehavioralVerificationTracker
internal typealias GeminiContextCompactor = com.adamstudio.workspace.harness.guards.GeminiContextCompactor
internal typealias GeminiSubAgentRunner = com.adamstudio.workspace.harness.subagent.GeminiSubAgentRunner
internal typealias GeminiSystemPrompts = com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
internal typealias GeminiWebResearchTools = com.adamstudio.workspace.harness.web.GeminiWebResearchTools
internal typealias GranularReadCacheHelper = com.adamstudio.workspace.harness.guards.GranularReadCacheHelper

internal fun addTokenUsage(a: TokenUsage?, b: TokenUsage?): TokenUsage? = addTokenUsageImpl(a, b)

internal fun buildGeminiContents(
    messages: List<ChatMessage>,
    continueFrom: String?,
    skipRawVideoUploadForVmClipper: Boolean = false,
): JSONArray =
    buildGeminiContentsImpl(messages, continueFrom, skipRawVideoUploadForVmClipper)

internal fun splitWhitespacePreservingTokens(text: String): List<String> =
    splitWhitespacePreservingTokensImpl(text)

internal suspend fun runDemoSseStream(
    model: String,
    messages: List<ChatMessage>,
    settings: AppSettings,
    builderMode: BuilderMode,
    workspaceInitial: VirtualWorkspace?,
    callbacks: GeminiStreamCallbacks,
) = runDemoSseStreamImpl(model, messages, settings, builderMode, workspaceInitial, callbacks)

internal fun buildVmNpmSyncSnippet(): String = buildVmNpmSyncSnippetImpl()

internal fun sanitizeVmSubdir(raw: String): String? = sanitizeVmSubdirImpl(raw)

internal fun buildPolyglotVmCheckCommand(
    nodeRoots: List<String>,
    pythonRoots: List<String>,
    checkType: String = "all",
    subdirFilter: String? = null,
    customCmd: String = "",
    okMarker: String = "__ADAM_CHECK_OK__",
): String = buildPolyglotVmCheckCommandImpl(
    nodeRoots = nodeRoots,
    pythonRoots = pythonRoots,
    checkType = checkType,
    subdirFilter = subdirFilter,
    customCmd = customCmd,
    okMarker = okMarker,
)

internal fun buildActivePlanSystemSection(
    plan: EmergentPlan?,
    workspace: VirtualWorkspace? = null,
    isResumeTurn: Boolean = false,
): String = buildActivePlanSystemSectionImpl(plan, workspace, isResumeTurn)

internal fun mergePlanPreservingProgress(
    prevPlan: EmergentPlan,
    incomingTitle: String,
    incomingSummary: String,
    incomingStack: List<String>,
    incomingFilesContract: List<String> = emptyList(),
    incomingArchitectureNotes: String? = null,
    incomingDesignContract: String? = null,
    incomingApiContract: String? = null,
    incomingTasks: List<EmergentPlanTask>,
    explicitPlanStatus: String,
    isResumeTurn: Boolean,
): EmergentPlan = mergePlanPreservingProgressImpl(
    prevPlan = prevPlan,
    incomingTitle = incomingTitle,
    incomingSummary = incomingSummary,
    incomingStack = incomingStack,
    incomingFilesContract = incomingFilesContract,
    incomingArchitectureNotes = incomingArchitectureNotes,
    incomingDesignContract = incomingDesignContract,
    incomingApiContract = incomingApiContract,
    incomingTasks = incomingTasks,
    explicitPlanStatus = explicitPlanStatus,
    isResumeTurn = isResumeTurn,
)

internal fun summarizeToolArgs(name: String, args: JSONObject): String =
    summarizeToolArgsImpl(name, args)

internal fun isWorkspaceSnapshotRollback(args: JSONObject): Boolean =
    isWorkspaceSnapshotRollbackImpl(args)

internal fun isCacheableReadOnlyTool(toolName: String, args: JSONObject): Boolean =
    HarnessToolRegistry.isCacheableReadOnlyTool(toolName, args)

internal fun isActionAwareMutatingToolCall(
    toolName: String,
    args: JSONObject,
    mutatingTools: Set<String> = DEFAULT_MUTATING_TOOLS,
): Boolean = isActionAwareMutatingToolCallImpl(toolName, args, mutatingTools)

internal fun updateVerifiedStateAfterTool(
    currentVerified: Boolean,
    toolName: String,
    args: JSONObject,
    ok: Boolean,
    mutatingTools: Set<String> = DEFAULT_MUTATING_TOOLS,
): Boolean = updateVerifiedStateAfterToolImpl(currentVerified, toolName, args, ok, mutatingTools)

internal fun resolveEmergentToolExposure(
    isEmergent: Boolean,
    daytonaActive: Boolean,
    hasGitHubProject: Boolean,
    hasGitHubTools: Boolean,
    workspace: VirtualWorkspace?,
): Pair<Boolean, Boolean> = resolveEmergentToolExposureImpl(
    isEmergent = isEmergent,
    daytonaActive = daytonaActive,
    hasGitHubProject = hasGitHubProject,
    hasGitHubTools = hasGitHubTools,
    workspace = workspace,
)

internal fun buildCodeIntelDeclarations(): List<JSONObject> = buildCodeIntelDeclarationsImpl()

internal fun buildWorkspaceDeclarations(
    includeInit: Boolean = true,
    includeAssets: Boolean = true,
    includeRemotionAudio: Boolean = false,
): List<JSONObject> = buildWorkspaceDeclarationsImpl(includeInit, includeAssets, includeRemotionAudio)

internal fun buildGitHubDeclarations(): List<JSONObject> = buildGitHubDeclarationsImpl()

internal fun buildDaytonaDeclarations(
    alreadyCloned: Boolean = false,
    includeGit: Boolean = true,
    includeDb: Boolean = true,
    includeSyncVm: Boolean = true,
    includeRemotionRender: Boolean = false,
): List<JSONObject> = buildDaytonaDeclarationsImpl(
    alreadyCloned = alreadyCloned,
    includeGit = includeGit,
    includeDb = includeDb,
    includeSyncVm = includeSyncVm,
    includeRemotionRender = includeRemotionRender,
)

internal fun buildWebResearchDeclarations(): List<JSONObject> = buildWebResearchDeclarationsImpl()

internal fun buildSubAgentDeclarations(): List<JSONObject> = buildSubAgentDeclarationsImpl()

internal fun GeminiEngine.buildCombinedInMemoryFileMap(
    ws: VirtualWorkspace?,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
): Map<String, String> = buildCombinedInMemoryFileMapImpl(runtime, ws, githubProject, attachmentFiles)

internal suspend fun GeminiEngine.streamSingleRound(
    targetModel: String,
    apiKeys: List<String>,
    contents: JSONArray,
    systemInstruction: String,
    maxOutputTokens: Int,
    includeThoughts: Boolean,
    thinkingLevel: ThinkingLevel,
    functionDeclarations: JSONArray?,
    enableGoogleSearch: Boolean,
    enableUrlContext: Boolean,
    autoFallback: Boolean = false,
    fallbackModel: String = "",
    geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    allowToolStrippingOn400: Boolean = true,
    callbacks: GeminiStreamCallbacks,
): SingleRoundResult = GeminiSseClientStreamSingleRound(
    runtime = runtime,
    targetModel = targetModel,
    apiKeys = apiKeys,
    contents = contents,
    systemInstruction = systemInstruction,
    maxOutputTokens = maxOutputTokens,
    includeThoughts = includeThoughts,
    thinkingLevel = thinkingLevel,
    functionDeclarations = functionDeclarations,
    enableGoogleSearch = enableGoogleSearch,
    enableUrlContext = enableUrlContext,
    autoFallback = autoFallback,
    fallbackModel = fallbackModel,
    geminiBaseUrl = geminiBaseUrl,
    allowToolStrippingOn400 = allowToolStrippingOn400,
    callbacks = callbacks,
)

internal suspend fun GeminiEngine.locateCodeUnified(
    query: String,
    dir: String,
    kind: String,
    isRegex: Boolean,
    includeSnippet: Boolean,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
): Pair<Boolean, JSONObject> = CodeIntelService.locateCodeUnified(
    runtime = runtime,
    query = query,
    dir = dir,
    kind = kind,
    isRegex = isRegex,
    includeSnippet = includeSnippet,
    ws = ws,
    attachmentFiles = attachmentFiles,
    githubProject = githubProject,
    settings = settings,
)

internal suspend fun GeminiEngine.outlineFileUnified(
    rawPath: String,
    query: String,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
): Pair<Boolean, JSONObject> = CodeIntelService.outlineFileUnified(
    runtime = runtime,
    rawPath = rawPath,
    query = query,
    ws = ws,
    attachmentFiles = attachmentFiles,
    githubProject = githubProject,
    settings = settings,
)

internal suspend fun GeminiEngine.readLinesUnified(
    rawPath: String,
    startLine: Int?,
    endLine: Int?,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
    maxChars: Int = 72_000,
    maxDefaultLines: Int = 1500,
): Pair<Boolean, JSONObject> = CodeIntelService.readLinesUnified(
    runtime = runtime,
    rawPath = rawPath,
    startLine = startLine,
    endLine = endLine,
    ws = ws,
    attachmentFiles = attachmentFiles,
    githubProject = githubProject,
    settings = settings,
    maxChars = maxChars,
    maxDefaultLines = maxDefaultLines,
)

internal suspend fun GeminiEngine.readSymbolUnified(
    rawPath: String,
    symbolName: String,
    contextLines: Int = 6,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
): Pair<Boolean, JSONObject> = CodeIntelService.readSymbolUnified(
    runtime = runtime,
    rawPath = rawPath,
    symbolName = symbolName,
    contextLines = contextLines,
    ws = ws,
    attachmentFiles = attachmentFiles,
    githubProject = githubProject,
    settings = settings,
)

internal suspend fun GeminiEngine.traceFeatureUnified(
    query: String,
    entryPath: String?,
    depth: Int,
    includeCode: Boolean,
    ws: VirtualWorkspace,
    attachmentFiles: Map<String, String>,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
): Pair<Boolean, JSONObject> = CodeIntelService.traceFeatureUnified(
    runtime = runtime,
    query = query,
    entryPath = entryPath,
    depth = depth,
    includeCode = includeCode,
    ws = ws,
    attachmentFiles = attachmentFiles,
    githubProject = githubProject,
    settings = settings,
)

internal suspend fun GeminiEngine.runIsolatedSubAgent(
    role: String,
    goal: String,
    scopePaths: List<String>,
    maxRounds: Int,
    preferredModel: String,
    workspace: VirtualWorkspace,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
    latestUserPrompt: String,
    onUsage: (TokenUsage) -> Unit,
    onStatus: (String) -> Unit,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit = {},
    onToolEvent: (ToolTraceItem) -> Unit = {},
    isParallelWorker: Boolean = false,
    builderMode: BuilderMode = BuilderMode.EMERGENT,
    allowReanimateShellOverride: Boolean = false,
): AgentToolResult = runIsolatedSubAgentImpl(
    runtime = runtime,
    role = role,
    goal = goal,
    scopePaths = scopePaths,
    maxRounds = maxRounds,
    preferredModel = preferredModel,
    workspace = workspace,
    githubProject = githubProject,
    attachmentFiles = attachmentFiles,
    settings = settings,
    latestUserPrompt = latestUserPrompt,
    onUsage = onUsage,
    onStatus = onStatus,
    onWorkspaceUpdate = onWorkspaceUpdate,
    onToolEvent = onToolEvent,
    isParallelWorker = isParallelWorker,
    builderMode = builderMode,
    allowReanimateShellOverride = allowReanimateShellOverride,
)

internal suspend fun GeminiEngine.runSandboxStartPreview(
    args: JSONObject,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult = runSandboxStartPreviewImpl(
    runtime = runtime,
    args = args,
    ws = ws,
    settings = settings,
    onWorkspaceUpdate = onWorkspaceUpdate,
    onStatus = onStatus,
)

internal suspend fun GeminiEngine.runSandboxCheckProject(
    args: JSONObject,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult = runSandboxCheckProjectImpl(
    runtime = runtime,
    args = args,
    ws = ws,
    settings = settings,
    onWorkspaceUpdate = onWorkspaceUpdate,
    onStatus = onStatus,
)

internal suspend fun GeminiEngine.runSandboxProcessControl(
    action: String,
    args: JSONObject,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult = runSandboxProcessControlImpl(
    runtime = runtime,
    action = action,
    args = args,
    ws = ws,
    settings = settings,
    onWorkspaceUpdate = onWorkspaceUpdate,
    onStatus = onStatus,
)

internal suspend fun GeminiEngine.executeDaytonaAgentTool(
    name: String,
    args: JSONObject,
    ws: VirtualWorkspace,
    githubProject: GitHubProjectContext?,
    settings: AppSettings,
    qaComparisonGroupOverride: String?,
    checkpointStore: WorkspaceCheckpointStore?,
    allowGradients: Boolean = true,
    allowMultiStopGradients: Boolean = false,
    renderCacheDir: File? = null,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onScreenshotCaptured: (
        mimeType: String,
        base64Data: String,
        fileName: String,
        badgeLabel: String,
        viewport: String,
        comparisonGroup: String,
    ) -> Unit,
    onScreenshotCapturedWithMeta: ((
        mimeType: String,
        base64Data: String,
        fileName: String,
        badgeLabel: String,
        viewport: String,
        comparisonGroup: String,
        qaRoute: String?,
        qaTarget: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> Unit)?,
    onMediaFileGenerated: ((
        mimeType: String,
        filePath: String,
        fileName: String?,
        badgeLabel: String?,
        viewport: String?,
        comparisonGroup: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> String?)? = null,
    onStatus: (String) -> Unit,
): AgentToolResult? {
    if (!name.startsWith("sandbox_") || HarnessToolRegistry.findTool(name) == null) return null
    val ctx = HarnessToolContext(
        runtime = runtime,
        workspace = ws,
        githubProject = githubProject,
        attachmentFiles = emptyMap(),
        settings = settings,
        qaComparisonGroupOverride = qaComparisonGroupOverride,
        checkpointStore = checkpointStore,
        renderCacheDir = renderCacheDir,
        onMediaFileGenerated = onMediaFileGenerated,
        onWorkspaceUpdate = onWorkspaceUpdate,
        onScreenshotCaptured = { mime, b64, fName, badge, vp, cg ->
            onScreenshotCaptured(mime, b64, fName ?: "", badge ?: "", vp ?: "", cg ?: "")
        },
        onScreenshotCapturedWithMeta = onScreenshotCapturedWithMeta?.let { metaCb ->
            { mime, b64, fName, badge, vp, cg, qaRoute, qaTarget, qaRound, qaMetrics ->
                metaCb(mime, b64, fName ?: "", badge ?: "", vp ?: "", cg ?: "", qaRoute, qaTarget, qaRound, qaMetrics)
            }
        },
        onStatus = onStatus,
    )
    return HarnessToolRegistry.executeTool(name, args, ctx)
}

private val WAVE2_COMPAT_TOOL_NAMES = setOf(
    "workspace_checkpoint",
    "workspace_diff",
    "workspace_rollback",
    "workspace_snapshot",
    "workspace_self_review",
    "project_memory_read",
    "project_memory_update",
    "project_memory",
    "generate_web_asset",
    "generate_remotion_audio",
)

internal suspend fun GeminiEngine.executeWave2HarnessTool(
    name: String,
    args: JSONObject,
    ws: VirtualWorkspace,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
    latestUserPrompt: String,
    preferredModel: String,
    checkpointStore: WorkspaceCheckpointStore?,
    vmBuildPassed: Boolean = false,
    deferVmSync: Boolean = false,
    isParallelWorker: Boolean = false,
    builderMode: BuilderMode = BuilderMode.EMERGENT,
    offlineTtsFallback: (suspend (String) -> ByteArray?)? = null,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onUsage: (TokenUsage) -> Unit,
    onStatus: (String) -> Unit,
    onToolEvent: (ToolTraceItem) -> Unit = {},
): AgentToolResult? {
    if (name !in WAVE2_COMPAT_TOOL_NAMES) return null
    val ctx = HarnessToolContext(
        runtime = runtime,
        workspace = ws,
        githubProject = githubProject,
        attachmentFiles = attachmentFiles,
        settings = settings,
        latestUserPrompt = latestUserPrompt,
        preferredModel = preferredModel,
        checkpointStore = checkpointStore,
        vmBuildPassed = vmBuildPassed,
        deferVmSync = deferVmSync,
        isParallelWorker = isParallelWorker,
        builderMode = builderMode,
        offlineTtsFallback = offlineTtsFallback,
        onUsage = onUsage,
        onWorkspaceUpdate = onWorkspaceUpdate,
        onStatus = onStatus,
        onToolEvent = onToolEvent,
    )
    return HarnessToolRegistry.executeTool(name, args, ctx)
}

internal suspend fun GeminiEngine.executeAgentTool(
    name: String,
    args: JSONObject,
    workspace: VirtualWorkspace?,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String> = emptyMap(),
    settings: AppSettings,
    latestUserPrompt: String,
    isResumeTurn: Boolean,
    explicitResetRequested: Boolean,
    qaComparisonGroupOverride: String? = null,
    preferredModel: String = ModelCatalog.DEFAULT_MODEL_ID,
    checkpointStore: WorkspaceCheckpointStore? = null,
    vmBuildPassed: Boolean = false,
    deferVmSync: Boolean = false,
    isParallelWorker: Boolean = false,
    builderMode: BuilderMode = BuilderMode.EMERGENT,
    renderCacheDir: File? = null,
    offlineTtsFallback: (suspend (String) -> ByteArray?)? = null,
    onMediaFileGenerated: ((
        mimeType: String,
        filePath: String,
        fileName: String?,
        badgeLabel: String?,
        viewport: String?,
        comparisonGroup: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> String?)? = null,
    onUsage: (TokenUsage) -> Unit = {},
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onClarification: (EmergentClarification) -> Unit,
    onPlan: (EmergentPlan) -> Unit,
    onScreenshotCaptured: (
        mimeType: String,
        base64Data: String,
        fileName: String,
        badgeLabel: String,
        viewport: String,
        comparisonGroup: String,
    ) -> Unit = { _, _, _, _, _, _ -> },
    onScreenshotCapturedWithMeta: ((
        mimeType: String,
        base64Data: String,
        fileName: String,
        badgeLabel: String,
        viewport: String,
        comparisonGroup: String,
        qaRoute: String?,
        qaTarget: String?,
        qaRoundLabel: String?,
        qaMetricsSummary: String?,
    ) -> Unit)? = null,
    onStatus: (String) -> Unit,
    onToolEvent: (ToolTraceItem) -> Unit = {},
): AgentToolResult {
    val ws = workspace ?: WorkspaceEngine.createEmptyWorkspace()
    val ctx = HarnessToolContext(
        runtime = runtime,
        workspace = ws,
        githubProject = githubProject,
        attachmentFiles = attachmentFiles,
        settings = settings,
        latestUserPrompt = latestUserPrompt,
        isResumeTurn = isResumeTurn,
        explicitResetRequested = explicitResetRequested,
        qaComparisonGroupOverride = qaComparisonGroupOverride,
        preferredModel = preferredModel,
        checkpointStore = checkpointStore,
        vmBuildPassed = vmBuildPassed,
        deferVmSync = deferVmSync,
        isParallelWorker = isParallelWorker,
        builderMode = builderMode,
        renderCacheDir = renderCacheDir,
        offlineTtsFallback = offlineTtsFallback,
        onMediaFileGenerated = onMediaFileGenerated,
        onUsage = onUsage,
        onWorkspaceUpdate = onWorkspaceUpdate,
        onClarification = onClarification,
        onPlan = onPlan,
        onScreenshotCaptured = { mime, b64, fName, badge, vp, cg ->
            onScreenshotCaptured(mime, b64, fName ?: "", badge ?: "", vp ?: "", cg ?: "")
        },
        onScreenshotCapturedWithMeta = onScreenshotCapturedWithMeta?.let { metaCb ->
            { mime, b64, fName, badge, vp, cg, qaRoute, qaTarget, qaRound, qaMetrics ->
                metaCb(mime, b64, fName ?: "", badge ?: "", vp ?: "", cg ?: "", qaRoute, qaTarget, qaRound, qaMetrics)
            }
        },
        onStatus = onStatus,
        onToolEvent = onToolEvent,
    )
    return HarnessToolRegistry.executeTool(name, args, ctx)
}
