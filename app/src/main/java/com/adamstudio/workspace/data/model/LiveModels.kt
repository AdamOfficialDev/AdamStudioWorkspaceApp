package com.adamstudio.workspace.data.model

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import kotlinx.serialization.Serializable

enum class LiveConnectionState {
    IDLE,
    CONNECTING,
    LIVE,
    RECONNECTING,
    ERROR,
}

enum class LiveProtocolMode {
    BIDI_GENERATE_CONTENT,
    LIVE_INTERACTIONS,
}

@Serializable
enum class LiveTransportMode {
    WEBSOCKET,
    WEBRTC,
}

@Serializable
enum class LiveWebRtcAudioMode {
    COMMUNICATION,
    MEDIA_ANTI_GATE,
}

@Serializable
enum class LivePersonaStyle {
    JARVIS_ADAM,
    CASUAL_ADAM,
    BOSS_ADAM,
    FORMAL_ADAM,
    STANDARD,
    ;

    private val spec: LivePersonaSpec?
        get() = LiveConfigRegistry.personasConfig.personas[name]

    val displayName: String
        get() = LiveConfigRegistry.applyPersonaTokens(spec?.displayName.orEmpty().ifBlank { name })

    val badge: String
        get() = spec?.badge.orEmpty().ifBlank { name }

    val description: String
        get() = LiveConfigRegistry.applyPersonaTokens(spec?.description.orEmpty())

    val promptDirective: String
        get() = LiveConfigRegistry.applyPersonaTokens(spec?.promptDirective.orEmpty())
}

@Serializable
enum class LiveInteractionMode {
    OBROLAN,
    KENDALI,
    ;

    private val spec: LiveInteractionModeSpec?
        get() = LiveConfigRegistry.personasConfig.interactionModes[name]

    val displayName: String
        get() = spec?.displayName.orEmpty().ifBlank { name }

    val badge: String
        get() = spec?.badge.orEmpty().ifBlank { name }

    val description: String
        get() = spec?.description.orEmpty()
}

enum class LiveNetworkQuality {
    UNKNOWN,
    GOOD,
    DEGRADED,
    POOR,
    ;

    val badgeTier: LiveNetworkBadgeTier
        get() = when (this) {
            POOR -> LiveNetworkBadgeTier.POOR
            DEGRADED -> LiveNetworkBadgeTier.DEGRADED
            GOOD, UNKNOWN -> LiveNetworkBadgeTier.NONE
        }
}

data class LiveWebRtcQualityStats(
    val packetsLost: Int = 0,
    val jitterMs: Int = 0,
    val jitterBufferDelayMs: Int = 0,
    val concealedSamples: Long = 0L,
    val acceleratedSamples: Long = 0L,
    val quality: LiveNetworkQuality = LiveNetworkQuality.UNKNOWN,
)

data class LiveTransportPreset(
    val mode: LiveTransportMode,
    val name: String,
    val description: String,
    val badge: String,
)

data class LiveModelPreset(
    val id: String,
    val name: String,
    val description: String,
    val badge: String,
)

