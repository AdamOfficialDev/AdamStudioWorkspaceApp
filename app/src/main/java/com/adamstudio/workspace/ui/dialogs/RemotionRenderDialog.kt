package com.adamstudio.workspace.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.RemotionRenderArtifact
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.listRemotionAudioTracks
import com.adamstudio.workspace.data.remote.parseRemotionCompositions
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import org.json.JSONObject
import java.util.Locale

private val DIALOG_FRAME_RANGE_RX = Regex("""^\d{1,7}(?:-\d{1,7})?$""")

@Composable
fun RemotionRenderDialog(
    workspace: VirtualWorkspace,
    daytonaBusy: Boolean,
    onRender: (
        compositionId: String,
        codec: String,
        renderType: String,
        scale: Double,
        muted: Boolean,
        frameRange: String?,
        propsJson: JSONObject?,
    ) -> Unit,
    onQuickGenerateAudio: (
        kind: String,
        style: String,
        voiceText: String,
        voiceName: String,
        durationSec: Double,
        deliveryStyle: String,
    ) -> Unit,
    onOpenRenderedMedia: (RemotionRenderArtifact) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val compositions = remember(workspace.files) { parseRemotionCompositions(workspace.files) }
    val audioTracks = remember(workspace.files) { listRemotionAudioTracks(workspace.files) }

    var activeSection by remember { mutableIntStateOf(0) } // 0 = Render, 1 = Audio Studio
    var selectedCompId by remember(compositions) { mutableStateOf(compositions.firstOrNull()?.id ?: "MainVideo") }
    var selectedRenderType by remember { mutableStateOf("video") } // "video" | "still"
    var selectedCodec by remember { mutableStateOf("h264") } // h264 | vp8 | gif | png
    var selectedScale by remember { mutableDoubleStateOf(1.0) }
    var includeAudio by remember(audioTracks) { mutableStateOf(audioTracks.isNotEmpty()) }
    var frameRangeInput by remember { mutableStateOf("") }
    var propsJsonInput by remember { mutableStateOf("") }

    // Audio Studio state
    var audioKind by remember { mutableStateOf("bgm") } // bgm | sfx | voiceover
    var selectedBgmStyle by remember { mutableStateOf("tech-pulse") }
    var selectedSfxStyle by remember { mutableStateOf("whoosh") }
    var voiceScript by remember { mutableStateOf("Selamat datang! Ini adalah demo motion graphics Remotion dengan audio tersinkronisasi.") }
    var voiceDeliveryStyle by remember { mutableStateOf("") }
    var selectedVoiceName by remember { mutableStateOf("Kore") }

    val selectedComp = compositions.find { it.id == selectedCompId } ?: compositions.first()
    val trimmedRange = frameRangeInput.trim()
    val rangeError = remember(trimmedRange) {
        if (trimmedRange.isEmpty()) {
            null
        } else if (!DIALOG_FRAME_RANGE_RX.matches(trimmedRange)) {
            "Format harus angka (mis. 45) atau rentang start-end (mis. 0-180)"
        } else if (trimmedRange.contains('-')) {
            val s = trimmedRange.substringBefore('-').toIntOrNull() ?: 0
            val e = trimmedRange.substringAfter('-').toIntOrNull() ?: 0
            if (e < s) "Frame akhir ($e) harus >= frame awal ($s)" else null
        } else {
            null
        }
    }
    val parsedPropsResult = remember(propsJsonInput) {
        val raw = propsJsonInput.trim()
        if (raw.isEmpty()) {
            null to null
        } else {
            runCatching { JSONObject(raw) }.fold(
                onSuccess = { obj -> obj to null },
                onFailure = { err -> null to ("JSON props tidak valid: ${err.message ?: "periksa sintaks"}") },
            )
        }
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 520.dp,
        maxHeight = 680.dp,
        accentColor = colors.violet,
    ) {
        StudioDialogHeader(
            icon = if (activeSection == 0) Icons.Filled.MovieCreation else Icons.Filled.GraphicEq,
            title = "Remotion Studio & Audio",
            subtitle = if (activeSection == 0) {
                "Atur format, resolusi, dan trek suara sebelum render di VM."
            } else {
                "Buat BGM, SFX, atau Voiceover AI langsung ke public/audio/."
            },
            accent = colors.violet,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                Triple(0, "Render Output", Icons.Filled.MovieCreation),
                Triple(1, "Audio Studio (${audioTracks.size})", Icons.Filled.Audiotrack),
            ).forEach { (idx, label, icon) ->
                val selected = activeSection == idx
                StudioInteractiveSurface(
                    onClick = { activeSection = idx },
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) colors.violet.copy(alpha = 0.18f) else colors.secondary,
                    borderColor = if (selected) colors.violet.copy(alpha = 0.55f) else colors.border,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(if (idx == 0) "remotion_tab_render" else "remotion_tab_audio"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = label,
                            tint = if (selected) colors.violet else colors.mutedForeground,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) colors.violet else colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val latestRender = workspace.latestRemotionRender
            if (latestRender != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.emerald.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = "Hasil render terakhir siap diunduh",
                            tint = colors.emerald,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = latestRender.fileName,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${latestRender.compositionId} • ${StudioFormatUtils.formatBytes(latestRender.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.emerald,
                            )
                        }
                        StudioInteractiveSurface(
                            onClick = { onOpenRenderedMedia(latestRender) },
                            shape = RoundedCornerShape(9.dp),
                            color = colors.emerald.copy(alpha = 0.2f),
                            borderColor = colors.emerald.copy(alpha = 0.55f),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("remotion_open_latest_render_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = "Putar atau unduh video terakhir",
                                    tint = colors.emerald,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Putar / Unduh",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.emerald,
                                )
                            }
                        }
                    }
                }
            }

            if (activeSection == 0) {
                // Composition picker
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Komposisi (${selectedComp.width}×${selectedComp.height} • ${String.format(Locale.US, "%.1fs", selectedComp.durationSeconds)} @ ${selectedComp.fps}fps)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.mutedForeground,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        compositions.forEach { comp ->
                            val isSel = comp.id == selectedCompId
                            StudioInteractiveSurface(
                                onClick = { selectedCompId = comp.id },
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSel) colors.violet.copy(alpha = 0.16f) else colors.secondary,
                                borderColor = if (isSel) colors.violet.copy(alpha = 0.55f) else colors.border,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = comp.id,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isSel) colors.violet else colors.foreground,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }
                }

                // Format picker
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Format Output",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.mutedForeground,
                    )
                    val formats = listOf(
                        Triple("MP4 (H.264)", "video", "h264"),
                        Triple("WebM (VP8)", "video", "vp8"),
                        Triple("GIF", "video", "gif"),
                        Triple("Cover PNG", "still", "png"),
                    )
                    StudioBalancedGrid(
                        items = formats,
                        columns = 2,
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 8.dp,
                    ) { (label, rType, codecVal) ->
                        val isSel = selectedRenderType == rType && selectedCodec == codecVal
                        StudioInteractiveSurface(
                            onClick = {
                                selectedRenderType = rType
                                selectedCodec = codecVal
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSel) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                            borderColor = if (isSel) colors.primary.copy(alpha = 0.55f) else colors.border,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            ) {
                                Icon(
                                    imageVector = if (rType == "still") Icons.Filled.PhotoCamera else Icons.Filled.MovieCreation,
                                    contentDescription = label,
                                    tint = if (isSel) colors.primary else colors.mutedForeground,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSel) colors.primary else colors.foreground,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // Scale / Resolution picker
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Skala Resolusi",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.mutedForeground,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            0.67 to "Draft 720p (0.67x)",
                            1.0 to "Full HD (1.0x)",
                        ).forEach { (sc, label) ->
                            val isSel = kotlin.math.abs(selectedScale - sc) < 0.05
                            StudioInteractiveSurface(
                                onClick = { selectedScale = sc },
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSel) colors.emerald.copy(alpha = 0.15f) else colors.secondary,
                                borderColor = if (isSel) colors.emerald.copy(alpha = 0.5f) else colors.border,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSel) colors.emerald else colors.foreground,
                                    )
                                }
                            }
                        }
                    }
                }

                // Audio toggle card
                if (selectedRenderType == "video" && selectedCodec != "gif") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.secondary,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = if (includeAudio) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                                contentDescription = "Toggle audio render",
                                tint = if (includeAudio) colors.emerald else colors.mutedForeground,
                                modifier = Modifier.size(20.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Sertakan Suara & Musik (Audio)",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                )
                                Text(
                                    text = if (audioTracks.isEmpty()) {
                                        "Belum ada file di public/audio/ — tambahkan di tab Audio Studio"
                                    } else {
                                        "${audioTracks.size} trek audio aktif siap di-mux"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.5.sp,
                                    color = colors.mutedForeground,
                                )
                            }
                            Switch(
                                checked = includeAudio,
                                onCheckedChange = { includeAudio = it },
                                modifier = Modifier.testTag("remotion_include_audio_switch"),
                            )
                        }
                    }
                }

                // Optional Frame Range + Input Props JSON
                StudioInputField(
                    value = frameRangeInput,
                    onValueChange = { frameRangeInput = it },
                    label = if (selectedRenderType == "still") "Nomor Frame Still (opsional, mis. 45)" else "Rentang Frame (opsional, mis. 0-180)",
                    placeholder = if (selectedRenderType == "still") "0" else "0-${selectedComp.durationInFrames}",
                    leadingIcon = Icons.Filled.MovieCreation,
                    monospace = true,
                    singleLine = true,
                    accent = colors.violet,
                )
                if (rangeError != null) {
                    Text(
                        text = rangeError,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                StudioInputField(
                    value = propsJsonInput,
                    onValueChange = { propsJsonInput = it },
                    label = "Input Props JSON Override (opsional)",
                    placeholder = """{"title": "Judul Baru", "ctaLabel": "Coba Sekarang"}""",
                    monospace = true,
                    singleLine = false,
                    accent = colors.primary,
                )
                parsedPropsResult.second?.let { propsErr ->
                    Text(
                        text = propsErr,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else {
                // Audio Studio Tab
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        Triple("bgm", "BGM Loop", Icons.Filled.Audiotrack),
                        Triple("sfx", "Efek SFX", Icons.Filled.GraphicEq),
                        Triple("voiceover", "Voiceover AI", Icons.Filled.RecordVoiceOver),
                    ).forEach { (k, label, ic) ->
                        val sel = audioKind == k
                        StudioInteractiveSurface(
                            onClick = { audioKind = k },
                            shape = RoundedCornerShape(10.dp),
                            color = if (sel) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                            borderColor = if (sel) colors.emerald.copy(alpha = 0.5f) else colors.border,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = ic,
                                    contentDescription = label,
                                    tint = if (sel) colors.emerald else colors.mutedForeground,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                    color = if (sel) colors.emerald else colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                when (audioKind) {
                    "bgm" -> {
                        Text(
                            text = "Pilih Gaya Musik Latar (WAV 16-bit)",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.mutedForeground,
                        )
                        StudioBalancedGrid(
                            items = RemotionAudioGenerator.SUPPORTED_BGM_STYLES,
                            columns = 2,
                            horizontalSpacing = 8.dp,
                            verticalSpacing = 8.dp,
                        ) { st ->
                            val sel = selectedBgmStyle == st
                            StudioInteractiveSurface(
                                onClick = { selectedBgmStyle = st },
                                shape = RoundedCornerShape(10.dp),
                                color = if (sel) colors.violet.copy(alpha = 0.16f) else colors.secondary,
                                borderColor = if (sel) colors.violet.copy(alpha = 0.55f) else colors.border,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = st,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (sel) colors.violet else colors.foreground,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        StudioPrimaryButton(
                            text = "Buat & Pasang BGM ($selectedBgmStyle)",
                            icon = Icons.Filled.Audiotrack,
                            accent = colors.emerald,
                            onClick = {
                                onQuickGenerateAudio(
                                    "bgm",
                                    selectedBgmStyle,
                                    "",
                                    "Kore",
                                    selectedComp.durationSeconds.coerceIn(4.0, 20.0),
                                    "",
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    "sfx" -> {
                        Text(
                            text = "Pilih Efek Suara Transisi",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.mutedForeground,
                        )
                        StudioBalancedGrid(
                            items = RemotionAudioGenerator.SUPPORTED_SFX_STYLES,
                            columns = 2,
                            horizontalSpacing = 8.dp,
                            verticalSpacing = 8.dp,
                        ) { st ->
                            val sel = selectedSfxStyle == st
                            StudioInteractiveSurface(
                                onClick = { selectedSfxStyle = st },
                                shape = RoundedCornerShape(10.dp),
                                color = if (sel) colors.violet.copy(alpha = 0.16f) else colors.secondary,
                                borderColor = if (sel) colors.violet.copy(alpha = 0.55f) else colors.border,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = st,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (sel) colors.violet else colors.foreground,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        StudioPrimaryButton(
                            text = "Buat Efek SFX ($selectedSfxStyle)",
                            icon = Icons.Filled.GraphicEq,
                            accent = colors.emerald,
                            onClick = {
                                onQuickGenerateAudio("sfx", selectedSfxStyle, "", "Kore", 0.6, "")
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    else -> {
                        StudioInputField(
                            value = voiceScript,
                            onValueChange = { voiceScript = it },
                            label = "Naskah Narasi Voiceover (otomatis buat subtitle captions.ts)",
                            placeholder = "Ketik naskah yang akan diucapkan...",
                            leadingIcon = Icons.Filled.RecordVoiceOver,
                            singleLine = false,
                            accent = colors.emerald,
                        )
                        StudioInputField(
                            value = voiceDeliveryStyle,
                            onValueChange = { voiceDeliveryStyle = it },
                            label = "Gaya Bicara / Pembawaan (opsional)",
                            placeholder = "Mis. gaul Indonesia santai, akrab, tempo cepat...",
                            leadingIcon = Icons.Filled.RecordVoiceOver,
                            singleLine = true,
                            accent = colors.emerald,
                            inputTestTag = "voiceover_delivery_style_input",
                        )
                        StudioBalancedGrid(
                            items = listOf("Kore", "Puck", "Charon", "Fenrir", "Aoede"),
                            columns = 3,
                            horizontalSpacing = 8.dp,
                            verticalSpacing = 8.dp,
                        ) { v ->
                            val sel = selectedVoiceName == v
                            StudioInteractiveSurface(
                                onClick = { selectedVoiceName = v },
                                shape = RoundedCornerShape(10.dp),
                                color = if (sel) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                                borderColor = if (sel) colors.primary.copy(alpha = 0.55f) else colors.border,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = v,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (sel) colors.primary else colors.foreground,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        StudioPrimaryButton(
                            text = "Buat Voiceover AI + Captions",
                            icon = Icons.Filled.RecordVoiceOver,
                            accent = colors.emerald,
                            enabled = voiceScript.isNotBlank(),
                            onClick = {
                                onQuickGenerateAudio("voiceover", "narration", voiceScript, selectedVoiceName, 8.0, voiceDeliveryStyle.trim())
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (audioTracks.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Trek Audio di Workspace (${audioTracks.size})",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.mutedForeground,
                        )
                        audioTracks.forEach { path ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.secondary,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Audiotrack,
                                        contentDescription = path,
                                        tint = colors.emerald,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = path,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StudioSecondaryButton(
                text = "Tutup",
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            )
            StudioPrimaryButton(
                text = if (selectedRenderType == "still") "Render PNG" else "Render Video",
                icon = if (selectedRenderType == "still") Icons.Filled.PhotoCamera else Icons.Filled.MovieCreation,
                accent = colors.violet,
                enabled = !daytonaBusy && rangeError == null && parsedPropsResult.second == null,
                onClick = {
                    onRender(
                        selectedCompId,
                        selectedCodec,
                        selectedRenderType,
                        selectedScale,
                        !includeAudio,
                        trimmedRange.takeIf { it.isNotBlank() },
                        parsedPropsResult.first,
                    )
                    onDismiss()
                },
                modifier = Modifier
                    .weight(1.4f)
                    .testTag("remotion_confirm_render_button"),
            )
        }
    }
}
