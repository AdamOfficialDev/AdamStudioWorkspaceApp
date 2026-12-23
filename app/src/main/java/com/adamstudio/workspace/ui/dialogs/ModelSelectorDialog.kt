package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.MediaModelPreset
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelCategory
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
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

private enum class ModelRoleTab(val label: String) {
    CHAT("Chat"),
    IMAGE("Gambar"),
    TTS("TTS"),
}

@Composable
fun ModelSelectorDialog(
    activeModelId: String,
    customSavedModels: List<String> = emptyList(),
    onSelectModel: (String) -> Unit,
    onRemoveCustomModel: (String) -> Unit = {},
    activeImageModelId: String = ModelCatalog.DEFAULT_IMAGE_MODEL_ID,
    customSavedImageModels: List<String> = emptyList(),
    onSelectImageModel: (String) -> Unit = {},
    onRemoveCustomImageModel: (String) -> Unit = {},
    activeTtsModelId: String = ModelCatalog.DEFAULT_TTS_MODEL_ID,
    customSavedTtsModels: List<String> = emptyList(),
    onSelectTtsModel: (String) -> Unit = {},
    onRemoveCustomTtsModel: (String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var selectedRole by remember { mutableStateOf(ModelRoleTab.CHAT) }
    val initialChatTab = remember(activeModelId) {
        if (ModelCatalog.PRESET_MODELS.none { it.id.equals(activeModelId, ignoreCase = true) }) {
            ModelCategory.CUSTOM
        } else {
            ModelCategory.FEATURED
        }
    }
    var selectedCategory by remember { mutableStateOf(initialChatTab) }
    var customModelInput by remember(activeModelId) { mutableStateOf(activeModelId) }
    var customImageInput by remember(activeImageModelId) { mutableStateOf(activeImageModelId) }
    var customTtsInput by remember(activeTtsModelId) { mutableStateOf(activeTtsModelId) }

    val roleTabs = remember {
        ModelRoleTab.entries.mapIndexed { idx, role ->
            val icon = when (role) {
                ModelRoleTab.CHAT -> Icons.Filled.AutoAwesome
                ModelRoleTab.IMAGE -> Icons.Filled.Image
                ModelRoleTab.TTS -> Icons.Filled.RecordVoiceOver
            }
            StudioTabItem(
                index = idx,
                label = role.label,
                icon = icon,
            )
        }
    }

    val chatCategoryTabs = remember {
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

    val activeBadgeId = when (selectedRole) {
        ModelRoleTab.CHAT -> activeModelId
        ModelRoleTab.IMAGE -> activeImageModelId
        ModelRoleTab.TTS -> activeTtsModelId
    }

    val headerSubtitle = when (selectedRole) {
        ModelRoleTab.CHAT -> "Atur model flagship, flash, atau ID kustom untuk Chat & Coding."
        ModelRoleTab.IMAGE -> "Model khusus generate gambar (dipakai langsung tanpa fallback)."
        ModelRoleTab.TTS -> "Model khusus voiceover TTS (dipakai langsung tanpa fallback)."
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 690.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = when (selectedRole) {
                ModelRoleTab.CHAT -> Icons.Filled.AutoAwesome
                ModelRoleTab.IMAGE -> Icons.Filled.Image
                ModelRoleTab.TTS -> Icons.Filled.RecordVoiceOver
            },
            title = "Pilih Model AI",
            subtitle = headerSubtitle,
            badgeText = StudioFormatUtils.shortModelTag(activeBadgeId),
            accent = colors.primary,
            onDismiss = onDismiss,
        )

        StudioSegmentedTabBar(
            tabs = roleTabs,
            selectedIndex = ModelRoleTab.entries.indexOf(selectedRole),
            onSelect = { idx -> selectedRole = ModelRoleTab.entries[idx] },
            accent = colors.primary,
            fillEvenly = true,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .testTag("model_role_tab_bar"),
        )

        if (selectedRole == ModelRoleTab.CHAT) {
            Spacer(Modifier.height(8.dp))
            StudioSegmentedTabBar(
                tabs = chatCategoryTabs,
                selectedIndex = ModelCategory.entries.indexOf(selectedCategory),
                onSelect = { idx -> selectedCategory = ModelCategory.entries[idx] },
                accent = colors.primary,
                fillEvenly = true,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        Spacer(Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (selectedRole) {
                ModelRoleTab.CHAT -> {
                    ChatModelTabContent(
                        selectedCategory = selectedCategory,
                        activeModelId = activeModelId,
                        customModelInput = customModelInput,
                        onCustomModelInputChange = { customModelInput = it },
                        customSavedModels = customSavedModels,
                        onSelectModel = { modelId ->
                            onSelectModel(modelId)
                            onDismiss()
                        },
                        onRemoveCustomModel = onRemoveCustomModel,
                    )
                }

                ModelRoleTab.IMAGE -> {
                    MediaModelTabContent(
                        roleLabel = "gambar",
                        activeModelId = activeImageModelId.ifBlank { ModelCatalog.DEFAULT_IMAGE_MODEL_ID },
                        presets = ModelCatalog.PRESET_IMAGE_MODELS,
                        customInput = customImageInput,
                        onCustomInputChange = { customImageInput = it },
                        customSavedModels = customSavedImageModels,
                        placeholder = ModelCatalog.DEFAULT_IMAGE_MODEL_ID,
                        leadingIcon = Icons.Filled.Image,
                        cardTagPrefix = "image_model_card_",
                        savedTagPrefix = "saved_image_model_",
                        inputTestTag = "image_custom_model_input",
                        applyTestTag = "image_custom_model_apply_button",
                        onSelectModel = { modelId ->
                            onSelectImageModel(modelId)
                            onDismiss()
                        },
                        onRemoveCustomModel = onRemoveCustomImageModel,
                    )
                }

                ModelRoleTab.TTS -> {
                    MediaModelTabContent(
                        roleLabel = "TTS",
                        activeModelId = activeTtsModelId.ifBlank { ModelCatalog.DEFAULT_TTS_MODEL_ID },
                        presets = ModelCatalog.PRESET_TTS_MODELS,
                        customInput = customTtsInput,
                        onCustomInputChange = { customTtsInput = it },
                        customSavedModels = customSavedTtsModels,
                        placeholder = ModelCatalog.DEFAULT_TTS_MODEL_ID,
                        leadingIcon = Icons.Filled.RecordVoiceOver,
                        cardTagPrefix = "tts_model_card_",
                        savedTagPrefix = "saved_tts_model_",
                        inputTestTag = "tts_custom_model_input",
                        applyTestTag = "tts_custom_model_apply_button",
                        onSelectModel = { modelId ->
                            onSelectTtsModel(modelId)
                            onDismiss()
                        },
                        onRemoveCustomModel = onRemoveCustomTtsModel,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatModelTabContent(
    selectedCategory: ModelCategory,
    activeModelId: String,
    customModelInput: String,
    onCustomModelInputChange: (String) -> Unit,
    customSavedModels: List<String>,
    onSelectModel: (String) -> Unit,
    onRemoveCustomModel: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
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
                onValueChange = onCustomModelInputChange,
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
                    }
                },
                modifier = Modifier.testTag("custom_model_apply_button"),
            )
        }

        if (customSavedModels.isNotEmpty()) {
            SavedCustomModelsSection(
                title = "Model Kustom Tersimpan",
                activeModelId = activeModelId,
                savedModels = customSavedModels,
                tagPrefix = "saved_custom_model_",
                onSelectModel = onSelectModel,
                onRemoveCustomModel = onRemoveCustomModel,
            )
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
                onClick = { onSelectModel(model.id) },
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

                        val metricSpecs = listOf(
                            "In $${model.inputPricePerMillion}/1M" to colors.mutedForeground,
                            "Out $${model.outputPricePerMillion}/1M" to colors.mutedForeground,
                            model.contextLabel to colors.emerald,
                        )
                        StudioBalancedGrid(
                            items = metricSpecs,
                            columns = 3,
                            horizontalSpacing = 6.dp,
                            verticalSpacing = 6.dp,
                        ) { (label, tint) ->
                            ModelMetricChip(
                                text = label,
                                tint = tint,
                                fillWidth = true,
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

@Composable
private fun MediaModelTabContent(
    roleLabel: String,
    activeModelId: String,
    presets: List<MediaModelPreset>,
    customInput: String,
    onCustomInputChange: (String) -> Unit,
    customSavedModels: List<String>,
    placeholder: String,
    leadingIcon: ImageVector,
    cardTagPrefix: String,
    savedTagPrefix: String,
    inputTestTag: String,
    applyTestTag: String,
    onSelectModel: (String) -> Unit,
    onRemoveCustomModel: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val normalizedPreview = ModelCatalog.normalizeModelIdInput(customInput)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.primary.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(16.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "Model $roleLabel aktif: $activeModelId",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = colors.foreground,
                )
                Text(
                    text = "Hanya model ini yang dipanggil saat generate $roleLabel — tidak ada fallback otomatis ke model lain.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.mutedForeground,
                )
            }
        }
    }

    presets.forEach { preset ->
        val isSelected = preset.id.equals(activeModelId, ignoreCase = true)
        val cardBg by animateColorAsState(
            targetValue = if (isSelected) colors.primary.copy(alpha = 0.13f) else colors.card,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "${cardTagPrefix}bg",
        )
        val cardBorder by animateColorAsState(
            targetValue = if (isSelected) colors.primary else colors.border,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "${cardTagPrefix}border",
        )
        StudioInteractiveSurface(
            onClick = { onSelectModel(preset.id) },
            shape = RoundedCornerShape(17.dp),
            color = cardBg,
            borderColor = cardBorder,
            borderWidth = if (isSelected) 1.5.dp else 1.dp,
            pressedScale = 0.975f,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("$cardTagPrefix${preset.id}"),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (isSelected) {
                    StudioGradientHairline(accent = colors.primary, alpha = 0.75f, height = 1.5.dp)
                }
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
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
                                    imageVector = leadingIcon,
                                    contentDescription = null,
                                    tint = if (isSelected) colors.primary else colors.mutedForeground,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = preset.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.emerald.copy(alpha = 0.18f),
                                border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                            ) {
                                Text(
                                    text = preset.badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.emerald,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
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
                        text = preset.id,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = colors.primary,
                    )
                    Text(
                        text = preset.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }
        }
    }

    StudioSectionSurface(accent = colors.primary) {
        Text(
            text = "Ganti dengan ID model $roleLabel lain dari Google AI Studio jika ketersediaan atau harga berubah. Prefix \"models/\" akan dirapikan otomatis.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.mutedForeground,
        )
        StudioInputField(
            value = customInput,
            onValueChange = onCustomInputChange,
            label = "ID Model ${roleLabel.replaceFirstChar { it.uppercase() }} Kustom",
            placeholder = placeholder,
            leadingIcon = Icons.Filled.Tune,
            monospace = true,
            singleLine = true,
            showClearButton = true,
            inputTestTag = inputTestTag,
            helperText = if (normalizedPreview.isNotBlank() && normalizedPreview != customInput.trim()) {
                "Akan dikirim sebagai: $normalizedPreview"
            } else {
                null
            },
            accent = colors.primary,
        )
        StudioPrimaryButton(
            text = "Terapkan Model ${roleLabel.replaceFirstChar { it.uppercase() }}",
            icon = Icons.Filled.CheckCircle,
            enabled = normalizedPreview.isNotBlank(),
            onClick = {
                if (normalizedPreview.isNotBlank()) {
                    onSelectModel(normalizedPreview)
                }
            },
            modifier = Modifier.testTag(applyTestTag),
        )
    }

    if (customSavedModels.isNotEmpty()) {
        SavedCustomModelsSection(
            title = "Riwayat Model ${roleLabel.replaceFirstChar { it.uppercase() }} Kustom",
            activeModelId = activeModelId,
            savedModels = customSavedModels,
            tagPrefix = savedTagPrefix,
            onSelectModel = onSelectModel,
            onRemoveCustomModel = onRemoveCustomModel,
        )
    }
}

@Composable
private fun SavedCustomModelsSection(
    title: String,
    activeModelId: String,
    savedModels: List<String>,
    tagPrefix: String,
    onSelectModel: (String) -> Unit,
    onRemoveCustomModel: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    StudioSectionSurface(accent = colors.primary) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.foreground,
        )
        savedModels.forEach { savedId ->
            val isSelected = savedId.equals(activeModelId, ignoreCase = true)
            StudioInteractiveSurface(
                onClick = { onSelectModel(savedId) },
                shape = RoundedCornerShape(13.dp),
                color = if (isSelected) colors.primary.copy(alpha = 0.13f) else colors.background.copy(alpha = 0.72f),
                borderColor = if (isSelected) colors.primary else colors.border,
                borderWidth = if (isSelected) 1.5.dp else 1.dp,
                pressedScale = 0.975f,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("$tagPrefix$savedId"),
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

@Composable
private fun ModelMetricChip(
    text: String,
    tint: androidx.compose.ui.graphics.Color,
    fillWidth: Boolean = false,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = colors.background.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, colors.border),
        modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
    ) {
        Box(
            modifier = (if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                color = tint,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
