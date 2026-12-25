package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.McpConnectorConfig
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.PersistedAgentRunJournal
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.harness.core.HarnessOrchestrator
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.guards.GeminiContextCompactor
import com.adamstudio.workspace.harness.singleturn.SingleTurnAiService
import com.adamstudio.workspace.harness.transport.FilesUploadRunTracker
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.json.JSONArray
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

interface GeminiStreamCallbacks {
    fun onDelta(text: String)
    fun onThought(text: String)
    fun onStatus(message: String)
    fun onToolEvent(event: ToolTraceItem)
    fun onClarification(clarification: EmergentClarification)
    fun onPlan(plan: EmergentPlan)
    fun onWorkspaceChanged(workspace: VirtualWorkspace)
    fun onGrounding(grounding: GroundingMetadataInfo)
    fun onUsage(usage: TokenUsage)
    fun onGeneratedImage(
        mimeType: String,
        base64Data: String,
        fileName: String? = null,
        badgeLabel: String? = null,
        viewport: String? = null,
        comparisonGroup: String? = null,
        qaRoute: String? = null,
        qaTarget: String? = null,
        qaRoundLabel: String? = null,
        qaMetricsSummary: String? = null,
    ) {}
    fun onGeneratedMediaFile(
        mimeType: String,
        filePath: String,
        fileName: String? = null,
        badgeLabel: String? = null,
        viewport: String? = null,
        comparisonGroup: String? = null,
        qaRoundLabel: String? = null,
        qaMetricsSummary: String? = null,
    ): String? = null
    fun onIncomplete(reason: String, retryable: Boolean) {}
    fun onRoundStarted(roundIndex: Int) {}
    fun onRoundCommitted(
        roundIndex: Int,
        roundText: String,
        isIntermediate: Boolean,
        reason: String? = null,
    ) {}
    fun onRunJournalUpdated(journal: PersistedAgentRunJournal) {}
    fun onFinish(usedModel: String, finishReason: String?)
    fun onError(message: String, retryable: Boolean)
}

