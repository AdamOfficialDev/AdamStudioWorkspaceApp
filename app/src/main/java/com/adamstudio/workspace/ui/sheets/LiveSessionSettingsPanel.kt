package com.adamstudio.workspace.ui.sheets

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Router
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

/**
 * Immutable settings-only snapshot isolated from high-frequency audio/frame/timer telemetry
 * so scrolling and toggling controls inside the Live settings drawer stay 60fps+ responsive.
 */
@Immutable
internal data class LiveSettingsSnapshot(
    val activeModelId: String,
    val activeTransportMode: LiveTransportMode,
    val voiceName: String,
    val autoOverlayEnabled: Boolean,
    val hasOverlayPermission: Boolean,
    val deviceControlEnabled: Boolean,
    val isAccessibilityActive: Boolean,
    val isAccessibilitySettingOnButUnbound: Boolean,
    val streamFps: Int,
    val streamJpegQuality: Int,
    val streamMaxEdgePx: Int,
    val customSystemInstruction: String,
    val webRtcAudioMode: LiveWebRtcAudioMode,
    val webRtcAntiClipEnabled: Boolean,
    val isLocked: Boolean,
)

internal fun bandwidthProfileLabel(fps: Int, jpegQuality: Int, maxEdgePx: Int): String {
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
    onSelectWebRtcAudioMode: (LiveWebRtcAudioMode) -> Unit,
    onToggleWebRtcAntiClip: (Boolean) -> Unit,
    onToggleAutoOverlay: (Boolean) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onToggleDeviceControl: (Boolean) -> Unit,
    onRequestAccessibilityPermission: () -> Unit,
    onSelectFps: (Int) -> Unit,
    onSelectJpegQuality: (Int) -> Unit,
    onSelectMaxEdgePx: (Int) -> Unit,
    onUpdateSystemInstruction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val editable = !snapshot.isLocked
    val profileLabel = bandwidthProfileLabel(
        fps = snapshot.streamFps,
        jpegQuality = snapshot.streamJpegQuality,
        maxEdgePx = snapshot.streamMaxEdgePx,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background),
    ) {
        // Sticky compact header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.card.copy(alpha = 0.92f))
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Tune,
                contentDescription = null,
                tint = statusAccent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "Pengaturan Live",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.foreground,
                modifier = Modifier.weight(1f),
            )
            if (snapshot.isLocked) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.amber.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.45f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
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
        HorizontalDivider(color = colors.border.copy(alpha = 0.5f))

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("live_settings_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Card 1: Model & Transport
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LiveModelCatalog.PRESET_TRANSPORTS.forEach { preset ->
                            val selected = snapshot.activeTransportMode == preset.mode
                            val tag = if (preset.mode == LiveTransportMode.WEBRTC) {
                                "live_transport_option_webrtc"
                            } else {
                                "live_transport_option_websocket"
                            }
                            StudioInteractiveSurface(
                                onClick = { if (editable) onSelectTransportMode(preset.mode) },
                                enabled = editable,
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) colors.primary.copy(alpha = 0.14f) else colors.secondary.copy(alpha = 0.42f),
                                borderColor = if (selected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.58f),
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

                    Text(
                        text = if (snapshot.activeTransportMode == LiveTransportMode.WEBRTC) {
                            "WebRTC (UDP) memberi latensi paling responsif dan tetap terkunci sesuai pilihanmu (tanpa pindah otomatis). Gunakan WebSocket (TCP) jika firewall memblokir UDP atau butuh input teks terpisah."
                        } else {
                            "WebSocket (TCP) mengutamakan paket utuh di jaringan lemah dan mendukung input teks terpisah pada Gemini Live 1."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }

            // Card 2: Voice & WebRTC Audio Stability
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LiveModelCatalog.PRESET_VOICES.forEach { voice ->
                            val selected = snapshot.voiceName.equals(voice, ignoreCase = true)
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
                                    .clickable(enabled = editable) { onSelectVoice(voice) }
                                    .padding(horizontal = 13.dp, vertical = 8.dp)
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

            // Card 3: Overlay & Device Control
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
                }
            }

            // Card 4: Screen Stream Quality
            item(key = "section_stream_quality") {
                SettingsGroupCard(
                    title = "KUALITAS STREAM LAYAR",
                    icon = Icons.Filled.HighQuality,
                    accent = colors.primary,
                    badge = profileLabel,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(1, 2, 3).forEach { fps ->
                            OptionChip48(
                                label = "$fps FPS",
                                selected = snapshot.streamFps == fps,
                                enabled = editable,
                                onClick = { onSelectFps(fps) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("live_fps_option_$fps"),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(45, 60, 80).forEach { quality ->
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
                        listOf(512, 768, 1024).forEach { edge ->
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
                        text = "FPS & Resolusi mengatur ketajaman dan beban bandwidth berbagi layar (untuk sinyal lemah, pilih 1 FPS · 512px agar suara tetap mulus). Kualitas JPEG berlaku pada WebSocket.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }

            // Card 5: Custom System Instruction
            item(key = "section_system_instruction") {
                SettingsGroupCard(
                    title = "INSTRUKSI SISTEM KUSTOM (opsional)",
                    icon = Icons.Filled.Tune,
                    accent = colors.mutedForeground,
                    badge = "${snapshot.customSystemInstruction.length}/1500",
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
                                    text = "Kosongkan untuk instruksi default Adam Studio Live.",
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
        shape = RoundedCornerShape(16.dp),
        color = colors.card,
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth(),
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
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = colors.mutedForeground,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!badge.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = accent.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }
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
        shape = RoundedCornerShape(10.dp),
        color = if (selected) colors.primary.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.42f),
        borderColor = if (selected) colors.primary.copy(alpha = 0.6f) else colors.border.copy(alpha = 0.55f),
        modifier = modifier.height(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) colors.primary else colors.foreground,
            )
        }
    }
}
