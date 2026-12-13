package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelCategory
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelSelectorDialog(
    activeModelId: String,
    customSavedModels: List<String> = emptyList(),
    onSelectModel: (String) -> Unit,
    onRemoveCustomModel: (String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val initialTab = remember(activeModelId) {
        if (ModelCatalog.PRESET_MODELS.none { it.id.equals(activeModelId, ignoreCase = true) }) {
            ModelCategory.CUSTOM
        } else {
            ModelCategory.FEATURED
        }
    }
    var selectedCategory by remember { mutableStateOf(initialTab) }
    var customModelInput by remember(activeModelId) { mutableStateOf(activeModelId) }

    val tabItems = remember {
        ModelCategory.entries.mapIndexed { idx, cat ->
            val icon = when (cat) {
                ModelCategory.FEATURED -> Icons.Filled.AutoAwesome
                ModelCategory.GEMINI -> Icons.Filled.Bolt
                ModelCategory.CUSTOM -> Icons.Filled.Tune
            }
            StudioTabItem(
                index = idx,
                label = cat.label,
                icon = icon,
            )
        }
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 670.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.AutoAwesome,
            title = "Pilih Model Gemini",
            subtitle = "Model flagship, flash ultra-cepat, atau masukkan ID model Gemini sendiri.",
            badgeText = StudioFormatUtils.shortModelTag(activeModelId),
            accent = colors.primary,
            onDismiss = onDismiss,
        )

        StudioSegmentedTabBar(
            tabs = tabItems,
            selectedIndex = ModelCategory.entries.indexOf(selectedCategory),
            onSelect = { idx -> selectedCategory = ModelCategory.entries[idx] },
            accent = colors.primary,
            fillEvenly = true,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Spacer(Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selectedCategory == ModelCategory.CUSTOM) {
                val normalizedPreview = ModelCatalog.normalizeModelIdInput(customModelInput)
                StudioSectionSurface(accent = colors.primary) {
                    Text(
                        text = "Masukkan ID model Gemini apa saja (misalnya ${ModelCatalog.DEFAULT_MODEL_ID}, ${ModelCatalog.DEFAULT_FAST_MODEL_ID}, atau ID model terbaru dari Google AI Studio). Prefix \"models/\" akan dirapikan otomatis.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                    StudioInputField(
                        value = customModelInput,
                        onValueChange = { customModelInput = it },
                        label = "Custom Model ID",
                        placeholder = ModelCatalog.DEFAULT_MODEL_ID,
                        leadingIcon = Icons.Filled.Tune,
                        monospace = true,
                        singleLine = true,
                        showClearButton = true,
                        inputTestTag = "custom_model_input",
                        helperText = if (normalizedPreview.isNotBlank() && normalizedPreview != customModelInput.trim()) {
                            "Akan dikirim sebagai: $normalizedPreview"
                        } else {
                            null
                        },
                        accent = colors.primary,
                    )
                    StudioPrimaryButton(
                        text = "Terapkan Model Kustom",
                        icon = Icons.Filled.CheckCircle,
                        enabled = normalizedPreview.isNotBlank(),
                        onClick = {
                            if (normalizedPreview.isNotBlank()) {
                                onSelectModel(normalizedPreview)
                                onDismiss()
                            }
                        },
                        modifier = Modifier.testTag("custom_model_apply_button"),
                    )
                }

                if (customSavedModels.isNotEmpty()) {
                    StudioSectionSurface(accent = colors.primary) {
                        Text(
                            text = "Model Kustom Tersimpan",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                        )
                        customSavedModels.forEach { savedId ->
                            val isSelected = savedId.equals(activeModelId, ignoreCase = true)
                            StudioInteractiveSurface(
                                onClick = {
                                    onSelectModel(savedId)
                                    onDismiss()
                                },
                                shape = RoundedCornerShape(13.dp),
                                color = if (isSelected) colors.primary.copy(alpha = 0.13f) else colors.background.copy(alpha = 0.72f),
                                borderColor = if (isSelected) colors.primary else colors.border,
                                borderWidth = if (isSelected) 1.5.dp else 1.dp,
                                pressedScale = 0.975f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("saved_custom_model_$savedId"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Filled.Memory,
                                            contentDescription = null,
                                            tint = if (isSelected) colors.primary else colors.mutedForeground,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = savedId,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = if (isSelected) colors.primary else colors.foreground,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveCustomModel(savedId) },
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Hapus model kustom $savedId",
                                            tint = colors.mutedForeground,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val models = ModelCatalog.PRESET_MODELS.filter { it.categories.contains(selectedCategory) }
                models.forEach { model ->
                    val isSelected = model.id == activeModelId
                    val cardBg by animateColorAsState(
                        targetValue = if (isSelected) colors.primary.copy(alpha = 0.13f) else colors.card,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "model_card_bg",
                    )
                    val cardBorder by animateColorAsState(
                        targetValue = if (isSelected) colors.primary else colors.border,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "model_card_border",
                    )
                    StudioInteractiveSurface(
                        onClick = {
                            onSelectModel(model.id)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(17.dp),
                        color = cardBg,
                        borderColor = cardBorder,
                        borderWidth = if (isSelected) 1.5.dp else 1.dp,
                        pressedScale = 0.975f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("model_card_${model.id}"),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (isSelected) {
                                StudioGradientHairline(accent = colors.primary, alpha = 0.75f, height = 1.5.dp)
                            }
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .background(
                                                    if (isSelected) colors.primary.copy(alpha = 0.22f) else colors.secondary,
                                                    RoundedCornerShape(9.dp),
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Memory,
                                                contentDescription = null,
                                                tint = if (isSelected) colors.primary else colors.mutedForeground,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        Text(
                                            text = model.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.foreground,
                                        )
                                        if (model.isNew) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = colors.emerald.copy(alpha = 0.18f),
                                                border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                                            ) {
                                                Text(
                                                    text = "NEW",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = colors.emerald,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Filled.CheckCircle,
                                            contentDescription = "Aktif",
                                            tint = colors.primary,
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                }

                                Text(
                                    text = model.id,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.primary,
                                )
                                Text(
                                    text = model.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.mutedForeground,
                                )

                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    ModelMetricChip(
                                        text = "In $${model.inputPricePerMillion}/1M",
                                        tint = colors.mutedForeground,
                                    )
                                    ModelMetricChip(
                                        text = "Out $${model.outputPricePerMillion}/1M",
                                        tint = colors.mutedForeground,
                                    )
                                    ModelMetricChip(
                                        text = model.contextLabel,
                                        tint = colors.emerald,
                                    )
                                }

                                model.thinking?.let { caps ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Psychology,
                                            contentDescription = null,
                                            tint = colors.primary,
                                            modifier = Modifier.size(13.dp),
                                        )
                                        Text(
                                            text = caps.note,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.mutedForeground,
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
private fun ModelMetricChip(
    text: String,
    tint: androidx.compose.ui.graphics.Color,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = colors.background.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, colors.border),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.5.sp,
            color = tint,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}