object LiveModelCatalog {
    val DEFAULT_LIVE_MODEL_ID: String get() = LiveConfigRegistry.modelsConfig.defaultModelId
    val DUPLEX_LIVE_MODEL_ID: String get() = LiveConfigRegistry.modelsConfig.duplexModelId
    val GEMINI_38_LIVE_MODEL_ID: String
        get() = LiveConfigRegistry.modelsConfig.models.firstOrNull { it.id == "gemini-3.8-live" }?.id
            ?: "gemini-3.8-live"
    val GEMINI_38_LIVE_EXTENDED_THINKING_MODEL_ID: String
        get() = LiveConfigRegistry.modelsConfig.models.firstOrNull { it.id == "gemini-3.8-live-extended-thinking" }?.id
            ?: "gemini-3.8-live-extended-thinking"
    val DEFAULT_VOICE_NAME: String get() = LiveConfigRegistry.modelsConfig.defaultVoiceName
    val DEFAULT_FPS: Int get() = LiveConfigRegistry.modelsConfig.defaultFps
    val MAX_FPS: Int get() = LiveConfigRegistry.modelsConfig.maxFps
    val DEFAULT_JPEG_QUALITY: Int get() = LiveConfigRegistry.modelsConfig.defaultJpegQuality
    val DEFAULT_MAX_FRAME_EDGE_PX: Int get() = LiveConfigRegistry.modelsConfig.defaultMaxFrameEdgePx
    val DEFAULT_MIN_CHANGE_INTERVAL_MS: Long get() = LiveConfigRegistry.modelsConfig.defaultMinChangeIntervalMs
    val DEFAULT_KEEPALIVE_INTERVAL_MS: Long get() = LiveConfigRegistry.modelsConfig.defaultKeepaliveIntervalMs
    val FPS_OPTIONS: List<Int> get() = LiveConfigRegistry.modelsConfig.fpsOptions
    val JPEG_QUALITY_OPTIONS: List<Int> get() = LiveConfigRegistry.modelsConfig.jpegQualityOptions
    val MAX_FRAME_EDGE_OPTIONS: List<Int> get() = LiveConfigRegistry.modelsConfig.maxFrameEdgeOptions
    val MIN_JPEG_QUALITY: Int get() = LiveConfigRegistry.modelsConfig.minJpegQuality
    val MAX_JPEG_QUALITY: Int get() = LiveConfigRegistry.modelsConfig.maxJpegQuality
    val MIN_FRAME_EDGE_PX: Int get() = LiveConfigRegistry.modelsConfig.minFrameEdgePx
    val MAX_FRAME_EDGE_PX: Int get() = LiveConfigRegistry.modelsConfig.maxFrameEdgePx
    val MAX_CUSTOM_INSTRUCTION_CHARS: Int get() = LiveConfigRegistry.modelsConfig.maxCustomInstructionChars

    val DEFAULT_SYSTEM_INSTRUCTION: String
        get() = LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION

    val PRESET_LIVE_MODELS: List<LiveModelPreset>
        get() = LiveConfigRegistry.modelsConfig.models.map { spec ->
            LiveModelPreset(
                id = spec.id,
                name = spec.name.ifBlank { spec.id },
                description = spec.description,
                badge = spec.badge,
            )
        }

    val PRESET_TRANSPORTS: List<LiveTransportPreset>
        get() = LiveConfigRegistry.modelsConfig.transports.mapNotNull { spec ->
            val mode = runCatching { LiveTransportMode.valueOf(spec.mode.uppercase()) }.getOrNull()
                ?: return@mapNotNull null
            LiveTransportPreset(
                mode = mode,
                name = spec.name.ifBlank { mode.name },
                description = spec.description,
                badge = spec.badge,
            )
        }

    val PRESET_VOICES: List<String>
        get() = LiveConfigRegistry.modelsConfig.voices

    fun findSpec(modelId: String?): LiveModelSpec? {
        val normalized = normalizeLiveModelId(modelId)
        return LiveConfigRegistry.modelsConfig.models.firstOrNull {
            it.id.equals(normalized, ignoreCase = true)
        }
    }

