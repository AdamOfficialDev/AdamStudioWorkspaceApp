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
    const val DEFAULT_FPS = 1
    const val DEFAULT_JPEG_QUALITY = 65
    const val DEFAULT_MAX_FRAME_EDGE_PX = 1024

    const val DEFAULT_SYSTEM_INSTRUCTION = LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION

    val PRESET_LIVE_MODELS: List<LiveModelPreset> = listOf(
        LiveModelPreset(
            id = DEFAULT_LIVE_MODEL_ID,
            name = "Gemini Live 1",
            description = "Model Live stabil (GA) untuk percakapan suara dua arah & pembacaan layar real-time.",
            badge = "DEFAULT",
        ),
        LiveModelPreset(
            id = DUPLEX_LIVE_MODEL_ID,
            name = "Gemini Live Duplex 1",
            description = "Full-duplex audio-visual (beta): mendengar, melihat layar, & merespons lebih natural saat disela.",
            badge = "BETA",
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
}

@Serializable
data class LiveTranscriptEntry(
    val id: String,
    val role: String, // "user" | "assistant" | "system"
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isFinal: Boolean = true,
)

data class LiveSessionConfig(
    val modelId: String = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
    val voiceName: String = LiveModelCatalog.DEFAULT_VOICE_NAME,
    val systemInstruction: String = LiveModelCatalog.DEFAULT_SYSTEM_INSTRUCTION,
    val fps: Int = LiveModelCatalog.DEFAULT_FPS,
    val jpegQuality: Int = LiveModelCatalog.DEFAULT_JPEG_QUALITY,
    val maxFrameEdgePx: Int = LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
    val enableDeviceControl: Boolean = true,
)

data class LiveSessionUiState(
    val connectionState: LiveConnectionState = LiveConnectionState.IDLE,
    val isScreenSharing: Boolean = false,
    val isMicMuted: Boolean = false,
    val isModelSpeaking: Boolean = false,
    val activeModelId: String = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
    val voiceName: String = LiveModelCatalog.DEFAULT_VOICE_NAME,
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
    val audioOutputLabel: String = "",
    val statusMessage: String = "Siap memulai sesi Gemini Live",
    val errorMessage: String? = null,
    val transcripts: List<LiveTranscriptEntry> = emptyList(),
)
