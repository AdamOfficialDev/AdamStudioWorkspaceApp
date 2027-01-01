package com.adamstudio.workspace.ui.sheets

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.StopScreenShare
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.audio.LiveAudioSource
import com.adamstudio.workspace.audio.LiveAudioTelemetry
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveVoiceEffect
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.LiveActionTicker
import com.adamstudio.workspace.ui.components.LiveCompactPresenceOrb
import com.adamstudio.workspace.ui.components.LivePresenceOrb
import com.adamstudio.workspace.ui.components.LiveQuickCommandEmptyState
import com.adamstudio.workspace.ui.components.LiveReadinessStrip
import com.adamstudio.workspace.ui.components.LiveTranscriptBubble
import com.adamstudio.workspace.ui.components.LiveWebRtcQualityBanner
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Security
import com.adamstudio.workspace.ui.components.JarvisAlertFrame
import com.adamstudio.workspace.ui.components.JarvisHudBadge
import com.adamstudio.workspace.ui.components.JarvisVoiceEffectStrip
import com.adamstudio.workspace.ui.components.LiveSpectrumWaveform
import com.adamstudio.workspace.ui.components.jarvisCornerBrackets
import com.adamstudio.workspace.ui.components.jarvisHudBackdrop
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun LiveSessionSheet(
    state: LiveSessionUiState,
    hasApiKey: Boolean,
    onMinimize: () -> Unit,
    onStartLive: () -> Unit,
    onStopLive: () -> Unit,
    onRequestScreenShare: () -> Unit,
    onStopScreenShare: () -> Unit,
    onToggleMute: () -> Unit,
    onSendText: (String) -> Boolean,
    onSelectModel: (String) -> Unit,
    onSelectVoice: (String) -> Unit,
    onSelectVoiceEffect: (LiveVoiceEffect) -> Unit = {},
    onSelectTransportMode: (LiveTransportMode) -> Unit = {},
    onClearTranscripts: () -> Unit,
    onOpenSettings: () -> Unit,
    autoOverlayEnabled: Boolean = true,
    hasOverlayPermission: Boolean = true,
    onToggleAutoOverlay: (Boolean) -> Unit = {},
    onRequestOverlayPermission: () -> Unit = {},
    onEnterOverlayHomeMode: () -> Unit = {},
    onToggleDeviceControl: (Boolean) -> Unit = {},
    onToggleCursorEnabled: (Boolean) -> Unit = {},
    onToggleDebugCrosshairEnabled: (Boolean) -> Unit = {},
    onRecalibrateCursor: () -> Unit = {},
    onClearCoordinateLog: () -> Unit = {},
    onRequestAccessibilityPermission: () -> Unit = {},
    onSelectFps: (Int) -> Unit = {},
    onSelectJpegQuality: (Int) -> Unit = {},
    onSelectMaxEdgePx: (Int) -> Unit = {},
    onUpdateSystemInstruction: (String) -> Unit = {},
    onSelectWebRtcAudioMode: (LiveWebRtcAudioMode) -> Unit = {},
    onToggleWebRtcAntiClip: (Boolean) -> Unit = {},
    onSwitchToWebSocket: () -> Unit = {},
    onApprovePendingAction: () -> Unit = {},
    onDenyPendingAction: () -> Unit = {},
    onSelectPersonaStyle: (LivePersonaStyle) -> Unit = {},
    onSelectInteractionMode: (LiveInteractionMode) -> Unit = {},
    onToggleMemoryEnabled: (Boolean) -> Unit = {},
    onClearJarvisMemories: () -> Unit = {},
    onToggleNotificationAccessEnabled: (Boolean) -> Unit = {},
    onToggleProactiveNotifAlerts: (Boolean) -> Unit = {},
    onToggleConfirmSensitiveActions: (Boolean) -> Unit = {},
    onToggleWorkspaceBridgeEnabled: (Boolean) -> Unit = {},
    onToggleCameraLookEnabled: (Boolean) -> Unit = {},
    onTogglePersonalSensesEnabled: (Boolean) -> Unit = {},
    onRequestNotificationAccessPermission: () -> Unit = {},
    onRequestDndPolicyPermission: () -> Unit = {},
    onRequestWriteSettingsPermission: () -> Unit = {},
    onRequestCameraPermission: () -> Unit = {},
    onRequestContactsPermission: () -> Unit = {},
    onRequestCalendarPermission: () -> Unit = {},
    onRequestLocationPermission: () -> Unit = {},
    onUpdateUiSubAgentModel: (String) -> Unit = {},
    onSelectUiSubAgentThinkingLevel: (ThinkingLevel) -> Unit = {},
    onSelectDuplexThinkingLevel: (com.adamstudio.workspace.data.model.LiveDuplexThinkingLevel) -> Unit = {},
    trackerUnreadIssueCount: Int = 0,
    onOpenUniversalTracker: () -> Unit = {},
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    var showConfigPanel by remember { mutableStateOf(false) }
    var textDraft by remember { mutableStateOf("") }
    var prevModelSpeaking by remember { mutableStateOf(state.isModelSpeaking) }
    val listState = rememberLazyListState()
    val spectrumBands by LiveAudioTelemetry.spectrumBands.collectAsStateWithLifecycle()
    val audioLevel by LiveAudioTelemetry.audioLevel.collectAsStateWithLifecycle()
    val audioSource by LiveAudioTelemetry.source.collectAsStateWithLifecycle()

    BackHandler {
        if (showConfigPanel) {
            showConfigPanel = false
        } else {
            onMinimize()
        }
    }

    LaunchedEffect(state.transcripts.size, state.transcripts.lastOrNull()?.text, showConfigPanel) {
        if (!showConfigPanel && state.transcripts.isNotEmpty()) {
            listState.animateScrollToItem(state.transcripts.lastIndex)
        }
    }

    val isLive = state.connectionState == LiveConnectionState.LIVE
    val isConnecting = state.connectionState == LiveConnectionState.CONNECTING ||
        state.connectionState == LiveConnectionState.RECONNECTING
    val isError = state.connectionState == LiveConnectionState.ERROR

    LaunchedEffect(state.isModelSpeaking, isLive) {
        if (isLive && state.isModelSpeaking && !prevModelSpeaking) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        prevModelSpeaking = state.isModelSpeaking
    }

    val statusAccent by animateColorAsState(
        targetValue = when {
            state.isExecutingAction -> colors.violet
            state.connectionState == LiveConnectionState.LIVE -> colors.emerald
            state.connectionState == LiveConnectionState.CONNECTING ||
                state.connectionState == LiveConnectionState.RECONNECTING -> colors.amber
            state.connectionState == LiveConnectionState.ERROR -> colors.destructive
            else -> colors.primary
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "live_status_accent",
    )

    val secondaryAccent by animateColorAsState(
        targetValue = when {
            state.isExecutingAction -> colors.primary
            state.isModelSpeaking -> colors.violet
            isLive -> colors.primary
            else -> colors.violet
        },
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "live_secondary_accent",
    )

    val statusBadgeText = when {
        state.isExecutingAction -> "AKSI"
        isLive && state.isModelSpeaking -> "BICARA"
        state.connectionState == LiveConnectionState.LIVE -> "LIVE"
        state.connectionState == LiveConnectionState.CONNECTING -> "CONNECT"
        state.connectionState == LiveConnectionState.RECONNECTING -> "RETRY"
        state.connectionState == LiveConnectionState.ERROR -> "ERROR"
        else -> "SIAP"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .jarvisHudBackdrop(
                statusAccent = statusAccent,
                secondaryAccent = secondaryAccent,
                isDark = colors.isDark,
                // Skip ambient backdrop redraws while the settings drawer is open so scrolling stays fluid.
                enabled = !showConfigPanel,
            )
            .testTag("live_session_sheet"),
    ) {
        // Sibling backdrop intercepts stray taps without merging child semantics or blocking nested scroll/fling.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding(),
        ) {
            // J.A.R.V.I.S. Top Command Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.card.copy(alpha = if (colors.isDark) 0.52f else 0.72f))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                IconButton(
                    onClick = onMinimize,
                    modifier = Modifier.testTag("live_minimize_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "Sembunyikan panel Live",
                        tint = colors.foreground,
                        modifier = Modifier.size(24.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Gemini Live",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.2.sp,
                            color = colors.foreground,
                            maxLines = 1,
                        )
                        JarvisHudBadge(
                            text = LiveConfigRegistry.assistantName,
                            accent = statusAccent,
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = statusAccent.copy(alpha = if (colors.isDark) 0.19f else 0.13f),
                            border = BorderStroke(1.dp, statusAccent.copy(alpha = 0.55f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                PulsingStatusDot(
                                    color = statusAccent,
                                    active = isLive || isConnecting || state.isExecutingAction,
                                    size = 6.dp,
                                )
                                Text(
                                    text = if (isLive && !state.isExecutingAction) {
                                        "$statusBadgeText · ${StudioFormatUtils.formatDuration(state.elapsedSeconds).ifBlank { "0:00" }}"
                                    } else {
                                        statusBadgeText
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    color = statusAccent,
                                )
                            }
                        }
                    }
                    val transportBadge = if (state.activeTransportMode == LiveTransportMode.WEBRTC) "WebRTC" else "WS"
                    val fxTag = if (state.voiceEffect != LiveVoiceEffect.NATURAL) " · ${state.voiceEffect.displayName}" else ""
                    Text(
                        text = "${state.activeModelId} · $transportBadge · suara ${state.voiceName}$fxTag",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (isLive) {
                    IconButton(
                        onClick = onEnterOverlayHomeMode,
                        modifier = Modifier.testTag("live_overlay_home_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PictureInPictureAlt,
                            contentDescription = "Tampilkan overlay & kembali ke layar utama",
                            tint = statusAccent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                if (state.transcripts.isNotEmpty()) {
                    IconButton(
                        onClick = onClearTranscripts,
                        modifier = Modifier.testTag("live_clear_transcripts_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = "Bersihkan transkrip",
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                IconButton(
                    onClick = onOpenUniversalTracker,
                    modifier = Modifier.testTag("live_open_tracker_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.BugReport,
                            contentDescription = "Buka Universal Tracker",
                            tint = if (trackerUnreadIssueCount > 0) colors.destructive else colors.mutedForeground,
                            modifier = Modifier.size(20.dp),
                        )
                        if (trackerUnreadIssueCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(8.dp)
                                    .background(colors.destructive, CircleShape)
                                    .testTag("live_tracker_unread_badge"),
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (showConfigPanel) statusAccent.copy(alpha = 0.20f) else Color.Transparent,
                    border = if (showConfigPanel) BorderStroke(1.dp, statusAccent.copy(alpha = 0.55f)) else null,
                ) {
                    IconButton(
                        onClick = { showConfigPanel = !showConfigPanel },
                        modifier = Modifier.testTag("live_config_toggle_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = "Atur model dan suara Live",
                            tint = if (showConfigPanel) statusAccent else colors.mutedForeground,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            StudioGradientHairline(accent = statusAccent, alpha = 0.55f)

            // Expandable Settings Drawer isolated via immutable settings-only snapshot + LazyColumn
            if (showConfigPanel) {
                val settingsSnapshot = remember(
                    state.activeModelId,
                    state.activeTransportMode,
                    state.voiceName,
                    state.voiceEffect,
                    autoOverlayEnabled,
                    hasOverlayPermission,
                    state.deviceControlEnabled,
                    state.cursorEnabled,
                    state.debugCrosshairEnabled,
                    state.isCursorOverlayAttached,
                    state.cursorOverlayMode,
                    state.cursorOverlayError,
                    state.cursorOverlayOriginPx,
                    state.coordinateDebugLog,
                    state.isAccessibilityActive,
                    state.isAccessibilitySettingOnButUnbound,
                    state.streamFps,
                    state.streamJpegQuality,
                    state.streamMaxEdgePx,
                    state.customSystemInstruction,
                    state.uiSubAgentModel,
                    state.uiSubAgentDefaultModel,
                    state.uiSubAgentThinkingLevel,
                    state.webRtcAudioMode,
                    state.webRtcAntiClipEnabled,
                    state.personaStyle,
                    state.interactionMode,
                    state.duplexThinkingLevel,
                    state.jarvisMemoryEnabled,
                    state.jarvisNotificationAccessEnabled,
                    state.jarvisProactiveNotifAlerts,
                    state.jarvisConfirmSensitiveActions,
                    state.jarvisWorkspaceBridgeEnabled,
                    state.jarvisCameraLookEnabled,
                    state.jarvisPersonalSensesEnabled,
                    state.capabilitiesStatus,
                    state.savedMemoriesCount,
                    state.savedRoutinesCount,
                    isLive,
                    isConnecting,
                ) {
                    LiveSettingsSnapshot(
                        activeModelId = state.activeModelId,
                        activeTransportMode = state.activeTransportMode,
                        voiceName = state.voiceName,
                        voiceEffect = state.voiceEffect,
                        autoOverlayEnabled = autoOverlayEnabled,
                        hasOverlayPermission = hasOverlayPermission,
                        deviceControlEnabled = state.deviceControlEnabled,
                        cursorEnabled = state.cursorEnabled,
                        debugCrosshairEnabled = state.debugCrosshairEnabled,
                        isCursorOverlayAttached = state.isCursorOverlayAttached,
                        cursorOverlayMode = state.cursorOverlayMode,
                        cursorOverlayError = state.cursorOverlayError,
                        cursorOverlayOriginPx = state.cursorOverlayOriginPx,
                        coordinateDebugLog = state.coordinateDebugLog,
                        isAccessibilityActive = state.isAccessibilityActive,
                        isAccessibilitySettingOnButUnbound = state.isAccessibilitySettingOnButUnbound,
                        streamFps = state.streamFps,
                        streamJpegQuality = state.streamJpegQuality,
                        streamMaxEdgePx = state.streamMaxEdgePx,
                        customSystemInstruction = state.customSystemInstruction,
                        uiSubAgentModel = state.uiSubAgentModel,
                        uiSubAgentDefaultModel = state.uiSubAgentDefaultModel,
                        uiSubAgentThinkingLevel = state.uiSubAgentThinkingLevel,
                        webRtcAudioMode = state.webRtcAudioMode,
                        webRtcAntiClipEnabled = state.webRtcAntiClipEnabled,
                        isLocked = isLive || isConnecting,
                        personaStyle = state.personaStyle,
                        interactionMode = state.interactionMode,
                        duplexThinkingLevel = state.duplexThinkingLevel,
                        memoryEnabled = state.jarvisMemoryEnabled,
                        notificationAccessEnabled = state.jarvisNotificationAccessEnabled,
                        proactiveNotifAlerts = state.jarvisProactiveNotifAlerts,
                        confirmSensitiveActions = state.jarvisConfirmSensitiveActions,
                        workspaceBridgeEnabled = state.jarvisWorkspaceBridgeEnabled,
                        cameraLookEnabled = state.jarvisCameraLookEnabled,
                        personalSensesEnabled = state.jarvisPersonalSensesEnabled,
                        capabilitiesStatus = state.capabilitiesStatus,
                        savedMemoriesCount = state.savedMemoriesCount,
                        savedRoutinesCount = state.savedRoutinesCount,
                    )
                }
                LiveSessionSettingsPanel(
                    snapshot = settingsSnapshot,
                    statusAccent = statusAccent,
                    onClose = { showConfigPanel = false },
                    onSelectModel = onSelectModel,
                    onSelectTransportMode = onSelectTransportMode,
                    onSelectVoice = onSelectVoice,
                    onSelectVoiceEffect = onSelectVoiceEffect,
                    onSelectWebRtcAudioMode = onSelectWebRtcAudioMode,
                    onToggleWebRtcAntiClip = onToggleWebRtcAntiClip,
                    onToggleAutoOverlay = onToggleAutoOverlay,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onToggleDeviceControl = onToggleDeviceControl,
                    onToggleCursorEnabled = onToggleCursorEnabled,
                    onToggleDebugCrosshairEnabled = onToggleDebugCrosshairEnabled,
                    onRecalibrateCursor = onRecalibrateCursor,
                    onClearCoordinateLog = onClearCoordinateLog,
                    onRequestAccessibilityPermission = onRequestAccessibilityPermission,
                    onSelectFps = onSelectFps,
                    onSelectJpegQuality = onSelectJpegQuality,
                    onSelectMaxEdgePx = onSelectMaxEdgePx,
                    onUpdateSystemInstruction = onUpdateSystemInstruction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    onSelectPersonaStyle = onSelectPersonaStyle,
                    onSelectInteractionMode = onSelectInteractionMode,
                    onToggleMemoryEnabled = onToggleMemoryEnabled,
                    onClearJarvisMemories = onClearJarvisMemories,
                    onToggleNotificationAccessEnabled = onToggleNotificationAccessEnabled,
                    onToggleProactiveNotifAlerts = onToggleProactiveNotifAlerts,
                    onToggleConfirmSensitiveActions = onToggleConfirmSensitiveActions,
                    onToggleWorkspaceBridgeEnabled = onToggleWorkspaceBridgeEnabled,
                    onToggleCameraLookEnabled = onToggleCameraLookEnabled,
                    onTogglePersonalSensesEnabled = onTogglePersonalSensesEnabled,
                    onRequestNotificationAccessPermission = onRequestNotificationAccessPermission,
                    onRequestDndPolicyPermission = onRequestDndPolicyPermission,
                    onRequestWriteSettingsPermission = onRequestWriteSettingsPermission,
                    onRequestCameraPermission = onRequestCameraPermission,
                    onRequestContactsPermission = onRequestContactsPermission,
                    onRequestCalendarPermission = onRequestCalendarPermission,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onUpdateUiSubAgentModel = onUpdateUiSubAgentModel,
                    onSelectUiSubAgentThinkingLevel = onSelectUiSubAgentThinkingLevel,
                    onSelectDuplexThinkingLevel = onSelectDuplexThinkingLevel,
                )
            } else {
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {

            // Tactical Mode Switcher Rail + Voice Effect Quick Strip (responsive across phone/tablet)
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                val wideHeader = maxWidth >= 600.dp
                val isRtc = state.activeTransportMode == LiveTransportMode.WEBRTC
                val modeBar: @Composable (Modifier) -> Unit = { m ->
                    Row(
                        modifier = m
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.secondary.copy(alpha = if (colors.isDark) 0.58f else 0.78f))
                            .padding(3.dp)
                            .testTag("live_interaction_mode_bar"),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        LiveInteractionMode.entries.forEach { mode ->
                            val selected = state.interactionMode == mode
                            val isKendali = mode == LiveInteractionMode.KENDALI
                            val accent = if (isKendali) colors.emerald else colors.primary
                            StudioInteractiveSurface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectInteractionMode(mode)
                                },
                                shape = RoundedCornerShape(9.dp),
                                color = if (selected) accent.copy(alpha = if (colors.isDark) 0.20f else 0.13f) else Color.Transparent,
                                borderColor = if (selected) accent.copy(alpha = 0.62f) else Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .then(
                                        if (selected) {
                                            Modifier.jarvisCornerBrackets(
                                                color = accent.copy(alpha = 0.85f),
                                                length = 6.dp,
                                                strokeWidth = 1.2.dp,
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .testTag("live_mode_toggle_${mode.name.lowercase()}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        imageVector = if (isKendali) Icons.Filled.Bolt else Icons.Filled.GraphicEq,
                                        contentDescription = null,
                                        tint = if (selected) accent else colors.mutedForeground,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = mode.displayName,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) accent else colors.mutedForeground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    JarvisHudBadge(
                                        text = mode.badge,
                                        accent = if (selected) accent else colors.mutedForeground,
                                        filled = selected,
                                    )
                                }
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (wideHeader) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            modeBar(Modifier.weight(1f))
                            JarvisVoiceEffectStrip(
                                selectedEffect = state.voiceEffect,
                                isWebRtcActive = isRtc,
                                accent = statusAccent,
                                onSelectEffect = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectVoiceEffect(it)
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        modeBar(Modifier.fillMaxWidth())
                        JarvisVoiceEffectStrip(
                            selectedEffect = state.voiceEffect,
                            isWebRtcActive = isRtc,
                            accent = statusAccent,
                            onSelectEffect = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectVoiceEffect(it)
                            },
                        )
                    }

                    // Transparent notice when a DSP voice effect is chosen while on WebRTC UDP
                    AnimatedVisibility(visible = state.voiceEffect.usesPcmDsp && isRtc) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.amber.copy(alpha = if (colors.isDark) 0.13f else 0.09f),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.52f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_voice_effect_webrtc_notice"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = colors.amber,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "Efek ${state.voiceEffect.displayName} aktif lewat WebSocket (PCM).",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.foreground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.amber.copy(alpha = 0.22f),
                                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.65f)),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            if (isLive) onSwitchToWebSocket() else onSelectTransportMode(LiveTransportMode.WEBSOCKET)
                                        }
                                        .testTag("live_voice_effect_webrtc_switch_ws_button"),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 36.dp)
                                            .padding(horizontal = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "Pakai WS",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.foreground,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Missing API Key Warning Banner
            if (!hasApiKey) {
                JarvisAlertFrame(
                    accent = colors.amber,
                    icon = Icons.Filled.Warning,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onOpenSettings() }
                        .testTag("live_missing_key_banner"),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
                        Text(
                            text = "Gemini API Key belum diatur",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                        )
                        Text(
                            text = "Ketuk untuk membuka Pengaturan dan menambahkan API Key.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                        )
                    }
                }
            }

            // Session Error Banner with 1-tap instant reconnect
            if (hasApiKey && isError && !state.errorMessage.isNullOrBlank()) {
                JarvisAlertFrame(
                    accent = colors.destructive,
                    icon = Icons.Filled.Warning,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 5.dp)
                        .testTag("live_error_retry_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Sesi Live terputus",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (state.errorMessage != state.statusMessage) {
                                    state.errorMessage
                                } else {
                                    "Ketuk Ulangi untuk menyambung kembali."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        StudioInteractiveSurface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onStartLive()
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = colors.destructive.copy(alpha = 0.20f),
                            borderColor = colors.destructive.copy(alpha = 0.65f),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("live_retry_session_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "Sambung ulang sesi Live",
                                    tint = colors.foreground,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Ulangi",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.foreground,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            if (state.isPrivacyPaused) {
                JarvisAlertFrame(
                    accent = colors.amber,
                    icon = Icons.Filled.Security,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 5.dp)
                        .testTag("live_privacy_paused_banner"),
                ) {
                    Text(
                        text = "Berbagi layar dijeda otomatis di aplikasi sensitif demi privasi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.foreground,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                    )
                }
            }

            val pendingApproval = state.pendingActionApproval
            if (pendingApproval != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.amber.copy(alpha = if (colors.isDark) 0.14f else 0.09f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.58f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .jarvisCornerBrackets(
                            color = colors.amber.copy(alpha = 0.85f),
                            length = 8.dp,
                            strokeWidth = 1.4.dp,
                            inset = 1.dp,
                        )
                        .testTag("live_pending_approval_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = colors.amber,
                                modifier = Modifier.size(16.dp),
                            )
                            JarvisHudBadge(
                                text = "OTORISASI DIPERLUKAN",
                                accent = colors.amber,
                                filled = true,
                            )
                        }
                        Text(
                            text = "Konfirmasi aksi sensitif: ${pendingApproval.summary}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                        )
                        Text(
                            text = pendingApproval.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StudioInteractiveSurface(
                                onClick = onDenyPendingAction,
                                shape = RoundedCornerShape(10.dp),
                                color = colors.secondary,
                                borderColor = colors.border,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("live_deny_action_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                    Text(
                                        text = "Tolak",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.foreground,
                                    )
                                }
                            }
                            StudioInteractiveSurface(
                                onClick = onApprovePendingAction,
                                shape = RoundedCornerShape(10.dp),
                                color = colors.emerald.copy(alpha = 0.20f),
                                borderColor = colors.emerald.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("live_approve_action_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                    Text(
                                        text = "Izinkan",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.emerald,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (state.activeTransportMode == LiveTransportMode.WEBRTC &&
                (state.webRtcQuality == LiveNetworkQuality.DEGRADED || state.webRtcQuality == LiveNetworkQuality.POOR)
            ) {
                LiveWebRtcQualityBanner(
                    quality = state.webRtcQuality,
                    packetsLost = state.webRtcPacketsLost,
                    jitterMs = state.webRtcJitterMs,
                    onSwitchToWebSocket = onSwitchToWebSocket,
                )
            }

            // Adaptive Hero Command Deck: full orb + spectrum when idle/empty, slim horizontal HUD strip once transcripts start
            val hasTranscripts = state.transcripts.isNotEmpty()
            val showHeroScroll = !hasTranscripts
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                val responsiveOrbSize = when {
                    maxHeight < 420.dp -> 114.dp
                    maxWidth < 360.dp -> 132.dp
                    maxWidth >= 600.dp -> 166.dp
                    else -> 146.dp
                }
                val waveformBarCount = when {
                    maxWidth < 360.dp -> 18
                    maxWidth >= 600.dp -> 32
                    else -> 24
                }

                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (showHeroScroll) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            LiveReadinessStrip(
                                isScreenSharing = state.isScreenSharing,
                                hasOverlayPermission = hasOverlayPermission,
                                isOverlayVisible = state.isOverlayVisible,
                                deviceControlEnabled = state.deviceControlEnabled,
                                isAccessibilityActive = state.isAccessibilityActive,
                                isAccessibilitySettingOnButUnbound = state.isAccessibilitySettingOnButUnbound,
                                onScreenClick = {
                                    if (state.isScreenSharing) onStopScreenShare() else onRequestScreenShare()
                                },
                                onOverlayClick = {
                                    when {
                                        !hasOverlayPermission -> onRequestOverlayPermission()
                                        isLive -> onEnterOverlayHomeMode()
                                        else -> showConfigPanel = true
                                    }
                                },
                                onControlClick = {
                                    when {
                                        !state.deviceControlEnabled -> onToggleDeviceControl(true)
                                        !state.isAccessibilityActive -> onRequestAccessibilityPermission()
                                        else -> showConfigPanel = true
                                    }
                                },
                            )

                            LivePresenceOrb(
                                accent = statusAccent,
                                secondaryAccent = secondaryAccent,
                                isActive = isLive,
                                isConnecting = isConnecting,
                                isSpeaking = state.isModelSpeaking,
                                isExecutingAction = state.isExecutingAction,
                                isMuted = state.isMicMuted,
                                isScreenSharing = state.isScreenSharing,
                                orbSize = responsiveOrbSize,
                                spectrumBands = spectrumBands,
                                audioLevel = audioLevel,
                            )

                            // Real-time audio-reactive spectrum visualizer ribbon
                            LiveSpectrumWaveform(
                                bands = spectrumBands,
                                source = if (audioLevel > 0.015f) audioSource else LiveAudioSource.IDLE,
                                aiAccent = colors.primary,
                                userAccent = colors.emerald,
                                idleAccent = statusAccent,
                                barCount = waveformBarCount,
                                height = 34.dp,
                                modifier = Modifier
                                    .widthIn(max = 360.dp)
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp),
                            )

                            Text(
                                text = state.statusMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isError) colors.destructive else colors.foreground,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )

                            LiveActionTicker(
                                isExecutingAction = state.isExecutingAction,
                                lastActionLabel = state.lastDeviceAction,
                                foregroundPackage = state.foregroundPackage,
                            )

                            if (isLive || state.isScreenSharing || state.framesSent > 0 || state.audioChunksReceived > 0 || state.audioChunksSent > 0 || state.deviceActionsExecuted > 0 || state.protocolDiagnostics.isNotBlank()) {
                                Row(
                                    modifier = Modifier
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (state.isScreenSharing) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.emerald.copy(alpha = 0.14f),
                                            border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.48f)),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                Icon(Icons.Filled.ScreenShare, null, tint = colors.emerald, modifier = Modifier.size(12.dp))
                                                Text(
                                                    text = if (state.screenResolutionLabel.isNotBlank()) {
                                                        "Layar ${state.screenResolutionLabel}"
                                                    } else {
                                                        "Layar Aktif"
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 10.sp,
                                                    color = colors.emerald,
                                                )
                                            }
                                        }
                                    }
                                    if (state.framesSent > 0) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.card.copy(alpha = 0.86f),
                                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
                                        ) {
                                            Text(
                                                text = "${state.framesSent} frame",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                color = colors.mutedForeground,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                    if (isLive || state.audioChunksSent > 0 || state.audioChunksReceived > 0) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.card.copy(alpha = 0.86f),
                                            border = BorderStroke(
                                                1.dp,
                                                if (state.audioChunksReceived > 0) colors.emerald.copy(alpha = 0.45f) else colors.border.copy(alpha = 0.72f),
                                            ),
                                        ) {
                                            val routePrefix = state.audioOutputLabel.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
                                            val micSegment = if (state.isMicActive) "mic ${state.audioChunksSent}" else "mic off"
                                            Text(
                                                text = "${routePrefix}$micSegment · suara ${state.audioChunksReceived}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                color = if (state.audioChunksReceived > 0) colors.emerald else colors.mutedForeground,
                                                modifier = Modifier
                                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                                    .testTag("live_audio_telemetry_pill"),
                                            )
                                        }
                                    }
                                    if (state.deviceActionsExecuted > 0) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.violet.copy(alpha = 0.14f),
                                            border = BorderStroke(1.dp, colors.violet.copy(alpha = 0.48f)),
                                        ) {
                                            Text(
                                                text = "${state.deviceActionsExecuted} aksi",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                color = colors.violet,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                    if (state.activeWatchRulesCount > 0) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.amber.copy(alpha = 0.15f),
                                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.52f)),
                                            modifier = Modifier.testTag("live_active_watcher_pill"),
                                        ) {
                                            Text(
                                                text = state.activeWatchSummary.ifBlank { "${state.activeWatchRulesCount} pantau" },
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                color = colors.amber,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            if (state.protocolDiagnostics.isNotBlank()) {
                                val diagAccent = if (state.protocolHasIssue) colors.amber else colors.mutedForeground
                                val diagBorder = if (state.protocolHasIssue) colors.amber.copy(alpha = 0.58f) else colors.border.copy(alpha = 0.72f)
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (state.protocolHasIssue) colors.amber.copy(alpha = 0.14f) else colors.card.copy(alpha = 0.86f),
                                    border = BorderStroke(1.dp, diagBorder),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                ) {
                                    Text(
                                        text = state.protocolDiagnostics,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = diagAccent,
                                        modifier = Modifier
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                            .testTag("live_protocol_diagnostics_pill"),
                                    )
                                }
                            }

                            if (state.deviceControlEnabled && !state.isAccessibilityActive) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = colors.amber.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.48f)),
                                    modifier = Modifier
                                        .padding(horizontal = 16.dp)
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onRequestAccessibilityPermission() }
                                        .testTag("live_accessibility_status_pill"),
                                ) {
                                    Text(
                                        text = if (state.isAccessibilitySettingOnButUnbound) {
                                            "Koneksi Aksesibilitas putus — ketuk untuk matikan & nyalakan ulang"
                                        } else {
                                            "Ketuk untuk aktifkan baca & kontrol layar (Aksesibilitas)"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.amber,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    )
                                }
                            }

                            StudioGradientHairline(accent = statusAccent, alpha = 0.30f)

                            LiveQuickCommandEmptyState(
                                modelId = state.activeModelId,
                                isLive = isLive,
                                supportsTextInput = state.supportsTextInput,
                                onCommandSelected = { prompt ->
                                    if (isLive) {
                                        onSendText(prompt)
                                    } else {
                                        onStartLive()
                                    }
                                },
                            )
                        }
                    } else {
                        // Active transcript mode: compact HUD telemetry strip with live inline spectrum
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.cardElevated.copy(alpha = if (colors.isDark) 0.78f else 0.94f),
                                border = BorderStroke(1.dp, statusAccent.copy(alpha = 0.38f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .jarvisCornerBrackets(
                                        color = statusAccent.copy(alpha = 0.78f),
                                        length = 7.dp,
                                        strokeWidth = 1.2.dp,
                                        inset = 1.dp,
                                    )
                                    .testTag("live_compact_header"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    LiveCompactPresenceOrb(
                                        accent = statusAccent,
                                        isActive = isLive,
                                        isSpeaking = state.isModelSpeaking,
                                        isExecutingAction = state.isExecutingAction,
                                        isMuted = state.isMicMuted,
                                        isScreenSharing = state.isScreenSharing,
                                        audioLevel = audioLevel,
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            text = state.statusMessage,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isError) colors.destructive else colors.foreground,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        LiveActionTicker(
                                            isExecutingAction = state.isExecutingAction,
                                            lastActionLabel = state.lastDeviceAction,
                                            foregroundPackage = state.foregroundPackage,
                                        )
                                    }
                                    LiveSpectrumWaveform(
                                        bands = spectrumBands,
                                        source = if (audioLevel > 0.015f) audioSource else LiveAudioSource.IDLE,
                                        aiAccent = colors.primary,
                                        userAccent = colors.emerald,
                                        idleAccent = statusAccent,
                                        barCount = 12,
                                        height = 28.dp,
                                        showBaselineRail = false,
                                        modifier = Modifier.width(64.dp),
                                    )
                                }
                            }

                if (isLive || state.isScreenSharing || state.framesSent > 0 || state.audioChunksReceived > 0 || state.audioChunksSent > 0 || state.deviceActionsExecuted > 0 || state.protocolDiagnostics.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.isScreenSharing) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.emerald.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.48f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(Icons.Filled.ScreenShare, null, tint = colors.emerald, modifier = Modifier.size(12.dp))
                                    Text(
                                        text = if (state.screenResolutionLabel.isNotBlank()) {
                                            "Layar ${state.screenResolutionLabel}"
                                        } else {
                                            "Layar Aktif"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = colors.emerald,
                                    )
                                }
                            }
                        }
                        if (state.framesSent > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.card.copy(alpha = 0.86f),
                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
                            ) {
                                Text(
                                    text = "${state.framesSent} frame",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                        if (isLive || state.audioChunksSent > 0 || state.audioChunksReceived > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.card.copy(alpha = 0.86f),
                                border = BorderStroke(
                                    1.dp,
                                    if (state.audioChunksReceived > 0) colors.emerald.copy(alpha = 0.45f) else colors.border.copy(alpha = 0.72f),
                                ),
                            ) {
                                val routePrefix = state.audioOutputLabel.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
                                val micSegment = if (state.isMicActive) "mic ${state.audioChunksSent}" else "mic off"
                                Text(
                                    text = "${routePrefix}$micSegment · suara ${state.audioChunksReceived}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = if (state.audioChunksReceived > 0) colors.emerald else colors.mutedForeground,
                                    modifier = Modifier
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                        .testTag("live_audio_telemetry_pill"),
                                )
                            }
                        }
                        if (state.deviceActionsExecuted > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.violet.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.violet.copy(alpha = 0.48f)),
                            ) {
                                Text(
                                    text = "${state.deviceActionsExecuted} aksi",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = colors.violet,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                        if (state.activeWatchRulesCount > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.amber.copy(alpha = 0.15f),
                                border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.52f)),
                                modifier = Modifier.testTag("live_active_watcher_pill"),
                            ) {
                                Text(
                                    text = state.activeWatchSummary.ifBlank { "${state.activeWatchRulesCount} pantau" },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = colors.amber,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
                if (state.protocolDiagnostics.isNotBlank()) {
                    val diagAccent = if (state.protocolHasIssue) colors.amber else colors.mutedForeground
                    val diagBorder = if (state.protocolHasIssue) colors.amber.copy(alpha = 0.58f) else colors.border.copy(alpha = 0.72f)
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (state.protocolHasIssue) colors.amber.copy(alpha = 0.14f) else colors.card.copy(alpha = 0.86f),
                        border = BorderStroke(1.dp, diagBorder),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    ) {
                        Text(
                            text = state.protocolDiagnostics,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = diagAccent,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("live_protocol_diagnostics_pill"),
                        )
                    }
                }

                if (state.deviceControlEnabled && !state.isAccessibilityActive) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.amber.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.48f)),
                        modifier = Modifier
                            .padding(horizontal = 16.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onRequestAccessibilityPermission() }
                            .testTag("live_accessibility_status_pill"),
                    ) {
                        Text(
                            text = if (state.isAccessibilitySettingOnButUnbound) {
                                "Koneksi Aksesibilitas putus — ketuk untuk matikan & nyalakan ulang"
                            } else {
                                "Ketuk untuk aktifkan baca & kontrol layar (Aksesibilitas)"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.amber,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }

                        StudioGradientHairline(accent = statusAccent, alpha = 0.35f)

                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .testTag("live_transcript_list"),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(state.transcripts, key = { it.id }) { entry ->
                                LiveTranscriptBubble(entry = entry)
                            }
                        }
                    }
                }
            }
            }
            }

            // Optional Text Command Input when Live (hidden for Interactions API voice+screen-only models)
            AnimatedVisibility(visible = isLive && state.supportsTextInput) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.cardElevated.copy(alpha = if (colors.isDark) 0.90f else 0.98f),
                        border = BorderStroke(1.dp, statusAccent.copy(alpha = if (textDraft.isNotBlank()) 0.62f else 0.30f)),
                        modifier = Modifier
                            .weight(1f)
                            .jarvisCornerBrackets(
                                color = statusAccent.copy(alpha = if (textDraft.isNotBlank()) 0.85f else 0.45f),
                                length = 7.dp,
                                strokeWidth = 1.2.dp,
                            ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = ">",
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                color = statusAccent,
                            )
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (textDraft.isEmpty()) {
                                    Text(
                                        text = stringResource(
                                            R.string.live_sheet_input_placeholder,
                                            LiveConfigRegistry.assistantName,
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.mutedForeground.copy(alpha = 0.72f),
                                    )
                                }
                                BasicTextField(
                                    value = textDraft,
                                    onValueChange = { textDraft = it },
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.foreground),
                                    cursorBrush = SolidColor(statusAccent),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                    keyboardActions = KeyboardActions(
                                        onSend = {
                                            if (onSendText(textDraft)) textDraft = ""
                                        },
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("live_text_input"),
                                )
                            }
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (textDraft.isNotBlank()) colors.primary else colors.secondary.copy(alpha = 0.68f),
                        border = BorderStroke(
                            1.dp,
                            if (textDraft.isNotBlank()) colors.primary else colors.border.copy(alpha = 0.6f),
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = textDraft.isNotBlank()) {
                                if (onSendText(textDraft)) textDraft = ""
                            }
                            .testTag("live_send_text_button"),
                    ) {
                        Box(
                            modifier = Modifier.size(48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Kirim teks ke Live",
                                tint = if (textDraft.isNotBlank()) colors.primaryForeground else colors.mutedForeground,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                }
            }
            AnimatedVisibility(visible = isLive && !state.supportsTextInput) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val isRtc = state.activeTransportMode == LiveTransportMode.WEBRTC
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.cardElevated.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = if (isRtc) 4.dp else 12.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Mic,
                                contentDescription = null,
                                tint = if (isRtc) colors.primary else colors.mutedForeground,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (isRtc) {
                                    "Mode WebRTC hanya suara & layar (tanpa ketik teks)."
                                } else {
                                    "${state.activeModelId} · mode suara & layar full-duplex (tanpa input teks terpisah)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.mutedForeground,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("live_duplex_voice_only_note"),
                            )
                            if (isRtc) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colors.primary.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f)),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(50))
                                        .clickable { onSwitchToWebSocket() }
                                        .testTag("live_webrtc_switch_ws_button"),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 36.dp)
                                            .padding(horizontal = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "Beralih ke WebSocket",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primary,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Floating Mark VII Command Console Dock (centered max width for tablets/landscape)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = colors.cardElevated.copy(alpha = if (colors.isDark) 0.94f else 0.98f),
                    border = BorderStroke(1.dp, statusAccent.copy(alpha = if (isLive) 0.50f else 0.30f)),
                    shadowElevation = 12.dp,
                    modifier = Modifier
                        .widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .jarvisCornerBrackets(
                            color = statusAccent.copy(alpha = if (isLive) 0.85f else 0.55f),
                            length = 10.dp,
                            strokeWidth = 1.5.dp,
                            inset = 1.dp,
                        ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Mic Mute / Unmute
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (state.isMicMuted) colors.destructive.copy(alpha = 0.16f) else colors.secondary,
                            border = BorderStroke(
                                1.dp,
                                if (state.isMicMuted) colors.destructive.copy(alpha = 0.55f) else colors.border,
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(enabled = isLive) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleMute()
                                }
                                .testTag("live_mute_button"),
                        ) {
                            Box(
                                modifier = Modifier.size(48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (state.isMicMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                                    contentDescription = if (state.isMicMuted) "Nyalakan mikrofon" else "Bisukan mikrofon",
                                    tint = when {
                                        !isLive -> colors.mutedForeground.copy(alpha = 0.45f)
                                        state.isMicMuted -> colors.destructive
                                        else -> colors.foreground
                                    },
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }

                        // Share Screen / Stop Share hero console bar
                        StudioInteractiveSurface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (state.isScreenSharing) onStopScreenShare() else onRequestScreenShare()
                            },
                            enabled = !isConnecting,
                            shape = RoundedCornerShape(14.dp),
                            color = if (state.isScreenSharing) colors.emerald.copy(alpha = 0.18f) else colors.primary.copy(alpha = 0.15f),
                            borderColor = if (state.isScreenSharing) colors.emerald.copy(alpha = 0.65f) else colors.primary.copy(alpha = 0.55f),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("live_screen_share_button"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = if (state.isScreenSharing) Icons.Filled.StopScreenShare else Icons.Filled.ScreenShare,
                                    contentDescription = null,
                                    tint = if (state.isScreenSharing) colors.emerald else colors.primary,
                                    modifier = Modifier.size(19.dp),
                                )
                                Spacer(modifier = Modifier.width(7.dp))
                                Text(
                                    text = if (state.isScreenSharing) "Henti Layar" else "Bagikan Layar",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (state.isScreenSharing) colors.emerald else colors.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        // Arc Reactor Start / End Live button
                        val showEndButton = isLive || isConnecting
                        val reactorColor = if (showEndButton) colors.destructive else colors.emerald
                        Surface(
                            shape = CircleShape,
                            color = reactorColor.copy(alpha = if (colors.isDark) 0.24f else 0.18f),
                            border = BorderStroke(1.8.dp, reactorColor),
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (showEndButton) onStopLive() else onStartLive()
                                }
                                .testTag("live_start_stop_button"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .background(
                                        Brush.radialGradient(
                                            colors = listOf(reactorColor, reactorColor.copy(alpha = 0.82f)),
                                        ),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isConnecting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.primaryForeground,
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (showEndButton) Icons.Filled.CallEnd else Icons.Filled.PlayArrow,
                                        contentDescription = if (showEndButton) "Akhiri sesi Live" else "Mulai sesi Live",
                                        tint = colors.primaryForeground,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compact floating strip displayed above the chat when a Live Screen Share session
 * is running minimized so the user can return to controls or stop immediately.
 */
@Composable
internal fun ActiveLiveMiniBanner(
    state: LiveSessionUiState,
    onOpenSheet: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val accent = when {
        state.isExecutingAction -> colors.violet
        state.connectionState == LiveConnectionState.LIVE -> colors.emerald
        else -> colors.amber
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = if (colors.isDark) 0.14f else 0.09f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.52f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable { onOpenSheet() }
            .jarvisCornerBrackets(
                color = accent.copy(alpha = 0.85f),
                length = 7.dp,
                strokeWidth = 1.2.dp,
                inset = 1.dp,
            )
            .testTag("active_live_mini_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(accent),
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PulsingStatusDot(color = accent, active = true, size = 8.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = buildString {
                                when {
                                    state.isExecutingAction && state.lastDeviceAction.isNotBlank() -> append(state.lastDeviceAction)
                                    state.connectionState == LiveConnectionState.LIVE -> append("Gemini Live Aktif")
                                    else -> append("Menghubungkan Live…")
                                }
                                if (state.isScreenSharing && !state.isExecutingAction) {
                                    append(if (state.isScreenMonitoringActive) " · Pantau layar aktif" else " · Layar dibagikan")
                                } else if (state.isScreenMonitoringActive && !state.isExecutingAction) {
                                    append(" · Pantau aktif")
                                }
                                if (state.activeWatchRulesCount > 0) {
                                    append(" · ")
                                    append(state.activeWatchSummary.ifBlank { "${state.activeWatchRulesCount} pantau" })
                                }
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        JarvisHudBadge(
                            text = if (state.activeTransportMode == LiveTransportMode.WEBRTC) "RTC" else "WS",
                            accent = accent,
                        )
                    }
                    Text(
                        text = "${state.activeModelId} · ${StudioFormatUtils.formatDuration(state.elapsedSeconds).ifBlank { "0:00" }} · ketuk untuk buka",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = colors.mutedForeground,
                        maxLines = 1,
                    )
                }
                IconButton(
                    onClick = onStop,
                    modifier = Modifier.testTag("active_live_mini_stop_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Akhiri sesi Live",
                        tint = colors.destructive,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
