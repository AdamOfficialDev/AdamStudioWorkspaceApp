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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.DensityMode
import com.adamstudio.workspace.data.model.DeviceSafetyMode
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
            shape = RoundedCornerShape(24.dp),
            color = colors.popover,
            border = BorderStroke(1.dp, colors.border),
            shadowElevation = 24.dp,
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 720.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header matching Screenshot 5
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 14.dp, top = 16.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Settings,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Settings & Appearance",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = colors.foreground,
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.primary.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                            ) {
                                Text(
                                    text = draft.skin.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.primary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = "API Key Rotation, Persona AI, Thinking Level, & Theme Skin.",
                                style = MaterialTheme.typography.bodySmall,
                                fontSize = 12.sp,
                                color = colors.mutedForeground,
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = colors.secondary,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable { onDismiss() },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Tutup",
                                tint = colors.mutedForeground,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // Segmented Pill Tab Bar matching Screenshot 5
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.background.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val tabs = listOf(
                            Triple(0, "Koneksi", Icons.Filled.Key),
                            Triple(1, "Memori", Icons.Filled.Layers),
                            Triple(2, "Persona", Icons.Filled.Tune),
                            Triple(3, "Tema", Icons.Filled.Palette),
                            Triple(4, "Data", Icons.Filled.Storage),
                        )
                        tabs.forEach { (idx, label, icon) ->
                            val selected = tab == idx
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) colors.secondary else Color.Transparent,
                                border = if (selected) BorderStroke(1.dp, colors.border) else null,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { tab = idx }
                                    .testTag("settings_tab_$idx"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (selected) colors.foreground else colors.mutedForeground,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) colors.foreground else colors.mutedForeground,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Tab Content Body
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (tab) {
                        0 -> {
                            // Card 1: Device Control Safety Gate matching Screenshot 5
                            SettingsSectionCard {
                                Text(
                                    text = "Device Control Safety Gate (Desktop & Android)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                )
                                Text(
                                    text = "Mengatur kapan AI meminta izin sebelum mengeksekusi klik, ketik, atau perintah pada perangkat.",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontSize = 12.sp,
                                    color = colors.mutedForeground,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    DeviceSafetyMode.entries.forEach { mode ->
                                        val selected = draft.deviceSafetyMode == mode
                                        Surface(
                                            shape = RoundedCornerShape(11.dp),
                                            color = if (selected) colors.primary.copy(alpha = 0.12f) else colors.background.copy(alpha = 0.65f),
                                            border = BorderStroke(
                                                width = if (selected) 1.5.dp else 1.dp,
                                                color = if (selected) colors.primary else colors.border,
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(11.dp))
                                                .clickable { draft = draft.copy(deviceSafetyMode = mode) },
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = mode.label,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                    color = if (selected) colors.primary else colors.foreground,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Card 2: Gemini API Key Pool (Auto-Rotation) matching Screenshot 5
                            val keyCount = StudioFormatUtils.countApiKeys(draft.apiKey)
                            SettingsSectionCard {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Filled.Shuffle, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = "Gemini API Key Pool (Auto-Rotation)",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.foreground,
                                    )
                                }

                                // Green pill badge: ● N Key Tersimpan
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (keyCount > 0) colors.emerald.copy(alpha = 0.13f) else colors.amber.copy(alpha = 0.13f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (keyCount > 0) colors.emerald.copy(alpha = 0.35f) else colors.amber.copy(alpha = 0.35f),
                                    ),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .background(if (keyCount > 0) colors.emerald else colors.amber, CircleShape),
                                        )
                                        Text(
                                            text = if (keyCount > 0) "$keyCount API Key Tersimpan" else "Belum Ada API Key",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (keyCount > 0) colors.emerald else colors.amber,
                                        )
                                    }
                                }

                                // Monospace dark key container with inline Eye toggle
                                Surface(
                                    shape = RoundedCornerShape(13.dp),
                                    color = colors.background.copy(alpha = 0.85f),
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(modifier = Modifier.weight(1f)) {
                                            if (!revealSecrets && keyCount > 0) {
                                                Text(
                                                    text = "$keyCount API key tersimpan tersembunyi (klik ikon mata untuk edit)",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 12.sp,
                                                    lineHeight = 18.sp,
                                                    color = colors.foreground.copy(alpha = 0.85f),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable { revealSecrets = true },
                                                )
                                            } else {
                                                if (draft.apiKey.isEmpty()) {
                                                    Text(
                                                        text = "AIzaSy... (1 per baris atau pisah koma)",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 12.sp,
                                                        color = colors.mutedForeground,
                                                    )
                                                }
                                                BasicTextField(
                                                    value = draft.apiKey,
                                                    onValueChange = { draft = draft.copy(apiKey = it) },
                                                    textStyle = MaterialTheme.typography.bodySmall.copy(
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 12.sp,
                                                        color = colors.foreground,
                                                    ),
                                                    cursorBrush = SolidColor(colors.primary),
                                                    minLines = 2,
                                                    maxLines = 5,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("settings_gemini_keys_input"),
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { revealSecrets = !revealSecrets },
                                            modifier = Modifier.size(34.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (revealSecrets) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                                contentDescription = if (revealSecrets) "Sembunyikan key" else "Tampilkan key",
                                                tint = colors.mutedForeground,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }

                                Text(
                                    text = "Masukkan banyak key (1 per baris atau pisah koma). Aplikasi merotasi key secara Round-Robin dan langsung pindah saat limit 429 / 503.",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontSize = 11.5.sp,
                                    lineHeight = 17.sp,
                                    color = colors.mutedForeground,
                                )

                                // Status Key Pool Header & Actions
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "Status Key Pool",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.foreground,
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = colors.secondary,
                                            border = BorderStroke(1.dp, colors.border),
                                        ) {
                                            Text(
                                                text = "Local Pool",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = colors.mutedForeground,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }

                                    val allHealthy = keyPoolSummary?.let { it.cooldown == 0 && it.invalid == 0 && it.ready > 0 } ?: (keyCount > 0)
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = if (allHealthy) colors.emerald.copy(alpha = 0.14f) else colors.amber.copy(alpha = 0.14f),
                                    ) {
                                        Text(
                                            text = when {
                                                keyPoolSummary == null -> if (keyCount > 0) "Siap digunakan" else "Kosong"
                                                allHealthy -> "Semua sehat"
                                                else -> "${keyPoolSummary.ready} Ready • ${keyPoolSummary.cooldown} Cool"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (allHealthy) colors.emerald else colors.amber,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            onSaveSettings(draft)
                                            onProbeKeys()
                                        },
                                        shape = RoundedCornerShape(11.dp),
                                        modifier = Modifier.weight(1f).testTag("settings_probe_keys_button"),
                                    ) {
                                        Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("Probe Keys")
                                    }
                                    OutlinedButton(
                                        onClick = onClearKeyCooldowns,
                                        shape = RoundedCornerShape(11.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Reset Cooldown")
                                    }
                                }

                                keyPoolSummary?.let { sum ->
                                    if (sum.items.isNotEmpty()) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(colors.background.copy(alpha = 0.6f), RoundedCornerShape(11.dp))
                                                .padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            sum.items.take(8).forEach { item ->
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
                                            if (sum.items.size > 8) {
                                                Text(
                                                    text = "+${sum.items.size - 8} key lainnya",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.mutedForeground,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Card 3: GitHub & Daytona Cloud VM Credentials
                            SettingsSectionCard {
                                Text(
                                    text = "Integrasi GitHub & Daytona Cloud VM",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                )
                                OutlinedTextField(
                                    value = draft.githubToken,
                                    onValueChange = { draft = draft.copy(githubToken = it) },
                                    label = { Text("GitHub Personal Access Token (PAT)") },
                                    placeholder = { Text("ghp_... atau github_pat_...") },
                                    singleLine = true,
                                    visualTransformation = if (revealSecrets) VisualTransformation.None else PasswordVisualTransformation(),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = draft.daytonaApiKey,
                                    onValueChange = { draft = draft.copy(daytonaApiKey = it) },
                                    label = { Text("Daytona API Key") },
                                    singleLine = true,
                                    visualTransformation = if (revealSecrets) VisualTransformation.None else PasswordVisualTransformation(),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = draft.daytonaApiUrl,
                                    onValueChange = { draft = draft.copy(daytonaApiUrl = it) },
                                    label = { Text("Daytona API URL") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = draft.serverUrl,
                                    onValueChange = { draft = draft.copy(serverUrl = it) },
                                    label = { Text("Optional Server URL") },
                                    placeholder = { Text("Kosongkan untuk koneksi langsung dari Android") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }

                        1 -> {
                            // Memori Tab (index 1)
                            SettingsSectionCard {
                                Text("Strategi Memori & Konteks", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                                ContextMode.entries.forEach { mode ->
                                    val selected = draft.contextMode == mode
                                    Surface(
                                        shape = RoundedCornerShape(13.dp),
                                        color = if (selected) colors.primary.copy(alpha = 0.12f) else colors.background.copy(alpha = 0.65f),
                                        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) colors.primary else colors.border),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(13.dp))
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
                        }

                        2 -> {
                            // Persona & Agent Tab (index 2)
                            SettingsSectionCard {
                                Text("Persona AI", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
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
                                    shape = RoundedCornerShape(12.dp),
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
                            }

                            SettingsSectionCard {
                                Text("Kemampuan & Stream", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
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
                                        shape = RoundedCornerShape(12.dp),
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
                        }

                        3 -> {
                            // Tema Tab (index 3)
                            SettingsSectionCard {
                                Text("Skin Tema Workspace", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                                ThemeSkin.entries.forEach { skinOption ->
                                    val palette = paletteForSkin(skinOption)
                                    val selected = draft.skin == skinOption
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (selected) colors.primary.copy(alpha = 0.13f) else colors.background.copy(alpha = 0.65f),
                                        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) colors.primary else colors.border),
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

                                Text("Kerapatan Antarmuka", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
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
                        }

                        else -> {
                            // Data Tab (index 4)
                            SettingsSectionCard {
                                Text("Backup & Manajemen Data Lokal (Room)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                                Button(
                                    onClick = onExportBackup,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().testTag("settings_export_backup_button"),
                                ) {
                                    Icon(Icons.Filled.Backup, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Ekspor Full Backup (.json)")
                                }

                                OutlinedButton(
                                    onClick = onImportBackup,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().testTag("settings_import_backup_button"),
                                ) {
                                    Icon(Icons.Filled.Restore, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Pulihkan Backup (.json)")
                                }

                                Spacer(Modifier.height(4.dp))
                                OutlinedButton(
                                    onClick = { confirmClearAll = true },
                                    shape = RoundedCornerShape(12.dp),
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

                // Sticky Bottom Footer matching Screenshot 5: [Batal] [Simpan Perubahan] + Reset Default
                HorizontalDivider(color = colors.border.copy(alpha = 0.7f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = colors.background.copy(alpha = 0.75f),
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .clickable { onDismiss() },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "Batal",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.foreground,
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = colors.primary,
                            modifier = Modifier
                                .weight(1.4f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .clickable {
                                    onSaveSettings(draft)
                                    onDismiss()
                                }
                                .testTag("settings_save_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "Simpan Perubahan",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryForeground,
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                draft = AppSettings(
                                    apiKey = draft.apiKey,
                                    githubToken = draft.githubToken,
                                    daytonaApiKey = draft.daytonaApiKey,
                                )
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "Reset Default",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.mutedForeground,
                        )
                    }
                }
            }
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            containerColor = colors.card,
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
private fun SettingsSectionCard(
    content: @Composable () -> Unit,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.card,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            content()
        }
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
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = colors.primary,
            ),
        )
    }
}
