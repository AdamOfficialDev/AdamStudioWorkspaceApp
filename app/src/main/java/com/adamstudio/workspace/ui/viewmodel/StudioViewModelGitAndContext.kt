package com.adamstudio.workspace.ui.viewmodel

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.CompactedContextState
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ConversationContextConfig
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.domain.LocalGitCommitInfo
import com.adamstudio.workspace.domain.ParsedImportResult
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.UnifiedFileDiff
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlin.math.max

internal suspend fun StudioViewModel.connectGitHubRepoImpl(
    owner: String,
    repo: String,
    branch: String?,
): Result<GitHubProjectContext> {
    val res = gitHubClient.getRepoTree(owner, repo, branch, settings.value.githubToken)
    res.onSuccess { ctx ->
        val current = activeConversation.value ?: Conversation(
            id = StudioFormatUtils.generateId(),
            title = "${ctx.owner}/${ctx.repo}",
            model = activeModelId.value,
            personaId = settings.value.activePersonaId,
            builderMode = _builderModeDraft.value,
        )
        repository.saveConversation(current.copy(githubProject = ctx, updatedAt = System.currentTimeMillis()))
        settingsStore.saveActiveConversationId(current.id)
    }
    return res
}

internal fun StudioViewModel.pinGitHubFilesToContextImpl(paths: List<String>) {
    val conv = activeConversation.value ?: return
    val gh = conv.githubProject ?: return
    viewModelScope.launch {
        val fetched = gitHubClient.readFiles(gh.owner, gh.repo, gh.branch, paths, settings.value.githubToken)
        val merged = (gh.pinnedFiles.filterNot { existing -> fetched.any { it.path == existing.path } } + fetched).take(16)
        repository.saveConversation(conv.copy(githubProject = gh.copy(pinnedFiles = merged)))
        showToast("${fetched.size} file disematkan ke konteks AI")
    }
}

