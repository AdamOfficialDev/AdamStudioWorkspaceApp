package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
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
    isVaultEncryptionReady: Boolean = true,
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
    val haptic = LocalHapticFeedback.current
    var tab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 4)) }
    var draft by remember(settings) { mutableStateOf(settings) }
    var revealSecrets by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }

    val settingsTabs = remember {
        listOf(
            StudioTabItem(0, "Koneksi", Icons.Filled.Key, testTag = "settings_tab_0"),
            StudioTabItem(1, "Memori", Icons.Filled.Layers, testTag = "settings_tab_1"),
            StudioTabItem(2, "Persona", Icons.Filled.Tune, testTag = "settings_tab_2"),
            StudioTabItem(3, "Tema", Icons.Filled.Palette, testTag = "settings_tab_3"),
            StudioTabItem(4, "Data", Icons.Filled.Storage, testTag = "settings_tab_4"),
        )
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 560.dp,
        maxHeight = 730.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Settings,
            title = "Settings & Appearance",
            subtitle = "API Key Rotation, Persona AI, Thinking Level, & Theme Skin.",
            badgeText = draft.skin.label,
            accent = colors.primary,
            onDismiss = onDismiss,
        )

        StudioSegmentedTabBar(
            tabs = settingsTabs,
            selectedIndex = tab,
            onSelect = { tab = it },
            accent = colors.primary,
            compactStacked = true,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Spacer(Modifier.height(10.dp))

        AnimatedContent(
            targetState = tab,
            transitionSpec = {
                fadeIn(tween(170)) togetherWith fadeOut(tween(110))
            },
            label = "settings_tab_content",
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth(),
        ) { currentTab ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (currentTab) {
                    0 -> {
                        val keyCount = StudioFormatUtils.countApiKeys(draft.apiKey)
                        val allHealthy = keyPoolSummary?.let { it.cooldown == 0 && it.invalid == 0 && it.ready > 0 } ?: (keyCount > 0)

                        StudioSectionSurface(accent = colors.primary) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                SectionTitleWithIcon(
                                    icon = Icons.Filled.Shuffle,
                                    title = "Gemini API Key Pool",
                                    accent = colors.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (isVaultEncryptionReady) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = colors.primary.copy(alpha = 0.12f),
                                            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.3f)),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(Icons.Filled.Lock, null, tint = colors.primary, modifier = Modifier.size(11.dp))
                                                Text(
                                                    text = "Tink AES-256",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primary,
                                                )
                                            }
                                        }
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = if (keyCount > 0) colors.emerald.copy(alpha = 0.14f) else colors.amber.copy(alpha = 0.14f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (keyCount > 0) colors.emerald.copy(alpha = 0.35f) else colors.amber.copy(alpha = 0.35f),
                                        ),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            PulsingStatusDot(
                                                color = if (keyCount > 0) colors.emerald else colors.amber,
                                                active = keyCount > 0,
                                                size = 6.dp,
                                            )
                                            Text(
                                                text = if (keyCount > 0) "$keyCount Keys" else "Kosong",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (keyCount > 0) colors.emerald else colors.amber,
                                            )
                                        }
                                    }
                                }
                            }

                            var keysFocused by remember { mutableStateOf(false) }
                            val keyBoxBorder by animateColorAsState(
                                targetValue = if (keysFocused) colors.primary else colors.border,
                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                label = "keys_box_border",
                            )
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = colors.background.copy(alpha = 0.85f),
                                border = BorderStroke(if (keysFocused) 1.4.dp else 1.dp, keyBoxBorder),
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
                                                text = "$keyCount API key tersimpan tersembunyi (ketuk ikon mata untuk edit)",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 12.sp,
                                                lineHeight = 18.sp,
                                                color = colors.foreground.copy(alpha = 0.85f),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        revealSecrets = true
                                                    },
                                            )
                                        } else {
                                            if (draft.apiKey.isEmpty()) {
                                                Text(
                                                    text = "AIzaSy... (1 per baris atau pisah koma)",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 12.sp,
                                                    color = colors.mutedForeground.copy(alpha = 0.78f),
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
                                                    .onFocusChanged { keysFocused = it.isFocused }
                                                    .testTag("settings_gemini_keys_input"),
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            revealSecrets = !revealSecrets
                                        },
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (revealSecrets) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            contentDescription = if (revealSecrets) "Sembunyikan key" else "Tampilkan key",
                                            tint = if (revealSecrets) colors.primary else colors.mutedForeground,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }

                            Text(
                                text = "Rotasi otomatis Round-Robin dan langsung berpindah saat terkena limit 429 / 503.",
                                style = MaterialTheme.typography.bodySmall,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = colors.mutedForeground,
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Status Pool",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.mutedForeground,
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (allHealthy) colors.emerald.copy(alpha = 0.14f) else colors.amber.copy(alpha = 0.14f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        PulsingStatusDot(
                                            color = if (allHealthy) colors.emerald else colors.amber,
                                            active = allHealthy,
                                            size = 6.dp,
                                        )
                                        Text(
                                            text = when {
                                                keyPoolSummary == null -> if (keyCount > 0) "Siap digunakan" else "Belum diisi"
                                                allHealthy -> "Semua sehat"
                                                else -> "${keyPoolSummary.ready} Ready • ${keyPoolSummary.cooldown} Cool"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = if (allHealthy) colors.emerald else colors.amber,
                                        )
                                    }
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StudioInteractiveSurface(
                                    onClick = {
                                        onSaveSettings(draft)
                                        onProbeKeys()
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.primary.copy(alpha = 0.13f),
                                    borderColor = colors.primary.copy(alpha = 0.42f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("settings_probe_keys_button"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    ) {
                                        Icon(Icons.Filled.Refresh, null, tint = colors.primary, modifier = Modifier.size(15.dp))
                                        Text(
                                            text = "Probe Keys",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primary,
                                        )
                                    }
                                }
                                StudioSecondaryButton(
                                    text = "Reset Cooldown",
                                    onClick = onClearKeyCooldowns,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            keyPoolSummary?.let { sum ->
                                if (sum.items.isNotEmpty()) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(colors.background.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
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
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(item.label, fontFamily = JetBrainsMonoFontFamily, fontSize = 11.5.sp, color = colors.mutedForeground)
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                ) {
                                                    PulsingStatusDot(color = tint, active = item.status == "ready", size = 6.dp)
                                                    Text(
                                                        text = if (item.cooldownRemainingSec > 0) "${item.status.uppercase()} (${item.cooldownRemainingSec}s)" else item.status.uppercase(),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = tint,
                                                    )
                                                }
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

                        StudioSectionSurface(accent = colors.violet) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                SectionTitleWithIcon(
                                    icon = Icons.Filled.Cloud,
                                    title = "GitHub & Daytona Cloud VM",
                                    accent = colors.violet,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.secondary,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            revealSecrets = !revealSecrets
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (revealSecrets) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            contentDescription = null,
                                            tint = if (revealSecrets) colors.primary else colors.mutedForeground,
                                            modifier = Modifier.size(13.dp),
                                        )
                                        Text(
                                            text = if (revealSecrets) "Sembunyikan" else "Tampilkan",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 10.sp,
                                            color = colors.mutedForeground,
                                        )
                                    }
                                }
                            }

                            StudioInputField(
                                value = draft.githubToken,
                                onValueChange = { draft = draft.copy(githubToken = it) },
                                label = "GitHub Personal Access Token (PAT)",
                                placeholder = "ghp_... atau github_pat_...",
                                leadingIcon = Icons.Filled.VpnKey,
                                monospace = true,
                                visualTransformation = if (revealSecrets) VisualTransformation.None else PasswordVisualTransformation(),
                                accent = colors.violet,
                            )
                            StudioInputField(
                                value = draft.daytonaApiKey,
                                onValueChange = { draft = draft.copy(daytonaApiKey = it) },
                                label = "Daytona API Key",
                                placeholder = "dtn_...",
                                leadingIcon = Icons.Filled.Terminal,
                                monospace = true,
                                visualTransformation = if (revealSecrets) VisualTransformation.None else PasswordVisualTransformation(),
                                accent = colors.violet,
                            )
                            StudioInputField(
                                value = draft.daytonaApiUrl,
                                onValueChange = { draft = draft.copy(daytonaApiUrl = it) },
                                label = "Daytona API URL",
                                placeholder = "https://app.daytona.io/api",
                                leadingIcon = Icons.Filled.Cloud,
                                monospace = true,
                                accent = colors.violet,
                            )
                            StudioInputField(
                                value = draft.serverUrl,
                                onValueChange = { draft = draft.copy(serverUrl = it) },
                                label = "Optional Server URL",
                                placeholder = "Kosongkan untuk koneksi langsung dari Android",
                                leadingIcon = Icons.Filled.Dns,
                                monospace = true,
                                accent = colors.violet,
                            )
                        }
                    }

                    1 -> {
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
                                    onClick = { draft = draft.copy(contextMode = mode) },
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
                            Slider(
                                value = draft.contextRecentMessages.toFloat(),
                                onValueChange = { draft = draft.copy(contextRecentMessages = it.roundToInt().coerceIn(4, 40)) },
                                valueRange = 4f..40f,
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.primary,
                                    activeTrackColor = colors.primary,
                                    inactiveTrackColor = colors.secondary,
                                ),
                            )

                            SliderHeaderRow(
                                label = "Batas Maksimal Riwayat API",
                                badge = if (draft.maxHistoryMessages <= 0) "Tanpa Batas" else "${draft.maxHistoryMessages} pesan",
                                accent = colors.primary,
                            )
                            Slider(
                                value = draft.maxHistoryMessages.toFloat(),
                                onValueChange = {
                                    val snapped = (it / 2f).roundToInt() * 2
                                    draft = draft.copy(maxHistoryMessages = snapped.coerceIn(0, 60))
                                },
                                valueRange = 0f..60f,
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.primary,
                                    activeTrackColor = colors.primary,
                                    inactiveTrackColor = colors.secondary,
                                ),
                            )

                            HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

                            StudioPremiumSwitchRow(
                                title = "Auto-Summarize Pesan Lama",
                                subtitle = "Ringkas pesan lama otomatis sebelum melewati batas konteks",
                                checked = draft.contextAutoSummarize,
                                onCheckedChange = { draft = draft.copy(contextAutoSummarize = it) },
                            )
                            StudioPremiumSwitchRow(
                                title = "Smart Recall dari Arsip",
                                subtitle = "Tarik ulang informasi relevan dari percakapan yang terarsip",
                                checked = draft.contextSmartRecall,
                                onCheckedChange = { draft = draft.copy(contextSmartRecall = it) },
                            )
                            StudioPremiumSwitchRow(
                                title = "Deduplikasi Blok Kode Lama",
                                subtitle = "Hapus salinan blok kode usang untuk menghemat ribuan token",
                                checked = draft.contextDedupeOldCode,
                                onCheckedChange = { draft = draft.copy(contextDedupeOldCode = it) },
                            )
                        }
                    }

                    2 -> {
                        StudioSectionSurface(accent = colors.primary) {
                            SectionTitleWithIcon(
                                icon = Icons.Filled.AutoAwesome,
                                title = "Persona & System Instruction",
                                accent = colors.primary,
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                PersonaCatalog.PRESETS.forEach { preset ->
                                    val selected = draft.activePersonaId == preset.id
                                    StudioSelectablePill(
                                        label = preset.name,
                                        selected = selected,
                                        onClick = {
                                            draft = draft.copy(
                                                activePersonaId = preset.id,
                                                systemInstruction = preset.systemInstruction,
                                                thinkingLevel = ModelCatalog.resolveValidThinkingLevel(activeModelId, preset.recommendedThinkingLevel),
                                            )
                                        },
                                    )
                                }
                            }

                            PersonaCatalog.PRESETS.firstOrNull { it.id == draft.activePersonaId }?.let { activePreset ->
                                Surface(
                                    shape = RoundedCornerShape(11.dp),
                                    color = colors.primary.copy(alpha = 0.08f),
                                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.22f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = activePreset.tagline,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontSize = 11.5.sp,
                                        color = colors.primary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    )
                                }
                            }

                            StudioInputField(
                                value = draft.systemInstruction,
                                onValueChange = { draft = draft.copy(systemInstruction = it) },
                                label = "System Instruction",
                                placeholder = "Instruksi khusus perilaku AI…",
                                singleLine = false,
                                minLines = 4,
                                maxLines = 6,
                                accent = colors.primary,
                            )

                            SliderHeaderRow(
                                label = "Max Output Tokens",
                                badge = "${draft.maxOutputTokens} tok",
                                accent = colors.primary,
                            )
                            Slider(
                                value = draft.maxOutputTokens.toFloat(),
                                onValueChange = { draft = draft.copy(maxOutputTokens = ((it / 1024f).roundToInt() * 1024).coerceIn(1024, 65536)) },
                                valueRange = 1024f..65536f,
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.primary,
                                    activeTrackColor = colors.primary,
                                    inactiveTrackColor = colors.secondary,
                                ),
                            )

                            val caps = ModelCatalog.getModelThinkingCapabilities(activeModelId)
                            if (caps.supported) {
                                Text("Thinking Level (${caps.note})", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    caps.supportedLevels.forEach { level ->
                                        StudioSelectablePill(
                                            label = ModelCatalog.THINKING_LEVEL_META[level]?.label ?: level.id,
                                            selected = draft.thinkingLevel == level,
                                            onClick = { draft = draft.copy(thinkingLevel = level) },
                                        )
                                    }
                                }
                            }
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
                                onCheckedChange = { draft = draft.copy(includeThoughts = it) },
                            )
                            StudioPremiumSwitchRow(
                                title = "Google Search Grounding",
                                subtitle = "Verifikasi fakta terbaru langsung melalui pencarian web",
                                checked = draft.enableGoogleSearch,
                                onCheckedChange = { draft = draft.copy(enableGoogleSearch = it) },
                            )
                            StudioPremiumSwitchRow(
                                title = "URL Context Reader",
                                subtitle = "Baca dan pahami tautan web yang disertakan di prompt",
                                checked = draft.enableUrlContext,
                                onCheckedChange = { draft = draft.copy(enableUrlContext = it) },
                            )
                            StudioPremiumSwitchRow(
                                title = "Auto-Fallback saat Overload",
                                subtitle = "Pindah model cadangan jika model utama sedang sibuk",
                                checked = draft.autoFallbackOnOverload,
                                onCheckedChange = { draft = draft.copy(autoFallbackOnOverload = it) },
                            )
                            if (draft.autoFallbackOnOverload) {
                                StudioInputField(
                                    value = draft.fallbackModel,
                                    onValueChange = { draft = draft.copy(fallbackModel = it) },
                                    label = "Model Fallback",
                                    placeholder = "gemini-2.5-flash",
                                    leadingIcon = Icons.Filled.Memory,
                                    monospace = true,
                                    accent = colors.emerald,
                                )
                            }
                            StudioPremiumSwitchRow(
                                title = "Auto-Continue saat Terputus",
                                subtitle = "Lanjutkan generasi otomatis apabila stream terhenti",
                                checked = draft.autoContinueOnError,
                                onCheckedChange = { draft = draft.copy(autoContinueOnError = it) },
                            )
                            if (draft.autoContinueOnError) {
                                SliderHeaderRow(
                                    label = "Maksimal Retry",
                                    badge = "${draft.autoContinueMaxRetries}x",
                                    accent = colors.emerald,
                                )
                                Slider(
                                    value = draft.autoContinueMaxRetries.toFloat(),
                                    onValueChange = { draft = draft.copy(autoContinueMaxRetries = it.roundToInt().coerceIn(1, 8)) },
                                    valueRange = 1f..8f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = colors.emerald,
                                        activeTrackColor = colors.emerald,
                                        inactiveTrackColor = colors.secondary,
                                    ),
                                )
                            }

                            HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

                            Text("Mode Speech-to-Text", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SttMode.entries.forEach { mode ->
                                    StudioSelectablePill(
                                        label = mode.label,
                                        selected = draft.sttMode == mode,
                                        onClick = { draft = draft.copy(sttMode = mode) },
                                    )
                                }
                            }

                            Text("Keamanan Eksekusi Agent", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                DeviceSafetyMode.entries.forEach { mode ->
                                    StudioSelectablePill(
                                        label = mode.label,
                                        selected = draft.deviceSafetyMode == mode,
                                        onClick = { draft = draft.copy(deviceSafetyMode = mode) },
                                    )
                                }
                            }

                            StudioPremiumSwitchRow(
                                title = "Chime Selesai Generate",
                                checked = draft.soundChime,
                                onCheckedChange = { draft = draft.copy(soundChime = it) },
                            )
                            StudioPremiumSwitchRow(
                                title = "Buka Artifact Otomatis",
                                checked = draft.autoOpenArtifacts,
                                onCheckedChange = { draft = draft.copy(autoOpenArtifacts = it) },
                            )
                        }
                    }

                    3 -> {
                        StudioSectionSurface(accent = colors.primary) {
                            SectionTitleWithIcon(
                                icon = Icons.Filled.Palette,
                                title = "Skin Tema Workspace",
                                accent = colors.primary,
                            )
                            val skinRows = remember { ThemeSkin.entries.chunked(2) }
                            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                skinRows.forEach { rowSkins ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        rowSkins.forEach { skinOption ->
                                            val palette = remember(skinOption) { paletteForSkin(skinOption) }
                                            val selected = draft.skin == skinOption
                                            val bg by animateColorAsState(
                                                targetValue = if (selected) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.68f),
                                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                label = "skin_card_bg",
                                            )
                                            val border by animateColorAsState(
                                                targetValue = if (selected) colors.primary else colors.border,
                                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                label = "skin_card_border",
                                            )
                                            StudioInteractiveSurface(
                                                onClick = { draft = draft.copy(skin = skinOption) },
                                                shape = RoundedCornerShape(15.dp),
                                                color = bg,
                                                borderColor = border,
                                                borderWidth = if (selected) 1.5.dp else 1.dp,
                                                pressedScale = 0.965f,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("theme_skin_${skinOption.id}"),
                                            ) {
                                                Column(
                                                    modifier = Modifier.padding(10.dp),
                                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    // Mini Live UI Swatch Preview
                                                    Surface(
                                                        shape = RoundedCornerShape(10.dp),
                                                        color = palette.background,
                                                        border = BorderStroke(1.dp, palette.border),
                                                        modifier = Modifier.fillMaxWidth(),
                                                    ) {
                                                        Column(
                                                            modifier = Modifier.padding(8.dp),
                                                            verticalArrangement = Arrangement.spacedBy(5.dp),
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                                verticalAlignment = Alignment.CenterVertically,
                                                            ) {
                                                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                                    Box(Modifier.size(7.dp).background(palette.primary, CircleShape))
                                                                    Box(Modifier.size(7.dp).background(palette.emerald, CircleShape))
                                                                    Box(Modifier.size(7.dp).background(palette.violet, CircleShape))
                                                                }
                                                                if (selected) {
                                                                    Icon(
                                                                        imageVector = Icons.Filled.CheckCircle,
                                                                        contentDescription = "Aktif",
                                                                        tint = palette.primary,
                                                                        modifier = Modifier.size(14.dp),
                                                                    )
                                                                }
                                                            }
                                                            Box(
                                                                modifier = Modifier
                                                                    .fillMaxWidth(0.75f)
                                                                    .height(6.dp)
                                                                    .background(palette.card, RoundedCornerShape(4.dp)),
                                                            )
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                horizontalArrangement = Arrangement.End,
                                                            ) {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .width(26.dp)
                                                                        .height(7.dp)
                                                                        .background(palette.primary, RoundedCornerShape(4.dp)),
                                                                )
                                                            }
                                                        }
                                                    }
                                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                        Text(
                                                            text = skinOption.label,
                                                            style = MaterialTheme.typography.labelLarge,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = if (selected) colors.primary else colors.foreground,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Text(
                                                            text = skinOption.tagline,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            fontSize = 10.5.sp,
                                                            color = colors.mutedForeground,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (rowSkins.size == 1) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }

                        StudioSectionSurface(accent = colors.violet) {
                            SectionTitleWithIcon(
                                icon = Icons.Filled.Tune,
                                title = "Kerapatan Antarmuka",
                                accent = colors.violet,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                DensityMode.entries.forEach { mode ->
                                    val selected = draft.density == mode
                                    StudioSelectablePill(
                                        label = mode.label,
                                        selected = selected,
                                        onClick = { draft = draft.copy(density = mode) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        StudioSectionSurface(accent = colors.primary) {
                            SectionTitleWithIcon(
                                icon = Icons.Filled.Storage,
                                title = "Backup & Portabilitas (JSON)",
                                accent = colors.primary,
                            )
                            Text(
                                text = "Simpan seluruh percakapan, pengaturan, dan proyek IDE ke file JSON portabel atau pulihkan kapan saja.",
                                style = MaterialTheme.typography.bodySmall,
                                fontSize = 12.sp,
                                color = colors.mutedForeground,
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                StudioInteractiveSurface(
                                    onClick = onExportBackup,
                                    shape = RoundedCornerShape(14.dp),
                                    color = colors.primary.copy(alpha = 0.13f),
                                    borderColor = colors.primary.copy(alpha = 0.4f),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("settings_export_backup_button"),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .background(colors.primary.copy(alpha = 0.18f), RoundedCornerShape(10.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Filled.Backup, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                                        }
                                        Text("Ekspor Backup", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                                        Text("Unduh arsip .json lengkap", style = MaterialTheme.typography.bodySmall, fontSize = 11.sp, color = colors.mutedForeground)
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onImportBackup,
                                    shape = RoundedCornerShape(14.dp),
                                    color = colors.background.copy(alpha = 0.72f),
                                    borderColor = colors.border,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("settings_import_backup_button"),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .background(colors.secondary, RoundedCornerShape(10.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Filled.Restore, null, tint = colors.foreground, modifier = Modifier.size(18.dp))
                                        }
                                        Text("Pulihkan Data", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                                        Text("Impor file backup .json", style = MaterialTheme.typography.bodySmall, fontSize = 11.sp, color = colors.mutedForeground)
                                    }
                                }
                            }
                        }

                        StudioSectionSurface(
                            accent = colors.destructive,
                            borderColor = colors.destructive.copy(alpha = 0.35f),
                        ) {
                            SectionTitleWithIcon(
                                icon = Icons.Filled.DeleteForever,
                                title = "Zona Berbahaya",
                                accent = colors.destructive,
                            )
                            StudioInteractiveSurface(
                                onClick = { confirmClearAll = true },
                                shape = RoundedCornerShape(13.dp),
                                color = colors.destructive.copy(alpha = 0.1f),
                                borderColor = colors.destructive.copy(alpha = 0.38f),
                                pressedBorderColor = colors.destructive,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_clear_all_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .background(colors.destructive.copy(alpha = 0.16f), RoundedCornerShape(10.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Filled.DeleteForever, null, tint = colors.destructive, modifier = Modifier.size(18.dp))
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Hapus Semua Percakapan", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.destructive)
                                        Text("Bersihkan seluruh riwayat chat lokal secara permanen", style = MaterialTheme.typography.bodySmall, fontSize = 11.sp, color = colors.mutedForeground)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Sticky Bottom Footer: [Batal] [Simpan Perubahan] + Reset Default
        HorizontalDivider(color = colors.border.copy(alpha = 0.72f))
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
                StudioSecondaryButton(
                    text = "Batal",
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
                StudioPrimaryButton(
                    text = "Simpan Perubahan",
                    icon = Icons.Filled.Check,
                    onClick = {
                        onSaveSettings(draft)
                        onDismiss()
                    },
                    modifier = Modifier
                        .weight(1.45f)
                        .testTag("settings_save_button"),
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        draft = AppSettings(
                            apiKey = draft.apiKey,
                            githubToken = draft.githubToken,
                            daytonaApiKey = draft.daytonaApiKey,
                            daytonaApiUrl = draft.daytonaApiUrl,
                            serverUrl = draft.serverUrl,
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
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "Reset Default",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.mutedForeground,
                )
            }
        }
    }

    if (confirmClearAll) {
        StudioAnimatedDialogShell(
            onDismiss = { confirmClearAll = false },
            maxWidth = 420.dp,
            maxHeight = 320.dp,
            accentColor = colors.destructive,
        ) {
            StudioDialogHeader(
                icon = Icons.Filled.DeleteForever,
                title = "Hapus Semua Percakapan?",
                subtitle = "Tindakan ini permanen dan tidak bisa dibatalkan.",
                accent = colors.destructive,
                onDismiss = { confirmClearAll = false },
            )
            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Seluruh riwayat chat, file workspace lokal, dan snapshot akan dihapus dari penyimpanan perangkat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.mutedForeground,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StudioSecondaryButton(
                        text = "Batal",
                        onClick = { confirmClearAll = false },
                        modifier = Modifier.weight(1f),
                    )
                    StudioPrimaryButton(
                        text = "Hapus Semua",
                        icon = Icons.Filled.DeleteForever,
                        accent = colors.destructive,
                        contentColor = androidx.compose.ui.graphics.Color.White,
                        onClick = {
                            confirmClearAll = false
                            onClearAllConversations()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1.25f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitleWithIcon(
    icon: ImageVector,
    title: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .background(accent.copy(alpha = 0.14f), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(14.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SliderHeaderRow(
    label: String,
    badge: String,
    accent: androidx.compose.ui.graphics.Color,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.foreground)
        Surface(
            shape = RoundedCornerShape(50),
            color = accent.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.3f)),
        ) {
            Text(
                text = badge,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun StudioSelectablePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val bg by animateColorAsState(
        targetValue = if (selected) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.72f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pill_bg",
    )
    val border by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pill_border",
    )
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(11.dp),
        color = bg,
        borderColor = border,
        borderWidth = if (selected) 1.5.dp else 1.dp,
        pressedScale = 0.95f,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        ) {
            if (selected) {
                Icon(Icons.Filled.Check, null, tint = colors.primary, modifier = Modifier.size(13.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) colors.primary else colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
