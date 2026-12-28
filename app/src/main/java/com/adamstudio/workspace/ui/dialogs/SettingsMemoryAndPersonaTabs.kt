package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.audio.SoundChimePlayer
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.SttMode
import com.adamstudio.workspace.ui.components.LiveUiSubAgentConfigBlock
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioHorizontalScrollRow
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.components.StudioSlider
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun SettingsMemoryTab(
    draft: AppSettings,
    onDraftChange: (AppSettings) -> Unit,
) {
    val colors = LocalStudioColors.current
    StudioSectionSurface(accent = colors.primary) {
        SectionTitleWithIcon(
            icon = Icons.Filled.Layers,
            title = "Strategi Memori & Konteks",
            accent = colors.primary,
        )
        ContextMode.entries.forEach { mode ->
            val selected = draft.contextMode == mode
            val bg by animateColorAsState(
                targetValue = if (selected) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.7f),
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "ctx_mode_bg",
            )
            val border by animateColorAsState(
                targetValue = if (selected) colors.primary else colors.border,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "ctx_mode_border",
            )
            StudioInteractiveSurface(
                onClick = { onDraftChange(draft.copy(contextMode = mode)) },
                shape = RoundedCornerShape(14.dp),
                color = bg,
                borderColor = border,
                borderWidth = if (selected) 1.5.dp else 1.dp,
                pressedScale = 0.975f,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(mode.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                        Text(mode.description, style = MaterialTheme.typography.bodySmall, fontSize = 11.5.sp, color = colors.mutedForeground)
                    }
                    if (selected) {
                        Icon(Icons.Filled.CheckCircle, null, tint = colors.primary, modifier = Modifier.size(19.dp))
                    }
                }
            }
        }

        SliderHeaderRow(
            label = "Pesan Terbaru Dipertahankan",
            badge = "${draft.contextRecentMessages} pesan",
            accent = colors.primary,
        )
        StudioSlider(
            value = draft.contextRecentMessages.toFloat(),
            onValueChange = { onDraftChange(draft.copy(contextRecentMessages = it.roundToInt().coerceIn(4, 40))) },
            valueRange = 4f..40f,
            stepSize = 1f,
            minLabel = "4 pesan",
            maxLabel = "40 pesan",
            accent = colors.primary,
        )

        SliderHeaderRow(
            label = "Batas Maksimal Riwayat API",
            badge = if (draft.maxHistoryMessages <= 0) "Tanpa Batas" else "${draft.maxHistoryMessages} pesan",
            accent = colors.primary,
        )
        StudioSlider(
            value = draft.maxHistoryMessages.toFloat(),
            onValueChange = {
                val snapped = (it / 2f).roundToInt() * 2
                onDraftChange(draft.copy(maxHistoryMessages = snapped.coerceIn(0, 60)))
            },
            valueRange = 0f..60f,
            stepSize = 2f,
            minLabel = "Tanpa batas",
            maxLabel = "60 pesan",
            accent = colors.primary,
        )

        HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

        StudioPremiumSwitchRow(
            title = "Auto-Summarize Pesan Lama",
            subtitle = "Ringkas pesan lama otomatis sebelum melewati batas konteks",
            checked = draft.contextAutoSummarize,
            onCheckedChange = { onDraftChange(draft.copy(contextAutoSummarize = it)) },
        )
        StudioPremiumSwitchRow(
            title = "Smart Recall dari Arsip",
            subtitle = "Tarik ulang informasi relevan dari percakapan yang terarsip",
            checked = draft.contextSmartRecall,
            onCheckedChange = { onDraftChange(draft.copy(contextSmartRecall = it)) },
        )
        StudioPremiumSwitchRow(
            title = "Deduplikasi Blok Kode Lama",
            subtitle = "Hapus salinan blok kode usang untuk menghemat ribuan token",
            checked = draft.contextDedupeOldCode,
            onCheckedChange = { onDraftChange(draft.copy(contextDedupeOldCode = it)) },
        )
    }
}

