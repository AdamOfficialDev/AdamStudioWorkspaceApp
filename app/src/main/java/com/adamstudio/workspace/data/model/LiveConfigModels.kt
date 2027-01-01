package com.adamstudio.workspace.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class LiveFailureKind {
    NONE,
    INVALID_API_KEY,
    DISCONNECTED,
    TIMEOUT,
    INVALID_PAYLOAD,
    PERMISSION_MISSING,
    DISABLED_BY_SETTING,
    APP_SWITCHED,
    SENSITIVE_SCREEN,
    USER_DENIED,
    UNKNOWN,
}

@Serializable
enum class LiveNetworkBadgeTier {
    NONE,
    DEGRADED,
    POOR,
}

@Serializable
data class LiveModelSpec(
    val id: String,
    val name: String = "",
    val description: String = "",
    val badge: String = "",
    val wsProtocol: String = "BIDI_GENERATE_CONTENT",
    val supportsInteractionsWebRtc: Boolean = false,
    val supportsTextInput: Boolean = true,
    val defaultVoice: String = "Zephyr",
    val maxFrameEdgePx: Int = 1024,
)

@Serializable
data class LiveTransportSpec(
    val mode: String = "WEBSOCKET",
    val name: String = "",
    val description: String = "",
    val badge: String = "",
)

@Serializable
data class LiveVoiceEffectSpec(
    val id: String,
    val displayName: String = "",
    val badge: String = "",
    val description: String = "",
    val recommendedVoiceHint: String = "",
)

@Serializable
data class LiveTuningConfig(
    val defaultDisplayWidthPx: Int = 1080,
    val defaultDisplayHeightPx: Int = 2400,
    val defaultApprovalTimeoutMs: Long = 30_000L,
    val retainedUtteranceTtlMs: Long = 25_000L,
    val notificationDedupMs: Long = 1_500L,
    val autoHomeDelayMs: Long = 250L,
    val reconnectDelayMs: Long = 400L,
    val watcherPollIntervalMs: Long = 350L,
    val fastPathCooldownMs: Long = 2_800L,
    val singleStepLockMs: Long = 8_000L,
    val sampleLimit: Int = 32,
    val maxCoordDebugLog: Int = 20,
    val graceWindowMs: Long = 650L,
    val takeoverDebounceMs: Long = 500L,
    val defaultMaxElements: Int = 90,
    val hardMaxElements: Int = 160,
    val internalScanLimit: Int = 900,
    val maxTreeDepth: Int = 40,
    val overlayIdleDimDelayMs: Long = 5_000L,
    val overlayIdleDimAlpha: Float = 0.72f,
    val cursorIdleDimDelayMs: Long = 4_500L,
    val cursorIdleDimAlpha: Float = 0.78f,
    val cursorFallbackOverlayAlpha: Float = 0.78f,
    val cursorActionLabelTimeoutMs: Long = 450L,
    val cursorMaxHistoryEvents: Int = 48,
    val cursorMaxActiveAnnotations: Int = 6,
    val cursorTrailMaxPoints: Int = 20,
    val cursorTrailMaxAgeMs: Long = 480L,
    val subAgentMaxTokens: Int = 384,
    val subAgentCallTimeoutMs: Long = 15_000L,
    val subAgentMaxKeyAttempts: Int = 2,
    val subAgentDigestMinChars: Int = 500,
    val subAgentDigestMaxChars: Int = 12_000,
    val subAgentSpokenDigestLimit: Int = 1_400,
    val subAgentStepSettleMs: Long = 220L,
    val maxRoutineSteps: Int = 12,
    val maxMemories: Int = 80,
    val maxRoutines: Int = 30,
    val defaultPromptMemories: Int = 20,
    val defaultPromptRoutines: Int = 12,
    val orchestratorDigestMaxChars: Int = 2_500,
    val orchestratorNotifDefaultLimit: Int = 20,
    val orchestratorNotifMaxLimit: Int = 50,
    val watchRuleDefaultCooldownMs: Long = 2_200L,
    val watchRuleMinCooldownMs: Long = 800L,
    val watchRuleMaxCooldownMs: Long = 15_000L,
    val backMinCount: Int = 1,
    val backMaxCount: Int = 10,
    val backRootReturnMaxSteps: Int = 8,
    val backRecentWindowMs: Long = 2_000L,
    val backDuplicateMergeWindowMs: Long = 4_000L,
    val fastRouterStandbyMaxAgeMs: Long = 10_000L,
    val fastRouterDedupWindowMs: Long = 6_500L,
    val visionMaxOutputTokens: Int = 1_024,
    val visionMaxCandidates: Int = 3,
    val workspaceMaxLines: Int = 120,
    val workspaceMaxChars: Int = 6_000,
    val workspaceMaxProjects: Int = 30,
)

