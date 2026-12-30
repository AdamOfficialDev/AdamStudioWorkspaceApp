package com.adamstudio.workspace.data.model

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
enum class LivePersonaStyle(
    val displayName: String,
    val badge: String,
    val description: String,
) {
    JARVIS_ADAM(
        displayName = "J.A.R.V.I.S. · Adam",
        badge = "OTONOM",
        description = "Asisten taktis cerdas ber-inisiatif penuh khusus untuk Adam (English harness, bicara sesuai bahasa Adam).",
    ),
    CASUAL_ADAM(
        displayName = "Santai · Bro Adam",
        badge = "SANTAI",
        description = "Gaya santai, hangat, responsif seperti partner akrab untuk Adam.",
    ),
    BOSS_ADAM(
        displayName = "Bos · Tactical",
        badge = "BOS",
        description = "Ringkas, sigap, langsung eksekusi memanggil Adam sebagai Bos.",
    ),
    FORMAL_ADAM(
        displayName = "Formal · Sir Adam",
        badge = "FORMAL",
        description = "Sopan, terstruktur, elegan ala kepala pelayan pribadi untuk Sir Adam.",
    ),
    STANDARD(
        displayName = "Standar · Netral",
        badge = "NETRAL",
        description = "Agen kontrol perangkat netral tanpa roleplay tambahan.",
    ),
}

@Serializable
enum class LiveInteractionMode(
    val displayName: String,
    val badge: String,
    val description: String,
) {
    OBROLAN(
        displayName = "Mode Obrolan",
        badge = "SUARA",
        description = "Percakapan dua arah penuh. AI selalu merespons dengan suara sambil tetap bisa menjalankan perintah.",
    ),
    KENDALI(
        displayName = "Mode Kendali",
        badge = "HENING",
        description = "Fokus eksekusi perintah perangkat tanpa narasi berlebih. AI hanya berbicara saat ditanya, terjadi error, atau butuh konfirmasi.",
    ),
}

enum class LiveNetworkQuality {
    UNKNOWN,
    GOOD,
    DEGRADED,
    POOR,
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
    const val DEFAULT_LIVE_MODEL_ID = "gemini-live-1"
    const val DUPLEX_LIVE_MODEL_ID = "gemini-live-duplex-1"
    const val GEMINI_38_LIVE_MODEL_ID = "gemini-3.8-live"
    const val GEMINI_38_LIVE_EXTENDED_THINKING_MODEL_ID = "gemini-3.8-live-extended-thinking"
    const val DEFAULT_VOICE_NAME = "Zephyr"
    const val DEFAULT_FPS = 2
    const val MAX_FPS = 5
    const val DEFAULT_JPEG_QUALITY = 75
    const val DEFAULT_MAX_FRAME_EDGE_PX = 1024
    const val DEFAULT_MIN_CHANGE_INTERVAL_MS = 220L
    const val DEFAULT_KEEPALIVE_INTERVAL_MS = 900L

    const val DEFAULT_SYSTEM_INSTRUCTION = LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION

    val PRESET_LIVE_MODELS: List<LiveModelPreset> = listOf(
        LiveModelPreset(
            id = DEFAULT_LIVE_MODEL_ID,
            name = "Gemini Live 1",
            description = "Model Live stabil untuk suara dua arah, layar real-time, & teks cepat (WebRTC / WebSocket).",
            badge = "DEFAULT",
        ),
        LiveModelPreset(
            id = DUPLEX_LIVE_MODEL_ID,
            name = "Gemini Live Duplex 1",
            description = "Full-duplex audio-visual (Live Interactions API): mendengar & melihat layar terus-menerus tanpa input teks terpisah.",
            badge = "BETA",
        ),
        LiveModelPreset(
            id = GEMINI_38_LIVE_MODEL_ID,
            name = "Gemini 3.8 Live",
            description = "Dialog real-time latensi rendah dengan tool calling asinkron (otomatis WebSocket BidiGenerateContent).",
            badge = "WS LIVE",
        ),
        LiveModelPreset(
            id = GEMINI_38_LIVE_EXTENDED_THINKING_MODEL_ID,
            name = "Gemini 3.8 Live Extended Thinking",
            description = "Model audio presisi tinggi untuk tugas kompleks dengan penalaran mendalam (otomatis WebSocket BidiGenerateContent).",
            badge = "THINKING",
        ),
    )

    val PRESET_TRANSPORTS: List<LiveTransportPreset> = listOf(
        LiveTransportPreset(
            mode = LiveTransportMode.WEBRTC,
            name = "WebRTC (UDP)",
            description = "Latensi terendah untuk model Interactions Live (Gemini Live 1 & Duplex). Model Bidi seperti Gemini 3.8 Live otomatis memakai WebSocket.",
            badge = "LOW LATENCY",
        ),
        LiveTransportPreset(
            mode = LiveTransportMode.WEBSOCKET,
            name = "WebSocket (TCP)",
            description = "Wajib untuk Gemini 3.8 Live / BidiGenerateContent, atau fallback stabil jika UDP diblokir.",
            badge = "STABLE",
        ),
    )