class GeminiEngine(
    internal val keyPoolManager: KeyPoolCooldownManager,
    internal val gitHubClient: GitHubClient,
    internal val daytonaClient: DaytonaClient,
    internal val streamClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
    internal val quickClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build(),
    internal val mcpClient: McpStreamableHttpClient = McpStreamableHttpClient(),
) {

    internal val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()
    internal val mediaJson = "application/json; charset=utf-8".toMediaType()

    internal val runtime: HarnessRuntime = HarnessRuntime(
        keyPoolManager = keyPoolManager,
        gitHubClient = gitHubClient,
        daytonaClient = daytonaClient,
        streamClient = streamClient,
        quickClient = quickClient,
        activeCalls = activeCalls,
        mediaJson = mediaJson,
        mcpClient = mcpClient,
    )

    fun cancelActiveRequests() {
        activeCalls.toList().forEach { call ->
            runCatching { call.cancel() }
        }
        mcpClient.cancelActiveCalls()
    }

    suspend fun runChatStream(
        model: String,
        messages: List<ChatMessage>,
        settings: AppSettings,
        builderMode: BuilderMode,
        workspaceInitial: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        sessionSystemInstruction: String?,
        continueFrom: String?,
        callbacks: GeminiStreamCallbacks,
        steeringMessageDrain: (() -> List<String>)? = null,
        initialRunJournal: PersistedAgentRunJournal? = null,
        remotionRenderCacheDir: File? = null,
        offlineTtsFallback: (suspend (String) -> ByteArray?)? = null,
        mcpConnectors: List<McpConnectorConfig> = emptyList(),
        onRequestMcpApproval: (suspend (McpPendingApproval) -> Boolean)? = null,
    ) = runChatStreamInternal(
        model = model,
        messages = messages,
        settings = settings,
        builderMode = builderMode,
        workspaceInitial = workspaceInitial,
        githubProject = githubProject,
        sessionSystemInstruction = sessionSystemInstruction,
        continueFrom = continueFrom,
        callbacks = callbacks,
        steeringMessageDrain = steeringMessageDrain,
        initialRunJournal = initialRunJournal,
        remotionRenderCacheDir = remotionRenderCacheDir,
        offlineTtsFallback = offlineTtsFallback,
        filesUploadTracker = null,
        mcpConnectors = mcpConnectors,
        onRequestMcpApproval = onRequestMcpApproval,
    )

    internal suspend fun runChatStreamInternal(
        model: String,
        messages: List<ChatMessage>,
        settings: AppSettings,
        builderMode: BuilderMode,
        workspaceInitial: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        sessionSystemInstruction: String?,
        continueFrom: String?,
        callbacks: GeminiStreamCallbacks,
        steeringMessageDrain: (() -> List<String>)? = null,
        initialRunJournal: PersistedAgentRunJournal? = null,
        remotionRenderCacheDir: File? = null,
        offlineTtsFallback: (suspend (String) -> ByteArray?)? = null,
        filesUploadTracker: FilesUploadRunTracker? = null,
        mcpConnectors: List<McpConnectorConfig> = emptyList(),
        onRequestMcpApproval: (suspend (McpPendingApproval) -> Boolean)? = null,
    ) {
        HarnessOrchestrator.runChatStream(
            runtime = runtime,
            model = model,
            messages = messages,
            settings = settings,
            builderMode = builderMode,
            workspaceInitial = workspaceInitial,
            githubProject = githubProject,
            sessionSystemInstruction = sessionSystemInstruction,
            continueFrom = continueFrom,
            callbacks = callbacks,
            steeringMessageDrain = steeringMessageDrain,
            initialRunJournal = initialRunJournal,
            remotionRenderCacheDir = remotionRenderCacheDir,
            offlineTtsFallback = offlineTtsFallback,
            filesUploadTracker = filesUploadTracker,
            mcpConnectors = mcpConnectors,
            onRequestMcpApproval = onRequestMcpApproval,
        )
    }

    internal fun compactOlderToolTurnsInPlace(
        workingContents: JSONArray,
        toolTurnIndexPairs: List<Pair<Int, Int>>,
        keepRecentToolRounds: Int = 2,
        keepRecentInlineDataRounds: Int = keepRecentToolRounds,
        keepRecentCodeReadRounds: Int = keepRecentToolRounds,
        systemInstruction: String = "",
        toolsSchemaChars: Int = 0,
        maxContextTokensBudget: Int = 240_000,
    ) {
        GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = workingContents,
            toolTurnIndexPairs = toolTurnIndexPairs,
            systemInstruction = systemInstruction,
            keepRecentToolRounds = keepRecentToolRounds,
            keepRecentInlineDataRounds = keepRecentInlineDataRounds,
            keepRecentCodeReadRounds = keepRecentCodeReadRounds,
            maxContextTokensBudget = maxContextTokensBudget,
            toolsSchemaChars = toolsSchemaChars,
        )
    }

    suspend fun countAttachmentTokensExact(
        model: String,
        attachment: Attachment,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Int? = SingleTurnAiService.countAttachmentTokensExact(
        runtime = runtime,
        model = model,
        attachment = attachment,
        rawApiKeys = rawApiKeys,
        geminiBaseUrl = geminiBaseUrl,
    )

    suspend fun generateSingleTurnText(
        prompt: String,
        preferredModel: String,
        rawApiKeys: String,
        maxTokens: Int = 2048,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = SingleTurnAiService.generateSingleTurnText(
        runtime = runtime,
        prompt = prompt,
        preferredModel = preferredModel,
        rawApiKeys = rawApiKeys,
        maxTokens = maxTokens,
        geminiBaseUrl = geminiBaseUrl,
    )

    suspend fun enhancePrompt(
        draft: String,
        rawApiKeys: String,
        model: String,
        demoMode: Boolean = false,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = SingleTurnAiService.enhancePrompt(
        runtime = runtime,
        draft = draft,
        rawApiKeys = rawApiKeys,
        model = model,
        demoMode = demoMode,
        geminiBaseUrl = geminiBaseUrl,
    )

    suspend fun generateCommitMessage(
        owner: String,
        repo: String,
        branch: String,
        addedPaths: List<String>,
        modifiedPaths: List<String>,
        deletedPaths: List<String>,
        detailMode: Boolean,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = SingleTurnAiService.generateCommitMessage(
        runtime = runtime,
        owner = owner,
        repo = repo,
        branch = branch,
        addedPaths = addedPaths,
        modifiedPaths = modifiedPaths,
        deletedPaths = deletedPaths,
        detailMode = detailMode,
        rawApiKeys = rawApiKeys,
        model = model,
        geminiBaseUrl = geminiBaseUrl,
    )

    suspend fun transcribeWavAudio(
        wavBytes: ByteArray,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        censorProfanity: Boolean = true,
    ): Result<String> = SingleTurnAiService.transcribeWavAudio(
        runtime = runtime,
        wavBytes = wavBytes,
        rawApiKeys = rawApiKeys,
        model = model,
        geminiBaseUrl = geminiBaseUrl,
        censorProfanity = censorProfanity,
    )

    suspend fun generateVoiceoverWav(
        scriptText: String,
        voiceName: String = "Kore",
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        preferredTtsModel: String = "",
        deliveryStyle: String? = null,
        speechRate: Double? = null,
    ): Result<Pair<ByteArray, String>> = SingleTurnAiService.generateVoiceoverWav(
        runtime = runtime,
        scriptText = scriptText,
        voiceName = voiceName,
        rawApiKeys = rawApiKeys,
        geminiBaseUrl = geminiBaseUrl,
        preferredTtsModel = preferredTtsModel,
        deliveryStyle = deliveryStyle,
        speechRate = speechRate,
    )

    suspend fun compactContextIncremental(
        messagesToCompact: List<ChatMessage>,
        existingSummary: String?,
        model: String,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        onProgress: (String) -> Unit,
    ): Result<String> = SingleTurnAiService.compactContextIncremental(
        runtime = runtime,
        messagesToCompact = messagesToCompact,
        existingSummary = existingSummary,
        model = model,
        rawApiKeys = rawApiKeys,
        geminiBaseUrl = geminiBaseUrl,
        onProgress = onProgress,
    )
}
