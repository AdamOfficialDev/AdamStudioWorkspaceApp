package com.adamstudio.workspace.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ThemeSkin(val id: String, val label: String, val tagline: String) {
    @SerialName("obsidian")
    OBSIDIAN("obsidian", "Obsidian", "Hitam karbon studio, fokus kode maksimal"),

    @SerialName("claude")
    CLAUDE("claude", "Claude Dusk", "Abu hangat nyaman untuk sesi baca panjang"),

    @SerialName("aurora")
    AURORA("aurora", "Cyber Aurora", "Biru malam elektrik dengan aksen neon sian"),

    @SerialName("paper")
    PAPER("paper", "Paper Editorial", "Kertas terang kontras tajam ala editorial"),
}

@Serializable
enum class DensityMode(val id: String, val label: String) {
    @SerialName("comfortable")
    COMFORTABLE("comfortable", "Comfortable"),

    @SerialName("compact")
    COMPACT("compact", "Compact"),
}

@Serializable
enum class BuilderMode(val id: String) {
    @SerialName("chat")
    CHAT("chat"),

    @SerialName("emergent")
    EMERGENT("emergent"),

    @SerialName("reanimate")
    REANIMATE("reanimate"),

    @SerialName("harness_builder")
    HARNESS_BUILDER("harness_builder");

    val usesEmergentHarness: Boolean
        get() = this == EMERGENT || this == REANIMATE || this == HARNESS_BUILDER
}

@Serializable
enum class ThinkingLevel(val id: String) {
    @SerialName("off")
    OFF("off"),

    @SerialName("minimal")
    MINIMAL("minimal"),

    @SerialName("low")
    LOW("low"),

    @SerialName("medium")
    MEDIUM("medium"),

    @SerialName("high")
    HIGH("high"),

    @SerialName("xhigh")
    XHIGH("xhigh"),
}

@Serializable
enum class ContextMode(val id: String, val label: String, val description: String) {
    @SerialName("full")
    FULL("full", "Full History", "Kirim seluruh riwayat percakapan ke model"),

    @SerialName("smart-rolling")
    SMART_ROLLING("smart-rolling", "Smart Rolling", "Ringkas pesan lama secara otomatis + pertahankan pesan terbaru"),

    @SerialName("sliding-window")
    SLIDING_WINDOW("sliding-window", "Sliding Window", "Hanya kirim N pesan terakhir untuk hemat token"),
}

@Serializable
enum class SttMode(val id: String, val label: String) {
    @SerialName("ai")
    AI("ai", "Gemini AI Audio"),

    @SerialName("browser")
    BROWSER("browser", "Android Speech"),
}

@Serializable
data class Attachment(
    val id: String,
    val kind: String, // image | video | audio | pdf | text
    val name: String,
    val mimeType: String,
    val size: Long = 0L,
    val data: String? = null,
    val textContent: String? = null,
    val previewUri: String? = null,
    val durationSec: Int? = null,
    val tokenCount: Int? = null,
    val tokenExact: Boolean = false,
    val countingTokens: Boolean = false,
    val badgeLabel: String? = null,
    val viewport: String? = null,
    val comparisonGroup: String? = null,
    val qaRoute: String? = null,
    val qaTarget: String? = null,
    val qaRoundLabel: String? = null,
    val qaMetricsSummary: String? = null,
)

@Serializable
data class VisualTarget(
    val id: String,
    val tagName: String,
    val selector: String,
    val textSnippet: String,
    val outerHtml: String,
)

@Serializable
data class GroundingSource(
    val title: String? = null,
    val uri: String,
)

@Serializable
data class UrlContextItem(
    val url: String,
    val status: String? = null,
)

@Serializable
data class GroundingMetadataInfo(
    val webSearchQueries: List<String> = emptyList(),
    val sources: List<GroundingSource> = emptyList(),
    val urlContexts: List<UrlContextItem> = emptyList(),
)

@Serializable
data class ToolTraceItem(
    val id: String,
    val name: String,
    val argsSummary: String,
    val status: String, // running | done | error
    val resultSummary: String? = null,
    val startedAt: Long? = null,
    val durationMs: Long? = null,
    val cached: Boolean = false,
    val diffLines: List<String>? = null,
    val diffAdded: Int = 0,
    val diffRemoved: Int = 0,
)