    fun normalizeLiveModelId(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
            .replace(Regex("^models/", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.ifBlank { DEFAULT_LIVE_MODEL_ID }
    }

    fun isPresetLiveModel(modelId: String?): Boolean = findSpec(modelId) != null

    fun normalizeVoiceName(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
        return cleaned.ifBlank { DEFAULT_VOICE_NAME }
    }

    /**
     * Driven strictly by `models_catalog.json` (`supportsInteractionsWebRtc` per model spec,
     * plus `interactionsWebRtcPatterns` fallback for future custom models) — zero hardcoded IDs.
     */
    fun supportsInteractionsWebRtc(modelId: String?): Boolean {
        val normalized = normalizeLiveModelId(modelId)
        findSpec(normalized)?.let { return it.supportsInteractionsWebRtc }
        return LiveConfigRegistry.modelsConfig.interactionsWebRtcPatterns.any { pattern ->
            pattern.isNotBlank() && normalized.contains(pattern, ignoreCase = true)
        }
    }

    /**
     * Driven strictly by `models_catalog.json` (`wsProtocol` per model spec, plus
     * `interactionsProtocolPatterns` fallback for future custom models) — zero hardcoded IDs.
     */
    fun protocolForModel(modelId: String?): LiveProtocolMode {
        val normalized = normalizeLiveModelId(modelId)
        findSpec(normalized)?.let { spec ->
            return if (spec.wsProtocol.equals(LiveProtocolMode.LIVE_INTERACTIONS.name, ignoreCase = true)) {
                LiveProtocolMode.LIVE_INTERACTIONS
            } else {
                LiveProtocolMode.BIDI_GENERATE_CONTENT
            }
        }
        return if (LiveConfigRegistry.modelsConfig.interactionsProtocolPatterns.any { pattern ->
                pattern.isNotBlank() && normalized.contains(pattern, ignoreCase = true)
            }
        ) {
            LiveProtocolMode.LIVE_INTERACTIONS
        } else {
            LiveProtocolMode.BIDI_GENERATE_CONTENT
        }
    }

    fun supportsTextInput(modelId: String?): Boolean {
        val normalized = normalizeLiveModelId(modelId)
        findSpec(normalized)?.let { return it.supportsTextInput }
        return protocolForModel(normalized) == LiveProtocolMode.BIDI_GENERATE_CONTENT
    }
}

@Serializable
data class LiveTranscriptEntry(
    val id: String,
    val role: String, // "user" | "assistant" | "system" | "action"
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isFinal: Boolean = true,
    val isError: Boolean = false,
)

data class LivePendingActionApproval(
    val callId: String,
    val toolName: String,
    val summary: String,
    val reason: String,
    val targetPackage: String = "",
)

@Serializable
enum class LiveVoiceEffect {
    NATURAL,
    JARVIS_TACTICAL,
    ROBOTIC_SYNTH,
    ;

    private val spec: LiveVoiceEffectSpec?
        get() = LiveConfigRegistry.modelsConfig.voiceEffects.firstOrNull {
            it.id.equals(name, ignoreCase = true)
        }

    val displayName: String get() = spec?.displayName.orEmpty().ifBlank { name }
    val badge: String get() = spec?.badge.orEmpty().ifBlank { name }
    val description: String get() = spec?.description.orEmpty()
    val recommendedVoiceHint: String get() = spec?.recommendedVoiceHint.orEmpty()

    val usesPcmDsp: Boolean get() = this != NATURAL
}

/**
 * Reasoning depth for Gemini Live Interactions (`gemini-live-duplex-1`).
 * Official API contract accepts "low", "medium", or "high" ("minimal" is rejected by Duplex 1).
 */
@Serializable
enum class LiveDuplexThinkingLevel(
    val apiValue: String,
    val label: String,
    val badge: String,
    val description: String,
) {
    LOW(
        apiValue = "low",
        label = "Rendah",
        badge = "LOW",
        description = "Respons suara tercepat dengan penalaran tool ringan.",
    ),
    MEDIUM(
        apiValue = "medium",
        label = "Sedang",
        badge = "MED",
        description = "Seimbang antara kecepatan bicara dan akurasi tool call.",
    ),
    HIGH(
        apiValue = "high",
        label = "Tinggi",
        badge = "HIGH",
        description = "Penalaran asinkron & perencanaan tool paling akurat (default).",
    ),
}

data class LiveSessionConfig(
    val modelId: String = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
    val voiceName: String = LiveModelCatalog.DEFAULT_VOICE_NAME,
    val voiceEffect: LiveVoiceEffect = LiveVoiceEffect.NATURAL,
    val systemInstruction: String = LiveModelCatalog.DEFAULT_SYSTEM_INSTRUCTION,
    val personaStyle: LivePersonaStyle = LivePersonaStyle.JARVIS_ADAM,
    val interactionMode: LiveInteractionMode = LiveInteractionMode.OBROLAN,
    val duplexThinkingLevel: LiveDuplexThinkingLevel = LiveDuplexThinkingLevel.HIGH,
    val fps: Int = LiveModelCatalog.DEFAULT_FPS,
    val jpegQuality: Int = LiveModelCatalog.DEFAULT_JPEG_QUALITY,
    val maxFrameEdgePx: Int = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
    val languageCodes: List<String>? = null,
    val enableDeviceControl: Boolean = true,
    val cursorEnabled: Boolean = true,
    val webRtcAudioMode: LiveWebRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
    val webRtcAntiClipEnabled: Boolean = true,
    val memoryEnabled: Boolean = true,
    val notificationAccessEnabled: Boolean = true,
    val proactiveNotifAlerts: Boolean = false,
    val confirmSensitiveActions: Boolean = true,
    val workspaceBridgeEnabled: Boolean = true,
    val cameraLookEnabled: Boolean = true,
    val personalSensesEnabled: Boolean = true,
    val sessionResumptionHandle: String? = null,
)

data class LiveSessionUiState(
    val connectionState: LiveConnectionState = LiveConnectionState.IDLE,
    val isScreenSharing: Boolean = false,
    val isPrivacyPaused: Boolean = false,
    val isMicMuted: Boolean = false,
    val isMicActive: Boolean = true,
    val isModelSpeaking: Boolean = false,
    val activeModelId: String = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
    val activeTransportMode: LiveTransportMode = LiveTransportMode.WEBRTC,
    val voiceName: String = LiveModelCatalog.DEFAULT_VOICE_NAME,
    val voiceEffect: LiveVoiceEffect = LiveVoiceEffect.NATURAL,
    val personaStyle: LivePersonaStyle = LivePersonaStyle.JARVIS_ADAM,
    val interactionMode: LiveInteractionMode = LiveInteractionMode.OBROLAN,
    val framesSent: Int = 0,
    val audioChunksSent: Int = 0,
    val audioChunksReceived: Int = 0,
    val elapsedSeconds: Int = 0,
    val screenResolutionLabel: String = "",
    val lastFrameTimestampMs: Long = 0L,
    val isOverlayVisible: Boolean = false,
    val deviceControlEnabled: Boolean = true,
    val cursorEnabled: Boolean = true,
    val debugCrosshairEnabled: Boolean = false,
    val isCursorOverlayAttached: Boolean = false,
    val cursorOverlayMode: String = "none",
    val cursorOverlayError: String? = null,
    val cursorOverlayOriginPx: String = "0,0",
    val coordinateDebugLog: List<com.adamstudio.workspace.service.LiveCoordinateLogEntry> = emptyList(),
    val isAccessibilityActive: Boolean = false,
    val isAccessibilitySettingOnButUnbound: Boolean = false,
    val isExecutingAction: Boolean = false,
    val foregroundPackage: String = "",
    val lastDeviceAction: String = "",
    val deviceActionsExecuted: Int = 0,
    val activeWatchRulesCount: Int = 0,
    val activeWatchSummary: String = "",
    val isScreenMonitoringActive: Boolean = false,
    val audioOutputLabel: String = "",
    val streamFps: Int = LiveModelCatalog.DEFAULT_FPS,
    val streamJpegQuality: Int = LiveModelCatalog.DEFAULT_JPEG_QUALITY,
    val streamMaxEdgePx: Int = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
    val customSystemInstruction: String = "",
    val uiSubAgentModel: String = "",
    val uiSubAgentDefaultModel: String = ModelCatalog.DEFAULT_FAST_MODEL_ID,
    val uiSubAgentThinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
    val duplexThinkingLevel: LiveDuplexThinkingLevel = LiveDuplexThinkingLevel.HIGH,
    val webRtcAudioMode: LiveWebRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
    val webRtcAntiClipEnabled: Boolean = true,
    val webRtcQuality: LiveNetworkQuality = LiveNetworkQuality.UNKNOWN,
    val webRtcPacketsLost: Int = 0,
    val webRtcJitterMs: Int = 0,
    val webRtcJitterBufferMs: Int = 0,
    val webRtcConcealedSamples: Long = 0L,
    val webRtcAcceleratedSamples: Long = 0L,
    val jarvisMemoryEnabled: Boolean = true,
    val jarvisNotificationAccessEnabled: Boolean = true,
    val jarvisProactiveNotifAlerts: Boolean = false,
    val jarvisConfirmSensitiveActions: Boolean = true,
    val jarvisWorkspaceBridgeEnabled: Boolean = true,
    val jarvisCameraLookEnabled: Boolean = true,
    val jarvisPersonalSensesEnabled: Boolean = true,
    val capabilitiesStatus: LiveCapabilitiesStatus = LiveCapabilitiesStatus(),
    val savedMemoriesCount: Int = 0,
    val savedRoutinesCount: Int = 0,
    val pendingActionApproval: LivePendingActionApproval? = null,
    val statusMessage: String = "Siap memulai sesi Gemini Live",
    val errorMessage: String? = null,
    val errorKind: LiveFailureKind = LiveFailureKind.NONE,
    val protocolDiagnostics: String = "",
    val protocolHasIssue: Boolean = false,
    val transcripts: List<LiveTranscriptEntry> = emptyList(),
) {
    val supportsTextInput: Boolean
        get() = activeTransportMode == LiveTransportMode.WEBSOCKET &&
            LiveModelCatalog.supportsTextInput(activeModelId)
}