@Serializable
data class LiveModelsConfig(
    val defaultModelId: String = "gemini-live-duplex-1",
    val duplexModelId: String = "gemini-live-duplex-1",
    val defaultVoiceName: String = "Zephyr",
    val defaultTransportMode: String = "WEBRTC",
    val defaultFps: Int = 2,
    val maxFps: Int = 30,
    val defaultJpegQuality: Int = 75,
    val defaultMaxFrameEdgePx: Int = 1024,
    val defaultMinChangeIntervalMs: Long = 33L,
    val defaultKeepaliveIntervalMs: Long = 700L,
    val fpsOptions: List<Int> = listOf(1, 2, 3, 5, 10, 15, 24, 30),
    val jpegQualityOptions: List<Int> = listOf(45, 60, 80),
    val maxFrameEdgeOptions: List<Int> = listOf(512, 768, 1024),
    val minJpegQuality: Int = 30,
    val maxJpegQuality: Int = 95,
    val minFrameEdgePx: Int = 384,
    val maxFrameEdgePx: Int = 1280,
    val maxCustomInstructionChars: Int = 1500,
    val encoderJpegMinQuality: Int = 30,
    val encoderJpegMaxQuality: Int = 90,
    val encoderArgbJpegDefaultQuality: Int = 78,
    val encoderArgbJpegMinQuality: Int = 40,
    val encoderArgbJpegMaxQuality: Int = 92,
    val interactionsWebRtcPatterns: List<String> = emptyList(),
    val interactionsProtocolPatterns: List<String> = emptyList(),
    val models: List<LiveModelSpec> = emptyList(),
    val transports: List<LiveTransportSpec> = emptyList(),
    val voices: List<String> = emptyList(),
    val voiceEffects: List<LiveVoiceEffectSpec> = emptyList(),
    val tuning: LiveTuningConfig = LiveTuningConfig(),
)

@Serializable
data class LivePersonaSpec(
    val displayName: String = "",
    val badge: String = "",
    val description: String = "",
    val promptDirective: String = "",
)

@Serializable
data class LiveInteractionModeSpec(
    val displayName: String = "",
    val badge: String = "",
    val description: String = "",
)

@Serializable
data class LiveQuickCommandSpec(
    val id: String,
    val label: String,
    val category: String,
    val prompt: String,
    val iconKey: String = "play",
)

@Serializable
data class LivePersonasConfig(
    val defaultUserName: String = "User",
    val defaultAssistantName: String = "Assistant",
    val defaultAppName: String = "Adam Studio",
    val defaultHudBadgeOffline: String = "READY",
    val defaultHudBadgeOnline: String = "ONLINE",
    val personas: Map<String, LivePersonaSpec> = emptyMap(),
    val interactionModes: Map<String, LiveInteractionModeSpec> = emptyMap(),
    val quickCommands: List<LiveQuickCommandSpec> = emptyList(),
)

@Serializable
data class LiveIceServerSpec(
    val urls: List<String> = emptyList(),
    val username: String = "",
    val credential: String = "",
)

