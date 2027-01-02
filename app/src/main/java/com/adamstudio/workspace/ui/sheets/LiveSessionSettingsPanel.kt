package com.adamstudio.workspace.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveCapabilitiesStatus
import com.adamstudio.workspace.data.model.LiveDuplexThinkingLevel
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveVoiceEffect
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.ui.components.LiveUiSubAgentConfigBlock
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import com.adamstudio.workspace.ui.components.JarvisHudBadge
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.jarvisCornerBrackets
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

private enum class LiveSettingsCategory(
    val id: String,
    val label: String,
) {
    ALL("all", "Semua"),
    CORE("core", "Inti"),
    PERSONA("persona", "Persona & Suara"),
    STREAM("stream", "Layar"),
    CONTROL("control", "Kontrol & Kursor"),
    PRIVACY("privacy", "Privasi & Izin"),
}

/**
 * Immutable settings-only snapshot isolated from high-frequency audio/frame/timer telemetry
 * so scrolling and toggling controls inside the Live settings drawer stay 60fps+ responsive.
 */
@Immutable
internal data class LiveSettingsSnapshot(
    val activeModelId: String,
    val activeTransportMode: LiveTransportMode,
    val voiceName: String,
    val voiceEffect: LiveVoiceEffect = LiveVoiceEffect.NATURAL,
    val autoOverlayEnabled: Boolean,
    val hasOverlayPermission: Boolean,
    val deviceControlEnabled: Boolean,
    val cursorEnabled: Boolean = true,
    val debugCrosshairEnabled: Boolean = false,
    val isCursorOverlayAttached: Boolean = false,
    val cursorOverlayMode: String = "none",
    val cursorOverlayError: String? = null,
    val cursorOverlayOriginPx: String = "0,0",
    val coordinateDebugLog: List<com.adamstudio.workspace.service.LiveCoordinateLogEntry> = emptyList(),
    val isAccessibilityActive: Boolean,
    val isAccessibilitySettingOnButUnbound: Boolean,
    val streamFps: Int,
    val streamJpegQuality: Int,
    val streamMaxEdgePx: Int,
    val customSystemInstruction: String,
    val uiSubAgentModel: String = "",
    val uiSubAgentDefaultModel: String = ModelCatalog.DEFAULT_FAST_MODEL_ID,
    val uiSubAgentThinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
    val webRtcAudioMode: LiveWebRtcAudioMode,
    val webRtcAntiClipEnabled: Boolean,
    val isLocked: Boolean,
    val personaStyle: LivePersonaStyle = LivePersonaStyle.JARVIS_ADAM,
    val interactionMode: LiveInteractionMode = LiveInteractionMode.OBROLAN,
    val duplexThinkingLevel: LiveDuplexThinkingLevel = LiveDuplexThinkingLevel.HIGH,
    val memoryEnabled: Boolean = true,
    val notificationAccessEnabled: Boolean = true,
    val proactiveNotifAlerts: Boolean = false,
    val confirmSensitiveActions: Boolean = true,
    val workspaceBridgeEnabled: Boolean = true,
    val cameraLookEnabled: Boolean = true,
    val personalSensesEnabled: Boolean = true,
    val capabilitiesStatus: LiveCapabilitiesStatus = LiveCapabilitiesStatus(),
    val savedMemoriesCount: Int = 0,
    val savedRoutinesCount: Int = 0,
)

internal fun bandwidthProfileLabel(fps: Int, jpegQuality: Int, maxEdgePx: Int): String {
    if (fps >= 24) return "Real-Time"
    if (fps >= 10) return "Ultra"
    val score = fps * 2 + when {
        jpegQuality >= 80 -> 3
        jpegQuality >= 60 -> 2
        else -> 1
    } + when {
        maxEdgePx >= 1024 -> 3
        maxEdgePx >= 768 -> 2
        else -> 1
    }
    return when {
        score <= 5 -> "Hemat"
        score <= 8 -> "Seimbang"
        else -> "Tajam"
    }
}

