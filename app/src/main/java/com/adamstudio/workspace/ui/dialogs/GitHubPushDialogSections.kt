package com.adamstudio.workspace.ui.dialogs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.data.remote.GitHubRepoSummary
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioHorizontalScrollRow
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay

internal enum class GitHubDiffFilter(val label: String, val tag: String) {
    ALL("Semua", "github_diff_filter_all"),
    ADDED("Ditambah", "github_diff_filter_added"),
    MODIFIED("Diubah", "github_diff_filter_modified"),
    DELETED("Dihapus", "github_diff_filter_deleted"),
}

@Composable
internal fun PushPipelineStepper(
    targetReady: Boolean,
    diffReady: Boolean,
    pushSucceeded: Boolean,
    accent: Color,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.card.copy(alpha = 0.65f))
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PipelineStepPill("1. Repo", done = targetReady, active = !targetReady, accent = accent, modifier = Modifier.weight(1f))
        PipelineStepPill("2. Diff", done = diffReady, active = targetReady && !diffReady, accent = colors.emerald, modifier = Modifier.weight(1f))
        PipelineStepPill("3. Push", done = pushSucceeded, active = targetReady && diffReady && !pushSucceeded, accent = colors.emerald, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun PipelineStepPill(
    label: String,
    done: Boolean,
    active: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val tint = when {
        done -> colors.emerald
        active -> accent
        else -> colors.mutedForeground
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = if (done || active) tint.copy(alpha = 0.13f) else colors.secondary.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, if (done || active) tint.copy(alpha = 0.4f) else colors.border),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            if (done) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(12.dp),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(tint.copy(alpha = if (active) 1f else 0.45f), CircleShape),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                fontWeight = if (done || active) FontWeight.SemiBold else FontWeight.Medium,
                color = if (done || active) tint else colors.mutedForeground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun GitHubPushRepoPickerPanel(
    repos: List<GitHubRepoSummary>,
    loading: Boolean,
    currentSlug: String,
    onReload: () -> Unit,
    onSelectRepo: (GitHubRepoSummary) -> Unit,
) {
    val colors = LocalStudioColors.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(repos, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) repos else repos.filter {
            it.fullName.lowercase().contains(q) || (it.description?.lowercase()?.contains(q) == true)
        }
    }

    StudioSectionSurface(accent = colors.primary) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (loading) "Memuat repository GitHub…" else "Pilih Repository (${filtered.size})",
                style = MaterialTheme.typography.labelMedium,
                color = colors.foreground,
                fontWeight = FontWeight.SemiBold,
            )
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = colors.primary)
            } else {
                Text(
                    text = "Muat Ulang",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onReload)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }

        StudioInputField(
            value = query,
            onValueChange = { query = it },
            placeholder = "Cari owner/repo…",
            leadingIcon = Icons.Filled.Search,
            monospace = true,
            singleLine = true,
            inputTestTag = "github_push_repo_search_input",
            accent = colors.primary,
        )

        if (filtered.isEmpty() && !loading) {
            Text(
                text = if (repos.isEmpty()) "Belum ada repository ditemukan." else "Tidak cocok dengan \"$query\".",
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("github_push_repo_picker_list"),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                filtered.take(25).forEach { r ->
                    val selected = currentSlug.equals(r.fullName, ignoreCase = true)
                    StudioInteractiveSurface(
                        onClick = { onSelectRepo(r) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.68f),
                        borderColor = if (selected) colors.primary else colors.border,
                        pressedScale = 0.98f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (r.isPrivate) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = "Private",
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
                                color = colors.primary.copy(alpha = 0.13f),
                            ) {
                                Text(
                                    text = r.defaultBranch,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    color = colors.primary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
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
internal fun GitHubPushCreateRepoPanel(
    creating: Boolean,
    onCreate: (name: String, isPrivate: Boolean, description: String?) -> Unit,
) {
    val colors = LocalStudioColors.current
    var repoName by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var isPrivate by remember { mutableStateOf(true) }

    StudioSectionSurface(accent = colors.emerald) {
        Text(
            text = "Buat Repository GitHub Baru",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = colors.emerald,
        )
        StudioInputField(
            value = repoName,
            onValueChange = { repoName = it },
            label = "Nama Repository",
            placeholder = "my-emergent-app",
            monospace = true,
            singleLine = true,
            inputTestTag = "github_create_repo_name_input",
            accent = colors.emerald,
        )
        StudioInputField(
            value = description,
            onValueChange = { description = it },
            label = "Deskripsi (opsional)",
            placeholder = "Built with Adam Studio",
            singleLine = true,
            accent = colors.emerald,
        )
        StudioPremiumSwitchRow(
            title = "Repository Privat",
            subtitle = "Hanya Anda dan kolaborator yang dapat mengakses",
            checked = isPrivate,
            onCheckedChange = { isPrivate = it },
            accent = colors.emerald,
        )
        StudioPrimaryButton(
            text = "Buat & Pilih Repository",
            icon = Icons.Filled.Add,
            loading = creating,
            enabled = !creating && repoName.isNotBlank(),
            accent = colors.emerald,
            onClick = { onCreate(repoName.trim(), isPrivate, description.trim().ifBlank { null }) },
            modifier = Modifier.testTag("github_create_repo_submit_button"),
        )
    }
}

@Composable
internal fun GitHubBranchChipsRow(
    currentBranch: String,
    remoteBranches: List<String>,
    loadingBranches: Boolean,
    canFetchBranches: Boolean,
    onFetchBranches: () -> Unit,
    onSelectBranch: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val presets = remember(remoteBranches) {
        (remoteBranches + listOf("main", "dev", "feat/ui-update")).distinct().take(10)
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (remoteBranches.isNotEmpty()) "Branch Tersedia" else "Preset Branch",
                style = MaterialTheme.typography.labelSmall,
                color = colors.mutedForeground,
            )
            if (canFetchBranches) {
                Text(
                    text = if (loadingBranches) "Memuat…" else "Muat Branch Repo",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !loadingBranches, onClick = onFetchBranches)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        StudioHorizontalScrollRow(accent = colors.primary, itemSpacing = 6.dp) {
            presets.forEach { b ->
                val selected = currentBranch.equals(b, ignoreCase = true)
                val existsRemote = remoteBranches.any { it.equals(b, ignoreCase = true) }
                val accent = if (selected) colors.primary else colors.mutedForeground
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (selected) accent.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, if (selected) accent else colors.border),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onSelectBranch(b) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (existsRemote) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .background(colors.emerald, CircleShape),
                            )
                        }
                        Text(
                            text = b,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) colors.primary else colors.foreground,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun GitHubDiffSummaryCard(
    diff: GitHubDiffSummary,
    isStale: Boolean,
    showUnifiedDiffs: Boolean,
    onToggleUnifiedDiffs: () -> Unit,
    onGenerateCommit: (detail: Boolean) -> Unit,
    busy: Boolean,
) {
    val colors = LocalStudioColors.current
    var activeFilter by remember(diff) { mutableStateOf(GitHubDiffFilter.ALL) }

    val totalChanges = diff.addedPaths.size + diff.modifiedPaths.size + diff.deletedPaths.size
    val taggedPaths = remember(diff, activeFilter) {
        val all = buildList {
            diff.addedPaths.forEach { add("+" to it) }
            diff.modifiedPaths.forEach { add("~" to it) }
            diff.deletedPaths.forEach { add("-" to it) }
        }
        when (activeFilter) {
            GitHubDiffFilter.ALL -> all
            GitHubDiffFilter.ADDED -> all.filter { it.first == "+" }
            GitHubDiffFilter.MODIFIED -> all.filter { it.first == "~" }
            GitHubDiffFilter.DELETED -> all.filter { it.first == "-" }
        }
    }
    val filteredDiffs = remember(diff.fileDiffs, activeFilter) {
        when (activeFilter) {
            GitHubDiffFilter.ALL -> diff.fileDiffs
            GitHubDiffFilter.ADDED -> diff.fileDiffs.filter { it.status == "added" }
            GitHubDiffFilter.MODIFIED -> diff.fileDiffs.filter { it.status == "modified" }
            GitHubDiffFilter.DELETED -> diff.fileDiffs.filter { it.status == "deleted" }
        }
    }

    StudioSectionSurface(accent = if (isStale) colors.amber else colors.emerald) {
        if (isStale) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.amber.copy(alpha = 0.13f),
                border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.42f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(Icons.Filled.Warning, null, tint = colors.amber, modifier = Modifier.size(15.dp))
                    Text(
                        text = "Konfigurasi repo/branch berubah — analisis ulang diff disarankan.",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.amber,
                    )
                }
            }
        }

        if (diff.isEmptyRepo) {
            DiffCountPill("Repo Kosong • Auto-Init", colors.primary, fillWidth = true)
        }
        StudioBalancedGrid(
            items = listOf(
                "+${diff.addedPaths.size} ditambah" to colors.emerald,
                "~${diff.modifiedPaths.size} diubah" to colors.amber,
                "-${diff.deletedPaths.size} dihapus" to colors.destructive,
                "${diff.unchangedCount} sama" to colors.mutedForeground,
            ),
            columns = 2,
            horizontalSpacing = 6.dp,
            verticalSpacing = 6.dp,
        ) { (label, tint) ->
            DiffCountPill(label, tint, fillWidth = true)
        }

        if (totalChanges == 0) {
            Text(
                text = "Workspace sudah sinkron 100% dengan branch ${diff.targetBranch}.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.emerald,
            )
        }

        if (diff.missingWorkflowScope) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.amber.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(Icons.Filled.Warning, null, tint = colors.amber, modifier = Modifier.size(16.dp))
                    Text(
                        text = "PAT belum memiliki scope 'workflow' untuk .github/workflows/.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.amber,
                    )
                }
            }
        }

        if (totalChanges > 0) {
            StudioHorizontalScrollRow(accent = colors.emerald, itemSpacing = 6.dp) {
                GitHubDiffFilter.entries.forEach { filter ->
                    val selected = activeFilter == filter
                    val count = when (filter) {
                        GitHubDiffFilter.ALL -> totalChanges
                        GitHubDiffFilter.ADDED -> diff.addedPaths.size
                        GitHubDiffFilter.MODIFIED -> diff.modifiedPaths.size
                        GitHubDiffFilter.DELETED -> diff.deletedPaths.size
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (selected) colors.emerald.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, if (selected) colors.emerald else colors.border),
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { activeFilter = filter }
                            .testTag(filter.tag),
                    ) {
                        Text(
                            text = "${filter.label} ($count)",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) colors.emerald else colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (taggedPaths.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 136.dp)
                        .verticalScroll(rememberScrollState())
                        .background(colors.background.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .border(1.dp, colors.border.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    taggedPaths.take(40).forEach { (op, path) ->
                        val tint = when (op) {
                            "+" -> colors.emerald
                            "-" -> colors.destructive
                            else -> colors.amber
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = op,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                color = tint,
                            )
                            Text(
                                text = path,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (taggedPaths.size > 40) {
                        Text(
                            text = "…dan ${taggedPaths.size - 40} file lainnya",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                        )
                    }
                }
            }
        }

        if (filteredDiffs.isNotEmpty()) {
            StudioSecondaryButton(
                text = if (showUnifiedDiffs) {
                    "Sembunyikan Detail Diff (${filteredDiffs.size} file)"
                } else {
                    "Inspeksi Detail Diff Baris (+/-)"
                },
                icon = Icons.Filled.Code,
                tint = colors.emerald,
                borderColor = colors.emerald.copy(alpha = 0.4f),
                onClick = onToggleUnifiedDiffs,
                modifier = Modifier.testTag("github_toggle_unified_diff_button"),
            )
            AnimatedVisibility(
                visible = showUnifiedDiffs,
                enter = fadeIn(tween(150)) + expandVertically(),
                exit = fadeOut(tween(120)) + shrinkVertically(),
            ) {
                UnifiedFileDiffListCard(diffs = filteredDiffs)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StudioSecondaryButton(
                text = "AI Commit Short",
                enabled = !busy,
                onClick = { onGenerateCommit(false) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("github_ai_commit_short"),
            )
            StudioSecondaryButton(
                text = "AI Commit Detail",
                enabled = !busy,
                onClick = { onGenerateCommit(true) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("github_ai_commit_detail"),
            )
        }
    }
}

@Composable
internal fun GitHubCommitPrefixRow(
    currentMessage: String,
    onApplyPrefix: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val prefixes = remember { listOf("feat:", "fix:", "refactor:", "chore:", "docs:") }
    StudioHorizontalScrollRow(accent = colors.primary, itemSpacing = 6.dp) {
        prefixes.forEach { prefix ->
            val active = currentMessage.trimStart().startsWith(prefix, ignoreCase = true)
            Surface(
                shape = RoundedCornerShape(50),
                color = if (active) colors.primary.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, if (active) colors.primary else colors.border),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { onApplyPrefix(prefix) }
                    .testTag("github_commit_prefix_${prefix.trimEnd(':')}"),
            ) {
                Text(
                    text = prefix,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.5.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) colors.primary else colors.foreground,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
internal fun GitHubPushResultCard(
    result: GitHubPushResult,
    repoSlug: String,
    defaultRepoBranch: String?,
    onOpenUri: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    var copiedSha by remember(result.commitSha) { mutableStateOf(false) }

    LaunchedEffect(copiedSha) {
        if (copiedSha) {
            delay(1800)
            copiedSha = false
        }
    }

    val accent = if (result.ok) colors.emerald else colors.destructive
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (result.ok) "github_push_success_card" else "github_push_error_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (result.ok) Icons.Filled.CheckCircle else Icons.Filled.Error,
                    contentDescription = if (result.ok) "Push berhasil" else "Push gagal",
                    tint = accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = result.message,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.foreground,
                    modifier = Modifier.weight(1f),
                )
            }

            result.commitSha?.takeIf { it.isNotBlank() }?.let { sha ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "SHA: ${sha.take(8)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = colors.mutedForeground,
                    )
                    StudioAnimatedCopyPill(
                        copied = copiedSha,
                        idleLabel = "Salin SHA",
                        copiedLabel = "Disalin",
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("commit_sha", sha))
                            copiedSha = true
                        },
                    )
                }
            }

            if (result.ok) {
                val cleanParts = normalizeRepoSlugParts(repoSlug)
                val targetBranch = result.branch?.takeIf { it.isNotBlank() }
                val prUrl = if (
                    cleanParts != null &&
                    !targetBranch.isNullOrBlank() &&
                    !defaultRepoBranch.isNullOrBlank() &&
                    !targetBranch.equals(defaultRepoBranch, ignoreCase = true)
                ) {
                    "https://github.com/${cleanParts.first}/${cleanParts.second}/compare/$targetBranch?expand=1"
                } else {
                    null
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    result.commitUrl?.let { url ->
                        StudioSecondaryButton(
                            text = "Buka Commit",
                            icon = Icons.Filled.Link,
                            tint = colors.emerald,
                            borderColor = colors.emerald.copy(alpha = 0.45f),
                            onClick = { onOpenUri(url) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (prUrl != null) {
                        StudioSecondaryButton(
                            text = "Buat PR",
                            icon = Icons.Filled.Link,
                            tint = colors.primary,
                            borderColor = colors.primary.copy(alpha = 0.45f),
                            onClick = { onOpenUri(prUrl) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    StudioSecondaryButton(
                        text = "Tutup",
                        onClick = onDismiss,
                        modifier = Modifier.weight(0.7f),
                    )
                }
            }
        }
    }
}

@Composable
internal fun DiffCountPill(
    text: String,
    tint: Color,
    fillWidth: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.3f)),
        modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
    ) {
        Box(
            modifier = (if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.5.sp,
                color = tint,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun normalizeRepoSlugParts(rawSlug: String): Pair<String, String>? {
    val clean = rawSlug.trim()
        .removePrefix("https://github.com/")
        .removePrefix("http://github.com/")
        .removePrefix("github.com/")
        .removeSuffix(".git")
        .trim('/')
    val parts = clean.split('/').filter { it.isNotBlank() }
    if (parts.size < 2) return null
    return parts[0] to parts[1]
}
