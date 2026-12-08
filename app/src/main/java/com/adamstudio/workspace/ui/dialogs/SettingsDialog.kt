package com.adamstudio.workspace.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.DensityMode
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.SttMode
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.paletteForSkin
import kotlin.math.roundToInt

@Composable
fun SettingsDialog(
    initialTab: Int = 0,
    settings: AppSettings,
    activeModelId: String,
    keyPoolSummary: KeyPoolStatusSummary?,
    onSaveSettings: (AppSettings) -> Unit,
    onSelectPersona: (String) -> Unit,
    onProbeKeys: () -> Unit,
    onClearKeyCooldowns: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onClearAllConversations: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var tab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 4)) }
    var draft by remember(settings) { mutableStateOf(settings) }
    var revealSecrets by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 680.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Pengaturan Studio", style = MaterialTheme.typography.titleMedium, color = colors.foreground)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = {
                                onSaveSettings(draft)
                                onDismiss()
                            },
                            modifier = Modifier.testTag("settings_save_button"),
                        ) {
                            Text("Simpan")
                        }
                        Spacer(Modifier.width(6.dp))
                        IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground)
                        }
                    }
                }

                ScrollableTabRow(
                    selectedTabIndex = tab,
                    containerColor = colors.card,
                    contentColor = colors.primary,
                    edgePadding = 12.dp,
                ) {
                    listOf(
                        Triple(0, "Keys", Icons.Filled.Key),
                        Triple(1, "Agent", Icons.Filled.Psychology),
                        Triple(2, "Memory", Icons.Filled.Memory),
                        Triple(3, "Theme", Icons.Filled.Palette),
                        Triple(4, "Data", Icons.Filled.Storage),
                    ).forEach { (idx, label, icon) ->
                        Tab(
                            selected = tab == idx,
                            onClick = { tab = idx },
                            modifier = Modifier.testTag("settings_tab_$idx"),
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Icon(icon, null, modifier = Modifier.size(15.dp))
                                    Text(label)
                                }
                            },
                        )
                    }
                }

                HorizontalDivider(color = colors.border)

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (tab) {
                        0 -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Kredensial & Key Pool", style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                                TextButton(onClick = { revealSecrets = !revealSecrets }) {
                                    Text(if (revealSecrets) "Sembunyikan" else "Tampilkan")
                                }
                            }

                            val keyCount = StudioFormatUtils.countApiKeys(draft.apiKey)
                            OutlinedTextField(
                                value = draft.apiKey,
                                onValueChange = { draft = draft.copy(apiKey = it) },
                                label = { Text("Gemini API Keys ($keyCount kunci — 1 per baris)") },
                                placeholder = { Text("AIzaSy... (bisa banyak kunci untuk rotasi anti-limit)") },
                                minLines = 3,
                                maxLines = 5,
                                visualTransformation = if (revealSecrets) VisualTransformation.None else PasswordVisualTransformation(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_gemini_keys_input"),
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        onSaveSettings(draft)
                                        onProbeKeys()
                                    },
                                    modifier = Modifier.weight(1f).testTag("settings_probe_keys_button"),
                                ) {
                                    Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Probe Keys")
                                }
                                OutlinedButton(
                                    onClick = onClearKeyCooldowns,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Reset Cooldown")
                                }
                            }

                            keyPoolSummary?.let { sum ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.card,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "Status Key Pool: ${sum.ready} Ready • ${sum.cooldown} Cooldown • ${sum.invalid} Invalid",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.foreground,
                                        )
                                        sum.items.forEach { item ->
                                            val tint = when (item.status) {
                                                "ready" -> colors.emerald
                                                "cooldown" -> colors.amber
                                                else -> colors.destructive
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(item.label, fontFamily = JetBrainsMonoFontFamily, fontSize = 11.5.sp, color = colors.mutedForeground)
                                                Text(
                                                    text = if (item.cooldownRemainingSec > 0) "${item.status.uppercase()} (${item.cooldownRemainingSec}s)" else item.status.uppercase(),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = tint,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = draft.githubToken,
                                onValueChange = { draft = draft.copy(githubToken = it) },
                                label = { Text("GitHub Personal Access Token (PAT)") },
                                placeholder = { Text("ghp_... atau github_pat_...") },
                                singleLine = true,
                                visualTransformation = if (revealSecrets) VisualTransformation.None else PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            OutlinedTextField(
                                value = draft.daytonaApiKey,
                                onValueChange = { draft = draft.copy(daytonaApiKey = it) },
                                label = { Text("Daytona API Key") },
                                singleLine = true,
                                visualTransformation = if (revealSecrets) VisualTransformation.None else PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            OutlinedTextField(
                                value = draft.daytonaApiUrl,
                                onValueChange = { draft = draft.copy(daytonaApiUrl = it) },
                                label = { Text("Daytona API URL") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            OutlinedTextField(
                                value = draft.serverUrl,
                                onValueChange = { draft = draft.copy(serverUrl = it) },
                                label = { Text("Optional Server URL (Opsional)") },
                                placeholder = { Text("Kosongkan untuk koneksi langsung dari Kotlin") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        1 -> {
                            Text("Persona AI", style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PersonaCatalog.PRESETS.forEach { preset ->
                                    val selected = draft.activePersonaId == preset.id
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            draft = draft.copy(
                                                activePersonaId = preset.id,
                                                systemInstruction = preset.systemInstruction,
                                                thinkingLevel = ModelCatalog.resolveValidThinkingLevel(activeModelId, preset.recommendedThinkingLevel),
                                            )
                                            onSelectPersona(preset.id)
                                        },
                                        label = { Text(preset.name) },
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = draft.systemInstruction,
                                onValueChange = { draft = draft.copy(systemInstruction = it) },
                                label = { Text("System Instruction") },
                                minLines = 4,
                                maxLines = 6,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Text(
                                text = "Max Output Tokens: ${draft.maxOutputTokens}",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.foreground,
                            )
                            Slider(
                                value = draft.maxOutputTokens.toFloat(),
                                onValueChange = { draft = draft.copy(maxOutputTokens = ((it / 1024f).roundToInt() * 1024).coerceIn(1024, 65536)) },
                                valueRange = 1024f..65536f,
                            )

                            val caps = ModelCatalog.getModelThinkingCapabilities(activeModelId)
                            if (caps.supported) {
                                Text("Thinking Level (${caps.note})", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    caps.supportedLevels.forEach { level ->
                                        FilterChip(
                                            selected = draft.thinkingLevel == level,
                                            onClick = { draft = draft.copy(thinkingLevel = level) },
                                            label = { Text(ModelCatalog.THINKING_LEVEL_META[level]?.label ?: level.id) },
                                        )
                                    }
                                }
                            }

                            SettingSwitchRow("Tampilkan Reasoning Thoughts", draft.includeThoughts) {
                                draft = draft.copy(includeThoughts = it)
                            }
                            SettingSwitchRow("Google Search Grounding", draft.enableGoogleSearch) {
                                draft = draft.copy(enableGoogleSearch = it)
                            }
                            SettingSwitchRow("URL Context Reader", draft.enableUrlContext) {
                                draft = draft.copy(enableUrlContext = it)
                            }
                            SettingSwitchRow("Auto-Fallback saat Model Overload", draft.autoFallbackOnOverload) {
                                draft = draft.copy(autoFallbackOnOverload = it)
                            }
                            if (draft.autoFallbackOnOverload) {
                                OutlinedTextField(
                                    value = draft.fallbackModel,
                                    onValueChange = { draft = draft.copy(fallbackModel = it) },
                                    label = { Text("Model Fallback") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            SettingSwitchRow("Auto-Continue saat Terputus", draft.autoContinueOnError) {
                                draft = draft.copy(autoContinueOnError = it)
                            }
                            if (draft.autoContinueOnError) {
                                Text("Maksimal Retry: ${draft.autoContinueMaxRetries}", style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                                Slider(
                                    value = draft.autoContinueMaxRetries.toFloat(),
                                    onValueChange = { draft = draft.copy(autoContinueMaxRetries = it.roundToInt().coerceIn(1, 8)) },
                                    valueRange = 1f..8f,
                                )
                            }

                            Text("Mode Speech-to-Text", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SttMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = draft.sttMode == mode,
                                        onClick = { draft = draft.copy(sttMode = mode) },
                                        label = { Text(mode.label) },
                                    )
                                }
                            }

                            SettingSwitchRow("Chime Selesai Generate", draft.soundChime) {
                                draft = draft.copy(soundChime = it)
                            }
                            SettingSwitchRow("Buka Artifact Otomatis", draft.autoOpenArtifacts) {
                                draft = draft.copy(autoOpenArtifacts = it)
                            }
                        }

                        2 -> {
                            Text("Strategi Memori & Konteks", style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                            ContextMode.entries.forEach { mode ->
                                val selected = draft.contextMode == mode
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (selected) colors.primary.copy(alpha = 0.12f) else colors.card,
                                    border = BorderStroke(1.dp, if (selected) colors.primary else colors.border),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { draft = draft.copy(contextMode = mode) },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(mode.label, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                                            Text(mode.description, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                                        }
                                        if (selected) {
                                            Icon(Icons.Filled.CheckCircle, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }

                            Text("Pesan Terbaru Dipertahankan: ${draft.contextRecentMessages}", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                            Slider(
                                value = draft.contextRecentMessages.toFloat(),
                                onValueChange = { draft = draft.copy(contextRecentMessages = it.roundToInt().coerceIn(4, 40)) },
                                valueRange = 4f..40f,
                            )

                            SettingSwitchRow("Auto-Summarize Pesan Lama", draft.contextAutoSummarize) {
                                draft = draft.copy(contextAutoSummarize = it)
                            }
                            SettingSwitchRow("Smart Recall dari Arsip", draft.contextSmartRecall) {
                                draft = draft.copy(contextSmartRecall = it)
                            }
                            SettingSwitchRow("Deduplikasi Blok Kode Lama", draft.contextDedupeOldCode) {
                                draft = draft.copy(contextDedupeOldCode = it)
                            }
                        }

                        3 -> {
                            Text("Skin Tema Workspace", style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                            ThemeSkin.entries.forEach { skinOption ->
                                val palette = paletteForSkin(skinOption)
                                val selected = draft.skin == skinOption
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (selected) colors.primary.copy(alpha = 0.14f) else colors.card,
                                    border = BorderStroke(1.dp, if (selected) colors.primary else colors.border),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { draft = draft.copy(skin = skinOption) }
                                        .testTag("theme_skin_${skinOption.id}"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Box(
                                                modifier = Modifier
                                                    .size(22.dp)
                                                    .background(palette.background, CircleShape),
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .size(22.dp)
                                                    .background(palette.primary, CircleShape),
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(skinOption.label, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                                            Text(skinOption.tagline, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                                        }
                                        if (selected) {
                                            Icon(Icons.Filled.CheckCircle, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }

                            Text("Kerapatan Antarmuka", style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DensityMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = draft.density == mode,
                                        onClick = { draft = draft.copy(density = mode) },
                                        label = { Text(mode.label) },
                                    )
                                }
                            }
                        }

                        else -> {
                            Text("Backup & Manajemen Data Lokal (Room)", style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                            Button(
                                onClick = onExportBackup,
                                modifier = Modifier.fillMaxWidth().testTag("settings_export_backup_button"),
                            ) {
                                Icon(Icons.Filled.Backup, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Ekspor Full Backup (.json)")
                            }

                            OutlinedButton(
                                onClick = onImportBackup,
                                modifier = Modifier.fillMaxWidth().testTag("settings_import_backup_button"),
                            ) {
                                Icon(Icons.Filled.Restore, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Pulihkan Backup (.json)")
                            }

                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { confirmClearAll = true },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.destructive),
                                modifier = Modifier.fillMaxWidth().testTag("settings_clear_all_button"),
                            ) {
                                Icon(Icons.Filled.DeleteForever, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Hapus Semua Percakapan")
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Hapus Semua Percakapan?") },
            text = { Text("Seluruh riwayat chat dan workspace lokal akan dihapus permanen.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClearAll = false
                        onClearAllConversations()
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.destructive),
                ) { Text("Hapus Semua") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) { Text("Batal") }
            },
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.foreground, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
