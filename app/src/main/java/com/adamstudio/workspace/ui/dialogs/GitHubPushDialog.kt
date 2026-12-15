package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Source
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.data.remote.GitHubRepoSummary
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.launch

private enum class PushBusyOp { NONE, REPOS, BRANCHES, CREATE_REPO, ANALYZE, COMMIT_AI, PUSH }

@Composable
fun GitHubPushDialog(
    hasToken: Boolean,
    defaultRepoSlug: String,
    defaultBranch: String,
    workspaceFileCount: Int = 0,
    onAnalyzeDiff: suspend (String, String, String, Boolean, Boolean) -> Result<GitHubDiffSummary>,
    onGenerateCommit: suspend (GitHubDiffSummary, Boolean) -> Result<String>,
    onExecutePush: suspend (String, String, String, String, Boolean, Boolean) -> GitHubPushResult,
    onListRepos: (suspend () -> Result<List<GitHubRepoSummary>>)? = null,
    onListBranches: (suspend (String, String) -> Result<List<String>>)? = null,
    onCreateRepo: (suspend (String, Boolean, String?) -> Result<GitHubRepoSummary>)? = null,
    onOpenSettingsKeys: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    var repoSlug by remember { mutableStateOf(defaultRepoSlug) }
    var branch by remember { mutableStateOf(defaultBranch.ifBlank { "main" }) }
    var includeWorkflows by remember { mutableStateOf(false) }
    var createBranch by remember { mutableStateOf(true) }
    var commitMessage by remember { mutableStateOf("feat: update workspace from Adam Studio Android") }

    var busyOp by remember { mutableStateOf(PushBusyOp.NONE) }
    val isBusy = busyOp != PushBusyOp.NONE

    var showRepoPicker by remember { mutableStateOf(false) }
    var showCreateRepo by remember { mutableStateOf(false) }
    var repos by remember { mutableStateOf<List<GitHubRepoSummary>>(emptyList()) }
    var remoteBranches by remember { mutableStateOf<List<String>>(emptyList()) }

    var diffSummary by remember { mutableStateOf<GitHubDiffSummary?>(null) }
    var analyzedKey by remember { mutableStateOf<String?>(null) }
    var showUnifiedDiffs by remember { mutableStateOf(false) }
    var pushResult by remember { mutableStateOf<GitHubPushResult?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val bodyScrollState = rememberScrollState()

    LaunchedEffect(pushResult, errorMsg) {
        if (pushResult != null || !errorMsg.isNullOrBlank()) {
            withFrameNanos { }
            bodyScrollState.animateScrollTo(bodyScrollState.maxValue)
        }
    }

    val parsedParts = remember(repoSlug) { normalizeRepoSlugParts(repoSlug) }
    val currentConfigKey = remember(repoSlug, branch, includeWorkflows, createBranch) {
        "${repoSlug.trim().lowercase()}|${branch.trim()}|$includeWorkflows|$createBranch"
    }
    val isDiffStale = diffSummary != null && analyzedKey != null && analyzedKey != currentConfigKey

    val headerAccent = when {
        pushResult?.ok == true -> colors.emerald
        !hasToken -> colors.amber
        else -> colors.primary
    }

    fun fetchBranchesFor(owner: String, repo: String) {
        val loader = onListBranches ?: return
        scope.launch {
            busyOp = PushBusyOp.BRANCHES
            loader(owner, repo)
                .onSuccess { remoteBranches = it }
                .onFailure { /* non-fatal, user can still type branch manually */ }
            if (busyOp == PushBusyOp.BRANCHES) busyOp = PushBusyOp.NONE
        }
    }

    fun loadReposList() {
        val loader = onListRepos ?: return
        scope.launch {
            busyOp = PushBusyOp.REPOS
            errorMsg = null
            loader()
                .onSuccess { repos = it }
                .onFailure { errorMsg = it.message ?: "Gagal memuat daftar repository" }
            if (busyOp == PushBusyOp.REPOS) busyOp = PushBusyOp.NONE
        }
    }

    fun applyPrefixToCommit(prefix: String) {
        val trimmed = commitMessage.trimStart()
        val existingPrefix = Regex("^(feat|fix|refactor|chore|docs):\\s*", RegexOption.IGNORE_CASE).find(trimmed)
        commitMessage = if (existingPrefix != null) {
            "$prefix ${trimmed.removePrefix(existingPrefix.value)}".trimEnd()
        } else if (trimmed.isEmpty()) {
            "$prefix "
        } else {
            "$prefix $trimmed"
        }
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 560.dp,
        maxHeight = 720.dp,
        accentColor = headerAccent,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.CloudUpload,
            title = "Smart GitHub Push",
            subtitle = "Pilih repo, inspeksi diff perubahan, buat commit AI, dan push.",
            badgeText = buildString {
                append(branch.ifBlank { "main" })
                if (workspaceFileCount > 0) append(" • $workspaceFileCount file")
            },
            accent = headerAccent,
            onDismiss = onDismiss,
        )

        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        PushPipelineStepper(
            targetReady = parsedParts != null && branch.isNotBlank(),
            diffReady = diffSummary != null && !isDiffStale,
            pushSucceeded = pushResult?.ok == true,
            accent = headerAccent,
        )

        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(bodyScrollState)
                .testTag("github_push_body_scroll")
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
                            text = "GitHub PAT wajib diisi di Settings untuk Analisis & Push.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        StudioInteractiveSurface(
                            onClick = onOpenSettingsKeys,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.amber.copy(alpha = 0.18f),
                            borderColor = colors.amber.copy(alpha = 0.45f),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = "Settings",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.amber,
                                )
                            }
                        }
                    }
                }
            }

            // Step 1: Target Repository & Branch
            StudioSectionSurface(accent = colors.primary) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "1. Target Repository & Branch",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                    )
                }

                if (hasToken && (onListRepos != null || onCreateRepo != null)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (onListRepos != null) {
                            StudioSecondaryButton(
                                text = if (showRepoPicker) "Tutup Daftar" else "Pilih Repo",
                                icon = Icons.Filled.FolderOpen,
                                enabled = !isBusy || busyOp == PushBusyOp.REPOS,
                                tint = colors.primary,
                                borderColor = colors.primary.copy(alpha = if (showRepoPicker) 0.7f else 0.4f),
                                onClick = {
                                    val next = !showRepoPicker
                                    showRepoPicker = next
                                    if (next) {
                                        showCreateRepo = false
                                        if (repos.isEmpty()) loadReposList()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("github_push_pick_repo_button"),
                            )
                        }
                        if (onCreateRepo != null) {
                            StudioSecondaryButton(
                                text = if (showCreateRepo) "Batal" else "Buat Repo Baru",
                                icon = Icons.Filled.Add,
                                enabled = !isBusy,
                                tint = colors.emerald,
                                borderColor = colors.emerald.copy(alpha = if (showCreateRepo) 0.7f else 0.4f),
                                onClick = {
                                    val next = !showCreateRepo
                                    showCreateRepo = next
                                    if (next) showRepoPicker = false
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("github_push_new_repo_button"),
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showRepoPicker,
                    enter = fadeIn(tween(150)) + expandVertically(),
                    exit = fadeOut(tween(120)) + shrinkVertically(),
                ) {
                    GitHubPushRepoPickerPanel(
                        repos = repos,
                        loading = busyOp == PushBusyOp.REPOS,
                        currentSlug = parsedParts?.let { "${it.first}/${it.second}" } ?: repoSlug,
                        onReload = { loadReposList() },
                        onSelectRepo = { picked ->
                            repoSlug = picked.fullName
                            branch = picked.defaultBranch
                            remoteBranches = emptyList()
                            showRepoPicker = false
                            errorMsg = null
                            pushResult = null
                            fetchBranchesFor(picked.owner, picked.repo)
                        },
                    )
                }

                AnimatedVisibility(
                    visible = showCreateRepo && onCreateRepo != null,
                    enter = fadeIn(tween(150)) + expandVertically(),
                    exit = fadeOut(tween(120)) + shrinkVertically(),
                ) {
                    GitHubPushCreateRepoPanel(
                        creating = busyOp == PushBusyOp.CREATE_REPO,
                        onCreate = { name, isPrivate, desc ->
                            val creator = onCreateRepo ?: return@GitHubPushCreateRepoPanel
                            scope.launch {
                                busyOp = PushBusyOp.CREATE_REPO
                                errorMsg = null
                                creator(name, isPrivate, desc)
                                    .onSuccess { created ->
                                        repoSlug = created.fullName
                                        branch = created.defaultBranch
                                        createBranch = true
                                        repos = listOf(created) + repos.filterNot { it.fullName == created.fullName }
                                        showCreateRepo = false
                                        diffSummary = null
                                        pushResult = null
                                    }
                                    .onFailure {
                                        errorMsg = it.message ?: "Gagal membuat repository baru"
                                    }
                                if (busyOp == PushBusyOp.CREATE_REPO) busyOp = PushBusyOp.NONE
                            }
                        },
                    )
                }

                StudioInputField(
                    value = repoSlug,
                    onValueChange = {
                        repoSlug = it
                        errorMsg = null
                    },
                    label = "Target Repo (owner/repo atau URL GitHub)",
                    placeholder = "owner/repository",
                    leadingIcon = Icons.Filled.Source,
                    monospace = true,
                    singleLine = true,
                    showClearButton = true,
                    inputTestTag = "github_push_repo_input",
                    accent = colors.primary,
                )

                StudioInputField(
                    value = branch,
                    onValueChange = {
                        branch = it
                        errorMsg = null
                    },
                    label = "Branch Target",
                    placeholder = "main",
                    leadingIcon = Icons.Filled.Code,
                    monospace = true,
                    singleLine = true,
                    inputTestTag = "github_push_branch_input",
                    accent = colors.primary,
                )

                GitHubBranchChipsRow(
                    currentBranch = branch,
                    remoteBranches = remoteBranches,
                    loadingBranches = busyOp == PushBusyOp.BRANCHES,
                    canFetchBranches = hasToken && parsedParts != null && onListBranches != null,
                    onFetchBranches = {
                        parsedParts?.let { (o, r) -> fetchBranchesFor(o, r) }
                    },
                    onSelectBranch = { pickedBranch ->
                        branch = pickedBranch
                        errorMsg = null
                    },
                )

                HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
                StudioPremiumSwitchRow("Sertakan .github/workflows", includeWorkflows, { includeWorkflows = it })
                StudioPremiumSwitchRow("Buat Branch Baru Jika Belum Ada", createBranch, { createBranch = it })
            }

            // Step 2: Analyze Diff & Inspect
            StudioSecondaryButton(
                text = when {
                    busyOp == PushBusyOp.ANALYZE -> "Menganalisis Perubahan dengan GitHub…"
                    isDiffStale -> "Analisis Ulang Perubahan (Diff)"
                    diffSummary != null -> "Segarkan Analisis Diff"
                    else -> "Analisis Perubahan (Diff)"
                },
                icon = Icons.Filled.Search,
                enabled = !isBusy && hasToken && parsedParts != null,
                tint = colors.primary,
                borderColor = colors.primary.copy(alpha = 0.45f),
                onClick = {
                    val parts = parsedParts ?: run {
                        errorMsg = "Format repo harus owner/repo"
                        return@StudioSecondaryButton
                    }
                    scope.launch {
                        busyOp = PushBusyOp.ANALYZE
                        errorMsg = null
                        val snapKey = currentConfigKey
                        onAnalyzeDiff(parts.first, parts.second, branch.trim(), includeWorkflows, createBranch)
                            .onSuccess {
                                diffSummary = it
                                analyzedKey = snapKey
                            }
                            .onFailure { errorMsg = it.message }
                        if (busyOp == PushBusyOp.ANALYZE) busyOp = PushBusyOp.NONE
                    }
                },
                modifier = Modifier.testTag("github_analyze_diff_button"),
            )

            diffSummary?.let { diff ->
                GitHubDiffSummaryCard(
                    diff = diff,
                    isStale = isDiffStale,
                    showUnifiedDiffs = showUnifiedDiffs,
                    onToggleUnifiedDiffs = { showUnifiedDiffs = !showUnifiedDiffs },
                    busy = isBusy,
                    onGenerateCommit = { detail ->
                        scope.launch {
                            busyOp = PushBusyOp.COMMIT_AI
                            errorMsg = null
                            onGenerateCommit(diff, detail)
                                .onSuccess { commitMessage = it }
                                .onFailure { errorMsg = it.message }
                            if (busyOp == PushBusyOp.COMMIT_AI) busyOp = PushBusyOp.NONE
                        }
                    },
                )
            }

            // Step 3: Commit Composer
            StudioSectionSurface(accent = colors.primary) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "3. Pesan Commit",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                    )
                    if (diffSummary == null && hasToken && parsedParts != null) {
                        StudioInteractiveSurface(
                            onClick = {
                                val parts = parsedParts
                                scope.launch {
                                    busyOp = PushBusyOp.COMMIT_AI
                                    errorMsg = null
                                    val snapKey = currentConfigKey
                                    val diffRes = onAnalyzeDiff(
                                        parts.first,
                                        parts.second,
                                        branch.trim(),
                                        includeWorkflows,
                                        createBranch,
                                    )
                                    val diff = diffRes.getOrElse {
                                        errorMsg = it.message
                                        busyOp = PushBusyOp.NONE
                                        return@launch
                                    }
                                    diffSummary = diff
                                    analyzedKey = snapKey
                                    onGenerateCommit(diff, false)
                                        .onSuccess { commitMessage = it }
                                        .onFailure { errorMsg = it.message }
                                    if (busyOp == PushBusyOp.COMMIT_AI) busyOp = PushBusyOp.NONE
                                }
                            },
                            enabled = !isBusy,
                            shape = RoundedCornerShape(50),
                            color = colors.primary.copy(alpha = 0.13f),
                            borderColor = colors.primary.copy(alpha = 0.4f),
                            modifier = Modifier.testTag("github_one_tap_ai_commit"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = "Buat pesan commit dengan AI",
                                    tint = colors.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = if (busyOp == PushBusyOp.COMMIT_AI) "AI Menulis…" else "AI Generate",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary,
                                )
                            }
                        }
                    }
                }

                GitHubCommitPrefixRow(
                    currentMessage = commitMessage,
                    onApplyPrefix = ::applyPrefixToCommit,
                )

                StudioInputField(
                    value = commitMessage,
                    onValueChange = { commitMessage = it },
                    placeholder = "feat: ...",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 5,
                    monospace = true,
                    showClearButton = true,
                    inputTestTag = "github_push_commit_input",
                    accent = colors.primary,
                )
            }

            errorMsg?.let { err ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.destructive.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.destructive,
                        modifier = Modifier.padding(11.dp),
                    )
                }
            }

            pushResult?.let { res ->
                GitHubPushResultCard(
                    result = res,
                    repoSlug = repoSlug,
                    defaultRepoBranch = diffSummary?.defaultBranch,
                    onOpenUri = { url -> runCatching { uriHandler.openUri(url) } },
                    onDismiss = onDismiss,
                )
            }
        }

        // Fixed Sticky Footer Push Action
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            val changeCount = diffSummary?.let {
                it.addedPaths.size + it.modifiedPaths.size + it.deletedPaths.size
            }
            val pushButtonLabel = when {
                busyOp == PushBusyOp.PUSH -> "Mengunggah ke GitHub…"
                changeCount != null && !isDiffStale && changeCount > 0 ->
                    "Push $changeCount Perubahan ke ${branch.ifBlank { "main" }}"
                else -> "Push ke ${branch.ifBlank { "main" }}"
            }

            StudioPrimaryButton(
                text = pushButtonLabel,
                icon = Icons.Filled.CloudUpload,
                loading = busyOp == PushBusyOp.PUSH,
                enabled = !isBusy && hasToken && parsedParts != null && commitMessage.isNotBlank(),
                accent = if (pushResult?.ok == true) colors.emerald else colors.primary,
                onClick = {
                    val parts = parsedParts ?: run {
                        errorMsg = "Format repo harus owner/repo"
                        return@StudioPrimaryButton
                    }
                    scope.launch {
                        busyOp = PushBusyOp.PUSH
                        errorMsg = null
                        pushResult = onExecutePush(
                            parts.first,
                            parts.second,
                            branch.trim().ifBlank { "main" },
                            commitMessage.trim(),
                            includeWorkflows,
                            createBranch,
                        )
                        if (busyOp == PushBusyOp.PUSH) busyOp = PushBusyOp.NONE
                    }
                },
                modifier = Modifier.testTag("github_push_execute_button"),
            )
        }
    }
}
