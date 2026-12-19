package com.adamstudio.workspace.ui.dialogs

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioBiometricGate
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.components.studioVerticalScrollbar
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun SettingsConnectionsTab(
    draft: AppSettings,
    onDraftChange: (AppSettings) -> Unit,
    keyPoolSummary: KeyPoolStatusSummary?,
    isVaultEncryptionReady: Boolean,
    revealSecrets: Boolean,
    onRevealSecretsChange: (Boolean) -> Unit,
    revealCloudSecrets: Boolean,
    onRevealCloudSecretsChange: (Boolean) -> Unit,
    onSaveSettings: (AppSettings) -> Unit,
    onProbeKeys: () -> Unit,
    onClearKeyCooldowns: () -> Unit,
    onShowToast: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current

    val keyCount = StudioFormatUtils.countApiKeys(draft.apiKey)
    val allHealthy = keyPoolSummary?.let { it.cooldown == 0 && it.invalid == 0 && it.ready > 0 } ?: (keyCount > 0)
    val readyCount = keyPoolSummary?.ready ?: keyCount
    val cooldownCount = keyPoolSummary?.cooldown ?: 0
    val invalidCount = keyPoolSummary?.invalid ?: 0

    StudioSectionSurface(accent = colors.primary) {
        // Clean unobstructed header + key counter pill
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
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = if (keyCount > 0) colors.emerald.copy(alpha = 0.14f) else colors.amber.copy(alpha = 0.14f),
                border = BorderStroke(
                    1.dp,
                    if (keyCount > 0) colors.emerald.copy(alpha = 0.35f) else colors.amber.copy(alpha = 0.35f),
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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

        // Dedicated security & failover capability strip (zero crowding with title)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isVaultEncryptionReady) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.primary.copy(alpha = 0.11f),
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.Lock, null, tint = colors.primary, modifier = Modifier.size(11.dp))
                        Text(
                            text = "Tink AES-256",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.destructive.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.4f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.Warning, null, tint = colors.destructive, modifier = Modifier.size(11.dp))
                        Text(
                            text = "Keystore Nonaktif",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.destructive,
                        )
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = colors.background.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "Sticky Failover • Auto-switch limit/429/503",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = colors.mutedForeground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        if (!isVaultEncryptionReady) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.destructive.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Enkripsi Android Keystore sedang tidak tersedia. API key atau token baru tidak akan disimpan sebagai teks biasa; key terenkripsi sebelumnya tetap dipertahankan.",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 11.sp,
                    color = colors.destructive,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }

        // Encrypted Vault Banner OR Multi-line Scrollable Key Editor
        if (!revealSecrets && keyCount > 0) {
            Surface(
                shape = RoundedCornerShape(15.dp),
                color = colors.background.copy(alpha = 0.88f),
                border = BorderStroke(
                    1.dp,
                    Brush.linearGradient(
                        listOf(
                            colors.primary.copy(alpha = 0.42f),
                            colors.border,
                        ),
                    ),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(15.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        StudioBiometricGate.authenticate(
                            context = context,
                            title = "Buka Vault Gemini API Key",
                            subtitle = "Verifikasi identitas untuk menampilkan dan mengedit API Key Gemini.",
                            onSuccess = { onRevealSecretsChange(true) },
                            onError = { msg -> onShowToast(msg) },
                        )
                    },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        colors.primary.copy(alpha = 0.22f),
                                        colors.emerald.copy(alpha = 0.14f),
                                    ),
                                ),
                                RoundedCornerShape(11.dp),
                            )
                            .border(1.dp, colors.primary.copy(alpha = 0.35f), RoundedCornerShape(11.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Shield, null, tint = colors.primary, modifier = Modifier.size(19.dp))
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "$keyCount API Key Tersimpan Aman",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                        )
                        Text(
                            text = "Disimpan terenkripsi. Ketuk untuk lihat atau edit.",
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.sp,
                            color = colors.mutedForeground,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.primary.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.36f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.Filled.Visibility, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                            Text(
                                text = "Edit",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                            )
                        }
                    }
                }
            }
        } else {
            var keysFocused by remember { mutableStateOf(false) }
            val keyBoxBorder by animateColorAsState(
                targetValue = if (keysFocused) colors.primary else colors.border,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "keys_box_border",
            )
            val keyEditorScroll = rememberScrollState()
            Surface(
                shape = RoundedCornerShape(15.dp),
                color = if (keysFocused) colors.background else colors.background.copy(alpha = 0.8f),
                border = BorderStroke(if (keysFocused) 1.5.dp else 1.dp, keyBoxBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Quick action bar: key counter + Paste + Bersihkan + Sembunyikan
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.secondary.copy(alpha = 0.36f))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "$keyCount key terdeteksi",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = if (keyCount > 0) colors.emerald else colors.mutedForeground,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            KeyEditorActionChip(
                                icon = Icons.Filled.ContentPaste,
                                label = "Paste",
                                tint = colors.primary,
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                    if (clip.isNotBlank()) {
                                        val merged = if (draft.apiKey.isBlank()) clip else "${draft.apiKey.trimEnd()}\n$clip"
                                        onDraftChange(draft.copy(apiKey = merged))
                                    }
                                },
                            )
                            if (draft.apiKey.isNotEmpty()) {
                                KeyEditorActionChip(
                                    icon = Icons.Filled.Close,
                                    label = "Hapus",
                                    tint = colors.destructive,
                                    onClick = { onDraftChange(draft.copy(apiKey = "")) },
                                )
                            }
                            if (keyCount > 0) {
                                KeyEditorActionChip(
                                    icon = Icons.Filled.VisibilityOff,
                                    label = "Tutup",
                                    tint = colors.mutedForeground,
                                    onClick = { onRevealSecretsChange(false) },
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 92.dp, max = 164.dp)
                            .studioVerticalScrollbar(
                                scrollState = keyEditorScroll,
                                thumbColor = colors.primary,
                                width = 3.5.dp,
                                endPadding = 4.dp,
                            )
                            .verticalScroll(keyEditorScroll)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        if (draft.apiKey.isEmpty()) {
                            Text(
                                text = "AIzaSy...\nTempel 1 API key per baris atau pisahkan dengan koma",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.5.sp,
                                lineHeight = 18.sp,
                                color = colors.mutedForeground.copy(alpha = 0.72f),
                            )
                        }
                        BasicTextField(
                            value = draft.apiKey,
                            onValueChange = { onDraftChange(draft.copy(apiKey = it)) },
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.5.sp,
                                lineHeight = 18.sp,
                                color = colors.foreground,
                            ),
                            cursorBrush = SolidColor(colors.primary),
                            minLines = 3,
                            maxLines = 80,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { keysFocused = it.isFocused }
                                .testTag("settings_gemini_keys_input"),
                        )
                    }
                }
            }
        }

        // 3-Metric Pool Health Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            PoolHealthStatChip(
                label = "Ready",
                count = readyCount,
                tint = colors.emerald,
                active = readyCount > 0,
                modifier = Modifier.weight(1f),
            )
            PoolHealthStatChip(
                label = "Cooldown",
                count = cooldownCount,
                tint = colors.amber,
                active = cooldownCount > 0,
                modifier = Modifier.weight(1f),
            )
            PoolHealthStatChip(
                label = "Invalid",
                count = invalidCount,
                tint = colors.destructive,
                active = invalidCount > 0,
                modifier = Modifier.weight(1f),
            )
        }

        // Action Row: Probe Keys & Reset Cooldown
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioInteractiveSurface(
                onClick = {
                    val normalizedDraft = draft.copy(
                        geminiBaseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(draft.geminiBaseUrl),
                    )
                    onDraftChange(normalizedDraft)
                    onSaveSettings(normalizedDraft)
                    onProbeKeys()
                },
                shape = RoundedCornerShape(13.dp),
                color = colors.primary.copy(alpha = 0.14f),
                borderColor = colors.primary.copy(alpha = 0.44f),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .testTag("settings_probe_keys_button"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(Icons.Filled.Refresh, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                    Text(
                        text = "Probe Keys",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                        maxLines = 1,
                    )
                }
            }
            StudioSecondaryButton(
                text = "Reset Cooldown",
                icon = Icons.Filled.Restore,
                onClick = onClearKeyCooldowns,
                modifier = Modifier.weight(1f),
            )
        }

        // Scrollable Key Pool List (shows all keys smoothly without hard cutoffs)
        keyPoolSummary?.let { sum ->
            if (sum.items.isNotEmpty()) {
                val poolListScroll = rememberScrollState()
                Surface(
                    shape = RoundedCornerShape(13.dp),
                    color = colors.background.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.secondary.copy(alpha = 0.3f))
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Daftar Key (${sum.items.size})",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                            )
                            Text(
                                text = if (sum.items.size > 5) "Scroll untuk semua" else if (allHealthy) "Semua sehat" else "Status live",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.mutedForeground,
                            )
                        }
                        HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 196.dp)
                                .studioVerticalScrollbar(
                                    scrollState = poolListScroll,
                                    thumbColor = colors.primary,
                                    width = 3.5.dp,
                                    endPadding = 4.dp,
                                )
                                .verticalScroll(poolListScroll)
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            sum.items.forEachIndexed { idx, item ->
                                val tint = when (item.status) {
                                    "ready" -> colors.emerald
                                    "cooldown" -> colors.amber
                                    else -> colors.destructive
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 5.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = item.label,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.5.sp,
                                        color = colors.foreground.copy(alpha = 0.85f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = tint.copy(alpha = 0.12f),
                                        border = BorderStroke(0.8.dp, tint.copy(alpha = 0.3f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            PulsingStatusDot(color = tint, active = item.status == "ready", size = 5.dp)
                                            val statusLabel = when (item.reason) {
                                                "billing_limit" -> "LIMIT"
                                                "quota_exhausted" -> "QUOTA"
                                                else -> item.status.uppercase()
                                            }
                                            val remainingLabel = StudioFormatUtils.formatCooldownRemaining(item.cooldownRemainingSec)
                                            Text(
                                                text = if (remainingLabel.isNotEmpty()) "$statusLabel $remainingLabel" else statusLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = tint,
                                            )
                                        }
                                    }
                                }
                                if (idx < sum.items.lastIndex) {
                                    HorizontalDivider(color = colors.border.copy(alpha = 0.32f))
                                }
                            }
                        }
                    }
                }
            }
        }

        StudioInputField(
            value = draft.geminiBaseUrl,
            onValueChange = { onDraftChange(draft.copy(geminiBaseUrl = it)) },
            label = "Gemini API Base URL (Opsional)",
            placeholder = AppSettings.DEFAULT_GEMINI_BASE_URL,
            leadingIcon = Icons.Filled.Cloud,
            monospace = true,
            showClearButton = true,
            helperText = "Default: generativelanguage.googleapis.com. Isi URL proxy/gateway HTTPS atau http://localhost (cleartext diizinkan khusus localhost).",
            accent = colors.primary,
            modifier = Modifier.testTag("settings_gemini_base_url_input"),
        )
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
                shape = RoundedCornerShape(9.dp),
                color = if (revealCloudSecrets) colors.violet.copy(alpha = 0.15f) else colors.secondary,
                border = BorderStroke(
                    1.dp,
                    if (revealCloudSecrets) colors.violet.copy(alpha = 0.42f) else colors.border,
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (revealCloudSecrets) {
                            onRevealCloudSecretsChange(false)
                        } else if (draft.githubToken.isBlank() && draft.daytonaApiKey.isBlank() && draft.cloudflareTunnelToken.isBlank()) {
                            onRevealCloudSecretsChange(true)
                        } else {
                            StudioBiometricGate.authenticate(
                                context = context,
                                title = "Buka Vault Cloud Secrets",
                                subtitle = "Verifikasi identitas untuk menampilkan GitHub PAT, Daytona API Key & Cloudflare Token.",
                                onSuccess = { onRevealCloudSecretsChange(true) },
                                onError = { msg -> onShowToast(msg) },
                            )
                        }
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = if (revealCloudSecrets) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = null,
                        tint = if (revealCloudSecrets) colors.violet else colors.mutedForeground,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = if (revealCloudSecrets) "Sembunyikan" else "Tampilkan",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (revealCloudSecrets) colors.violet else colors.mutedForeground,
                    )
                }
            }
        }

        StudioInputField(
            value = draft.githubToken,
            onValueChange = { onDraftChange(draft.copy(githubToken = it)) },
            label = "GitHub Personal Access Token (PAT)",
            placeholder = "ghp_... atau github_pat_...",
            leadingIcon = Icons.Filled.VpnKey,
            monospace = true,
            showClearButton = true,
            visualTransformation = if (revealCloudSecrets) VisualTransformation.None else PasswordVisualTransformation(),
            accent = colors.violet,
        )
        StudioInputField(
            value = draft.daytonaApiKey,
            onValueChange = { onDraftChange(draft.copy(daytonaApiKey = it)) },
            label = "Daytona API Key",
            placeholder = "dtn_...",
            leadingIcon = Icons.Filled.Terminal,
            monospace = true,
            showClearButton = true,
            visualTransformation = if (revealCloudSecrets) VisualTransformation.None else PasswordVisualTransformation(),
            accent = colors.violet,
        )
        StudioInputField(
            value = draft.daytonaApiUrl,
            onValueChange = { onDraftChange(draft.copy(daytonaApiUrl = it)) },
            label = "Daytona API URL",
            placeholder = "https://app.daytona.io/api",
            leadingIcon = Icons.Filled.Cloud,
            monospace = true,
            showClearButton = true,
            helperText = "Endpoint cloud sandbox VM untuk tool Daytona & Live Preview.",
            accent = colors.violet,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.45f))
        StudioInputField(
            value = draft.cloudflareTunnelToken,
            onValueChange = { onDraftChange(draft.copy(cloudflareTunnelToken = it)) },
            label = "Cloudflare Named Tunnel Token (Opsional)",
            placeholder = "eyJhIjoi...",
            leadingIcon = Icons.Filled.Language,
            monospace = true,
            showClearButton = true,
            visualTransformation = if (revealCloudSecrets) VisualTransformation.None else PasswordVisualTransformation(),
            helperText = "Opsional: token Cloudflare Zero Trust untuk domain stabil tanpa api.trycloudflare.com.",
            accent = colors.amber,
            modifier = Modifier.testTag("settings_cf_tunnel_token_input"),
        )
        StudioInputField(
            value = draft.cloudflareTunnelUrl,
            onValueChange = { onDraftChange(draft.copy(cloudflareTunnelUrl = it)) },
            label = "Public Hostname Domain Tunnel (Opsional)",
            placeholder = "https://app.domainanda.com",
            leadingIcon = Icons.Filled.Language,
            monospace = true,
            showClearButton = true,
            accent = colors.amber,
            modifier = Modifier.testTag("settings_cf_tunnel_url_input"),
        )
        StudioPremiumSwitchRow(
            title = "Auto-Fallback SSH Tunnel (localhost.run / pinggy)",
            subtitle = "Otomatis beralih jika api.trycloudflare.com terblokir jaringan VM",
            checked = draft.cloudflareTunnelFallback,
            onCheckedChange = { onDraftChange(draft.copy(cloudflareTunnelFallback = it)) },
            accent = colors.amber,
            modifier = Modifier.testTag("settings_cf_tunnel_fallback_switch"),
        )
    }
}
