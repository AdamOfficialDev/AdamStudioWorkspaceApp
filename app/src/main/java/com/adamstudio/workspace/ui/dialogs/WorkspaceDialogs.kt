package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import com.adamstudio.workspace.ui.components.StudioCoilPreviewImage
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ContextMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ConversationContextConfig
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.data.remote.GitHubRepoSummary
import com.adamstudio.workspace.domain.ContextManagerEngine
import com.adamstudio.workspace.domain.ParsedImportResult
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.UniversalChatImporter
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.ContextTelemetry
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import kotlinx.coroutines.launch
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
    var recentCount by remember(resolved) { mutableStateOf(resolved.recentMessages) }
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

@Composable
fun GitHubConnectorDialog(
    hasToken: Boolean,
    connectedProject: GitHubProjectContext?,
    onListRepos: suspend () -> Result<List<GitHubRepoSummary>>,
    onConnectRepo: suspend (String, String, String?) -> Result<GitHubProjectContext>,
    onPinFiles: (List<String>) -> Unit,
    onCloneToIde: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenSettingsKeys: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    var slugInput by remember(connectedProject) {
        mutableStateOf(connectedProject?.let { "${it.owner}/${it.repo}" } ?: "")
    }
    var branchInput by remember(connectedProject) {
        mutableStateOf(connectedProject?.branch ?: "")
    }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var repos by remember { mutableStateOf<List<GitHubRepoSummary>>(emptyList()) }
    var treeQuery by remember { mutableStateOf("") }
    val selectedTreePaths = remember(connectedProject) {
        mutableStateListOf<String>().apply {
            connectedProject?.pinnedFiles?.forEach { add(it.path) }
        }
    }

    val accent = if (connectedProject != null) colors.emerald else colors.primary

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 560.dp,
        maxHeight = 690.dp,
        accentColor = accent,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Source,
            title = "GitHub Repo Connector",
            subtitle = "Hubungkan repository untuk konteks file AI & sinkronisasi IDE.",
            badgeText = connectedProject?.let { "${it.totalFiles} files" },
            accent = accent,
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
            if (!hasToken) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.amber.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Tambahkan GitHub PAT di Settings untuk repo privat & daftar repo otomatis.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        StudioInteractiveSurface(
                            onClick = onOpenSettingsKeys,
                            shape = RoundedCornerShape(9.dp),
                            color = colors.amber.copy(alpha = 0.18f),
                            borderColor = colors.amber.copy(alpha = 0.45f),
                        ) {
                            Text(
                                text = "Isi PAT",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.amber,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            } else {
                StudioSecondaryButton(
                    text = "Muat Daftar Repository GitHub Saya",
                    icon = Icons.Filled.Source,
                    enabled = !loading,
                    tint = colors.primary,
                    borderColor = colors.primary.copy(alpha = 0.42f),
                    onClick = {
                        scope.launch {
                            loading = true
                            errorMsg = null
                            onListRepos().onSuccess { repos = it }.onFailure { errorMsg = it.message }
                            loading = false
                        }
                    },
                )
            }

            if (repos.isNotEmpty()) {
                StudioSectionSurface(accent = colors.primary) {
                    Text("Pilih Repository (${repos.size})", style = MaterialTheme.typography.labelMedium, color = colors.mutedForeground)
                    repos.take(12).forEach { r ->
                        val isMatch = slugInput.equals(r.fullName, ignoreCase = true)
                        StudioInteractiveSurface(
                            onClick = {
                                slugInput = r.fullName
                                branchInput = r.defaultBranch
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isMatch) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.7f),
                            borderColor = if (isMatch) colors.primary else colors.border,
                            pressedScale = 0.975f,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = r.fullName,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colors.primary.copy(alpha = 0.14f),
                                ) {
                                    Text(
                                        text = r.defaultBranch,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = colors.primary,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            StudioSectionSurface(accent = accent) {
                StudioInputField(
                    value = slugInput,
                    onValueChange = { slugInput = it },
                    label = "Repository (owner/repo atau URL GitHub)",
                    placeholder = "owner/repository",
                    leadingIcon = Icons.Filled.Source,
                    monospace = true,
                    singleLine = true,
                    inputTestTag = "github_repo_slug_input",
                    accent = accent,
                )

                StudioInputField(
                    value = branchInput,
                    onValueChange = { branchInput = it },
                    label = "Branch (kosongkan = default)",
                    placeholder = "main",
                    leadingIcon = Icons.Filled.Code,
                    monospace = true,
                    singleLine = true,
                    accent = accent,
                )

                StudioPrimaryButton(
                    text = "Hubungkan Repository",
                    icon = Icons.Filled.Link,
                    loading = loading,
                    enabled = !loading && slugInput.isNotBlank(),
                    accent = accent,
                    onClick = {
                        val parts = slugInput.trim()
                            .removePrefix("https://github.com/")
                            .removeSuffix(".git")
                            .trim('/')
                            .split('/')
                        if (parts.size < 2) {
                            errorMsg = "Format harus owner/repo"
                            return@StudioPrimaryButton
                        }
                        scope.launch {
                            loading = true
                            errorMsg = null
                            onConnectRepo(parts[0], parts[1], branchInput.ifBlank { null })
                                .onFailure { errorMsg = it.message }
                            loading = false
                        }
                    },
                    modifier = Modifier.testTag("github_connect_button"),
                )
            }

            errorMsg?.let { err ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.destructive.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(err, style = MaterialTheme.typography.bodySmall, color = colors.destructive, modifier = Modifier.padding(11.dp))
                }
            }

            if (connectedProject != null) {
                StudioSectionSurface(accent = colors.emerald) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.emerald.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PulsingStatusDot(color = colors.emerald, active = true, size = 7.dp)
                            Text(
                                text = "${connectedProject.owner}/${connectedProject.repo} @ ${connectedProject.branch} (${connectedProject.totalFiles} file)",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.emerald,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StudioPrimaryButton(
                            text = "Klon ke IDE",
                            icon = Icons.Filled.Code,
                            accent = colors.emerald,
                            onClick = {
                                onCloneToIde()
                                onDismiss()
                            },
                            modifier = Modifier
                                .weight(1.25f)
                                .testTag("github_clone_ide_button"),
                        )
                        StudioSecondaryButton(
                            text = "Lepas",
                            onClick = onDisconnect,
                            tint = colors.destructive,
                            borderColor = colors.destructive.copy(alpha = 0.35f),
                            modifier = Modifier.weight(0.75f),
                        )
                    }

                    StudioInputField(
                        value = treeQuery,
                        onValueChange = { treeQuery = it },
                        label = "Filter file disematkan (${selectedTreePaths.size} dipilih)",
                        placeholder = "src/...",
                        leadingIcon = Icons.Filled.Search,
                        monospace = true,
                        singleLine = true,
                        accent = colors.emerald,
                    )

                    val filteredPaths = remember(connectedProject.treePaths, treeQuery) {
                        val q = treeQuery.trim().lowercase()
                        connectedProject.treePaths
                            .filter { q.isEmpty() || it.lowercase().contains(q) }
                            .take(40)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        filteredPaths.forEach { p ->
                            val checked = selectedTreePaths.contains(p)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (checked) colors.emerald.copy(alpha = 0.11f) else colors.background.copy(alpha = 0.55f))
                                    .border(
                                        1.dp,
                                        if (checked) colors.emerald.copy(alpha = 0.45f) else colors.border.copy(alpha = 0.6f),
                                        RoundedCornerShape(10.dp),
                                    )
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (checked) selectedTreePaths.remove(p) else if (selectedTreePaths.size < 16) selectedTreePaths.add(p)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(if (checked) colors.emerald else colors.secondary)
                                        .border(1.dp, if (checked) colors.emerald else colors.border, RoundedCornerShape(5.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (checked) {
                                        Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(12.dp))
                                    }
                                }
                                Text(
                                    text = p,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    StudioPrimaryButton(
                        text = "Sematkan ${selectedTreePaths.size} File ke Konteks",
                        icon = Icons.Filled.Check,
                        enabled = selectedTreePaths.isNotEmpty(),
                        accent = colors.emerald,
                        onClick = {
                            onPinFiles(selectedTreePaths.toList())
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GitHubPushDialog(
    hasToken: Boolean,
    defaultRepoSlug: String,
    defaultBranch: String,
    onAnalyzeDiff: suspend (String, String, String, Boolean, Boolean) -> Result<GitHubDiffSummary>,
    onGenerateCommit: suspend (GitHubDiffSummary, Boolean) -> Result<String>,
    onExecutePush: suspend (String, String, String, String, Boolean, Boolean) -> GitHubPushResult,
    onOpenSettingsKeys: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    var repoSlug by remember { mutableStateOf(defaultRepoSlug) }
    var branch by remember { mutableStateOf(defaultBranch.ifBlank { "main" }) }
    var includeWorkflows by remember { mutableStateOf(false) }
    var createBranch by remember { mutableStateOf(false) }
    var commitMessage by remember { mutableStateOf("feat: update workspace from Adam Studio Android") }

    var busy by remember { mutableStateOf(false) }
    var diffSummary by remember { mutableStateOf<GitHubDiffSummary?>(null) }
    var showUnifiedDiffs by remember { mutableStateOf(false) }
    var pushResult by remember { mutableStateOf<GitHubPushResult?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 560.dp,
        maxHeight = 680.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.CloudUpload,
            title = "Smart GitHub Push",
            subtitle = "Analisis diff file IDE, buat pesan commit AI, dan push ke branch.",
            badgeText = branch.ifBlank { "main" },
            accent = colors.primary,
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
            if (!hasToken) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.amber.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "GitHub PAT wajib diisi untuk Push.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        StudioInteractiveSurface(
                            onClick = onOpenSettingsKeys,
                            shape = RoundedCornerShape(9.dp),
                            color = colors.amber.copy(alpha = 0.18f),
                            borderColor = colors.amber.copy(alpha = 0.45f),
                        ) {
                            Text(
                                text = "Settings",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.amber,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            StudioSectionSurface(accent = colors.primary) {
                StudioInputField(
                    value = repoSlug,
                    onValueChange = { repoSlug = it },
                    label = "Target Repo (owner/repo)",
                    placeholder = "owner/repository",
                    leadingIcon = Icons.Filled.Source,
                    monospace = true,
                    singleLine = true,
                )
                StudioInputField(
                    value = branch,
                    onValueChange = { branch = it },
                    label = "Branch Target",
                    placeholder = "main",
                    leadingIcon = Icons.Filled.Code,
                    monospace = true,
                    singleLine = true,
                )
                HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
                StudioPremiumSwitchRow("Sertakan .github/workflows", includeWorkflows, { includeWorkflows = it })
                StudioPremiumSwitchRow("Buat Branch Baru Jika Belum Ada", createBranch, { createBranch = it })
            }

            StudioSecondaryButton(
                text = "Analisis Perubahan (Diff)",
                icon = Icons.Filled.Search,
                enabled = !busy && hasToken && repoSlug.isNotBlank(),
                tint = colors.primary,
                borderColor = colors.primary.copy(alpha = 0.42f),
                onClick = {
                    val parts = repoSlug.trim().trim('/').split('/')
                    if (parts.size < 2) {
                        errorMsg = "Isi owner/repo dengan benar"
                        return@StudioSecondaryButton
                    }
                    scope.launch {
                        busy = true
                        errorMsg = null
                        onAnalyzeDiff(parts[0], parts[1], branch.trim(), includeWorkflows, createBranch)
                            .onSuccess { diffSummary = it }
                            .onFailure { errorMsg = it.message }
                        busy = false
                    }
                },
                modifier = Modifier.testTag("github_analyze_diff_button"),
            )

            diffSummary?.let { diff ->
                StudioSectionSurface(accent = colors.emerald) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (diff.isEmptyRepo) {
                            DiffCountPill("Repo Kosong • Auto-Init", colors.primary)
                        }
                        DiffCountPill("+${diff.addedPaths.size} ditambah", colors.emerald)
                        DiffCountPill("~${diff.modifiedPaths.size} diubah", colors.amber)
                        DiffCountPill("-${diff.deletedPaths.size} dihapus", colors.destructive)
                        DiffCountPill("${diff.unchangedCount} sama", colors.mutedForeground)
                    }
                    if (diff.missingWorkflowScope) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Filled.Warning, null, tint = colors.amber, modifier = Modifier.size(16.dp))
                            Text("PAT tidak memiliki scope 'workflow'.", style = MaterialTheme.typography.bodySmall, color = colors.amber)
                        }
                    }
                    if (diff.fileDiffs.isNotEmpty()) {
                        StudioSecondaryButton(
                            text = if (showUnifiedDiffs) "Sembunyikan Detail Diff (${diff.fileDiffs.size} file)" else "Inspeksi Detail Diff Baris (+/-)",
                            icon = Icons.Filled.Code,
                            tint = colors.emerald,
                            borderColor = colors.emerald.copy(alpha = 0.4f),
                            onClick = { showUnifiedDiffs = !showUnifiedDiffs },
                        )
                        AnimatedVisibility(visible = showUnifiedDiffs) {
                            UnifiedFileDiffListCard(diffs = diff.fileDiffs)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StudioSecondaryButton(
                            text = "AI Commit Short",
                            icon = Icons.Filled.AutoAwesome,
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    onGenerateCommit(diff, false).onSuccess { commitMessage = it }.onFailure { errorMsg = it.message }
                                    busy = false
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        StudioSecondaryButton(
                            text = "AI Commit Detail",
                            icon = Icons.Filled.AutoAwesome,
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    onGenerateCommit(diff, true).onSuccess { commitMessage = it }.onFailure { errorMsg = it.message }
                                    busy = false
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            StudioSectionSurface(accent = colors.primary) {
                StudioInputField(
                    value = commitMessage,
                    onValueChange = { commitMessage = it },
                    label = "Commit Message",
                    placeholder = "feat: ...",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 5,
                    monospace = true,
                )
            }

            errorMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.destructive) }

            pushResult?.let { res ->
                Surface(
                    shape = RoundedCornerShape(13.dp),
                    color = if (res.ok) colors.emerald.copy(alpha = 0.14f) else colors.destructive.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, if (res.ok) colors.emerald else colors.destructive),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(res.message, style = MaterialTheme.typography.bodySmall, color = colors.foreground)
                        res.commitUrl?.let { url ->
                            StudioSecondaryButton(
                                text = "Buka Commit di GitHub",
                                icon = Icons.Filled.Link,
                                tint = colors.emerald,
                                borderColor = colors.emerald.copy(alpha = 0.45f),
                                onClick = { runCatching { uriHandler.openUri(url) } },
                            )
                        }
                    }
                }
            }

            StudioPrimaryButton(
                text = "Push ke GitHub",
                icon = Icons.Filled.CloudUpload,
                loading = busy,
                enabled = !busy && hasToken && repoSlug.isNotBlank() && commitMessage.isNotBlank(),
                onClick = {
                    val parts = repoSlug.trim().trim('/').split('/')
                    if (parts.size < 2) {
                        errorMsg = "Isi owner/repo dengan benar"
                        return@StudioPrimaryButton
                    }
                    scope.launch {
                        busy = true
                        errorMsg = null
                        pushResult = onExecutePush(parts[0], parts[1], branch.trim(), commitMessage.trim(), includeWorkflows, createBranch)
                        busy = false
                    }
                },
                modifier = Modifier.testTag("github_push_execute_button"),
            )
        }
    }
}

@Composable
private fun DiffCountPill(text: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.3f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.5.sp,
            color = tint,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
fun ImportChatDialog(
    onPickImportFile: ((String) -> Unit) -> Unit,
    onImportParsed: (ParsedImportResult) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var rawText by remember { mutableStateOf("") }
    val parsed = remember(rawText) {
        if (rawText.isBlank()) null else UniversalChatImporter.parseImportedChatContent(rawText)
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 650.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.FileUpload,
            title = "Impor Percakapan AI",
            subtitle = "Google AI Studio JSON, ChatGPT, Claude, Backup, atau Markdown/Text.",
            badgeText = parsed?.takeIf { it.ok }?.let { "${it.messages.size} msg" },
            accent = colors.primary,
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
            StudioSectionSurface(accent = colors.primary) {
                StudioSecondaryButton(
                    text = "Pilih File (.json / .md / .txt)",
                    icon = Icons.Filled.FileUpload,
                    tint = colors.primary,
                    borderColor = colors.primary.copy(alpha = 0.42f),
                    onClick = { onPickImportFile { content -> rawText = content } },
                    modifier = Modifier.testTag("import_pick_file_button"),
                )

                StudioInputField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    label = "Atau paste teks / JSON di sini",
                    placeholder = "{ \"chunkedPrompt\": ... } atau transkrip Markdown…",
                    singleLine = false,
                    minLines = 6,
                    maxLines = 10,
                    monospace = true,
                    inputTestTag = "import_paste_input",
                )
            }

            parsed?.let { p ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (p.ok) colors.emerald.copy(alpha = 0.12f) else colors.destructive.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, if (p.ok) colors.emerald.copy(alpha = 0.55f) else colors.destructive.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (p.ok) {
                            Text("Format: ${p.sourceLabel ?: "Terdeteksi"}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.emerald)
                            Text("Judul: ${p.title ?: "Imported Session"}", style = MaterialTheme.typography.bodySmall, color = colors.foreground)
                            Text("${p.messages.size} pesan • ~${StudioFormatUtils.formatCompactTokens(p.estimatedTokens)} token", style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                        } else {
                            Text(p.error ?: "Format tidak dikenali", style = MaterialTheme.typography.bodySmall, color = colors.destructive)
                        }
                    }
                }
            }

            StudioPrimaryButton(
                text = "Impor Sekarang",
                icon = Icons.Filled.FileUpload,
                enabled = parsed?.ok == true,
                onClick = {
                    if (parsed != null && parsed.ok) {
                        onImportParsed(parsed)
                        onDismiss()
                    }
                },
                modifier = Modifier.testTag("import_confirm_button"),
            )
        }
    }
}

@Composable
fun BookmarksDialog(
    conversations: List<Conversation>,
    onSelectConversation: (String) -> Unit,
    onUnstarMessage: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val starred = remember(conversations) {
        conversations.flatMap { conv ->
            conv.messages.filter { it.starred }.map { msg -> conv to msg }
        }.sortedByDescending { it.second.createdAt }
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 620.dp,
        accentColor = colors.amber,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Bookmark,
            title = "Pesan Ditandai",
            subtitle = "Lompat langsung ke jawaban penting di seluruh sesi.",
            badgeText = "${starred.size}",
            accent = colors.amber,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        if (starred.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(colors.amber.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                        .border(1.dp, colors.amber.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Bookmark, null, tint = colors.amber, modifier = Modifier.size(21.dp))
                }
                Text("Belum ada pesan yang di-bookmark.", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                Text("Tekan ikon Bintang pada respons AI untuk menyimpannya di sini.", style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(starred, key = { "${it.first.id}:${it.second.id}" }) { (conv, msg) ->
                    StudioInteractiveSurface(
                        onClick = {
                            onSelectConversation(conv.id)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = colors.card,
                        borderColor = colors.border,
                        pressedScale = 0.975f,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(13.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(conv.title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.amber, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(msg.content, style = MaterialTheme.typography.bodySmall, color = colors.foreground, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onUnstarMessage(conv.id, msg.id)
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Icons.Filled.Delete, contentDescription = "Hapus bookmark", tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CommandPaletteDialog(
    conversations: List<Conversation>,
    builderMode: BuilderMode,
    onNewChat: () -> Unit,
    onToggleBuilderMode: (BuilderMode) -> Unit,
    onCycleSkin: () -> Unit,
    onToggleZen: () -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
    onSelectConversation: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var query by remember { mutableStateOf("") }

    data class CmdAction(val id: String, val label: String, val icon: ImageVector, val action: () -> Unit)

    val actions = listOf(
        CmdAction("new", "Percakapan Baru", Icons.Filled.Add) { onNewChat(); onDismiss() },
        CmdAction(
            "mode",
            if (builderMode == BuilderMode.EMERGENT) "Ganti ke Chat Mode" else "Ganti ke Emergent E1 IDE",
            Icons.Filled.RocketLaunch,
        ) {
            onToggleBuilderMode(if (builderMode == BuilderMode.EMERGENT) BuilderMode.CHAT else BuilderMode.EMERGENT)
            onDismiss()
        },
        CmdAction("model", "Pilih Model Gemini", Icons.Filled.AutoAwesome) { onOpenDialog(StudioDialog.ModelSelector) },
        CmdAction("settings", "Pengaturan Studio & API Keys", Icons.Filled.Settings) { onOpenDialog(StudioDialog.Settings(0)) },
        CmdAction("memory", "Manajemen Memori Konteks", Icons.Filled.Memory) { onOpenDialog(StudioDialog.ContextManager) },
        CmdAction("github", "Hubungkan Repository GitHub", Icons.Filled.Source) { onOpenDialog(StudioDialog.GitHubConnector) },
        CmdAction("import", "Impor Percakapan JSON/MD", Icons.Filled.FileUpload) { onOpenDialog(StudioDialog.ImportChat) },
        CmdAction("bookmarks", "Lihat Bookmark", Icons.Filled.Bookmark) { onOpenDialog(StudioDialog.Bookmarks) },
        CmdAction("skin", "Ganti Tema Warna", Icons.Filled.Palette) { onCycleSkin(); onDismiss() },
        CmdAction("zen", "Toggle Mode Zen", Icons.Filled.Fullscreen) { onToggleZen(); onDismiss() },
    )

    val q = query.trim().lowercase()
    val filteredActions = actions.filter { q.isEmpty() || it.label.lowercase().contains(q) }
    val filteredConvs = conversations.filter { q.isEmpty() || it.title.lowercase().contains(q) }.take(8)

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 610.dp,
        accentColor = colors.primary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StudioInputField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Cari perintah atau percakapan…",
                leadingIcon = Icons.Filled.Search,
                singleLine = true,
                inputTestTag = "command_palette_search",
                trailingContent = if (query.isNotEmpty()) {
                    {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(colors.secondary)
                                .clickable { query = "" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Bersihkan", tint = colors.mutedForeground, modifier = Modifier.size(12.dp))
                        }
                    }
                } else null,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = CircleShape,
                color = colors.secondary,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable { onDismiss() },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                }
            }
        }
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        LazyColumn(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(filteredActions, key = { it.id }) { item ->
                StudioInteractiveSurface(
                    onClick = item.action,
                    shape = RoundedCornerShape(13.dp),
                    color = colors.card,
                    borderColor = colors.border,
                    pressedScale = 0.975f,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(9.dp))
                                .border(1.dp, colors.primary.copy(alpha = 0.25f), RoundedCornerShape(9.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(item.icon, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                        }
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colors.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                    }
                }
            }

            if (filteredConvs.isNotEmpty()) {
                item {
                    Text(
                        text = "PERCAKAPAN TERKINI",
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.8.sp,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(top = 8.dp, bottom = 3.dp, start = 4.dp),
                    )
                }
                items(filteredConvs, key = { "conv-${it.id}" }) { conv ->
                    StudioInteractiveSurface(
                        onClick = {
                            onSelectConversation(conv.id)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = colors.card,
                        borderColor = colors.border,
                        pressedScale = 0.975f,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = conv.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.secondary,
                            ) {
                                Text(
                                    text = StudioFormatUtils.shortModelTag(conv.model),
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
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
fun ShortcutsDialog(
    onInsertSlashTemplate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 600.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Keyboard,
            title = "Slash Commands & Tips Studio",
            subtitle = "Ketuk perintah untuk langsung menyisipkannya ke composer.",
            badgeText = "${PersonaCatalog.SLASH_PROMPTS.size} cmds",
            accent = colors.primary,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        LazyColumn(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(PersonaCatalog.SLASH_PROMPTS, key = { it.command }) { sp ->
                StudioInteractiveSurface(
                    onClick = {
                        onInsertSlashTemplate(sp.template)
                        onDismiss()
                    },
                    shape = RoundedCornerShape(14.dp),
                    color = colors.card,
                    borderColor = colors.border,
                    pressedScale = 0.975f,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = colors.primary.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                        ) {
                            Text(
                                text = sp.command,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.primary,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(sp.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                            Text(sp.description, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun ImagePreviewDialog(
    dataBase64: String,
    title: String,
    filePath: String? = null,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val hasSource = dataBase64.isNotBlank() || !filePath.isNullOrBlank()

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 560.dp,
        maxHeight = 620.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Fullscreen,
            title = title,
            subtitle = "Pratinjau lampiran gambar",
            accent = colors.primary,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        if (hasSource) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.background,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            ) {
                StudioCoilPreviewImage(
                    dataBase64 = dataBase64,
                    filePath = filePath,
                    contentDescription = title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .padding(6.dp),
                )
            }
        } else {
            Text(
                text = "Gambar tidak dapat dirender.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
                modifier = Modifier.padding(24.dp),
            )
        }
    }
}