internal fun StudioViewModel.cloneGitHubRepoIntoEmergentWorkspaceImpl() {
    val conv = activeConversation.value ?: return
    val gh = conv.githubProject ?: return
    viewModelScope.launch {
        showToast("Mengklon ${gh.owner}/${gh.repo} ke Workspace…")
        val res = gitHubClient.cloneRepoFiles(
            owner = gh.owner,
            repo = gh.repo,
            branch = gh.branch,
            token = settings.value.githubToken,
            maxFiles = 1500,
        )
        res.onSuccess { files ->
            val targetConvId = conv.id
            val latestBaseConv = conversations.value.find { it.id == targetConvId } ?: conv
            val ws = withContext(Dispatchers.Default) {
                WorkspaceEngine.mergeWorkspaceFiles(
                    workspace = latestBaseConv.workspace,
                    entries = files,
                    clearDeletedPaths = true,
                )
            }
            var currentConv = latestBaseConv.copy(
                builderMode = BuilderMode.EMERGENT,
                workspace = ws,
                updatedAt = System.currentTimeMillis(),
            )
            repository.saveConversation(currentConv)
            _workspaceSheetOpen.value = true

            val cfg = settings.value
            val repoNote = if (gh.totalFiles > files.size) {
                "${files.size}/${gh.totalFiles} file siap di Emergent IDE"
            } else {
                "${files.size} file siap di Emergent IDE"
            }

            if (cfg.daytonaApiKey.isBlank()) {
                showToast("$repoNote (isi DAYTONA_API_KEY untuk auto-VM)")
                return@onSuccess
            }
            if (_daytonaBusy.value) {
                showToast("$repoNote (VM sedang sibuk)")
                return@onSuccess
            }

            _daytonaBusy.value = true
            _daytonaCommandLabel.value = "Menyiapkan & Sync Daytona VM (daytona-large)…"
            val entryId = StudioFormatUtils.generateId()
            val started = System.currentTimeMillis()
            appendTerminalEntry(
                TerminalEntry(
                    id = entryId,
                    kind = "running",
                    command = "daytona provision & sync (${gh.owner}/${gh.repo})",
                    output = "Membuat / menyambungkan sandbox Daytona (daytona-large)…",
                    cwd = "~/adam-app",
                ),
                convId = targetConvId,
            )
            fun updateTerm(transform: (TerminalEntry) -> TerminalEntry) {
                val updated = (terminalEntriesByConv[targetConvId] ?: defaultTerminalWelcomeEntries()).map { entry ->
                    if (entry.id == entryId) transform(entry) else entry
                }
                terminalEntriesByConv[targetConvId] = updated
                if (targetConvId == (activeConversationId.value ?: "__new__")) {
                    _terminalEntries.value = updated
                }
            }

            var provisionedSandboxId: String? = ws.daytonaSandboxId
            val vmRes = runCatching {
                val sbId = daytonaClient.ensureSandbox(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                ).getOrThrow()
                provisionedSandboxId = sbId

                // Persist sandbox ID immediately so later steps never leave an orphaned VM
                val midConv = conversations.value.find { it.id == targetConvId } ?: currentConv
                val midWs = (midConv.workspace ?: ws).copy(
                    daytonaSandboxId = sbId,
                    vmBacked = true,
                )
                currentConv = midConv.copy(workspace = midWs, updatedAt = System.currentTimeMillis())
                repository.saveConversation(currentConv)

                updateTerm { it.copy(output = "Sandbox $sbId aktif. Menyinkronkan ${files.size} file ke VM…") }
                val runnableFiles = withContext(Dispatchers.Default) {
                    WorkspaceEngine.scaffoldRunnableProjectFiles(
                        rawFiles = midWs.files,
                        projectTitle = midWs.plan?.title ?: gh.repo,
                        port = midWs.selectedPort,
                    )
                }
                var tb = daytonaClient.resolveToolboxBaseUrl(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                tb = daytonaClient.syncFiles(
                    sandboxId = sbId,
                    toolboxBaseUrl = tb,
                    files = runnableFiles,
                    deletedPaths = emptyList(),
                    allowEmpty = false,
                    projectId = midWs.projectId.orEmpty(),
                    forceFull = true,
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                )
                val (allPaths, _) = runCatching {
                    daytonaClient.listTree(sbId, tb, apiKey = cfg.daytonaApiKey, apiUrl = cfg.daytonaApiUrl)
                }.getOrDefault(runnableFiles.map { it.first } to tb)

                val latestConv = conversations.value.find { it.id == targetConvId } ?: currentConv
                val latestWs = (latestConv.workspace ?: midWs).copy(
                    daytonaSandboxId = sbId,
                    vmBacked = true,
                    vmFileTree = allPaths.ifEmpty { runnableFiles.map { it.first }.sorted() },
                    vmTotalFiles = if (allPaths.isNotEmpty()) allPaths.size else runnableFiles.size,
                    deletedPaths = emptyList(),
                    updatedAt = System.currentTimeMillis(),
                )
                repository.saveConversation(latestConv.copy(workspace = latestWs, updatedAt = System.currentTimeMillis()))
                sbId to runnableFiles.size
            }
            val duration = System.currentTimeMillis() - started
            _daytonaBusy.value = false
            _daytonaCommandLabel.value = ""

            vmRes.onSuccess { (sbId, syncedCount) ->
                updateTerm { entry ->
                    entry.copy(
                        kind = "success",
                        output = "Daytona VM $sbId (daytona-large) aktif & $syncedCount file tersinkron. Siap Run in Daytona atau Sandbox lokal.",
                        durationMs = duration,
                        exitCode = 0,
                    )
                }
                showToast("$repoNote • Daytona VM siap!")
                inspectDaytonaVm(silent = true)
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                val note = err.message ?: "Gagal menyiapkan Daytona VM"
                updateTerm { entry ->
                    entry.copy(
                        kind = "error",
                        output = "File tersimpan di IDE lokal, namun sync VM gagal${provisionedSandboxId?.let { " (VM: $it)" } ?: ""}: $note",
                        durationMs = duration,
                        exitCode = 1,
                    )
                }
                showToast("$repoNote • VM: $note")
            }
        }.onFailure { err ->
            showToast(err.message ?: "Gagal klon repo")
        }
    }
}

internal fun StudioViewModel.disconnectGitHubRepoImpl() {
    val conv = activeConversation.value ?: return
    viewModelScope.launch {
        repository.saveConversation(conv.copy(githubProject = null))
        showToast("Repository GitHub dilepas dari sesi ini")
    }
}

internal suspend fun StudioViewModel.analyzeGitHubPushDiffImpl(
    owner: String,
    repo: String,
    branch: String,
    includeWorkflows: Boolean,
    createBranch: Boolean,
): Result<GitHubDiffSummary> {
    val ws = activeConversation.value?.workspace ?: return Result.failure(IllegalStateException("Workspace kosong"))
    val files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
    return gitHubClient.analyzeWorkspaceDiff(
        token = settings.value.githubToken,
        owner = owner,
        repo = repo,
        branch = branch,
        files = files,
        deletedPaths = ws.deletedPaths,
        includeWorkflows = includeWorkflows,
        createBranch = createBranch,
    )
}

internal suspend fun StudioViewModel.generateAiCommitMessageImpl(
    diff: GitHubDiffSummary,
    detailMode: Boolean,
): Result<String> {
    return geminiEngine.generateCommitMessage(
        owner = diff.owner,
        repo = diff.repo,
        branch = diff.targetBranch,
        addedPaths = diff.addedPaths,
        modifiedPaths = diff.modifiedPaths,
        deletedPaths = diff.deletedPaths,
        detailMode = detailMode,
        rawApiKeys = settings.value.apiKey,
        model = activeConversation.value?.model ?: activeModelId.value,
        geminiBaseUrl = settings.value.geminiBaseUrl,
    )
}

internal suspend fun StudioViewModel.executeGitHubPushImpl(
    owner: String,
    repo: String,
    branch: String,
    commitMessage: String,
    includeWorkflows: Boolean,
    createBranch: Boolean,
): GitHubPushResult {
    val ws = activeConversation.value?.workspace ?: return GitHubPushResult(false, "Workspace kosong")
    val files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
    return gitHubClient.pushWorkspace(
        token = settings.value.githubToken,
        owner = owner,
        repo = repo,
        branch = branch,
        commitMessage = commitMessage,
        files = files,
        deletedPaths = ws.deletedPaths,
        includeWorkflows = includeWorkflows,
        createBranch = createBranch,
    )
}

internal suspend fun StudioViewModel.commitLocalWorkspaceSnapshotImpl(message: String): Result<LocalGitCommitInfo> {
    val conv = activeConversation.value ?: return Result.failure(IllegalStateException("Belum ada sesi aktif"))
    val ws = conv.workspace ?: return Result.failure(IllegalStateException("Workspace masih kosong"))
    return WorkspaceGitEngine.commitWorkspaceSnapshot(
        filesDir = getApplication<Application>().filesDir,
        conversationId = conv.id,
        files = ws.files,
        commitMessage = message,
    )
}

internal suspend fun StudioViewModel.loadLocalGitHistoryImpl(): List<LocalGitCommitInfo> {
    val convId = activeConversationId.value ?: return emptyList()
    return WorkspaceGitEngine.getCommitHistory(
        filesDir = getApplication<Application>().filesDir,
        conversationId = convId,
    )
}

internal suspend fun StudioViewModel.loadLocalGitCommitDiffImpl(commitId: String): List<UnifiedFileDiff> {
    val convId = activeConversationId.value ?: return emptyList()
    return WorkspaceGitEngine.getCommitUnifiedDiffs(
        filesDir = getApplication<Application>().filesDir,
        conversationId = convId,
        commitId = commitId,
    )
}

internal suspend fun StudioViewModel.restoreLocalGitCommitImpl(commitId: String): Result<Int> {
    val conv = activeConversation.value ?: return Result.failure(IllegalStateException("Belum ada sesi aktif"))
    val res = WorkspaceGitEngine.loadFilesAtCommit(
        filesDir = getApplication<Application>().filesDir,
        conversationId = conv.id,
        commitId = commitId,
    )
    return res.mapCatching { filesMap ->
        if (filesMap.isEmpty()) error("Snapshot commit kosong")
        var ws = WorkspaceEngine.createEmptyWorkspace()
        ws = ws.copy(
            projectId = conv.workspace?.projectId ?: ws.projectId,
            plan = conv.workspace?.plan,
            daytonaSandboxId = conv.workspace?.daytonaSandboxId,
            daytonaPreviewUrl = conv.workspace?.daytonaPreviewUrl,
            selectedPort = conv.workspace?.selectedPort ?: 5173,
        )
        filesMap.forEach { (p, content) ->
            ws = WorkspaceEngine.upsertWorkspaceFile(ws, p, content)
        }
        repository.saveConversation(conv.copy(workspace = ws, updatedAt = System.currentTimeMillis()))
        showToast("Workspace dipulihkan ke snapshot ${commitId.take(7)} (${filesMap.size} file)")
        filesMap.size
    }
}

internal fun StudioViewModel.updateConversationContextConfigImpl(config: ConversationContextConfig) {
    val conv = activeConversation.value ?: return
    viewModelScope.launch {
        repository.saveConversation(conv.copy(contextConfig = config))
        showToast("Konfigurasi memori sesi disimpan")
    }
}

internal fun StudioViewModel.compactActiveContextWithAiImpl(keepRecentCount: Int) {
    val conv = activeConversation.value ?: return
    if (_contextCompacting.value) return
    val splitIdx = max(0, conv.messages.size - keepRecentCount)
    if (splitIdx <= 0) {
        showToast("Belum cukup pesan lama untuk dirangkum")
        return
    }
    _contextCompacting.value = true
    viewModelScope.launch {
        val res = geminiEngine.compactContextIncremental(
            messagesToCompact = conv.messages.take(splitIdx),
            existingSummary = conv.compactedContext?.summaryPrefix,
            model = conv.model,
            rawApiKeys = settings.value.apiKey,
            geminiBaseUrl = settings.value.geminiBaseUrl,
            onProgress = { _contextCompactProgress.value = it },
        )
        _contextCompacting.value = false
        _contextCompactProgress.value = ""
        res.onSuccess { summary ->
            repository.saveConversation(
                conv.copy(
                    compactedContext = CompactedContextState(
                        mode = "ai-summary",
                        summaryPrefix = summary,
                        keepRecentCount = keepRecentCount,
                        archivedCount = splitIdx,
                        estimatedTokens = StudioFormatUtils.estimateTokens(summary),
                    )
                )
            )
            showToast("Konteks berhasil dipadatkan")
        }.onFailure { err ->
            showToast(err.message ?: "Gagal meringkas konteks")
        }
    }
}

internal fun StudioViewModel.resetCompactedContextImpl() {
    val conv = activeConversation.value ?: return
    viewModelScope.launch {
        repository.saveConversation(conv.copy(compactedContext = null))
        showToast("Ringkasan memori dihapus (mode riwayat penuh)")
    }
}

internal fun StudioViewModel.createImportedConversationImpl(parsed: ParsedImportResult) {
    if (!parsed.ok || parsed.messages.isEmpty()) return
    val now = System.currentTimeMillis()
    val conv = Conversation(
        id = StudioFormatUtils.generateId(),
        title = parsed.title ?: "Imported Session",
        model = parsed.model ?: activeModelId.value,
        importedSource = parsed.sourceLabel,
        sessionSystemInstruction = parsed.sessionSystemInstruction,
        messages = parsed.messages,
        createdAt = now,
        updatedAt = now,
    )
    viewModelScope.launch {
        repository.saveConversation(conv)
        settingsStore.saveActiveConversationId(conv.id)
        showToast("Sesi diimpor (${parsed.messages.size} pesan)")
    }
}

internal fun StudioViewModel.exportActiveConversationMarkdownImpl(): String {
    val conv = activeConversation.value ?: return ""
    return buildString {
        appendLine("# ${conv.title}")
        appendLine("Model: ${conv.model}")
        appendLine()
        conv.messages.forEach { m ->
            appendLine(if (m.role == "user") "## User" else "## Assistant")
            appendLine(m.content)
            appendLine()
        }
    }
}

internal fun StudioViewModel.exportActiveConversationJsonImpl(): String {
    val conv = activeConversation.value ?: return "{}"
    return repository.json.encodeToString(conv)
}

internal suspend fun StudioViewModel.importFullBackupJsonImpl(rawJson: String): Result<Int> {
    return runCatching {
        val (convs, restoredSettings) = repository.importBackupJson(rawJson)
        if (restoredSettings != null) {
            settingsStore.saveSettings(restoredSettings)
        }
        convs.size
    }
}
