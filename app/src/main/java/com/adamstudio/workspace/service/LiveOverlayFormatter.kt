package com.adamstudio.workspace.service

import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.domain.StudioFormatUtils

/**
 * Immutable display snapshot for [LiveOverlayController] so the overlay diffs exact
 * rendered fields and skips redundant View updates / WindowManager IPC calls.
 */
data class LiveOverlaySnapshot(
    val accentKey: String,
    val pillText: String,
    val expandedTitle: String,
    val metaLine: String,
    val captionText: String,
    val captionRole: String,
    val transportBadge: String,
    val qualityBadge: String,
    val isLive: Boolean,
    val isSpeaking: Boolean,
    val isMuted: Boolean,
    val isScreenSharing: Boolean,
    val isExecutingAction: Boolean,
    val isPrivacyPaused: Boolean,
    val hasPendingApproval: Boolean,
    val approvalKey: String,
    val approvalSummary: String,
    val approvalReason: String,
)

/**
 * Pure formatting and layout-geometry helpers for the floating Gemini Live HUD overlay.
 */
object LiveOverlayFormatter {

    private val PARENTHETICAL_SUFFIX_REGEX = Regex("\\s*\\([^)]*\\)?\\s*$")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    /**
     * Trims verbose trailing parentheticals (e.g. `"Buka Pengaturan (main)"` -> `"Buka Pengaturan"`)
     * and truncates strictly on word boundaries whenever possible so labels never end with `"(m..."`.
     */
    fun truncateAtWordBoundary(rawText: String, maxChars: Int): String {
        val cleaned = rawText
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty() || maxChars <= 0) return ""
        if (cleaned.length <= maxChars) return cleaned