@Composable
internal fun LiveSessionSettingsPanel(
    snapshot: LiveSettingsSnapshot,
    statusAccent: Color,
    onClose: () -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectTransportMode: (LiveTransportMode) -> Unit,
    onSelectVoice: (String) -> Unit,
    onSelectVoiceEffect: (LiveVoiceEffect) -> Unit = {},
    onSelectWebRtcAudioMode: (LiveWebRtcAudioMode) -> Unit,
    onToggleWebRtcAntiClip: (Boolean) -> Unit,
    onToggleAutoOverlay: (Boolean) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onToggleDeviceControl: (Boolean) -> Unit,
    onToggleCursorEnabled: (Boolean) -> Unit = {},
    onToggleDebugCrosshairEnabled: (Boolean) -> Unit = {},
    onRecalibrateCursor: () -> Unit = {},
    onClearCoordinateLog: () -> Unit = {},
    onRequestAccessibilityPermission: () -> Unit,
    onSelectFps: (Int) -> Unit,
    onSelectJpegQuality: (Int) -> Unit,
    onSelectMaxEdgePx: (Int) -> Unit,
    onUpdateSystemInstruction: (String) -> Unit,
    modifier: Modifier = Modifier,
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
    onSelectDuplexThinkingLevel: (LiveDuplexThinkingLevel) -> Unit = {},
) {
    val colors = LocalStudioColors.current
    val editable = !snapshot.isLocked
    val profileLabel = bandwidthProfileLabel(
        fps = snapshot.streamFps,
        jpegQuality = snapshot.streamJpegQuality,
        maxEdgePx = snapshot.streamMaxEdgePx,
    )

    var selectedCategory by remember { mutableStateOf(LiveSettingsCategory.ALL) }
    val showCategory = { cat: LiveSettingsCategory ->
        selectedCategory == LiveSettingsCategory.ALL || selectedCategory == cat
    }
    val caps = snapshot.capabilitiesStatus
    val grantedSensesCount = listOf(
        caps.notificationListenerGranted,
        caps.cameraGranted,
        caps.contactsGranted,
        caps.calendarGranted,
        caps.locationGranted,
        caps.dndPolicyGranted,
        caps.writeSettingsGranted,
    ).count { it }
    val transportShort = if (snapshot.activeTransportMode == LiveTransportMode.WEBRTC) "WebRTC" else "WS"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background),
    ) {
        // Sticky J.A.R.V.I.S. Settings Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.card.copy(alpha = if (colors.isDark) 0.94f else 0.98f)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 788.dp)
                    .fillMaxWidth(),
            ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(statusAccent.copy(alpha = if (colors.isDark) 0.18f else 0.12f))
                        .border(1.dp, statusAccent.copy(alpha = 0.48f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        tint = statusAccent,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Pengaturan Live",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.foreground,
                        )
                        JarvisHudBadge(text = "SYS CFG", accent = statusAccent)
                    }
                    Text(
                        text = "${snapshot.activeModelId} · $transportShort · $grantedSensesCount/7 izin",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (snapshot.isLocked) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = colors.amber.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.50f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = colors.amber,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = "Terkunci",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.amber,
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("live_settings_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Tutup pengaturan Live",
                        tint = colors.mutedForeground,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Live Subsystem Summary Strip (real snapshot state only)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JarvisHudBadge(
                    text = "$transportShort · ${snapshot.interactionMode.badge}",
                    accent = if (snapshot.interactionMode == LiveInteractionMode.KENDALI) colors.emerald else colors.primary,
                    filled = true,
                )
                JarvisHudBadge(
                    text = snapshot.personaStyle.badge,
                    accent = colors.violet,
                )
                JarvisHudBadge(
                    text = "${snapshot.streamFps} FPS · ${snapshot.streamMaxEdgePx}px · $profileLabel",
                    accent = colors.primary,
                )
            }

            // Quick Category Filter Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .testTag("live_settings_filter_bar"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiveSettingsCategory.entries.forEach { category ->
                    val selected = selectedCategory == category
                    StudioInteractiveSurface(
                        onClick = { selectedCategory = category },
                        shape = RoundedCornerShape(9.dp),
                        color = if (selected) statusAccent.copy(alpha = if (colors.isDark) 0.20f else 0.14f) else colors.secondary.copy(alpha = 0.50f),
                        borderColor = if (selected) statusAccent.copy(alpha = 0.65f) else colors.border.copy(alpha = 0.55f),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("live_settings_filter_${category.id}"),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = category.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) statusAccent else colors.mutedForeground,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            }
        }
        StudioGradientHairline(accent = statusAccent, alpha = 0.45f)

        val settingsListState = rememberLazyListState()
        LaunchedEffect(selectedCategory) {
            settingsListState.scrollToItem(0)
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            val sidePadding = ((maxWidth - 760.dp) / 2).coerceAtLeast(14.dp)
            LazyColumn(
                state = settingsListState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("live_settings_list"),
                contentPadding = PaddingValues(horizontal = sidePadding, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            // Card 1: Model & Transport
            if (showCategory(LiveSettingsCategory.CORE)) {
            item(key = "section_model_transport") {
                SettingsGroupCard(
                    title = "MODEL & TRANSPORT",
                    icon = Icons.Filled.Router,
                    accent = colors.emerald,
                    subtitle = if (snapshot.isLocked) "Perubahan berlaku untuk sesi berikutnya." else null,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LiveModelCatalog.PRESET_LIVE_MODELS.forEach { preset ->
                            val selected = snapshot.activeModelId.equals(preset.id, ignoreCase = true)
                            StudioInteractiveSurface(
                                onClick = { if (editable) onSelectModel(preset.id) },
                                enabled = editable,
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) colors.emerald.copy(alpha = 0.13f) else colors.secondary.copy(alpha = 0.42f),
                                borderColor = if (selected) colors.emerald.copy(alpha = 0.58f) else colors.border.copy(alpha = 0.58f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("live_model_option_${preset.id}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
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
                                                color = colors.background.copy(alpha = 0.72f),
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

                        // Custom manual Live model ID input
                        val normalizedActiveModel = LiveModelCatalog.normalizeLiveModelId(snapshot.activeModelId)
                        val isPresetActive = LiveModelCatalog.isPresetLiveModel(normalizedActiveModel)
                        var customModelDraft by remember(normalizedActiveModel) {
                            mutableStateOf(if (isPresetActive) "" else normalizedActiveModel)
                        }
                        val cleanedDraft = customModelDraft
                            .trim()
                            .replace(Regex("^models/", RegexOption.IGNORE_CASE), "")
                            .trim()
                        val previewModelId = cleanedDraft.ifBlank { normalizedActiveModel }
                        val previewProtocol = LiveModelCatalog.protocolForModel(previewModelId)
                        val canApplyCustomModel = editable &&
                            cleanedDraft.isNotBlank() &&
                            !cleanedDraft.equals(normalizedActiveModel, ignoreCase = true)

                        Spacer(modifier = Modifier.height(2.dp))

                        if (!isPresetActive) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.emerald.copy(alpha = 0.13f),
                                border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.58f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("live_model_custom_active_badge"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = "Model Kustom Aktif",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.foreground,
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = colors.background.copy(alpha = 0.72f),
                                            ) {
                                                Text(
                                                    text = "KUSTOM",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.sp,
                                                    color = colors.emerald,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = normalizedActiveModel,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = colors.emerald,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "Model kustom aktif",
                                        tint = colors.emerald,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        StudioInputField(
                            value = customModelDraft,
                            onValueChange = { customModelDraft = it.take(128) },
                            label = "ID Model Live Kustom (Manual)",
                            placeholder = stringResource(R.string.live_settings_model_placeholder),
                            leadingIcon = Icons.Filled.Bolt,
                            monospace = true,
                            singleLine = true,
                            showClearButton = editable,
                            enabled = editable,
                            inputTestTag = "live_model_custom_input",
                            accent = colors.emerald,
                            helperText = when {
                                cleanedDraft.isNotBlank() || !isPresetActive -> {
                                    val protoText = if (previewProtocol == LiveProtocolMode.LIVE_INTERACTIONS) {
                                        "Live Interactions (full-duplex, tanpa input teks)"
                                    } else if (LiveModelCatalog.supportsInteractionsWebRtc(previewModelId)) {
                                        "BidiGenerateContent (WebRTC / WebSocket · mendukung input teks)"
                                    } else {
                                        "BidiGenerateContent (otomatis WebSocket · mendukung input teks)"
                                    }
                                    "Protokol: $protoText"
                                }
                                else -> "Masukkan ID model Live Gemini lain (awalan models/ dibersihkan otomatis)."
                            },
                        )

                        StudioInteractiveSurface(
                            onClick = {
                                if (canApplyCustomModel) {
                                    val normalized = LiveModelCatalog.normalizeLiveModelId(cleanedDraft)
                                    onSelectModel(normalized)
                                }
                            },
                            enabled = canApplyCustomModel,
                            shape = RoundedCornerShape(12.dp),
                            color = if (canApplyCustomModel) colors.emerald.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.35f),
                            borderColor = if (canApplyCustomModel) colors.emerald.copy(alpha = 0.65f) else colors.border.copy(alpha = 0.5f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("live_model_custom_apply_button"),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = if (canApplyCustomModel) colors.emerald else colors.mutedForeground,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (!editable) {
                                        "Terkunci selama sesi aktif"
                                    } else if (cleanedDraft.isNotBlank() && cleanedDraft.equals(normalizedActiveModel, ignoreCase = true)) {
                                        "ID Model Sudah Aktif"
                                    } else {
                                        "Terapkan ID Model"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (canApplyCustomModel) colors.emerald else colors.mutedForeground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = if (snapshot.isLocked) {
                            "TRANSPORT LIVE (berlaku untuk sesi berikutnya)"
                        } else {
                            "TRANSPORT LIVE"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.7.sp,
                        color = colors.mutedForeground,
                    )
                    val activeSupportsWebRtc = LiveModelCatalog.supportsInteractionsWebRtc(snapshot.activeModelId)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LiveModelCatalog.PRESET_TRANSPORTS.forEach { preset ->
                            val isWebRtcOption = preset.mode == LiveTransportMode.WEBRTC
                            val optionEnabled = editable && (!isWebRtcOption || activeSupportsWebRtc)
                            val effectiveSelected = if (activeSupportsWebRtc) {
                                snapshot.activeTransportMode == preset.mode
                            } else {
                                !isWebRtcOption
                            }
                            val tag = if (isWebRtcOption) {
                                "live_transport_option_webrtc"
                            } else {
                                "live_transport_option_websocket"
                            }
                            StudioInteractiveSurface(
                                onClick = { if (optionEnabled) onSelectTransportMode(preset.mode) },
                                enabled = optionEnabled,
                                shape = RoundedCornerShape(12.dp),
                                color = if (effectiveSelected) colors.primary.copy(alpha = 0.14f) else colors.secondary.copy(alpha = 0.42f),
                                borderColor = if (effectiveSelected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.58f),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag(tag),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 9.dp),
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
                                            color = if (effectiveSelected) colors.primary else colors.foreground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (effectiveSelected) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = "Transport terpilih",
                                                tint = colors.primary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (isWebRtcOption && !activeSupportsWebRtc) "WS ONLY" else preset.badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.sp,
                                        color = if (effectiveSelected) colors.primary else colors.mutedForeground,
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = when {
                            !activeSupportsWebRtc -> {
                                val normalized = LiveModelCatalog.normalizeLiveModelId(snapshot.activeModelId)
                                "$normalized memakai BidiGenerateContent, sehingga otomatis terhubung lewat WebSocket (TCP). WebRTC (UDP) hanya tersedia untuk Gemini Live 1 & Duplex."
                            }
                            snapshot.activeTransportMode == LiveTransportMode.WEBRTC ->
                                "WebRTC (UDP) memberi latensi paling responsif dan tetap terkunci sesuai pilihanmu (tanpa pindah otomatis). Gunakan WebSocket (TCP) jika firewall memblokir UDP atau butuh input teks terpisah."
                            else ->
                                "WebSocket (TCP) mengutamakan paket utuh di jaringan lemah dan mendukung input teks terpisah pada model non-duplex (seperti Gemini Live 1 & Gemini 3.8 Live)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = if (snapshot.isLocked) {
                            "THINKING LEVEL DUPLEX (berlaku untuk sesi berikutnya)"
                        } else {
                            "THINKING LEVEL DUPLEX"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.7.sp,
                        color = colors.mutedForeground,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LiveDuplexThinkingLevel.entries.forEach { level ->
                            val selected = snapshot.duplexThinkingLevel == level
                            StudioInteractiveSurface(
                                onClick = { if (editable) onSelectDuplexThinkingLevel(level) },
                                enabled = editable,
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) colors.violet.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.42f),
                                borderColor = if (selected) colors.violet.copy(alpha = 0.65f) else colors.border.copy(alpha = 0.58f),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("live_duplex_thinking_level_${level.apiValue}"),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = level.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) colors.violet else colors.foreground,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = level.badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.sp,
                                        color = if (selected) colors.violet else colors.mutedForeground,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = "${snapshot.duplexThinkingLevel.description} Berlaku untuk model Live Interactions (seperti Gemini Live Duplex 1).",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }
            }

            // Card 1A: Sub-Agen UI (Navigator) — Always editable & non-hardcoded
            if (showCategory(LiveSettingsCategory.CORE)) {
            item(key = "section_ui_subagent") {
                val effectiveSubAgent = ModelCatalog.normalizeModelIdInput(snapshot.uiSubAgentModel)
                    .ifBlank { snapshot.uiSubAgentDefaultModel.ifBlank { ModelCatalog.DEFAULT_FAST_MODEL_ID } }
                SettingsGroupCard(
                    title = "SUB-AGEN UI (NAVIGATOR)",
                    icon = Icons.Filled.AutoAwesome,
                    accent = colors.violet,
                    subtitle = "Langsung berlaku untuk misi klik layar berikutnya (preset atau ID manual).",
                ) {
                    LiveUiSubAgentConfigBlock(
                        explicitModel = snapshot.uiSubAgentModel,
                        effectiveModel = effectiveSubAgent,
                        thinkingLevel = snapshot.uiSubAgentThinkingLevel,
                        onModelChange = onUpdateUiSubAgentModel,
                        onThinkingLevelChange = onSelectUiSubAgentThinkingLevel,
                        accent = colors.violet,
                        tagPrefix = "live_ui_subagent",
                    )
                }
            }
            }

            // Card 1A-0: Mode Sesi Live (Mode Obrolan vs Mode Kendali) — Always editable live!
            if (showCategory(LiveSettingsCategory.CORE)) {
            item(key = "section_interaction_mode") {
                SettingsGroupCard(
                    title = "MODE SESI LIVE",
                    icon = Icons.Filled.Tune,
                    accent = colors.primary,
                    subtitle = "Langsung berlaku meski sesi sedang aktif.",
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LiveInteractionMode.entries.forEach { mode ->
                            val selected = snapshot.interactionMode == mode
                            val accent = if (mode == LiveInteractionMode.KENDALI) colors.emerald else colors.primary
                            StudioInteractiveSurface(
                                onClick = { onSelectInteractionMode(mode) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) accent.copy(alpha = 0.14f) else colors.secondary.copy(alpha = 0.42f),
                                borderColor = if (selected) accent.copy(alpha = 0.62f) else colors.border.copy(alpha = 0.58f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("live_mode_option_${mode.name.lowercase()}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = mode.displayName,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.foreground,
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = colors.background.copy(alpha = 0.72f),
                                            ) {
                                                Text(
                                                    text = mode.badge,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.sp,
                                                    color = if (selected) accent else colors.mutedForeground,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = mode.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.mutedForeground,
                                        )
                                    }
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = "Mode terpilih",
                                            tint = accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }

            // Card 1B: Roleplay Persona & Adaptive Free-Will Harness (Adam)
            if (showCategory(LiveSettingsCategory.PERSONA)) {
            item(key = "section_persona_harness") {
                SettingsGroupCard(
                    title = "PERSONA & ROLEPLAY HARNESS",
                    icon = Icons.Filled.AccessibilityNew,
                    accent = colors.violet,
                    subtitle = if (snapshot.isLocked) "Ubah setelah mengakhiri sesi." else null,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LivePersonaStyle.entries.forEach { style ->
                            val selected = snapshot.personaStyle == style
                            StudioInteractiveSurface(
                                onClick = { if (editable) onSelectPersonaStyle(style) },
                                enabled = editable,
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) colors.violet.copy(alpha = 0.14f) else colors.secondary.copy(alpha = 0.42f),
                                borderColor = if (selected) colors.violet.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.58f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("live_persona_option_${style.name.lowercase()}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = style.displayName,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.foreground,
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = colors.background.copy(alpha = 0.72f),
                                            ) {
                                                Text(
                                                    text = style.badge,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.sp,
                                                    color = if (selected) colors.violet else colors.mutedForeground,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = style.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.mutedForeground,
                                        )
                                    }
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = "Persona terpilih",
                                            tint = colors.violet,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        text = "Instruksi inti harness ditulis dalam Bahasa Inggris agar agen otonom lebih presisi memantau layar & mengontrol perangkat untuk ${LiveConfigRegistry.userName}, sementara suara tetap merespons sesuai bahasa ${LiveConfigRegistry.userName}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }
            }

            // Card 2: Voice & WebRTC Audio Stability
            if (showCategory(LiveSettingsCategory.PERSONA)) {
            item(key = "section_voice_webrtc") {
                SettingsGroupCard(
                    title = "SUARA & STABILITAS WEBRTC",
                    icon = Icons.Filled.GraphicEq,
                    accent = colors.primary,
                    subtitle = if (snapshot.isLocked) "Ubah setelah mengakhiri sesi." else null,
                ) {
                    Text(
                        text = if (snapshot.isLocked) "SUARA (berlaku untuk sesi berikutnya)" else "SUARA",
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.7.sp,
                        color = colors.mutedForeground,
                    )
                    StudioBalancedGrid(
                        items = LiveModelCatalog.PRESET_VOICES,
                        columns = 3,
                        horizontalSpacing = 6.dp,
                        verticalSpacing = 6.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) { voice ->
                        val selected = snapshot.voiceName.equals(voice, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_voice_option_$voice")
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(50))
                                .background(if (selected) colors.primary.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.55f))
                                .border(
                                    1.dp,
                                    if (selected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.55f),
                                    RoundedCornerShape(50),
                                )
                                .clickable(enabled = editable) { onSelectVoice(voice) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = voice,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) colors.primary else colors.foreground,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    HorizontalDivider(color = colors.border.copy(alpha = 0.4f))

                    Text(
                        text = "EFEK VOKAL (DSP REAL-TIME)",
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.7.sp,
                        color = colors.mutedForeground,
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LiveVoiceEffect.entries.forEach { effect ->
                            val selected = snapshot.voiceEffect == effect
                            val effectAccent = when (effect) {
                                LiveVoiceEffect.NATURAL -> colors.primary
                                LiveVoiceEffect.JARVIS_TACTICAL -> colors.emerald
                                LiveVoiceEffect.ROBOTIC_SYNTH -> colors.violet
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) {
                                    effectAccent.copy(alpha = if (colors.isDark) 0.16f else 0.10f)
                                } else {
                                    colors.secondary.copy(alpha = if (colors.isDark) 0.48f else 0.72f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) effectAccent.copy(alpha = 0.65f) else colors.border.copy(alpha = 0.55f),
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onSelectVoiceEffect(effect) }
                                    .testTag("live_voice_effect_option_${effect.name.lowercase()}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = effect.displayName,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (selected) effectAccent else colors.foreground,
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = effectAccent.copy(alpha = 0.18f),
                                            ) {
                                                Text(
                                                    text = effect.badge,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = effectAccent,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = effect.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.mutedForeground,
                                        )
                                        if (effect.recommendedVoiceHint.isNotBlank()) {
                                            Text(
                                                text = effect.recommendedVoiceHint,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = effectAccent.copy(alpha = 0.85f),
                                            )
                                        }
                                    }
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = "Efek vokal terpilih",
                                            tint = effectAccent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (snapshot.voiceEffect.usesPcmDsp && snapshot.activeTransportMode == LiveTransportMode.WEBRTC) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.amber.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.50f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_settings_voice_effect_webrtc_note"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "Efek vokal ${snapshot.voiceEffect.displayName} aktif lewat jalur WebSocket (PCM). WebRTC memutar audio langsung lewat UDP.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.foreground,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.amber.copy(alpha = 0.22f),
                                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.65f)),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = editable) {
                                            onSelectTransportMode(LiveTransportMode.WEBSOCKET)
                                        }
                                        .testTag("live_settings_voice_effect_switch_ws_button"),
                                ) {
                                    Text(
                                        text = "Pakai WS",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.foreground,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = colors.border.copy(alpha = 0.4f))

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
                                Icon(
                                    imageVector = Icons.Filled.SettingsInputAntenna,
                                    contentDescription = null,
                                    tint = colors.primary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "Buffer Anti-Terpotong (SDP)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.foreground,
                                )
                            }
                            Text(
                                text = "Kunci Opus nonstop (tanpa DTX), aktifkan FEC pemulih paket hilang, QoS audio prioritas tinggi, & tahan burst video agar awal kata WebRTC mulus.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                            )
                        }
                        Switch(
                            checked = snapshot.webRtcAntiClipEnabled,
                            onCheckedChange = { if (editable) onToggleWebRtcAntiClip(it) },
                            enabled = editable,
                            modifier = Modifier.testTag("live_webrtc_anticlip_switch"),
                        )
                    }

                    Text(
                        text = "MODE AUDIO WEBRTC",
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.7.sp,
                        color = colors.mutedForeground,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WebRtcAudioModeChip(
                            title = "Komunikasi",
                            subtitle = "AEC speaker penuh",
                            selected = snapshot.webRtcAudioMode == LiveWebRtcAudioMode.COMMUNICATION,
                            enabled = editable,
                            onClick = { onSelectWebRtcAudioMode(LiveWebRtcAudioMode.COMMUNICATION) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("live_webrtc_audio_mode_communication"),
                        )
                        WebRtcAudioModeChip(
                            title = "Media Anti-Gate",
                            subtitle = "Cegah DSP sleep HP",
                            selected = snapshot.webRtcAudioMode == LiveWebRtcAudioMode.MEDIA_ANTI_GATE,
                            enabled = editable,
                            onClick = { onSelectWebRtcAudioMode(LiveWebRtcAudioMode.MEDIA_ANTI_GATE) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("live_webrtc_audio_mode_media"),
                        )
                    }
                    Text(
                        text = if (snapshot.webRtcAudioMode == LiveWebRtcAudioMode.MEDIA_ANTI_GATE) {
                            "Media Anti-Gate memakai jalur USAGE_MEDIA agar speaker tidak 'tidur' saat jeda — paling jernih dengan headset/TWS agar gema tidak masuk ke mic."
                        } else {
                            "Komunikasi cocok untuk speaker HP tanpa headset karena memakai Echo Canceller penuh. Jika awal kata terasa kepotong gate HP, coba Media Anti-Gate."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (snapshot.webRtcAudioMode == LiveWebRtcAudioMode.MEDIA_ANTI_GATE) {
                            colors.amber
                        } else {
                            colors.mutedForeground
                        },
                    )
                }
            }
            }

            // Card 3: Overlay & Device Control
            if (showCategory(LiveSettingsCategory.CONTROL)) {
            item(key = "section_overlay_control") {
                SettingsGroupCard(
                    title = "OVERLAY & KONTROL PERANGKAT",
                    icon = Icons.Filled.PictureInPictureAlt,
                    accent = colors.violet,
                ) {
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
                                text = if (snapshot.hasOverlayPermission) {
                                    "Saat berbagi layar aktif, tampilkan gelembung Live & kembali ke layar utama."
                                } else {
                                    "Izin \"Tampil di atas aplikasi lain\" belum aktif."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (snapshot.hasOverlayPermission) colors.mutedForeground else colors.amber,
                            )
                        }
                        Switch(
                            checked = snapshot.autoOverlayEnabled,
                            onCheckedChange = onToggleAutoOverlay,
                            modifier = Modifier.testTag("live_auto_overlay_switch"),
                        )
                    }

                    if (!snapshot.hasOverlayPermission) {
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
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = "Izinkan Overlay Melayang",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.amber,
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = colors.border.copy(alpha = 0.4f))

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
                                Icon(
                                    imageVector = Icons.Filled.AccessibilityNew,
                                    contentDescription = null,
                                    tint = colors.violet,
                                    modifier = Modifier.size(15.dp),
                                )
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
                                    snapshot.isAccessibilityActive ->
                                        "Aktif: observe layar, tap index, tahan, geser, ketik, alarm, media, volume, senter & lainnya."
                                    snapshot.isAccessibilitySettingOnButUnbound ->
                                        "Toggle di Pengaturan masih ON, tetapi koneksi sistem terputus (umum di HyperOS/MIUI/hemat baterai). Matikan lalu nyalakan ulang, dan atur baterai ke Tanpa Pembatasan."
                                    else ->
                                        "Intent sistem sudah aktif. Aktifkan Aksesibilitas untuk membaca & mengontrol layar."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    snapshot.isAccessibilityActive -> colors.emerald
                                    snapshot.isAccessibilitySettingOnButUnbound -> colors.amber
                                    else -> colors.mutedForeground
                                },
                            )
                        }
                        Switch(
                            checked = snapshot.deviceControlEnabled,
                            onCheckedChange = onToggleDeviceControl,
                            modifier = Modifier.testTag("live_device_control_switch"),
                        )
                    }

                    if (snapshot.deviceControlEnabled && !snapshot.isAccessibilityActive) {
                        val accent = if (snapshot.isAccessibilitySettingOnButUnbound) colors.amber else colors.primary
                        StudioInteractiveSurface(
                            onClick = onRequestAccessibilityPermission,
                            shape = RoundedCornerShape(10.dp),
                            color = accent.copy(alpha = 0.14f),
                            borderColor = accent.copy(alpha = 0.5f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("live_accessibility_button"),
                        ) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (snapshot.isAccessibilitySettingOnButUnbound) {
                                        "Re-bind Aksesibilitas (OFF → ON)"
                                    } else {
                                        "Aktifkan Aksesibilitas Kontrol"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = accent,
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = colors.border.copy(alpha = 0.4f))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Kursor AI Real-Time",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.foreground,
                            )
                            Text(
                                text = "Tampilkan kursor bergerak halus di layar saat AI mengetuk, menahan, atau menggeser koordinat X/Y.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                            )
                            val (cursorStatusText, cursorStatusColor) = when {
                                !snapshot.cursorEnabled ->
                                    "Status: Nonaktif (kursor disembunyikan)" to colors.mutedForeground
                                snapshot.isCursorOverlayAttached && snapshot.cursorOverlayMode == com.adamstudio.workspace.service.LiveCursorOverlayController.MODE_ACCESSIBILITY ->
                                    "Status: Tampil di layar (Overlay Aksesibilitas)" to colors.emerald
                                snapshot.isCursorOverlayAttached && snapshot.cursorOverlayMode == com.adamstudio.workspace.service.LiveCursorOverlayController.MODE_APP_OVERLAY_FALLBACK ->
                                    "Status: Tampil di layar (Overlay Aplikasi cadangan)" to colors.amber
                                !snapshot.cursorOverlayError.isNullOrBlank() ->
                                    "Status: Gagal tampil — ${snapshot.cursorOverlayError}" to colors.destructive
                                !snapshot.isAccessibilityActive ->
                                    "Status: Belum tampil — aktifkan Layanan Aksesibilitas terlebih dahulu" to colors.amber
                                !snapshot.deviceControlEnabled ->
                                    "Status: Nonaktif — aktifkan Kontrol Perangkat di atas" to colors.amber
                                else ->
                                    "Status: Siap — muncul otomatis saat sesi Live aktif" to colors.mutedForeground
                            }
                            Text(
                                text = cursorStatusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = cursorStatusColor,
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .testTag("live_cursor_overlay_status"),
                            )
                        }
                        Switch(
                            checked = snapshot.cursorEnabled,
                            onCheckedChange = onToggleCursorEnabled,
                            modifier = Modifier.testTag("live_cursor_overlay_switch"),
                        )
                    }

                    // Fallback overlay accuracy notice with live origin readout
                    if (snapshot.cursorEnabled &&
                        snapshot.isCursorOverlayAttached &&
                        snapshot.cursorOverlayMode == com.adamstudio.workspace.service.LiveCursorOverlayController.MODE_APP_OVERLAY_FALLBACK
                    ) {
                        Surface(
                            color = colors.amber.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_cursor_fallback_warning"),
                        ) {
                            Text(
                                text = "Mode overlay cadangan aktif (origin=${snapshot.cursorOverlayOriginPx}). Aktifkan Overlay Aksesibilitas agar posisi kursor bebas offset status bar/notch.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.amber,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }

                    HorizontalDivider(color = colors.border.copy(alpha = 0.4f))

                    // Calibration debug crosshair toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Crosshair Debug Kalibrasi",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.foreground,
                            )
                            Text(
                                text = "Tampilkan garis bidik & kotak target sementara (~0.5 detik) saat AI mengetuk layar untuk cek presisi piksel.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                            )
                        }
                        Switch(
                            checked = snapshot.debugCrosshairEnabled,
                            onCheckedChange = onToggleDebugCrosshairEnabled,
                            modifier = Modifier.testTag("live_debug_crosshair_switch"),
                        )
                    }

                    // Quick actions: Re-kalibrasi & Expandable Log Koordinat
                    var showCoordLog by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StudioInteractiveSurface(
                            onClick = onRecalibrateCursor,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.secondary,
                            borderColor = colors.border,
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("live_recalibrate_cursor_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.RestartAlt,
                                    contentDescription = "Re-kalibrasi kursor",
                                    tint = colors.foreground,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Re-kalibrasi",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        StudioInteractiveSurface(
                            onClick = { showCoordLog = !showCoordLog },
                            shape = RoundedCornerShape(10.dp),
                            color = if (showCoordLog) statusAccent.copy(alpha = 0.16f) else colors.secondary,
                            borderColor = if (showCoordLog) statusAccent.copy(alpha = 0.55f) else colors.border,
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("live_coord_log_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Tune,
                                    contentDescription = "Buka log koordinat",
                                    tint = if (showCoordLog) statusAccent else colors.foreground,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Log Koordinat (${snapshot.coordinateDebugLog.size})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (showCoordLog) statusAccent else colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (showCoordLog) {
                        Surface(
                            color = colors.background,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_coord_log_panel"),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Origin: (${snapshot.cursorOverlayOriginPx}) · Mode: ${snapshot.cursorOverlayMode}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                        ),
                                        color = colors.mutedForeground,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (snapshot.coordinateDebugLog.isNotEmpty()) {
                                        StudioInteractiveSurface(
                                            onClick = onClearCoordinateLog,
                                            shape = RoundedCornerShape(8.dp),
                                            color = Color.Transparent,
                                            borderColor = Color.Transparent,
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("live_coord_log_clear_button"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.DeleteSweep,
                                                contentDescription = "Bersihkan log koordinat",
                                                tint = colors.mutedForeground,
                                                modifier = Modifier
                                                    .padding(8.dp)
                                                    .size(16.dp),
                                            )
                                        }
                                    }
                                }
                                if (snapshot.coordinateDebugLog.isEmpty()) {
                                    Text(
                                        text = "Belum ada log ketukan koordinat pada sesi ini.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.mutedForeground,
                                    )
                                } else {
                                    snapshot.coordinateDebugLog.take(8).forEach { entry ->
                                        val snapText = if (entry.snapped) " snap(${entry.dx},${entry.dy})" else ""
                                        val elemText = if (entry.tappedElement.isNotBlank()) " · \"${entry.tappedElement.take(24)}\"" else ""
                                        Text(
                                            text = "${entry.tool} [${entry.coordSpace}] (${entry.finalPx},${entry.finalPy})$snapText$elemText · origin(${entry.overlayOriginX},${entry.overlayOriginY})",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                            ),
                                            color = colors.foreground,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }

            // Card 3B: J.A.R.V.I.S. Sub-Agents & Personal Intelligence
            if (showCategory(LiveSettingsCategory.PRIVACY)) {
            item(key = "section_jarvis_intelligence") {
                val totalSaved = snapshot.savedMemoriesCount + snapshot.savedRoutinesCount
                SettingsGroupCard(
                    title = "SUB-AGENT & KECERDASAN ${LiveConfigRegistry.assistantName.uppercase()}",
                    icon = Icons.Filled.AutoAwesome,
                    accent = colors.emerald,
                    badge = "${snapshot.savedMemoriesCount} memori · ${snapshot.savedRoutinesCount} rutin",
                ) {
                    JarvisToggleRow(
                        title = "Memori Jangka Panjang & Rutin",
                        subtitle = "Simpan fakta preferensi ${LiveConfigRegistry.userName} & jalankan rutin makro multi-langkah.",
                        checked = snapshot.memoryEnabled,
                        onCheckedChange = onToggleMemoryEnabled,
                        switchTag = "live_memory_switch",
                    )
                    if (totalSaved > 0) {
                        StudioInteractiveSurface(
                            onClick = onClearJarvisMemories,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.destructive.copy(alpha = 0.12f),
                            borderColor = colors.destructive.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("live_clear_memory_button"),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteSweep,
                                    contentDescription = null,
                                    tint = colors.destructive,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Hapus Memori & Rutin ($totalSaved)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.destructive,
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = colors.border.copy(alpha = 0.35f))

                    JarvisToggleRow(
                        title = "Jembatan Proyek ${LiveConfigRegistry.appName}",
                        subtitle = "Izinkan ${LiveConfigRegistry.assistantName} membuka proyek, membaca kode, membuat checkpoint & kirim tugas builder.",
                        checked = snapshot.workspaceBridgeEnabled,
                        onCheckedChange = onToggleWorkspaceBridgeEnabled,
                        switchTag = "live_workspace_bridge_switch",
                    )

                    HorizontalDivider(color = colors.border.copy(alpha = 0.35f))

                    JarvisToggleRow(
                        title = "Baca & Balas Notifikasi Masuk",
                        subtitle = "Izinkan tool get_notifications, reply_notification & dismiss_notification.",
                        checked = snapshot.notificationAccessEnabled,
                        onCheckedChange = onToggleNotificationAccessEnabled,
                        switchTag = "live_notif_access_switch",
                    )

                    JarvisToggleRow(
                        title = "Peringatan Proaktif Notifikasi",
                        subtitle = "Beritahu ${LiveConfigRegistry.assistantName} otomatis saat ada pesan baru masuk selama sesi Live aktif.",
                        checked = snapshot.proactiveNotifAlerts && snapshot.notificationAccessEnabled,
                        enabled = snapshot.notificationAccessEnabled,
                        onCheckedChange = onToggleProactiveNotifAlerts,
                        switchTag = "live_proactive_notif_switch",
                    )

                    HorizontalDivider(color = colors.border.copy(alpha = 0.35f))

                    JarvisToggleRow(
                        title = "Kontak, Kalender & Lokasi Pribadi",
                        subtitle = "Aktifkan find_contact, jadwal kalender, lokasi GPS, dan navigasi peta.",
                        checked = snapshot.personalSensesEnabled,
                        onCheckedChange = onTogglePersonalSensesEnabled,
                        switchTag = "live_personal_senses_switch",
                    )

                    JarvisToggleRow(
                        title = "Penglihatan Kamera Fisik",
                        subtitle = "Izinkan capture_camera_look mengambil 1 foto lewat kamera atas perintah.",
                        checked = snapshot.cameraLookEnabled,
                        onCheckedChange = onToggleCameraLookEnabled,
                        switchTag = "live_camera_look_switch",
                    )

                    HorizontalDivider(color = colors.border.copy(alpha = 0.35f))

                    JarvisToggleRow(
                        title = "Konfirmasi Aksi Sensitif",
                        subtitle = "Minta persetujuan sebelum membaca clipboard atau membalas notifikasi (app bank selalu terkunci).",
                        checked = snapshot.confirmSensitiveActions,
                        onCheckedChange = onToggleConfirmSensitiveActions,
                        switchTag = "live_confirm_sensitive_switch",
                    )
                }
            }
            }

            // Card 3C: Android Personal Senses & System Permission Readiness
            if (showCategory(LiveSettingsCategory.PRIVACY)) {
            item(key = "section_jarvis_permissions") {
                val caps = snapshot.capabilitiesStatus
                val readyCount = listOf(
                    caps.notificationListenerGranted,
                    caps.cameraGranted,
                    caps.contactsGranted,
                    caps.calendarGranted,
                    caps.locationGranted,
                    caps.dndPolicyGranted,
                    caps.writeSettingsGranted,
                ).count { it }
                SettingsGroupCard(
                    title = "IZIN PANCA INDERA ANDROID",
                    icon = Icons.Filled.Security,
                    accent = colors.amber,
                    badge = "$readyCount/7 aktif",
                ) {
                    JarvisPermissionRow(
                        label = "Akses Notifikasi",
                        detail = if (caps.notificationListenerDisconnected) {
                            "Izin aktif, tetapi layanan terputus sistem — ketuk Sambungkan"
                        } else {
                            "Baca & balas cepat notifikasi WhatsApp / Telegram"
                        },
                        granted = caps.notificationListenerGranted,
                        isDisconnected = caps.notificationListenerDisconnected,
                        buttonText = if (caps.notificationListenerDisconnected) "Sambungkan" else "Aktifkan",
                        buttonTag = "live_perm_notif_button",
                        onRequest = onRequestNotificationAccessPermission,
                    )
                    JarvisPermissionRow(
                        label = "Kamera Fisik",
                        detail = "Ambil snapshot kamera saat diminta",
                        granted = caps.cameraGranted,
                        buttonText = "Izinkan",
                        buttonTag = "live_perm_camera_button",
                        onRequest = onRequestCameraPermission,
                    )
                    JarvisPermissionRow(
                        label = "Kontak",
                        detail = "Cari nomor telepon & email teman",
                        granted = caps.contactsGranted,
                        buttonText = "Izinkan",
                        buttonTag = "live_perm_contacts_button",
                        onRequest = onRequestContactsPermission,
                    )
                    JarvisPermissionRow(
                        label = "Kalender",
                        detail = "Cek agenda hari ini & buat pengingat",
                        granted = caps.calendarGranted,
                        buttonText = "Izinkan",
                        buttonTag = "live_perm_calendar_button",
                        onRequest = onRequestCalendarPermission,
                    )
                    JarvisPermissionRow(
                        label = "Lokasi GPS",
                        detail = "Baca koordinat & jarak lokasi saat ini",
                        granted = caps.locationGranted,
                        buttonText = "Izinkan",
                        buttonTag = "live_perm_location_button",
                        onRequest = onRequestLocationPermission,
                    )
                    JarvisPermissionRow(
                        label = "Mode Dering & DND",
                        detail = "Ubah dering/senyap & Jangan Ganggu",
                        granted = caps.dndPolicyGranted,
                        buttonText = "Buka Izin",
                        buttonTag = "live_perm_dnd_button",
                        onRequest = onRequestDndPolicyPermission,
                    )
                    JarvisPermissionRow(
                        label = "Ubah Kecerahan Layar",
                        detail = "Atur kecerahan layar lewat perintah suara",
                        granted = caps.writeSettingsGranted,
                        buttonText = "Buka Izin",
                        buttonTag = "live_perm_write_settings_button",
                        onRequest = onRequestWriteSettingsPermission,
                    )
                }
            }
            }

            // Card 4: Screen Stream Quality
            if (showCategory(LiveSettingsCategory.STREAM)) {
            item(key = "section_stream_quality") {
                SettingsGroupCard(
                    title = "KUALITAS STREAM LAYAR",
                    icon = Icons.Filled.HighQuality,
                    accent = colors.primary,
                    badge = profileLabel,
                ) {
                    StudioBalancedGrid(
                        items = LiveModelCatalog.FPS_OPTIONS,
                        columns = 4,
                        horizontalSpacing = 6.dp,
                        verticalSpacing = 6.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) { fps ->
                        OptionChip48(
                            label = "$fps FPS",
                            selected = snapshot.streamFps == fps,
                            enabled = editable,
                            onClick = { onSelectFps(fps) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("live_fps_option_$fps"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LiveModelCatalog.JPEG_QUALITY_OPTIONS.forEach { quality ->
                            OptionChip48(
                                label = "JPEG $quality",
                                selected = snapshot.streamJpegQuality == quality,
                                enabled = editable,
                                onClick = { onSelectJpegQuality(quality) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("live_quality_option_$quality"),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LiveModelCatalog.MAX_FRAME_EDGE_OPTIONS.forEach { edge ->
                            OptionChip48(
                                label = "${edge}px",
                                selected = snapshot.streamMaxEdgePx == edge,
                                enabled = editable,
                                onClick = { onSelectMaxEdgePx(edge) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("live_resolution_option_$edge"),
                            )
                        }
                    }
                    Text(
                        text = "FPS hingga 30 FPS mengirim layar real-time non-stop melalui WebRTC VideoTrack (jalur WebSocket memakai latest-frame-wins agar audio tetap lancar). Untuk sinyal lemah, pilih 1–2 FPS · 512px.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }
            }

            // Card 5: Custom System Instruction
            if (showCategory(LiveSettingsCategory.PERSONA)) {
            item(key = "section_system_instruction") {
                SettingsGroupCard(
                    title = "INSTRUKSI SISTEM KUSTOM (opsional)",
                    icon = Icons.Filled.Tune,
                    accent = colors.mutedForeground,
                    badge = "${snapshot.customSystemInstruction.length}/${LiveModelCatalog.MAX_CUSTOM_INSTRUCTION_CHARS}",
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.62f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            if (snapshot.customSystemInstruction.isEmpty()) {
                                Text(
                                    text = "Kosongkan untuk instruksi default ${LiveConfigRegistry.appName} Live.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.mutedForeground.copy(alpha = 0.75f),
                                )
                            }
                            BasicTextField(
                                value = snapshot.customSystemInstruction,
                                onValueChange = { if (editable) onUpdateSystemInstruction(it) },
                                enabled = editable,
                                textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.foreground),
                                cursorBrush = SolidColor(colors.primary),
                                minLines = 2,
                                maxLines = 5,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("live_system_instruction_input"),
                            )
                        }
                    }
                    if (editable && snapshot.customSystemInstruction.isNotEmpty()) {
                        StudioInteractiveSurface(
                            onClick = { onUpdateSystemInstruction("") },
                            shape = RoundedCornerShape(10.dp),
                            color = colors.secondary.copy(alpha = 0.55f),
                            borderColor = colors.border.copy(alpha = 0.6f),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("live_system_instruction_reset_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.RestartAlt,
                                    contentDescription = null,
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Reset ke Default",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.foreground,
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
}

@Composable
private fun SettingsGroupCard(
    title: String,
    icon: ImageVector,
    accent: Color,
    subtitle: String? = null,
    badge: String? = null,
    content: @Composable () -> Unit,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.card.copy(alpha = if (colors.isDark) 0.90f else 0.99f),
        border = BorderStroke(1.dp, accent.copy(alpha = if (colors.isDark) 0.30f else 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .jarvisCornerBrackets(
                color = accent.copy(alpha = 0.65f),
                length = 8.dp,
                strokeWidth = 1.3.dp,
                inset = 1.dp,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(accent.copy(alpha = if (colors.isDark) 0.17f else 0.11f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.85.sp,
                    color = colors.foreground.copy(alpha = 0.90f),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!badge.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = accent.copy(alpha = 0.15f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.45f),
                                colors.border.copy(alpha = 0.35f),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.amber,
                )
            }
            content()
        }
    }
}

@Composable
private fun WebRtcAudioModeChip(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    StudioInteractiveSurface(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.primary.copy(alpha = 0.14f) else colors.secondary.copy(alpha = 0.42f),
        borderColor = if (selected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.58f),
        modifier = modifier.height(54.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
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
                        contentDescription = "Mode audio terpilih",
                        tint = colors.primary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(1.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = colors.mutedForeground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OptionChip48(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    StudioInteractiveSurface(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        shape = RoundedCornerShape(9.dp),
        color = if (selected) colors.primary.copy(alpha = if (colors.isDark) 0.19f else 0.13f) else colors.secondary.copy(alpha = 0.45f),
        borderColor = if (selected) colors.primary.copy(alpha = 0.68f) else colors.border.copy(alpha = 0.55f),
        modifier = modifier
            .height(48.dp)
            .then(
                if (selected) {
                    Modifier.jarvisCornerBrackets(
                        color = colors.primary.copy(alpha = 0.85f),
                        length = 5.dp,
                        strokeWidth = 1.1.dp,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                maxLines = 1,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) colors.primary else colors.foreground,
            )
        }
    }
}

@Composable
private fun JarvisToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTag: String,
    enabled: Boolean = true,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = if (enabled) colors.foreground else colors.mutedForeground,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(switchTag),
        )
    }
}

@Composable
private fun JarvisPermissionRow(
    label: String,
    detail: String,
    granted: Boolean,
    buttonText: String,
    buttonTag: String,
    onRequest: () -> Unit,
    isDisconnected: Boolean = false,
) {
    val colors = LocalStudioColors.current
    val isReady = granted && !isDisconnected
    val statusColor = if (isReady) colors.emerald else colors.amber
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = statusColor.copy(alpha = if (colors.isDark) 0.07f else 0.05f),
        border = BorderStroke(0.9.dp, statusColor.copy(alpha = if (isReady) 0.30f else 0.36f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(statusColor),
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.foreground,
                    )
                    JarvisHudBadge(
                        text = when {
                            isReady -> "Aktif"
                            isDisconnected -> "Terputus"
                            else -> "Perlu Izin"
                        },
                        accent = statusColor,
                        filled = isReady,
                    )
                }
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.mutedForeground,
                )
            }
            if (!isReady) {
                StudioInteractiveSurface(
                    onClick = onRequest,
                    shape = RoundedCornerShape(9.dp),
                    color = colors.primary.copy(alpha = 0.16f),
                    borderColor = colors.primary.copy(alpha = 0.52f),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag(buttonTag),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    ) {
                        Text(
                            text = buttonText,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                    }
                }
            }
        }
    }
}