    val PRESET_VOICES: List<String> = listOf(
        "Zephyr",
        "Puck",
        "Kore",
        "Aoede",
        "Charon",
        "Fenrir",
    )

    fun normalizeLiveModelId(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
            .replace(Regex("^models/", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.ifBlank { DEFAULT_LIVE_MODEL_ID }
    }

    fun isPresetLiveModel(modelId: String?): Boolean {
        val normalized = normalizeLiveModelId(modelId)
        return PRESET_LIVE_MODELS.any { it.id.equals(normalized, ignoreCase = true) }
    }

    fun normalizeVoiceName(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
        return cleaned.ifBlank { DEFAULT_VOICE_NAME }
    }

    /**
     * Only Google's Live Interactions models (`gemini-live-1` and `gemini-live-duplex-*`)
     * accept `/v1beta/interactions/{id}:webrtc`. Standard Live API models (`gemini-3.8-live`,
     * `gemini-3.8-live-extended-thinking`, `gemini-2.5-flash-native-audio-*`, etc.) MUST use
     * `BidiGenerateContent` WebSocket instead or `/v1beta/interactions` returns HTTP 400.
     */
    fun supportsInteractionsWebRtc(modelId: String?): Boolean {
        val normalized = normalizeLiveModelId(modelId)
        return normalized.equals(DEFAULT_LIVE_MODEL_ID, ignoreCase = true) ||
            normalized.equals(DUPLEX_LIVE_MODEL_ID, ignoreCase = true) ||
            normalized.contains("duplex", ignoreCase = true)
    }

    fun protocolForModel(modelId: String?): LiveProtocolMode {
        val normalized = normalizeLiveModelId(modelId)
        return if (
            normalized.equals(DUPLEX_LIVE_MODEL_ID, ignoreCase = true) ||
            normalized.contains("duplex", ignoreCase = true)
        ) {
            LiveProtocolMode.LIVE_INTERACTIONS
        } else {
            LiveProtocolMode.BIDI_GENERATE_CONTENT
        }
    }

    fun supportsTextInput(modelId: String?): Boolean =
        protocolForModel(modelId) == LiveProtocolMode.BIDI_GENERATE_CONTENT
}

@Serializable
data class LiveTranscriptEntry(
    val id: String,
    val role: String, // "user" | "assistant" | "system"
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isFinal: Boolean = true,
)

data class LivePendingActionApproval(
    val callId: String,
    val toolName: String,
    val summary: String,
    val reason: String,
    val targetPackage: String = "",
)

@Serializable
enum class LiveVoiceEffect(
    val displayName: String,
    val badge: String,
    val description: String,
    val recommendedVoiceHint: String = "",
) {
    NATURAL(
        displayName = "Natural",
        badge = "STD",
        description = "Suara asli Gemini Live tanpa modifikasi efek.",
    ),
    JARVIS_TACTICAL(
        displayName = "Jarvis HUD",
        badge = "HUD",
        description = "Resonansi metalik tipis & vokal presisi ala asisten taktis.",
        recommendedVoiceHint = "Paling cocok dengan Charon / Fenrir",
    ),
    ROBOTIC_SYNTH(
        displayName = "Robotik",
        badge = "SYN",
        description = "Modulasi cincin halus & resonansi ganda khas android.",
        recommendedVoiceHint = "Paling cocok dengan Charon / Orus",
    ),
    ;

    val usesPcmDsp: Boolean get() = this != NATURAL
}

data class LiveSessionConfig(
    val modelId: String = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
    val voiceName: String = LiveModelCatalog.DEFAULT_VOICE_NAME,
    val voiceEffect: LiveVoiceEffect = LiveVoiceEffect.NATURAL,
    val systemInstruction: String = LiveModelCatalog.DEFAULT_SYSTEM_INSTRUCTION,
    val personaStyle: LivePersonaStyle = LivePersonaStyle.JARVIS_ADAM,
    val interactionMode: LiveInteractionMode = LiveInteractionMode.OBROLAN,
    val fps: Int = LiveModelCatalog.DEFAULT_FPS,
    val jpegQuality: Int = LiveModelCatalog.DEFAULT_JPEG_QUALITY,
    val maxFrameEdgePx: Int = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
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
    val transcripts: List<LiveTranscriptEntry> = emptyList(),
) {
    val supportsTextInput: Boolean
        get() = activeTransportMode == LiveTransportMode.WEBSOCKET &&
            LiveModelCatalog.supportsTextInput(activeModelId)
}
