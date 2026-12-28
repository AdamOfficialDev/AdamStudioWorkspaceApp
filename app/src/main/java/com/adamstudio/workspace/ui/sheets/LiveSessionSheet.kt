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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.material3.Switch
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.ui.components.LiveActionTicker
import com.adamstudio.workspace.ui.components.LivePresenceOrb
import com.adamstudio.workspace.ui.components.LiveQuickCommandEmptyState
import com.adamstudio.workspace.ui.components.LiveReadinessStrip
import com.adamstudio.workspace.ui.components.LiveTranscriptBubble
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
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
    onSelectTransportMode: (LiveTransportMode) -> Unit = {},
    onClearTranscripts: () -> Unit,
    onOpenSettings: () -> Unit,
    autoOverlayEnabled: Boolean = true,
    hasOverlayPermission: Boolean = true,
    onToggleAutoOverlay: (Boolean) -> Unit = {},
    onRequestOverlayPermission: () -> Unit = {},
    onEnterOverlayHomeMode: () -> Unit = {},
    onToggleDeviceControl: (Boolean) -> Unit = {},
    onRequestAccessibilityPermission: () -> Unit = {},
    onSelectFps: (Int) -> Unit = {},
    onSelectJpegQuality: (Int) -> Unit = {},
    onSelectMaxEdgePx: (Int) -> Unit = {},
    onUpdateSystemInstruction: (String) -> Unit = {},
    onApprovePendingAction: () -> Unit = {},
    onDenyPendingAction: () -> Unit = {},
) {
    val colors = LocalStudioColors.current
    var showConfigPanel by remember { mutableStateOf(false) }
    var textDraft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    BackHandler(onBack = onMinimize)

    LaunchedEffect(state.transcripts.size, state.transcripts.lastOrNull()?.text) {
        if (state.transcripts.isNotEmpty()) {
            listState.animateScrollToItem(state.transcripts.lastIndex)
        }
    }

    val isLive = state.connectionState == LiveConnectionState.LIVE
    val isConnecting = state.connectionState == LiveConnectionState.CONNECTING ||
        state.connectionState == LiveConnectionState.RECONNECTING
    val isError = state.connectionState == LiveConnectionState.ERROR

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
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            }
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            statusAccent.copy(alpha = if (colors.isDark) 0.19f else 0.10f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.19f),
                        radius = size.width * 0.92f,
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.19f),
                    radius = size.width * 0.92f,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            secondaryAccent.copy(alpha = if (colors.isDark) 0.08f else 0.04f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.85f, size.height * 0.72f),
                        radius = size.width * 0.7f,
                    ),
                    center = Offset(size.width * 0.85f, size.height * 0.72f),
                    radius = size.width * 0.7f,
                )
            }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .testTag("live_session_sheet"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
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

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Text(
                            text = "Gemini Live",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.foreground,
                            maxLines = 1,
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = statusAccent.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, statusAccent.copy(alpha = 0.48f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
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
                                    color = statusAccent,
                                )
                            }
                        }
                    }
                    val transportBadge = if (state.activeTransportMode == LiveTransportMode.WEBRTC) "WebRTC" else "WS"
                    Text(
                        text = "${state.activeModelId} · $transportBadge · suara ${state.voiceName}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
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

            StudioGradientHairline(accent = statusAccent, alpha = 0.55f)

            // Expandable Settings Drawer (occupies body with scroll so bottom dock stays pinned & clickable)
            if (showConfigPanel) {
                Surface(
                    color = colors.card,
                    border = BorderStroke(1.dp, colors.border.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "MODEL LIVE",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.8.sp,
                            color = colors.mutedForeground,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LiveModelCatalog.PRESET_LIVE_MODELS.forEach { preset ->
                                val selected = state.activeModelId.equals(preset.id, ignoreCase = true)
                                StudioInteractiveSurface(
                                    onClick = { if (!isLive && !isConnecting) onSelectModel(preset.id) },
                                    enabled = !isLive && !isConnecting,
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) colors.emerald.copy(alpha = 0.12f) else colors.secondary.copy(alpha = 0.45f),
                                    borderColor = if (selected) colors.emerald.copy(alpha = 0.55f) else colors.border.copy(alpha = 0.6f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("live_model_option_${preset.id}"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = preset.name,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.foreground,
                                                )
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = colors.background.copy(alpha = 0.7f),
                                                ) {
                                                    Text(
                                                        text = preset.badge,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 9.sp,
                                                        color = if (selected) colors.emerald else colors.mutedForeground,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                            Text(
                                                text = preset.description,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.mutedForeground,
                                            )
                                        }
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = "Terpilih",
                                                tint = colors.emerald,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Text(
                            text = if (isLive || isConnecting) "TRANSPORT LIVE (berlaku untuk sesi berikutnya)" else "TRANSPORT LIVE",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.8.sp,
                            color = colors.mutedForeground,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LiveModelCatalog.PRESET_TRANSPORTS.forEach { preset ->
                                val selected = state.activeTransportMode == preset.mode
                                val tag = if (preset.mode == LiveTransportMode.WEBRTC) {
                                    "live_transport_option_webrtc"
                                } else {
                                    "live_transport_option_websocket"
                                }
                                StudioInteractiveSurface(
                                    onClick = { if (!isLive && !isConnecting) onSelectTransportMode(preset.mode) },
                                    enabled = !isLive && !isConnecting,
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) colors.primary.copy(alpha = 0.14f) else colors.secondary.copy(alpha = 0.45f),
                                    borderColor = if (selected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.6f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag(tag),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                text = preset.name,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (selected) colors.primary else colors.foreground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (selected) {
                                                Icon(
                                                    imageVector = Icons.Filled.Check,
                                                    contentDescription = "Transport terpilih",
                                                    tint = colors.primary,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = preset.badge,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.sp,
                                            color = if (selected) colors.primary else colors.mutedForeground,
                                        )
                                    }
                                }
                            }
                        }

                        if (state.activeTransportMode == LiveTransportMode.WEBRTC &&
                            state.activeModelId.equals(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID, ignoreCase = true)
                        ) {
                            Text(
                                text = "WebRTC terhubung lewat endpoint Interactions API real-time. Untuk input teks terpisah, gunakan WebSocket.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                            )
                        }

                        Text(
                            text = if (isLive || isConnecting) "SUARA (berlaku untuk sesi berikutnya)" else "SUARA",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.8.sp,
                            color = colors.mutedForeground,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            LiveModelCatalog.PRESET_VOICES.forEach { voice ->
                                val selected = state.voiceName.equals(voice, ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(50))
                                        .background(if (selected) colors.primary.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.55f))
                                        .border(
                                            1.dp,
                                            if (selected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.55f),
                                            RoundedCornerShape(50),
                                        )
                                        .clickable(enabled = !isLive && !isConnecting) { onSelectVoice(voice) }
                                        .padding(horizontal = 12.dp, vertical = 7.dp)
                                        .testTag("live_voice_option_$voice"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = voice,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) colors.primary else colors.foreground,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = colors.border.copy(alpha = 0.45f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Overlay & kembali ke Home otomatis",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.foreground,
                                )
                                Text(
                                    text = if (hasOverlayPermission) {
                                        "Saat berbagi layar aktif, tampilkan gelembung Live & kembali ke layar utama."
                                    } else {
                                        "Izin \"Tampil di atas aplikasi lain\" belum aktif."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (hasOverlayPermission) colors.mutedForeground else colors.amber,
                                )
                            }
                            Switch(
                                checked = autoOverlayEnabled,
                                onCheckedChange = onToggleAutoOverlay,
                                modifier = Modifier.testTag("live_auto_overlay_switch"),
                            )
                        }

                        if (!hasOverlayPermission) {
                            StudioInteractiveSurface(
                                onClick = onRequestOverlayPermission,
                                shape = RoundedCornerShape(10.dp),
                                color = colors.amber.copy(alpha = 0.14f),
                                borderColor = colors.amber.copy(alpha = 0.5f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("live_overlay_permission_button"),
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Izinkan Overlay Melayang",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.amber,
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = colors.border.copy(alpha = 0.45f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "Kontrol perangkat",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.foreground,
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = colors.violet.copy(alpha = 0.18f),
                                    ) {
                                        Text(
                                            text = "${LiveDeviceActionExecutor.ALL_CANONICAL_TOOLS.size} TOOL",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.violet,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = when {
                                        state.isAccessibilityActive ->
                                            "Aktif: observe layar, tap index, tahan, geser, ketik, alarm, media, volume, senter & lainnya."
                                        state.isAccessibilitySettingOnButUnbound ->
                                            "Toggle di Pengaturan masih ON, tetapi koneksi sistem terputus (umum di HyperOS/MIUI/hemat baterai). Matikan lalu nyalakan ulang, dan atur baterai ke Tanpa Pembatasan."
                                        else ->
                                            "Intent sistem sudah aktif. Aktifkan Aksesibilitas untuk membaca & mengontrol layar."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        state.isAccessibilityActive -> colors.emerald
                                        state.isAccessibilitySettingOnButUnbound -> colors.amber
                                        else -> colors.mutedForeground
                                    },
                                )
                            }
                            Switch(
                                checked = state.deviceControlEnabled,
                                onCheckedChange = onToggleDeviceControl,
                                modifier = Modifier.testTag("live_device_control_switch"),
                            )
                        }

                        if (state.deviceControlEnabled && !state.isAccessibilityActive) {
                            StudioInteractiveSurface(
                                onClick = onRequestAccessibilityPermission,
                                shape = RoundedCornerShape(10.dp),
                                color = (if (state.isAccessibilitySettingOnButUnbound) colors.amber else colors.primary).copy(alpha = 0.14f),
                                borderColor = (if (state.isAccessibilitySettingOnButUnbound) colors.amber else colors.primary).copy(alpha = 0.5f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("live_accessibility_button"),
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (state.isAccessibilitySettingOnButUnbound) {
                                            "Re-bind Aksesibilitas (OFF → ON)"
                                        } else {
                                            "Aktifkan Aksesibilitas Kontrol"
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (state.isAccessibilitySettingOnButUnbound) colors.amber else colors.primary,
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = colors.border.copy(alpha = 0.45f))

                        Text(
                            text = "KUALITAS STREAM LAYAR",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.8.sp,
                            color = colors.mutedForeground,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(1, 2, 3).forEach { fps ->
                                val selected = state.streamFps == fps
                                StudioInteractiveSurface(
                                    onClick = { if (!isLive && !isConnecting) onSelectFps(fps) },
                                    enabled = !isLive && !isConnecting,
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) colors.primary.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.45f),
                                    borderColor = if (selected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.55f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("live_fps_option_$fps"),
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                        Text(
                                            text = "$fps FPS",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = if (selected) colors.primary else colors.foreground,
                                        )
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(45, 60, 80).forEach { quality ->
                                val selected = state.streamJpegQuality == quality
                                StudioInteractiveSurface(
                                    onClick = { if (!isLive && !isConnecting) onSelectJpegQuality(quality) },
                                    enabled = !isLive && !isConnecting,
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) colors.primary.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.45f),
                                    borderColor = if (selected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.55f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("live_quality_option_$quality"),
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                        Text(
                                            text = "JPEG $quality",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = if (selected) colors.primary else colors.foreground,
                                        )
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(512, 768, 1024).forEach { edge ->
                                val selected = state.streamMaxEdgePx == edge
                                StudioInteractiveSurface(
                                    onClick = { if (!isLive && !isConnecting) onSelectMaxEdgePx(edge) },
                                    enabled = !isLive && !isConnecting,
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) colors.primary.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.45f),
                                    borderColor = if (selected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.55f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("live_resolution_option_$edge"),
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                        Text(
                                            text = "${edge}px",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = if (selected) colors.primary else colors.foreground,
                                        )
                                    }
                                }
                            }
                        }

                        Text(
                            text = "INSTRUKSI SISTEM KUSTOM (opsional)",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.8.sp,
                            color = colors.mutedForeground,
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.background.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                if (state.customSystemInstruction.isEmpty()) {
                                    Text(
                                        text = "Kosongkan untuk instruksi default Adam Studio Live.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.mutedForeground.copy(alpha = 0.75f),
                                    )
                                }
                                BasicTextField(
                                    value = state.customSystemInstruction,
                                    onValueChange = { if (!isLive && !isConnecting) onUpdateSystemInstruction(it) },
                                    enabled = !isLive && !isConnecting,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.foreground),
                                    cursorBrush = SolidColor(colors.primary),
                                    minLines = 2,
                                    maxLines = 4,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("live_system_instruction_input"),
                                )
                            }
                        }
                    }
                }
            } else {
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {

            // Missing API Key Warning Banner
            if (!hasApiKey) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.amber.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.42f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .clickable { onOpenSettings() }
                        .testTag("live_missing_key_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Filled.Warning, null, tint = colors.amber, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Gemini API Key belum diatur",
                                style = MaterialTheme.typography.labelLarge,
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
            }

            if (state.isPrivacyPaused) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.amber.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("live_privacy_paused_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Filled.Warning, null, tint = colors.amber, modifier = Modifier.size(18.dp))
                        Text(
                            text = "Berbagi layar dijeda otomatis di aplikasi sensitif demi privasi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.foreground,
                        )
                    }
                }
            }

            val pendingApproval = state.pendingActionApproval
            if (pendingApproval != null) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.amber.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("live_pending_approval_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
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
                                color = colors.emerald.copy(alpha = 0.18f),
                                borderColor = colors.emerald.copy(alpha = 0.6f),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("live_approve_action_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                    Text(
                                        text = "Izinkan",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.emerald,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Hero Command Deck: Readiness Strip + Resonance Orb + Status + Action Ticker + Telemetry
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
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

                if (isLive || state.isScreenSharing || state.framesSent > 0 || state.audioChunksReceived > 0 || state.audioChunksSent > 0 || state.deviceActionsExecuted > 0) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.isScreenSharing) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.emerald.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.45f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(Icons.Filled.ScreenShare, null, tint = colors.emerald, modifier = Modifier.size(13.dp))
                                    Text(
                                        text = if (state.screenResolutionLabel.isNotBlank()) {
                                            "Layar ${state.screenResolutionLabel}"
                                        } else {
                                            "Layar Aktif"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = colors.emerald,
                                    )
                                }
                            }
                        }
                        if (state.framesSent > 0) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.card,
                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                            ) {
                                Text(
                                    text = "${state.framesSent} frame",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            }
                        }
                        if (isLive || state.audioChunksSent > 0 || state.audioChunksReceived > 0) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.card,
                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                            ) {
                                val routePrefix = state.audioOutputLabel.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
                                val micSegment = if (state.isMicActive) "mic ${state.audioChunksSent}" else "mic off"
                                Text(
                                    text = "${routePrefix}$micSegment · suara ${state.audioChunksReceived}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = if (state.audioChunksReceived > 0) colors.emerald else colors.mutedForeground,
                                    modifier = Modifier
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                        .testTag("live_audio_telemetry_pill"),
                                )
                            }
                        }
                        if (state.deviceActionsExecuted > 0) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.violet.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.violet.copy(alpha = 0.45f)),
                            ) {
                                Text(
                                    text = "${state.deviceActionsExecuted} aksi",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.violet,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }

                if (state.deviceControlEnabled && !state.isAccessibilityActive) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.amber.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.42f)),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(50))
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
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            HorizontalDivider(color = colors.border.copy(alpha = 0.45f))

            // Real-time Transcript Area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                if (state.transcripts.isEmpty()) {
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
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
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

            // Optional Text Steering Input when Live (hidden for Interactions API voice+screen-only models)
            AnimatedVisibility(visible = isLive && state.supportsTextInput) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = colors.cardElevated,
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (textDraft.isEmpty()) {
                                Text(
                                    text = "Ketik perintah cepat ke Live…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.mutedForeground.copy(alpha = 0.75f),
                                )
                            }
                            BasicTextField(
                                value = textDraft,
                                onValueChange = { textDraft = it },
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.foreground),
                                cursorBrush = SolidColor(colors.primary),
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
                    Surface(
                        shape = CircleShape,
                        color = if (textDraft.isNotBlank()) colors.primary else colors.secondary.copy(alpha = 0.65f),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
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
            AnimatedVisibility(visible = isLive && !state.supportsTextInput) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val noteText = if (state.activeTransportMode == LiveTransportMode.WEBRTC) {
                        "${state.activeModelId} · WebRTC (UDP) suara & layar full-duplex — beralih ke WebSocket untuk input teks terpisah"
                    } else {
                        "${state.activeModelId} · mode suara & layar full-duplex (tanpa input teks terpisah)"
                    }
                    Text(
                        text = noteText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.mutedForeground,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("live_duplex_voice_only_note"),
                    )
                }
            }

            // Floating Capsule Bottom Dock
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(30.dp),
                    color = colors.cardElevated.copy(alpha = if (colors.isDark) 0.96f else 0.98f),
                    border = BorderStroke(1.dp, statusAccent.copy(alpha = if (isLive) 0.42f else 0.25f)),
                    shadowElevation = 10.dp,
                    modifier = Modifier.fillMaxWidth(),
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
                            shape = CircleShape,
                            color = if (state.isMicMuted) colors.destructive.copy(alpha = 0.16f) else colors.secondary,
                            border = BorderStroke(
                                1.dp,
                                if (state.isMicMuted) colors.destructive.copy(alpha = 0.5f) else colors.border,
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .clickable(enabled = isLive) { onToggleMute() }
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

                        // Share Screen / Stop Share hero pill
                        StudioInteractiveSurface(
                            onClick = {
                                if (state.isScreenSharing) onStopScreenShare() else onRequestScreenShare()
                            },
                            enabled = !isConnecting,
                            shape = RoundedCornerShape(24.dp),
                            color = if (state.isScreenSharing) colors.emerald.copy(alpha = 0.18f) else colors.primary.copy(alpha = 0.16f),
                            borderColor = if (state.isScreenSharing) colors.emerald.copy(alpha = 0.62f) else colors.primary.copy(alpha = 0.52f),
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

                        // Start / End Live button
                        val showEndButton = isLive || isConnecting
                        Surface(
                            shape = CircleShape,
                            color = if (showEndButton) colors.destructive else colors.emerald,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .clickable { if (showEndButton) onStopLive() else onStartLive() }
                                .testTag("live_start_stop_button"),
                        ) {
                            Box(
                                modifier = Modifier.size(48.dp),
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
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.13f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable { onOpenSheet() }
            .testTag("active_live_mini_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PulsingStatusDot(color = accent, active = true, size = 7.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = buildString {
                        when {
                            state.isExecutingAction && state.lastDeviceAction.isNotBlank() -> append(state.lastDeviceAction)
                            state.connectionState == LiveConnectionState.LIVE -> append("Gemini Live Aktif")
                            else -> append("Menghubungkan Live…")
                        }
                        if (state.isScreenSharing && !state.isExecutingAction) append(" · Layar dibagikan")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${state.activeModelId} · ${StudioFormatUtils.formatDuration(state.elapsedSeconds).ifBlank { "0:00" }} · ketuk untuk buka",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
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
