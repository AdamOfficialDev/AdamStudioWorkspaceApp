package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
fun SettingsDialog(
    initialTab: Int = 0,
    settings: AppSettings,
    activeModelId: String,
    keyPoolSummary: KeyPoolStatusSummary?,
    isVaultEncryptionReady: Boolean = true,
    onSaveSettings: (AppSettings) -> Unit,
    onProbeKeys: () -> Unit,
    onClearKeyCooldowns: () -> Unit,
    onExportBackup: (includeSecrets: Boolean) -> Unit,
    onImportBackup: () -> Unit,
    onClearAllConversations: () -> Unit,
    onOpenUniversalTracker: () -> Unit = {},
    trackerUnreadIssueCount: Int = 0,
    trackerHasUnviewedCrash: Boolean = false,
    onShowToast: (String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    var tab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 4)) }
    var draft by remember(settings) { mutableStateOf(settings) }
    var revealSecrets by remember { mutableStateOf(false) }
    var revealCloudSecrets by remember { mutableStateOf(false) }
    var includeSecretsInBackup by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }

    val dataLabel = when {
        trackerHasUnviewedCrash -> "Data!"
        trackerUnreadIssueCount > 0 -> "Data·"
        else -> "Data"
    }
    val settingsTabs = remember(dataLabel) {
        listOf(
            StudioTabItem(0, "Koneksi", Icons.Filled.Key, testTag = "settings_tab_0"),
            StudioTabItem(1, "Memori", Icons.Filled.Layers, testTag = "settings_tab_1"),
            StudioTabItem(2, "Persona", Icons.Filled.Tune, testTag = "settings_tab_2"),
            StudioTabItem(3, "Tema", Icons.Filled.Palette, testTag = "settings_tab_3"),
            StudioTabItem(4, dataLabel, Icons.Filled.Storage, testTag = "settings_tab_4"),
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
                    0 -> SettingsConnectionsTab(
                        draft = draft,
                        onDraftChange = { draft = it },
                        keyPoolSummary = keyPoolSummary,
                        isVaultEncryptionReady = isVaultEncryptionReady,
                        revealSecrets = revealSecrets,
                        onRevealSecretsChange = { revealSecrets = it },
                        revealCloudSecrets = revealCloudSecrets,
                        onRevealCloudSecretsChange = { revealCloudSecrets = it },
                        onSaveSettings = onSaveSettings,
                        onProbeKeys = onProbeKeys,
                        onClearKeyCooldowns = onClearKeyCooldowns,
                        onShowToast = onShowToast,
                    )

                    1 -> SettingsMemoryTab(
                        draft = draft,
                        onDraftChange = { draft = it },
                    )

                    2 -> SettingsPersonaTab(
                        draft = draft,
                        activeModelId = activeModelId,
                        onDraftChange = { draft = it },
                    )

                    3 -> SettingsAppearanceTab(
                        draft = draft,
                        onDraftChange = { draft = it },
                    )

                    else -> SettingsDataTab(
                        includeSecretsInBackup = includeSecretsInBackup,
                        onIncludeSecretsChange = { includeSecretsInBackup = it },
                        onExportBackup = onExportBackup,
                        onImportBackup = onImportBackup,
                        onRequestClearAll = { confirmClearAll = true },
                        onOpenUniversalTracker = onOpenUniversalTracker,
                        trackerUnreadIssueCount = trackerUnreadIssueCount,
                        trackerHasUnviewedCrash = trackerHasUnviewedCrash,
                        onShowToast = onShowToast,
                    )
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
                        onSaveSettings(
                            draft.copy(
                                geminiBaseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(draft.geminiBaseUrl),
                                fallbackModel = com.adamstudio.workspace.data.model.ModelCatalog.normalizeModelIdInput(draft.fallbackModel),
                                tieredFastModel = com.adamstudio.workspace.data.model.ModelCatalog.normalizeModelIdInput(draft.tieredFastModel),
                                tieredWorkerModel = com.adamstudio.workspace.data.model.ModelCatalog.normalizeModelIdInput(draft.tieredWorkerModel),
                                liveUiSubAgentModel = com.adamstudio.workspace.data.model.ModelCatalog.normalizeModelIdInput(draft.liveUiSubAgentModel),
                            )
                        )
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
                            geminiBaseUrl = StudioFormatUtils.normalizeGeminiBaseUrl(draft.geminiBaseUrl),
                            githubToken = draft.githubToken,
                            daytonaApiKey = draft.daytonaApiKey,
                            daytonaApiUrl = draft.daytonaApiUrl,
                            customSavedModels = draft.customSavedModels,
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
                        contentColor = Color.White,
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