@Composable
internal fun SettingsPersonaTab(
    draft: AppSettings,
    activeModelId: String,
    onDraftChange: (AppSettings) -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val activePreset = PersonaCatalog.PRESETS.firstOrNull { it.id == draft.activePersonaId }
    val isInstructionCustomized = activePreset != null && draft.systemInstruction != activePreset.systemInstruction

    StudioSectionSurface(accent = colors.primary) {
        SectionTitleWithIcon(
            icon = Icons.Filled.AutoAwesome,
            title = "Persona & System Instruction",
            accent = colors.primary,
        )
        StudioHorizontalScrollRow(
            accent = colors.primary,
            itemSpacing = 8.dp,
        ) {
            PersonaCatalog.PRESETS.forEach { preset ->
                val selected = draft.activePersonaId == preset.id
                StudioSelectablePill(
                    label = preset.name,
                    selected = selected,
                    onClick = {
                        onDraftChange(
                            draft.copy(
                                activePersonaId = preset.id,
                                systemInstruction = preset.systemInstruction,
                                thinkingLevel = ModelCatalog.resolveValidThinkingLevel(activeModelId, preset.recommendedThinkingLevel),
                            ),
                        )
                    },
                )
            }
        }

        activePreset?.let { preset ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.primary.copy(alpha = 0.09f),
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.24f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = preset.tagline,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.5.sp,
                        color = colors.primary,
                        modifier = Modifier.weight(1f),
                    )
                    if (isInstructionCustomized) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colors.primary.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.38f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onDraftChange(draft.copy(systemInstruction = preset.systemInstruction))
                                },
                        ) {
                            Text(
                                text = "Reset Preset",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        StudioInputField(
            value = draft.systemInstruction,
            onValueChange = { onDraftChange(draft.copy(systemInstruction = it)) },
            label = "System Instruction",
            placeholder = "Instruksi khusus perilaku AI…",
            singleLine = false,
            minLines = 4,
            maxLines = 12,
            maxAreaHeight = 168.dp,
            helperText = "Mengatur gaya bahasa, peran arsitektur, dan aturan dasar respons AI.",
            accent = colors.primary,
        )

        SliderHeaderRow(
            label = "Max Output Tokens",
            badge = "${draft.maxOutputTokens} tok",
            accent = colors.primary,
        )
        StudioSlider(
            value = draft.maxOutputTokens.toFloat(),
            onValueChange = { onDraftChange(draft.copy(maxOutputTokens = ((it / 1024f).roundToInt() * 1024).coerceIn(1024, 65536))) },
            valueRange = 1024f..65536f,
            stepSize = 1024f,
            minLabel = "1K tok",
            maxLabel = "64K tok",
            accent = colors.primary,
        )

        val caps = ModelCatalog.getModelThinkingCapabilities(activeModelId)
        if (caps.supported) {
            val activeMeta = ModelCatalog.THINKING_LEVEL_META[draft.thinkingLevel]
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Thinking Level",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.foreground,
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.primary.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.32f)),
                    ) {
                        Text(
                            text = activeMeta?.label ?: draft.thinkingLevel.id,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    }
                }
                Text(
                    text = caps.note,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = colors.mutedForeground,
                )
                val thinkingColumns = when {
                    caps.supportedLevels.size >= 5 -> 3
                    caps.supportedLevels.size == 4 -> 2
                    else -> caps.supportedLevels.size.coerceAtLeast(1)
                }
                StudioBalancedGrid(
                    items = caps.supportedLevels,
                    columns = thinkingColumns,
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 8.dp,
                    modifier = Modifier.testTag("settings_thinking_level_flow"),
                ) { level ->
                    StudioSelectablePill(
                        label = ModelCatalog.THINKING_LEVEL_META[level]?.label ?: level.id,
                        selected = draft.thinkingLevel == level,
                        fillWidth = true,
                        onClick = { onDraftChange(draft.copy(thinkingLevel = level)) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("settings_thinking_level_${level.id}"),
                    )
                }
                activeMeta?.shortDesc?.takeIf { it.isNotBlank() }?.let { desc ->
                    Text(
                        text = desc,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 11.sp,
                        color = colors.primary.copy(alpha = 0.9f),
                    )
                }
            }
        }
    }

    StudioSectionSurface(accent = colors.violet) {
        SectionTitleWithIcon(
            icon = Icons.Filled.Bolt,
            title = "Sub-Agen UI (Live Navigator)",
            accent = colors.violet,
        )
        Text(
            text = "Atur model dan thinking level khusus sub-agen klik layar (delegate_ui_mission). Bebas pilih preset atau ketik ID model kustom.",
            style = MaterialTheme.typography.bodySmall,
            fontSize = 11.5.sp,
            color = colors.mutedForeground,
        )
        val effectiveSubAgentModel = ModelCatalog.resolveLiveUiSubAgentModel(
            explicitModel = draft.liveUiSubAgentModel,
            geminiBaseUrl = draft.geminiBaseUrl,
            enableTieredRouting = draft.enableTieredModelRouting,
            fastModelOverride = draft.tieredFastModel,
            reviewModelOverride = draft.tieredWorkerModel,
            fallbackModel = draft.fallbackModel,
        )
        LiveUiSubAgentConfigBlock(
            explicitModel = draft.liveUiSubAgentModel,
            effectiveModel = effectiveSubAgentModel,
            thinkingLevel = draft.liveUiSubAgentThinkingLevel,
            onModelChange = { onDraftChange(draft.copy(liveUiSubAgentModel = it)) },
            onThinkingLevelChange = { onDraftChange(draft.copy(liveUiSubAgentThinkingLevel = it)) },
            accent = colors.violet,
            tagPrefix = "settings_ui_subagent",
        )
    }

    StudioSectionSurface(accent = colors.emerald) {
        SectionTitleWithIcon(
            icon = Icons.Filled.Psychology,
            title = "Kemampuan & Stream",
            accent = colors.emerald,
        )
        StudioPremiumSwitchRow(
            title = "Tampilkan Reasoning Thoughts",
            subtitle = "Tampilkan panel jejak berpikir AI secara real-time",
            checked = draft.includeThoughts,
            onCheckedChange = { onDraftChange(draft.copy(includeThoughts = it)) },
        )
        StudioPremiumSwitchRow(
            title = "Google Search Grounding",
            subtitle = "Verifikasi fakta terbaru langsung melalui pencarian web",
            checked = draft.enableGoogleSearch,
            onCheckedChange = { onDraftChange(draft.copy(enableGoogleSearch = it)) },
        )
        StudioPremiumSwitchRow(
            title = "URL Context Reader",
            subtitle = "Baca dan pahami tautan web yang disertakan di prompt",
            checked = draft.enableUrlContext,
            onCheckedChange = { onDraftChange(draft.copy(enableUrlContext = it)) },
        )
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.emerald.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.28f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Bolt,
                    contentDescription = null,
                    tint = colors.emerald,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Mode Eksekusi Penuh (Zero Auto-Fallback)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                    )
                    Text(
                        text = "Model dan Thinking Level terkunci 100% sesuai pilihanmu—tidak pernah diturunkan atau dialihkan otomatis saat overload atau di sub-agent.",
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.5.sp,
                        color = colors.mutedForeground,
                    )
                }
            }
        }
        StudioPremiumSwitchRow(
            title = "Tiered Model Routing (Opsional)",
            subtitle = "Nonaktif secara default agar 100% sub-agent & AI compaction memakai model utama dan thinking level penuh pilihanmu",
            checked = draft.enableTieredModelRouting,
            onCheckedChange = { onDraftChange(draft.copy(enableTieredModelRouting = it)) },
        )
        if (draft.enableTieredModelRouting) {
            val effectiveFast = ModelCatalog.resolveTieredModel(
                primaryModel = activeModelId,
                task = ModelCatalog.HarnessModelTask.SUBAGENT_EXPLORATION,
                geminiBaseUrl = draft.geminiBaseUrl,
                enableTieredRouting = true,
                fastModelOverride = draft.tieredFastModel,
                reviewModelOverride = draft.tieredWorkerModel,
                fallbackModel = draft.fallbackModel,
            )
            val effectiveWorker = ModelCatalog.resolveTieredModel(
                primaryModel = activeModelId,
                task = ModelCatalog.HarnessModelTask.SUBAGENT_REVIEW,
                geminiBaseUrl = draft.geminiBaseUrl,
                enableTieredRouting = true,
                fastModelOverride = draft.tieredFastModel,
                reviewModelOverride = draft.tieredWorkerModel,
                fallbackModel = draft.fallbackModel,
            )
            StudioInputField(
                value = draft.tieredFastModel,
                onValueChange = { onDraftChange(draft.copy(tieredFastModel = it)) },
                label = "Model Explorer & Compaction (Fast Tier)",
                placeholder = ModelCatalog.DEFAULT_FAST_MODEL_ID,
                leadingIcon = Icons.Filled.Bolt,
                monospace = true,
                showClearButton = true,
                inputTestTag = "settings_tiered_fast_model_input",
                helperText = "Aktif: $effectiveFast (Thinking Level tetap mengikuti pengaturan utama).",
                accent = colors.emerald,
            )
            StudioInputField(
                value = draft.tieredWorkerModel,
                onValueChange = { onDraftChange(draft.copy(tieredWorkerModel = it)) },
                label = "Model Worker & Reviewer (Pro Tier)",
                placeholder = activeModelId,
                leadingIcon = Icons.Filled.Memory,
                monospace = true,
                showClearButton = true,
                inputTestTag = "settings_tiered_worker_model_input",
                helperText = "Aktif: $effectiveWorker (untuk worker_implementer, architect_planner, security_auditor, qa_reviewer).",
                accent = colors.emerald,
            )
        }
        StudioPremiumSwitchRow(
            title = "Auto-Continue saat Terputus",
            subtitle = "Lanjutkan generasi otomatis apabila stream terhenti",
            checked = draft.autoContinueOnError,
            onCheckedChange = { onDraftChange(draft.copy(autoContinueOnError = it)) },
        )
        if (draft.autoContinueOnError) {
            SliderHeaderRow(
                label = "Maksimal Retry",
                badge = "${draft.autoContinueMaxRetries}x",
                accent = colors.emerald,
            )
            StudioSlider(
                value = draft.autoContinueMaxRetries.toFloat(),
                onValueChange = { onDraftChange(draft.copy(autoContinueMaxRetries = it.roundToInt().coerceIn(1, 8))) },
                valueRange = 1f..8f,
                stepSize = 1f,
                minLabel = "1x",
                maxLabel = "8x",
                accent = colors.emerald,
            )
        }

        HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

        Text("Mode Speech-to-Text", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SttMode.entries.forEach { mode ->
                val selected = draft.sttMode == mode
                val pillBg by animateColorAsState(
                    targetValue = if (selected) colors.emerald.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.72f),
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "stt_bg",
                )
                val pillBorder by animateColorAsState(
                    targetValue = if (selected) colors.emerald else colors.border,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "stt_border",
                )
                StudioInteractiveSurface(
                    onClick = { onDraftChange(draft.copy(sttMode = mode)) },
                    shape = RoundedCornerShape(13.dp),
                    color = pillBg,
                    borderColor = pillBorder,
                    borderWidth = if (selected) 1.5.dp else 1.dp,
                    pressedScale = 0.96f,
                    modifier = Modifier.weight(1f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 11.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (mode == SttMode.AI) Icons.Filled.GraphicEq else Icons.Filled.Mic,
                            contentDescription = null,
                            tint = if (selected) colors.emerald else colors.mutedForeground,
                            modifier = Modifier.size(16.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) colors.emerald else colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (mode == SttMode.AI) "Akurasi tinggi" else "Langsung OS",
                                style = MaterialTheme.typography.bodySmall,
                                fontSize = 10.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        val chimeScope = rememberCoroutineScope()
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StudioPremiumSwitchRow(
                title = "Chime Selesai Generate",
                subtitle = "Putar nada singkat lewat saluran Media saat AI selesai menjawab",
                checked = draft.soundChime,
                onCheckedChange = { onDraftChange(draft.copy(soundChime = it)) },
                modifier = Modifier.weight(1f),
            )
            StudioInteractiveSurface(
                onClick = { chimeScope.launch { SoundChimePlayer.playCompletionChime() } },
                shape = RoundedCornerShape(10.dp),
                color = colors.emerald.copy(alpha = 0.14f),
                borderColor = colors.emerald.copy(alpha = 0.42f),
                modifier = Modifier.testTag("settings_test_chime_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Uji Suara Chime",
                        tint = colors.emerald,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "Uji",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.emerald,
                    )
                }
            }
        }
        StudioPremiumSwitchRow(
            title = "Buka Artifact Otomatis",
            checked = draft.autoOpenArtifacts,
            onCheckedChange = { onDraftChange(draft.copy(autoOpenArtifacts = it)) },
        )
    }
}
