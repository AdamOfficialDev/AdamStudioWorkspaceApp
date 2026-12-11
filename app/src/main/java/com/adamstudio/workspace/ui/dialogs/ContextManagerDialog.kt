package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ConversationContextConfig
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.ContextTelemetry
import kotlin.math.roundToInt

@Composable
fun ContextManagerDialog(
    conversation: Conversation?,
    settings: AppSettings,
    telemetry: ContextTelemetry,
    isCompacting: Boolean,
    compactProgress: String,
    onUpdateConfig: (ConversationContextConfig) -> Unit,
    onCompactWithAi: (Int) -> Unit,
    onResetCompacted: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val resolved = remember(settings, conversation) {
        ContextManagerEngine.resolveEffectiveContextConfig(settings, conversation)
    }
    var mode by remember(resolved) { mutableStateOf(resolved.contextMode) }
    var recentCount by remember(resolved) { mutableIntStateOf(resolved.recentMessages) }
    var autoSummarize by remember(resolved) { mutableStateOf(resolved.autoSummarize) }
    var dedupeCode by remember(resolved) { mutableStateOf(resolved.dedupeOldCode) }
    var smartRecall by remember(resolved) { mutableStateOf(resolved.smartRecall) }

    val statusColor = if (telemetry.isOverFreeTier) colors.amber else colors.primary

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 680.dp,
        accentColor = statusColor,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Memory,
            title = "Manajemen Memori Konteks",
            subtitle = "Atur strategi rolling window, deduplikasi kode, dan ringkasan AI.",
            badgeText = "${telemetry.usagePct}%",
            accent = statusColor,
            onDismiss = onDismiss,
        )

        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StudioSectionSurface(
                accent = statusColor,
                borderColor = if (telemetry.isOverFreeTier) colors.amber.copy(alpha = 0.45f) else colors.border,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PulsingStatusDot(color = statusColor, active = telemetry.usagePct > 0, size = 7.dp)
                        Text("Estimasi Terpakai", style = MaterialTheme.typography.labelMedium, color = colors.mutedForeground)
                    }
                    Text(
                        text = "${StudioFormatUtils.formatCompactTokens(telemetry.tokenEstimate)} / ${StudioFormatUtils.formatCompactTokens(telemetry.contextLimit)}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (telemetry.isOverFreeTier) colors.amber else colors.foreground,
                    )
                }

                val ratio = (telemetry.usagePct / 100f).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(colors.secondary),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(ratio.coerceAtLeast(0.02f))
                            .fillMaxHeight()
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(statusColor.copy(alpha = 0.8f), statusColor),
                                ),
                                RoundedCornerShape(50),
                            ),
                    )
                }

                if (telemetry.isOverFreeTier) {
                    Text(
                        text = "Melebihi batas nyaman >250k token. Gunakan Smart Rolling atau Padatkan Konteks untuk menjaga kecepatan dan kuota.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.amber,
                    )
                }
                conversation?.compactedContext?.let { cc ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.emerald.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                    ) {
                        Text(
                            text = "Aktif diringkas: ${cc.archivedCount ?: 0} pesan diarsip (${cc.estimatedTokens} tok ringkasan).",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.emerald,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            Text("Mode Sesi Ini", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ContextMode.entries.forEach { m ->
                    val selected = mode == m
                    val bg by animateColorAsState(
                        targetValue = if (selected) colors.primary.copy(alpha = 0.15f) else colors.card,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "ctx_pill_bg",
                    )
                    val border by animateColorAsState(
                        targetValue = if (selected) colors.primary else colors.border,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "ctx_pill_border",
                    )
                    StudioInteractiveSurface(
                        onClick = { mode = m },
                        shape = RoundedCornerShape(11.dp),
                        color = bg,
                        borderColor = border,
                        borderWidth = if (selected) 1.5.dp else 1.dp,
                        pressedScale = 0.95f,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (selected) {
                                Icon(Icons.Filled.Check, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                            }
                            Text(
                                text = m.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) colors.primary else colors.foreground,
                            )
                        }
                    }
                }
            }

            StudioSectionSurface(accent = colors.primary) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Pertahankan pesan terbaru", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.primary.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.3f)),
                    ) {
                        Text(
                            text = "$recentCount pesan",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.primary,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 2.dp),
                        )
                    }
                }
                Slider(
                    value = recentCount.toFloat(),
                    onValueChange = { recentCount = it.roundToInt().coerceIn(4, 40) },
                    valueRange = 4f..40f,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.primary,
                        activeTrackColor = colors.primary,
                        inactiveTrackColor = colors.secondary,
                    ),
                )

                HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

                StudioPremiumSwitchRow("Auto-Summarize Pesan Lama", autoSummarize, { autoSummarize = it })
                StudioPremiumSwitchRow("Deduplikasi Blok Kode Lama", dedupeCode, { dedupeCode = it })
                StudioPremiumSwitchRow("Smart Recall Arsip", smartRecall, { smartRecall = it })
            }

            if (conversation != null) {
                StudioPrimaryButton(
                    text = if (isCompacting) compactProgress.ifBlank { "Meringkas Konteks…" } else "Padatkan Konteks dengan AI Sekarang",
                    icon = Icons.Filled.Compress,
                    loading = isCompacting,
                    enabled = !isCompacting,
                    onClick = { onCompactWithAi(recentCount) },
                    modifier = Modifier.testTag("context_compact_now_button"),
                )

                if (conversation.compactedContext != null) {
                    StudioSecondaryButton(
                        text = "Hapus Ringkasan (Kembali ke Riwayat Penuh)",
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onResetCompacted()
                        },
                        tint = colors.amber,
                        borderColor = colors.amber.copy(alpha = 0.35f),
                    )
                }
            }
        }

        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StudioSecondaryButton(
                text = "Tutup",
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            )
            StudioPrimaryButton(
                text = "Simpan Sesi",
                icon = Icons.Filled.Check,
                enabled = conversation != null,
                onClick = {
                    onUpdateConfig(
                        ConversationContextConfig(
                            contextMode = mode,
                            recentMessages = recentCount,
                            autoSummarize = autoSummarize,
                            dedupeOldCode = dedupeCode,
                            smartRecall = smartRecall,
                        ),
                    )
                    onDismiss()
                },
                modifier = Modifier.weight(1.3f),
            )
        }
    }
}
