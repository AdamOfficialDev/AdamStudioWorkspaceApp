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
    const val DEFAULT_VOICE_NAME = "Zephyr"
    const val DEFAULT_FPS = 2
    const val MAX_FPS = 5
    const val DEFAULT_JPEG_QUALITY = 60
    const val DEFAULT_MAX_FRAME_EDGE_PX = 768
    const val DEFAULT_MIN_CHANGE_INTERVAL_MS = 220L
    const val DEFAULT_KEEPALIVE_INTERVAL_MS = 900L

    const val DEFAULT_SYSTEM_INSTRUCTION = LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION

    val PRESET_LIVE_MODELS: List<LiveModelPreset> = listOf(
        LiveModelPreset(
            id = DEFAULT_LIVE_MODEL_ID,
            name = "Gemini Live 1",
            description = "Model Live stabil untuk suara dua arah, layar real-time, & teks cepat (mode WebSocket).",
            badge = "DEFAULT",
        ),
        LiveModelPreset(
            id = DUPLEX_LIVE_MODEL_ID,
            name = "Gemini Live Duplex 1",
            description = "Full-duplex audio-visual (Live Interactions API): mendengar & melihat layar terus-menerus tanpa input teks terpisah.",
            badge = "BETA",
        ),
    )

    val PRESET_TRANSPORTS: List<LiveTransportPreset> = listOf(
        LiveTransportPreset(
            mode = LiveTransportMode.WEBRTC,
            name = "WebRTC (UDP)",
            description = "Latensi terendah untuk HP: audio & layar mengalir via RTP/UDP dengan AEC bawaan & event di DataChannel.",
            badge = "LOW LATENCY",
        ),
        LiveTransportPreset(
            mode = LiveTransportMode.WEBSOCKET,
            name = "WebSocket (TCP)",
            description = "Fallback stabil jika jaringan/firewall memblokir UDP. Mendukung teks & event proaktif pada Gemini Live 1.",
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
            .removePrefix("models/")
            .trim()
        return cleaned.ifBlank { DEFAULT_LIVE_MODEL_ID }
    }

    fun normalizeVoiceName(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
        return cleaned.ifBlank { DEFAULT_VOICE_NAME }
    }

    fun protocolForModel(modelId: String?): LiveProtocolMode {
        val normalized = normalizeLiveModelId(modelId)
        return if (normalized.equals(DUPLEX_LIVE_MODEL_ID, ignoreCase = true)) {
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

data class LiveSessionConfig(
    val modelId: String = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
    val voiceName: String = LiveModelCatalog.DEFAULT_VOICE_NAME,
    val systemInstruction: String = LiveModelCatalog.DEFAULT_SYSTEM_INSTRUCTION,
    val personaStyle: LivePersonaStyle = LivePersonaStyle.JARVIS_ADAM,
    val fps: Int = LiveModelCatalog.DEFAULT_FPS,
    val jpegQuality: Int = LiveModelCatalog.DEFAULT_JPEG_QUALITY,
    val maxFrameEdgePx: Int = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
    val enableDeviceControl: Boolean = true,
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
    val personaStyle: LivePersonaStyle = LivePersonaStyle.JARVIS_ADAM,
    val framesSent: Int = 0,
    val audioChunksSent: Int = 0,
    val audioChunksReceived: Int = 0,
    val elapsedSeconds: Int = 0,
    val screenResolutionLabel: String = "",
    val lastFrameTimestampMs: Long = 0L,
    val isOverlayVisible: Boolean = false,
    val deviceControlEnabled: Boolean = true,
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
