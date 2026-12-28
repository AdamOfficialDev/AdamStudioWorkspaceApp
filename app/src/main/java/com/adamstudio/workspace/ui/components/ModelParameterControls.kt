package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

/**
 * Flexible Sub-Agent UI Navigator configuration block:
 * - Preset model pills + manual custom model ID input (no hardcoding)
 * - Thinking level selector resolved against the effective sub-agent model capabilities
 *   (modern Gemini models configure reasoning via Thinking Level only — no temperature).
 */
@Composable
internal fun LiveUiSubAgentConfigBlock(
    explicitModel: String,
    effectiveModel: String,
    thinkingLevel: ThinkingLevel,
    onModelChange: (String) -> Unit,
    onThinkingLevelChange: (ThinkingLevel) -> Unit,
    accent: Color,
    tagPrefix: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val normalizedExplicit = ModelCatalog.normalizeModelIdInput(explicitModel)
    val subCaps = remember(effectiveModel) { ModelCatalog.getModelThinkingCapabilities(effectiveModel) }
    val validSubThinking = remember(effectiveModel, thinkingLevel) {
        ModelCatalog.resolveValidThinkingLevel(effectiveModel, thinkingLevel)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Model Sub-Agen UI",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.foreground,
            )
            Surface(
                shape = RoundedCornerShape(50),
                color = accent.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.34f)),
            ) {
                Text(
                    text = effectiveModel,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                        .testTag("${tagPrefix}_effective_model"),
                )
            }
        }

        val modelChoices = buildList {
            add("Default" to "")
            ModelCatalog.PRESET_MODELS.forEach { preset ->
                add(preset.id to preset.id)
            }
        }
        StudioBalancedGrid(
            items = modelChoices,
            columns = 2,
            horizontalSpacing = 6.dp,
            verticalSpacing = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) { (label, modelIdValue) ->
            val selected = if (modelIdValue.isBlank()) {
                normalizedExplicit.isBlank()
            } else {
                normalizedExplicit.equals(modelIdValue, ignoreCase = true)
            }
            val chipTag = if (modelIdValue.isBlank()) {
                "${tagPrefix}_model_default"
            } else {
                "${tagPrefix}_model_$modelIdValue"
            }
            SubAgentOptionChip(
                label = label,
                selected = selected,
                accent = accent,
                enabled = true,
                fillWidth = true,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onModelChange(modelIdValue)
                },
                modifier = Modifier.testTag(chipTag),
            )
        }

        StudioInputField(
            value = explicitModel,
            onValueChange = onModelChange,
            label = "ID Model Sub-Agen Kustom (Manual)",
            placeholder = ModelCatalog.DEFAULT_FAST_MODEL_ID,
            leadingIcon = Icons.Filled.Bolt,
            monospace = true,
            singleLine = true,
            showClearButton = true,
            inputTestTag = "${tagPrefix}_model_input",
            helperText = if (normalizedExplicit.isNotBlank()) {
                "Terkunci ke model: $normalizedExplicit"
            } else {
                "Kosong = otomatis pakai $effectiveModel (sesuai pengaturan Tiered Routing / default)."
            },
            accent = accent,
        )

        if (subCaps.supported && subCaps.supportedLevels.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Thinking Level Sub-Agen",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                    )
                    Text(
                        text = ModelCatalog.THINKING_LEVEL_META[validSubThinking]?.label ?: validSubThinking.id,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                    )
                }
                val cols = when {
                    subCaps.supportedLevels.size >= 5 -> 3
                    subCaps.supportedLevels.size == 4 -> 2
                    else -> subCaps.supportedLevels.size.coerceAtLeast(1)
                }
                StudioBalancedGrid(
                    items = subCaps.supportedLevels,
                    columns = cols,
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp,
                ) { lvl ->
                    val sel = validSubThinking == lvl
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (sel) accent.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.5f),
                        border = BorderStroke(
                            if (sel) 1.3.dp else 1.dp,
                            if (sel) accent else colors.border.copy(alpha = 0.58f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .testTag("${tagPrefix}_thinking_${lvl.id}")
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onThinkingLevelChange(lvl)
                            },
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = ModelCatalog.THINKING_LEVEL_META[lvl]?.label ?: lvl.id,
                                style = MaterialTheme.typography.labelMedium,
                                fontSize = 11.5.sp,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (sel) accent else colors.foreground.copy(alpha = 0.8f),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubAgentOptionChip(
    label: String,
    selected: Boolean,
    accent: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = false,
) {
    val colors = LocalStudioColors.current
    val bg by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.55f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "subagent_chip_bg",
    )
    val border by animateColorAsState(
        targetValue = if (selected) accent else colors.border.copy(alpha = 0.6f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "subagent_chip_border",
    )
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bg,
        border = BorderStroke(if (selected) 1.3.dp else 1.dp, border),
        modifier = modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(horizontal = 8.dp, vertical = 9.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontSize = 11.5.sp,
                fontFamily = if (label == "Default") null else JetBrainsMonoFontFamily,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) accent else colors.foreground.copy(alpha = 0.85f),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
