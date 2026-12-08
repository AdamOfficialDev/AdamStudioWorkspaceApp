package com.adamstudio.workspace.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelCategory
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
fun ModelSelectorDialog(
    activeModelId: String,
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var selectedCategory by remember { mutableStateOf(ModelCategory.FEATURED) }
    var customModelInput by remember(activeModelId) { mutableStateOf(activeModelId) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .padding(vertical = 24.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.AutoAwesome, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                        Text("Pilih Model Gemini", style = MaterialTheme.typography.titleMedium, color = colors.foreground)
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                    }
                }

                TabRow(
                    selectedTabIndex = ModelCategory.entries.indexOf(selectedCategory),
                    containerColor = colors.card,
                    contentColor = colors.primary,
                ) {
                    ModelCategory.entries.forEach { cat ->
                        Tab(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            text = { Text(cat.label) },
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (selectedCategory == ModelCategory.CUSTOM) {
                        Text(
                            text = "Masukkan ID model Gemini apa saja (misalnya gemini-2.5-pro, gemini-2.5-flash, gemini-4-hydrogen) untuk diteruskan ke endpoint SSE.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                        )
                        OutlinedTextField(
                            value = customModelInput,
                            onValueChange = { customModelInput = it },
                            label = { Text("Custom Model ID") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("custom_model_input"),
                        )
                        Button(
                            onClick = {
                                if (customModelInput.isNotBlank()) {
                                    onSelectModel(customModelInput.trim())
                                    onDismiss()
                                }
                            },
                            enabled = customModelInput.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("custom_model_apply_button"),
                        ) {
                            Text("Terapkan Model Kustom")
                        }
                    } else {
                        val models = ModelCatalog.PRESET_MODELS.filter { it.categories.contains(selectedCategory) }
                        models.forEach { model ->
                            val isSelected = model.id == activeModelId
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (isSelected) colors.primary.copy(alpha = 0.12f) else colors.card,
                                border = BorderStroke(1.dp, if (isSelected) colors.primary else colors.border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable {
                                        onSelectModel(model.id)
                                        onDismiss()
                                    }
                                    .testTag("model_card_${model.id}"),
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(model.name, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                                            if (model.isNew) {
                                                Surface(shape = RoundedCornerShape(50), color = colors.emerald.copy(alpha = 0.18f)) {
                                                    Text(
                                                        text = "NEW",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = colors.emerald,
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        }
                                        if (isSelected) {
                                            Icon(Icons.Filled.CheckCircle, null, tint = colors.primary, modifier = Modifier.size(18.dp))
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
                                    Spacer(Modifier.height(2.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            text = "In: $${model.inputPricePerMillion}/1M",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.mutedForeground,
                                        )
                                        Text(
                                            text = "Out: $${model.outputPricePerMillion}/1M",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.mutedForeground,
                                        )
                                        Text(
                                            text = model.contextLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.emerald,
                                        )
                                    }
                                    model.thinking?.let { caps ->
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