@Serializable
data class LiveVideoRtpLadderConfig(
    val smallEdgeThresholdPx: Int = 512,
    val smallBaseBps: Int = 240_000,
    val smallStepBps: Int = 70_000,
    val smallHighFpsExtraBps: Int = 680_000,
    val mediumEdgeThresholdPx: Int = 768,
    val mediumBaseBps: Int = 340_000,
    val mediumStepBps: Int = 100_000,
    val mediumHighFpsExtraBps: Int = 1_060_000,
    val largeBaseBps: Int = 460_000,
    val largeStepBps: Int = 130_000,
    val largeHighFpsExtraBps: Int = 1_520_000,
    val poorMultiplier: Double = 0.45,
    val poorMinBps: Int = 140_000,
    val poorMaxFps: Int = 1,
    val degradedMultiplier: Double = 0.70,
    val degradedMinBps: Int = 180_000,
    val degradedMaxFps: Int = 2,
)

@Serializable
data class LiveNetworkQualityThresholds(
    val poorLossRatio: Double = 0.08,
    val poorJitterMs: Int = 80,
    val poorConcealedSamples: Long = 9_600L,
    val poorAcceleratedSamples: Long = 9_600L,
    val degradedLossRatio: Double = 0.02,
    val degradedJitterMs: Int = 40,
    val degradedConcealedSamples: Long = 3_200L,
    val degradedAcceleratedSamples: Long = 4_800L,
)

@Serializable
data class LiveNetworkProtocolConfig(
    val bidiPath: String = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
    val interactionsLivePath: String = "/v1beta/interactions/live",
    val interactionsPath: String = "/v1beta/interactions",
    val generateContentPathTemplate: String = "/v1beta/models/{{MODEL}}:generateContent",
    val playoutDelayUri: String = "http://www.webrtc.org/experiments/rtp-hdrext/playout-delay",
    val eventsDataChannelLabel: String = "events",
    val defaultLanguageCodes: List<String> = listOf("en-US"),
    val useDeviceLocaleWhenAvailable: Boolean = false,
    val inputAudioSampleRateHz: Int = 16_000,
    val defaultOutputAudioSampleRateHz: Int = 24_000,
    val defaultVadPrefixPaddingMs: Int = 250,
    val defaultVadSilenceDurationMs: Int = 500,
    val maxDataChannelJpegBytes: Int = 47_104,
    val maxDataChannelBufferedBytes: Long = 65_536L,
    val remoteAudioJitterMinDelaySec: Double = 0.18,
    val remoteSpeakingAudioLevelThreshold: Double = 0.015,
    val defaultPlayoutDelayMinMs: Int = 180,
    val defaultPlayoutDelayMaxMs: Int = 600,
    val speechOnsetVideoThrottleMs: Long = 450L,
    val iceServers: List<LiveIceServerSpec> = emptyList(),
    val videoRtpLadder: LiveVideoRtpLadderConfig = LiveVideoRtpLadderConfig(),
    val networkQualityThresholds: LiveNetworkQualityThresholds = LiveNetworkQualityThresholds(),
)

@Serializable
data class LivePrivacyPolicyConfig(
    val maskedPasswordText: String = "[HIDDEN_PASSWORD]",
    val exactSensitivePackages: List<String> = emptyList(),
    val packageSegmentTokens: List<String> = emptyList(),
    val allowlistPackages: List<String> = emptyList(),
    val denylistPackages: List<String> = emptyList(),
    val safeGlobalActionsInSensitiveApps: List<String> = listOf("back", "home", "recents", ""),
    val mutatingUiTools: List<String> = emptyList(),
    val clipboardReadActions: List<String> = listOf("read", "get"),
)

@Serializable
data class LiveAppCatalogConfig(
    val appAliasGroups: List<List<String>> = emptyList(),
    val knownDisplayLabels: Map<String, String> = emptyMap(),
    val systemSettingsPackagesFallback: List<String> = emptyList(),
    val transientSystemPackages: List<String> = emptyList(),
    val launcherPackageTokens: List<String> = emptyList(),
    val systemStatusBarPackages: List<String> = emptyList(),
    val adSkipViewIdTokens: List<String> = emptyList(),
    val searchViewIdTokens: List<String> = emptyList(),
    val modalDrawerViewIdTokens: List<String> = emptyList(),
    val browserPackages: List<String> = emptyList(),
)

