package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.data.remote.GitHubRepoSummary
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
import kotlinx.coroutines.launch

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
    var repoQuery by remember { mutableStateOf("") }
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
                val filteredRepos = remember(repos, repoQuery) {
                    val q = repoQuery.trim().lowercase()
                    if (q.isEmpty()) repos
                    else repos.filter {
                        it.fullName.lowercase().contains(q) ||
                            (it.description?.lowercase()?.contains(q) == true)
                    }
                }
                StudioSectionSurface(accent = colors.primary) {
                    val countText = if (repoQuery.isBlank()) {
                        "Pilih Repository (${repos.size})"
                    } else {
                        "Pilih Repository (${filteredRepos.size}/${repos.size})"
                    }
                    Text(countText, style = MaterialTheme.typography.labelMedium, color = colors.mutedForeground)

                    StudioInputField(
                        value = repoQuery,
                        onValueChange = { repoQuery = it },
                        label = "Cari repository",
                        placeholder = "nama-repo atau owner/...",
                        leadingIcon = Icons.Filled.Search,
                        monospace = true,
                        singleLine = true,
                        inputTestTag = "github_repo_search_input",
                        accent = colors.primary,
                    )

                    if (filteredRepos.isEmpty()) {
                        Text(
                            text = "Tidak ada repository yang cocok dengan \"${repoQuery.trim()}\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .testTag("github_repo_list"),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(filteredRepos, key = { it.fullName }) { r ->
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
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (r.isPrivate) {
                                            Icon(
                                                imageVector = Icons.Filled.Lock,
                                                contentDescription = "Private repo",
                                                tint = colors.amber,
                                                modifier = Modifier.size(13.dp),
                                            )
                                        }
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
                            text = "Klon ke IDE & VM",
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