@Serializable
data class AgentAttemptLog(
    val id: String,
    val attempt: Int = 1,
    val round: Int = 1,
    val phase: String = "building", // planning | building | verifying | retrying | error | stopped | completed
    val narrative: String = "",
    val statusText: String = "",
    val errorSummary: String? = null,
    val toolCount: Int = 0,
    val durationMs: Long? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

@Serializable
data class PersistedVisualBaseline(
    val wcagContrastIssueCount: Int = 0,
    val clippedElementCount: Int = 0,
    val placeholderTextCount: Int = 0,
    val unloadedFontCount: Int = 0,
    val deadControlCount: Int = 0,
    val emptySvgCount: Int = 0,
    val rawHtmlControlCount: Int = 0,
    val missingCustomScrollbarCount: Int = 0,
    val distortedImageCount: Int = 0,
    val smallTapTargetCount: Int = 0,
    val overlapIssueCount: Int = 0,
    val gradientCount: Int = 0,
    val garishGradientCount: Int = 0,
    val stuckHiddenCount: Int = 0,
    val captureCount: Int = 1,
    val primaryCaptureCount: Int = 0,
    val maxMetricCounts: Map<String, Int> = emptyMap(),
)

@Serializable
data class PersistedAgentRunJournal(
    val lastCompletedRound: Int = 0,
    val verifyGateRetries: Int = 0,
    val lastVerifyFailureHint: String? = null,
    val touchedFiles: Map<String, String> = emptyMap(),
    val inspectedFiles: Map<String, String> = emptyMap(),
    val affectedQaTargets: List<String> = emptyList(),
    val verificationNotes: List<String> = emptyList(),
    val steeringDirectives: List<String> = emptyList(),
    val lastSelfReviewScore: Int? = null,
    val latestVerificationError: String? = null,
    val latestBundleStats: String? = null,
    val latestBrowserQaSummary: String? = null,
    val scaffoldSummary: String? = null,
    val wroteFilesInRun: Boolean = false,
    val wroteUiFilesInRun: Boolean = false,
    val minorNonLayoutUiOnlyInRun: Boolean = false,
    val wroteInteractiveCodeInRun: Boolean = false,
    val staticOrBuildVerified: Boolean = false,
    val vmBuildPassedInRun: Boolean = false,
    val selfReviewRunInRun: Boolean = false,
    val hasSelfReviewBlockers: Boolean = false,
    val needsSelfReviewReverifyInRun: Boolean = false,
    val selfReviewBlockersInRun: List<String> = emptyList(),
    val buildVerifiedBeforeSubcheckFailure: Boolean = false,
    val failedSubchecksInRun: List<String> = emptyList(),
    val testPassedInRun: Boolean = false,
    val e2eFailedInRun: Boolean = false,
    val e2ePassedInRun: Boolean = false,
    val browserQaPassedInRun: Boolean = false,
    val screenshotCapturedInRun: Boolean = false,
    val visualIssuesPendingInRun: Boolean = false,
    val hasCriticalVisualBlockerInRun: Boolean = false,
    val customUiWriteBatchCount: Int = 0,
    val requiresMandatoryVisualScreenshot: Boolean = false,
    val touchedRemotionInRun: Boolean = false,
    val remotionRenderedInRun: Boolean = false,
    val clipperCutInRun: Boolean = false,
    val remotionRenderedVideoInRun: Boolean = false,
    val touchedUiPathsInRun: List<String> = emptyList(),
    val softVisualPolishNotesInRun: List<String> = emptyList(),
    val beforeVisualBaseline: PersistedVisualBaseline? = null,
    val harnessHasWebUiInRun: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class GitHubProjectFile(
    val path: String,
    val content: String,
    val tokens: Int,
)

@Serializable
data class EmergentClarificationOption(
    val id: String,
    val label: String,
    val description: String? = null,
    val recommended: Boolean = false,
)

@Serializable
data class EmergentClarificationQuestion(
    val id: String,
    val question: String,
    val type: String = "single", // single | multiple | input
    val placeholder: String? = null,
    val allowCustomInput: Boolean = false,
    val options: List<EmergentClarificationOption> = emptyList(),
)

@Serializable
data class EmergentClarification(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val recommendation: String? = null,
    val questions: List<EmergentClarificationQuestion> = emptyList(),
    val submitted: Boolean = false,
    val submittedSummary: String? = null,
)

@Serializable
data class EmergentPlanTask(
    val id: String,
    val title: String,
    val status: String = "pending", // pending | in_progress | completed | failed
    val detail: String? = null,
)

@Serializable
data class EmergentPlan(
    val title: String,
    val summary: String,
    val stack: List<String> = emptyList(),
    val filesContract: List<String> = emptyList(),
    val architectureNotes: String? = null,
    val designContract: String? = null,
    val apiContract: String? = null,
    val tasks: List<EmergentPlanTask> = emptyList(),
    val status: String = "planning", // planning | building | verifying | ready | error
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class WorkspaceFile(
    val path: String,
    val content: String,
    val language: String,
    val updatedAt: Long = System.currentTimeMillis(),
    val truncated: Boolean = false,
)

@Serializable
data class PersistedWorkspaceCheckpoint(
    val id: String,
    val label: String,
    val createdAt: Long = System.currentTimeMillis(),
    val autoCreated: Boolean = false,
    val files: Map<String, WorkspaceFile> = emptyMap(),
    val activePath: String = "",
    val entryPath: String = "",
)

@Serializable
data class RemotionRenderArtifact(
    val fileName: String,
    val mimeType: String = "video/mp4",
    val compositionId: String = "MainVideo",
    val codec: String = "h264",
    val renderType: String = "video",
    val sizeBytes: Long = 0L,
    val localFilePath: String? = null,
    val previewDownloadUrl: String? = null,
    val renderedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class VirtualWorkspace(
    val projectId: String? = null,
    val files: Map<String, WorkspaceFile> = emptyMap(),
    val activePath: String = "index.html",
    val entryPath: String = "index.html",
    val plan: EmergentPlan? = null,
    val lastBuildError: String? = null,
    val daytonaSandboxId: String? = null,
    val daytonaPreviewUrl: String? = null,
    val daytonaPreviewToken: String? = null,
    val vmBacked: Boolean = false,
    val vmFileTree: List<String> = emptyList(),
    val vmTotalFiles: Int = 0,
    val deletedPaths: List<String> = emptyList(),
    val selectedPort: Int = 5173,
    val deployNonce: Int = 0,
    val hostingMode: String = "dev",
    val hostingAlwaysOn: Boolean = false,
    val hostingPublic: Boolean = true,
    val hostingTunnelUrl: String? = null,
    val hostingTunnelProvider: String? = null,
    val persistedCheckpoints: List<PersistedWorkspaceCheckpoint> = emptyList(),
    val latestRemotionRender: RemotionRenderArtifact? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class GitHubProjectContext(
    val owner: String,
    val repo: String,
    val branch: String,
    val commitSha: String? = null,
    val isPrivate: Boolean = false,
    val totalFiles: Int = 0,
    val treePaths: List<String> = emptyList(),
    val pinnedFiles: List<GitHubProjectFile> = emptyList(),
    val agenticToolsEnabled: Boolean = true,
    val attachedAt: Long = System.currentTimeMillis(),
    val lastSyncedAt: Long? = null,
)

@Serializable
data class TokenUsage(
    val promptTokenCount: Int? = null,
    val candidatesTokenCount: Int? = null,
    val thoughtsTokenCount: Int? = null,
    val totalTokenCount: Int? = null,
    val cachedContentTokenCount: Int? = null,
)

@Serializable
data class StreamMetrics(
    val ttftMs: Long? = null,
    val thinkingDurationMs: Long? = null,
    val durationMs: Long? = null,
    val tokensPerSec: Double? = null,
)

@Serializable
data class ArtifactItem(
    val id: String,
    val title: String,
    val language: String,
    val content: String,
    val kind: String, // html | svg | markdown | mermaid | code
)

@Serializable
data class ChatMessage(
    val id: String,
    val role: String, // user | assistant
    val content: String,
    val thought: String? = null,
    val statusText: String? = null,
    val toolEvents: List<ToolTraceItem>? = null,
    val clarification: EmergentClarification? = null,
    val plan: EmergentPlan? = null,
    val grounding: GroundingMetadataInfo? = null,
    val visualTarget: VisualTarget? = null,
    val attachments: List<Attachment>? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val model: String? = null,
    val usage: TokenUsage? = null,
    val metrics: StreamMetrics? = null,
    val isStreaming: Boolean = false,
    val stopped: Boolean = false,
    val error: String? = null,
    val isDemo: Boolean = false,
    val starred: Boolean = false,
    val isBackgroundRun: Boolean = false,
    val attemptLogs: List<AgentAttemptLog>? = null,
    val backgroundDurationMs: Long? = null,
    val runJournal: PersistedAgentRunJournal? = null,
)

@Serializable
data class CompactedContextState(
    val mode: String, // keep-latest-code | ai-summary
    val summaryPrefix: String? = null,
    val keepRecentCount: Int = 10,
    val archivedCount: Int? = null,
    val estimatedTokens: Int = 0,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class ConversationContextConfig(
    val contextMode: ContextMode? = null,
    val recentMessages: Int? = null,
    val autoSummarize: Boolean? = null,
    val compactBatchSize: Int? = null,
    val smartRecall: Boolean? = null,
    val dedupeOldCode: Boolean? = null,
    val keepCodeBlocks: Int? = null,
)

@Serializable
data class Conversation(
    val id: String,
    val title: String,
    val model: String,
    val pinned: Boolean = false,
    val personaId: String? = null,
    val sessionSystemInstruction: String? = null,
    val importedSource: String? = null,
    val githubProject: GitHubProjectContext? = null,
    val builderMode: BuilderMode = BuilderMode.CHAT,
    val workspace: VirtualWorkspace? = null,
    val compactedContext: CompactedContextState? = null,
    val contextConfig: ConversationContextConfig? = null,
    val messages: List<ChatMessage> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class AppSettings(
    val apiKey: String = "",
    val geminiBaseUrl: String = DEFAULT_GEMINI_BASE_URL,
    val githubToken: String = "",
    val daytonaApiKey: String = "",
    val daytonaApiUrl: String = "https://app.daytona.io/api",
    val cloudflareTunnelToken: String = "",
    val cloudflareTunnelUrl: String = "",
    val cloudflareTunnelFallback: Boolean = true,
    val systemInstruction: String = PersonaCatalog.PRESETS.first().systemInstruction,
    val maxOutputTokens: Int = 65536,
    val includeThoughts: Boolean = true,
    val thinkingLevel: ThinkingLevel = PersonaCatalog.PRESETS.first().recommendedThinkingLevel,
    val enableGoogleSearch: Boolean = false,
    val enableUrlContext: Boolean = true,
    val autoFallbackOnOverload: Boolean = false,
    val fallbackModel: String = "",
    val enableTieredModelRouting: Boolean = false,
    val tieredFastModel: String = "",
    val tieredWorkerModel: String = "",
    val liveUiSubAgentModel: String = "",
    val liveUiSubAgentThinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
    val customSavedModels: List<String> = emptyList(),
    val imageModelId: String = ModelCatalog.DEFAULT_IMAGE_MODEL_ID,
    val ttsModelId: String = ModelCatalog.DEFAULT_TTS_MODEL_ID,
    val liveModelId: String = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
    val liveTransportMode: LiveTransportMode = LiveTransportMode.WEBRTC,
    val liveDuplexThinkingLevel: LiveDuplexThinkingLevel = LiveDuplexThinkingLevel.HIGH,
    val liveVoiceName: String = LiveModelCatalog.DEFAULT_VOICE_NAME,
    val liveVoiceEffect: LiveVoiceEffect = LiveVoiceEffect.NATURAL,
    val liveAutoOverlay: Boolean = true,
    val liveDeviceControlEnabled: Boolean = true,
    val liveCursorEnabled: Boolean = true,
    val liveDebugCrosshairEnabled: Boolean = false,
    val liveFps: Int = LiveModelCatalog.DEFAULT_FPS,
    val liveJpegQuality: Int = LiveModelCatalog.DEFAULT_JPEG_QUALITY,
    val liveMaxFrameEdgePx: Int = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
    val liveSystemInstruction: String = "",
    val livePersonaStyle: LivePersonaStyle = LivePersonaStyle.JARVIS_ADAM,
    val liveInteractionMode: LiveInteractionMode = LiveInteractionMode.OBROLAN,
    val liveWebRtcAudioMode: LiveWebRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
    val liveWebRtcAntiClipEnabled: Boolean = true,
    val liveMemoryEnabled: Boolean = true,
    val liveNotificationAccessEnabled: Boolean = true,
    val liveProactiveNotifAlerts: Boolean = false,
    val liveConfirmSensitiveActions: Boolean = true,
    val liveWorkspaceBridgeEnabled: Boolean = true,
    val liveCameraLookEnabled: Boolean = true,
    val livePersonalSensesEnabled: Boolean = true,
    val customSavedImageModels: List<String> = emptyList(),
    val customSavedTtsModels: List<String> = emptyList(),
    val maxHistoryMessages: Int = 0,
    val contextMode: ContextMode = ContextMode.FULL,
    val contextRecentMessages: Int = 15,
    val contextAutoSummarize: Boolean = true,
    val contextCompactBatchSize: Int = 6,
    val contextDedupeOldCode: Boolean = true,
    val contextKeepCodeBlocks: Int = 2,
    val contextSmartRecall: Boolean = true,
    val sttMode: SttMode = SttMode.AI,
    val soundChime: Boolean = true,
    val demoMode: Boolean = false,
    val autoOpenArtifacts: Boolean = false,
    val activePersonaId: String = PersonaCatalog.PRESETS.first().id,
    val skin: ThemeSkin = ThemeSkin.OBSIDIAN,
    val density: DensityMode = DensityMode.COMFORTABLE,
    val autoContinueOnError: Boolean = false,
    val autoContinueMaxRetries: Int = 5,
) {
    companion object {
        const val DEFAULT_GEMINI_BASE_URL = "https://generativelanguage.googleapis.com"
    }
}

@Serializable
data class KeyCooldownModelInfo(
    val model: String,
    val remainingSec: Int,
    val reason: String,
    val statusCode: Int? = null,
    val message: String? = null,
)

@Serializable
data class KeyPoolStatusItem(
    val index: Int,
    val label: String,
    val status: String, // ready | cooldown | invalid
    val cooldownRemainingSec: Int = 0,
    val reason: String? = null,
    val statusCode: Int? = null,
    val model: String? = null,
    val message: String? = null,
    val cooldownModels: List<KeyCooldownModelInfo> = emptyList(),
)

@Serializable
data class KeyPoolStatusSummary(
    val total: Int,
    val ready: Int,
    val cooldown: Int,
    val invalid: Int,
    val items: List<KeyPoolStatusItem>,
    val probed: Boolean = false,
)

data class ActiveStreamState(
    val conversationId: String? = null,
    val messageId: String? = null,
    val isStreaming: Boolean = false,
    val content: String = "",
    val thought: String = "",
    val statusText: String = "",
    val toolEvents: List<ToolTraceItem> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val clarification: EmergentClarification? = null,
    val plan: EmergentPlan? = null,
    val grounding: GroundingMetadataInfo? = null,
    val usage: TokenUsage? = null,
    val metrics: StreamMetrics? = null,
    val workspace: VirtualWorkspace? = null,
    val isBackgroundRun: Boolean = false,
    val currentAttempt: Int = 1,
    val currentRound: Int = 1,
    val liveRoundDraft: String = "",
    val attemptLogs: List<AgentAttemptLog> = emptyList(),
    val startedAtMs: Long = 0L,
    val contentRevision: Long = 0L,
)

@Serializable
data class StudioBackupPayload(
    val version: Int = 3,
    val exportedAt: Long = System.currentTimeMillis(),
    val conversations: List<Conversation> = emptyList(),
    val settings: AppSettings? = null,
)