        val target = (maxChars - 1).coerceAtLeast(1)
        val candidate = cleaned.substring(0, target)
        val lastSpace = candidate.lastIndexOf(' ')
        val cut = if (lastSpace >= (maxChars / 2)) {
            candidate.substring(0, lastSpace)
        } else {
            candidate
        }
        val trimmed = cut.trimEnd(' ', ',', '.', ';', ':', '-', '(', '[', '/', '·', '…')
        return if (trimmed.isEmpty()) cleaned.take(target) + "…" else "$trimmed…"
    }

    fun formatCompactActionLabel(rawLabel: String, maxChars: Int = 20): String {
        val stripped = rawLabel
            .replace(PARENTHETICAL_SUFFIX_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        val source = stripped.ifBlank { rawLabel.trim() }
        return truncateAtWordBoundary(source, maxChars)
    }

    fun buildSnapshot(state: LiveSessionUiState): LiveOverlaySnapshot {
        val approval = state.pendingActionApproval
        val isLive = state.connectionState == LiveConnectionState.LIVE
        val accentKey = when {
            state.connectionState == LiveConnectionState.ERROR -> "error"
            approval != null -> "amber"
            state.isPrivacyPaused -> "amber"
            state.isExecutingAction -> "violet"
            state.connectionState == LiveConnectionState.CONNECTING ||
                state.connectionState == LiveConnectionState.RECONNECTING -> "amber"
            state.isMicMuted -> "muted"
            state.isModelSpeaking -> "speaking"
            else -> "live"
        }

        val pillText = when {
            state.connectionState == LiveConnectionState.CONNECTING -> "Menghubungkan…"
            state.connectionState == LiveConnectionState.RECONNECTING -> "Coba ulang"
            state.connectionState == LiveConnectionState.ERROR -> "Koneksi Error"
            approval != null -> "Konfirmasi"
            state.isPrivacyPaused -> "Privasi"
            state.isExecutingAction -> formatCompactActionLabel(
                state.lastDeviceAction.ifBlank { "Menjalankan…" },
                maxChars = 20,
            )
            state.isModelSpeaking -> "Bicara…"
            state.isMicMuted -> "Mic Bisukan"
            state.lastDeviceAction.isNotBlank() && state.deviceActionsExecuted > 0 ->
                formatCompactActionLabel(state.lastDeviceAction, maxChars = 18)
            state.isScreenSharing -> "Live · Layar"
            else -> "Live"
        }

        val expandedTitle = when {
            approval != null -> "Menunggu konfirmasi pengguna"
            state.isPrivacyPaused -> "Privasi · Layar dijeda"
            state.isExecutingAction -> formatCompactActionLabel(
                state.lastDeviceAction.ifBlank { "Menjalankan aksi…" },
                maxChars = 28,
            )
            state.isModelSpeaking -> "Gemini sedang bicara"
            state.isScreenSharing -> "Gemini Live · Layar"
            isLive -> "Gemini Live · Suara"
            state.connectionState == LiveConnectionState.RECONNECTING -> "Menyambung ulang…"
            state.connectionState == LiveConnectionState.ERROR -> "Sesi Terhenti"
            else -> "Gemini Live"
        }

        val duration = StudioFormatUtils.formatDuration(state.elapsedSeconds).ifBlank { "0:00" }
        val shortApp = state.foregroundPackage
            .substringAfterLast('.')
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        val metaParts = buildList {
            add(duration)
            if (shortApp.isNotBlank()) add(truncateAtWordBoundary(shortApp, 14))
            if (state.audioOutputLabel.isNotBlank()) add(state.audioOutputLabel)
            if (state.framesSent > 0) add("${state.framesSent} fr")
            if (state.deviceActionsExecuted > 0) add("${state.deviceActionsExecuted} aksi")
        }

        val latestEntry = state.transcripts.lastOrNull { entry ->
            entry.role == "assistant" || entry.role == "action" || entry.role == "user"
        }
        val (captionRole, captionText) = when {
            approval != null -> "approval" to truncateAtWordBoundary(approval.reason, 96)
            state.isPrivacyPaused -> "system" to "Berbagi layar dijeda otomatis di aplikasi sensitif."
            latestEntry != null -> latestEntry.role to truncateAtWordBoundary(latestEntry.text, 108)
            state.isScreenSharing -> "system" to "Membaca layar & siap menerima perintah suara."
            isLive -> "system" to "Mendengarkan suara Anda secara langsung."
            else -> "system" to truncateAtWordBoundary(state.statusMessage, 96)
        }

        val transportBadge = if (state.activeTransportMode == LiveTransportMode.WEBRTC) "WebRTC" else "WS"
        val qualityBadge = if (state.activeTransportMode == LiveTransportMode.WEBRTC) {
            when (state.webRtcQuality) {
                LiveNetworkQuality.POOR -> "UDP Lemah"
                LiveNetworkQuality.DEGRADED -> "Jitter"
                LiveNetworkQuality.GOOD, LiveNetworkQuality.UNKNOWN -> ""
            }
        } else {
            ""
        }

        return LiveOverlaySnapshot(
            accentKey = accentKey,
            pillText = pillText,
            expandedTitle = expandedTitle,
            metaLine = metaParts.joinToString(" · "),
            captionText = captionText,
            captionRole = captionRole,
            transportBadge = transportBadge,
            qualityBadge = qualityBadge,
            isLive = isLive,
            isSpeaking = state.isModelSpeaking,
            isMuted = state.isMicMuted,
            isScreenSharing = state.isScreenSharing,
            isExecutingAction = state.isExecutingAction,
            isPrivacyPaused = state.isPrivacyPaused,
            hasPendingApproval = approval != null,
            approvalKey = approval?.callId.orEmpty(),
            approvalSummary = approval?.summary.orEmpty(),
            approvalReason = approval?.reason.orEmpty(),
        )
    }

    /**
     * Computes clamped safe-area bounds and snaps horizontally to the nearest edge.
     */
    fun computeSafeSnapPosition(
        screenWidthPx: Int,
        screenHeightPx: Int,
        viewWidthPx: Int,
        viewHeightPx: Int,
        currentX: Int,
        currentY: Int,
        marginPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
    ): Pair<Int, Int> {
        val safeW = viewWidthPx.coerceAtLeast(1)
        val safeH = viewHeightPx.coerceAtLeast(1)
        val centerX = currentX + safeW / 2
        val targetX = if (centerX < screenWidthPx / 2) {
            marginPx
        } else {
            (screenWidthPx - safeW - marginPx).coerceAtLeast(marginPx)
        }
        val minY = (topInsetPx + marginPx).coerceAtLeast(marginPx)
        val maxY = (screenHeightPx - safeH - bottomInsetPx - marginPx).coerceAtLeast(minY)
        val targetY = currentY.coerceIn(minY, maxY)
        return targetX to targetY
    }

    /**
     * Returns true only when WindowManager geometry must be pushed over IPC.
     */
    fun shouldUpdateWindowLayout(
        prevExpanded: Boolean,
        nextExpanded: Boolean,
        prevX: Int,
        nextX: Int,
        prevY: Int,
        nextY: Int,
    ): Boolean = prevExpanded != nextExpanded || prevX != nextX || prevY != nextY

    fun shouldAutoDim(snapshot: LiveOverlaySnapshot, isExpanded: Boolean): Boolean =
        !isExpanded &&
            !snapshot.isSpeaking &&
            !snapshot.isExecutingAction &&
            !snapshot.hasPendingApproval &&
            !snapshot.isPrivacyPaused &&
            snapshot.accentKey != "error"
}