@Serializable
data class LiveModifierPenaltySpec(
    val terms: List<String> = emptyList(),
    val penalty: Int = 0,
)

@Serializable
data class LiveLexiconConfig(
    val fillerPrefixes: List<String> = emptyList(),
    val fillerSuffixes: List<String> = emptyList(),
    val ctaPriorityKeywords: List<String> = emptyList(),
    val searchInputTokens: List<String> = emptyList(),
    val genericPlaceholderPhrases: List<String> = emptyList(),
    val nonDismissLabels: List<String> = emptyList(),
    val clearQueries: List<String> = emptyList(),
    val cursorTokens: List<String> = emptyList(),
    val bulkScopeWords: List<String> = emptyList(),
    val queryStopwords: List<String> = emptyList(),
    val unrelatedMediaControlTerms: List<String> = emptyList(),
    val compoundMarkers: List<String> = emptyList(),
    val explicitSystemSettingsPhrases: List<String> = emptyList(),
    val inAppSettingsKeywords: List<String> = emptyList(),
    val browserHostShellTerms: List<String> = emptyList(),
    val adSkipExactLabels: List<String> = emptyList(),
    val adSkipPhrases: List<String> = emptyList(),
    val adCountdownPattern: String = "",
    val skipAdNegationPattern: String = "",
    val skipAdWordPattern: String = "",
    val skipVerbPattern: String = "",
    val backCoreTerms: List<String> = emptyList(),
    val backNumberWords: Map<String, Int> = emptyMap(),
    val backFillerTokens: List<String> = emptyList(),
    val nonSystemBackTargets: List<String> = emptyList(),
    val backRootReturnTargetTokens: List<String> = emptyList(),
    val backRepeatFollowUpTerms: List<String> = emptyList(),
    val doubleTapActionVerbs: List<String> = emptyList(),
    val questionOrSpeechPhrases: List<String> = emptyList(),
    val singleWordQuestions: List<String> = emptyList(),
    val commandLeadVerbs: List<String> = emptyList(),
    val questionReplyTools: List<String> = emptyList(),
    val readOnlyNavTools: List<String> = emptyList(),
    val synonymGroups: List<List<String>> = emptyList(),
    val unrequestedModifierPenalties: List<LiveModifierPenaltySpec> = emptyList(),
    val saveVideoAliases: List<String> = emptyList(),
    val likeAliases: List<String> = emptyList(),
    val commentAliases: List<String> = emptyList(),
    val shareAliases: List<String> = emptyList(),
    val explicitTapPrefixes: List<String> = emptyList(),
    val visualMediaTargetTerms: List<String> = emptyList(),
    val openAppPrefixes: List<String> = emptyList(),
    val overflowMenuQueries: List<String> = emptyList(),
    val intermediateMenuOpenerTerms: List<String> = emptyList(),
    val complaintOrMetaPatterns: List<String> = emptyList(),
    val complaintCueTokens: List<String> = emptyList(),
    val explicitImperativeActionWords: List<String> = emptyList(),
    val explicitDoubleTapMarkers: List<String> = emptyList(),
)

/**
 * Runtime override envelope loaded optionally from app filesDir (`live_config_override.json`)
 * or applied programmatically without rebuilding the app.
 */
@Serializable
data class LiveRuntimeConfigOverride(
    val userName: String? = null,
    val assistantName: String? = null,
    val appName: String? = null,
    val languageCodes: List<String>? = null,
    val models: LiveModelsConfig? = null,
    val personas: LivePersonasConfig? = null,
    val networkProtocol: LiveNetworkProtocolConfig? = null,
    val privacyPolicy: LivePrivacyPolicyConfig? = null,
    val appCatalog: LiveAppCatalogConfig? = null,
    val lexicon: LiveLexiconConfig? = null,
)
