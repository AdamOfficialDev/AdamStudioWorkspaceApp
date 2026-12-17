package com.adamstudio.workspace.ui.viewmodel

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.CompactedContextState
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ConversationContextConfig
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.remote.GitHubDiffSummary
import com.adamstudio.workspace.data.remote.GitHubPushResult
import com.adamstudio.workspace.data.remote.detectWorkspaceTopology
import com.adamstudio.workspace.data.remote.ensureCriticalVmFilesSynced
import com.adamstudio.workspace.domain.LocalGitCommitInfo
import com.adamstudio.workspace.domain.ParsedImportResult
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.UnifiedFileDiff
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlin.math.max

internal suspend fun StudioViewModel.connectGitHubRepoImpl(
    owner: String,
    repo: String,
    branch: String?,
): Result<GitHubProjectContext> {
    val originKey = currentSessionKey()
    val startConv = activeConversation.value?.takeIf { it.id == originKey }
    val originComposer = sessionRegistry.getComposerState(originKey)
    val res = gitHubClient.getRepoTree(owner, repo, branch, settings.value.githubToken)
    res.onSuccess { ctx ->
        val prevGh = startConv?.githubProject
        val targetConv = if (startConv != null) {
            updateConversationById(startConv.id, fallback = startConv) { latest ->
                latest.copy(githubProject = ctx, updatedAt = System.currentTimeMillis())
            } ?: startConv.copy(githubProject = ctx)
        } else {
            val created = Conversation(
                id = StudioFormatUtils.generateId(),
                title = "${ctx.owner}/${ctx.repo}",
                model = activeModelId.value,
                personaId = settings.value.activePersonaId,
                builderMode = originComposer.builderMode,
                workspace = if (originComposer.builderMode.usesEmergentHarness) WorkspaceEngine.createEmptyWorkspace() else null,
                githubProject = ctx,
                updatedAt = System.currentTimeMillis(),
            )
            repository.saveConversation(created)
            sessionRegistry.migrateSession(originKey, created.id)
            if (currentSessionKey() == originKey) {
                userChangedSessionSinceInit = true
                sessionRegistry.selectConversation(created.id)
                syncActiveSessionUiState()
                settingsStore.saveActiveConversationId(created.id)
            }
            created
        }

        val repoChanged = prevGh?.owner != ctx.owner || prevGh.repo != ctx.repo || prevGh.branch != ctx.branch
        if (targetConv.builderMode.usesEmergentHarness &&
            (repoChanged || targetConv.workspace?.files.isNullOrEmpty())
        ) {
            cloneGitHubRepoIntoEmergentWorkspaceImpl(
                targetConvIdOverride = targetConv.id,
                openWorkspaceSheet = false,
            )
        }
    }
    return res
}

internal fun StudioViewModel.pinGitHubFilesToContextImpl(paths: List<String>) {
    val conv = activeConversation.value ?: return
    val gh = conv.githubProject ?: return
    val targetConvId = conv.id
    viewModelScope.launch {
        val fetched = gitHubClient.readFiles(gh.owner, gh.repo, gh.branch, paths, settings.value.githubToken)
        updateConversationById(targetConvId, fallback = conv) { latest ->
            val curGh = latest.githubProject ?: gh
            val merged = (curGh.pinnedFiles.filterNot { existing -> fetched.any { it.path == existing.path } } + fetched).take(16)
            latest.copy(githubProject = curGh.copy(pinnedFiles = merged))
        }
        showToast("${fetched.size} file disematkan ke konteks AI")
    }
}

internal fun StudioViewModel.cloneGitHubRepoIntoEmergentWorkspaceImpl(
    targetConvIdOverride: String? = null,
    openWorkspaceSheet: Boolean = true,
) {
    val conv = if (targetConvIdOverride != null) {
        conversations.value.find { it.id == targetConvIdOverride } ?: activeConversation.value
    } else {
        activeConversation.value
    } ?: return
    val gh = conv.githubProject ?: return
    val targetConvId = conv.id
    viewModelScope.launch {
        if (sessionRegistry.isDaytonaBusy(targetConvId)) {
            repeat(40) {
                if (!sessionRegistry.isDaytonaBusy(targetConvId)) return@repeat
                delay(500)
            }
        }
        val latestBeforeClone = conversations.value.find { it.id == targetConvId } ?: conv
        val latestGh = latestBeforeClone.githubProject ?: gh
        val wsSnapshot = latestBeforeClone.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        val cfg = settings.value

        if (cfg.daytonaApiKey.isNotBlank() && !sessionRegistry.isDaytonaBusy(targetConvId)) {
            showToast("Meng-clone ${latestGh.owner}/${latestGh.repo} langsung di Daytona VM…")
            if (openWorkspaceSheet) {
                setWorkspaceSheetOpenFor(targetConvId, true)
            }
            setDaytonaBusyFor(targetConvId, true, "Clone ${latestGh.owner}/${latestGh.repo} di Daytona VM…")
            val entryId = StudioFormatUtils.generateId()
            val started = System.currentTimeMillis()
            appendTerminalEntry(
                TerminalEntry(
                    id = entryId,
                    kind = "running",
                    command = "git clone ${latestGh.owner}/${latestGh.repo} (${latestGh.branch})",
                    output = "Menyiapkan sandbox Daytona & menjalankan git clone di ~/adam-app…",
                    cwd = "~/adam-app",
                ),
                convId = targetConvId,
            )
            fun updateTerm(transform: (TerminalEntry) -> TerminalEntry) {
                val updated = (terminalEntriesByConv[targetConvId] ?: defaultTerminalWelcomeEntries()).map { entry ->
                    if (entry.id == entryId) transform(entry) else entry
                }
                terminalEntriesByConv[targetConvId] = updated
                if (targetConvId == currentSessionKey()) {
                    _terminalEntries.value = updated
                }
            }

            val vmCloneOut = try {
                daytonaClient.cloneGitHubIntoSandbox(
                    sandboxId = wsSnapshot.daytonaSandboxId,
                    projectId = wsSnapshot.projectId.orEmpty(),
                    owner = latestGh.owner,
                    repo = latestGh.repo,
                    branch = latestGh.branch,
                    githubToken = cfg.githubToken,
                    maxWorkspaceFiles = 1500,
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                )
            } finally {
                setDaytonaBusyFor(targetConvId, false)
            }
            val duration = System.currentTimeMillis() - started

            if (vmCloneOut.ok && vmCloneOut.files.isNotEmpty()) {
                withContext(Dispatchers.Default) {
                    updateConversationById(targetConvId, fallback = latestBeforeClone) { latest ->
                        val baseWs = (latest.workspace ?: wsSnapshot).copy(
                            daytonaSandboxId = vmCloneOut.sandboxId,
                            vmBacked = true,
                            vmTotalFiles = vmCloneOut.totalFiles,
                        )
                        val mergedWs = WorkspaceEngine.mergeWorkspaceFiles(
                            workspace = baseWs,
                            entries = vmCloneOut.files,
                            clearDeletedPaths = true,
                            replaceProjectFiles = true,
                        ).copy(
                            vmFileTree = vmCloneOut.allPaths.ifEmpty { vmCloneOut.files.map { it.first }.sorted() },
                            vmTotalFiles = vmCloneOut.totalFiles,
                        )
                        latest.copy(
                            builderMode = if (latest.builderMode == BuilderMode.REANIMATE) BuilderMode.REANIMATE else BuilderMode.EMERGENT,
                            workspace = mergedWs,
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                }
                updateTerm { entry ->
                    entry.copy(
                        kind = "success",
                        output = "Daytona VM ${vmCloneOut.sandboxId} clone selesai: ${vmCloneOut.files.size}/${vmCloneOut.totalFiles} file siap di VM & Emergent IDE.",
                        durationMs = duration,
                        exitCode = 0,
                    )
                }
                showToast("${vmCloneOut.files.size} file tersinkron di Daytona VM & IDE!")
                inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
                return@launch
            } else {
                updateTerm { entry ->
                    entry.copy(
                        kind = "info",
                        output = "Clone langsung di VM gagal (${vmCloneOut.message ?: "error"}); mencoba fallback zipball GitHub…",
                        durationMs = duration,
                    )
                }
            }
        }

        // Fallback (when DAYTONA_API_KEY is empty OR VM direct git clone failed): clone via GitHub zipball then sync to VM if available
        showToast("Mengklon ${latestGh.owner}/${latestGh.repo} ke Workspace…")
        val res = gitHubClient.cloneRepoFiles(
            owner = latestGh.owner,
            repo = latestGh.repo,
            branch = latestGh.branch,
            token = cfg.githubToken,
            maxFiles = 1500,
        )
        res.onSuccess { files ->
            var previousVmPaths: List<String> = emptyList()
            val savedConv = withContext(Dispatchers.Default) {
                updateConversationById(targetConvId, fallback = latestBeforeClone) { latest ->
                    val oldWs = latest.workspace
                    if (oldWs != null) {
                        previousVmPaths = (oldWs.vmFileTree + oldWs.files.keys).distinct()
                        oldWs.daytonaSandboxId?.takeIf { it.isNotBlank() }?.let { sbId ->
                            daytonaClient.syncedFileHashes.remove(sbId)
                        }
                    }
                    val mergedWs = WorkspaceEngine.mergeWorkspaceFiles(
                        workspace = oldWs,
                        entries = files,
                        clearDeletedPaths = true,
                        replaceProjectFiles = true,
                    ).copy(vmBacked = false)
                    latest.copy(
                        builderMode = if (latest.builderMode == BuilderMode.REANIMATE) BuilderMode.REANIMATE else BuilderMode.EMERGENT,
                        workspace = mergedWs,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
            } ?: return@onSuccess

            var currentConv = savedConv
            val ws = currentConv.workspace ?: WorkspaceEngine.createEmptyWorkspace()
            if (openWorkspaceSheet) {
                setWorkspaceSheetOpenFor(targetConvId, true)
            }

            val repoNote = if (latestGh.totalFiles > files.size) {
                "${files.size}/${latestGh.totalFiles} file siap di Emergent IDE"
            } else {
                "${files.size} file siap di Emergent IDE"
            }

            if (cfg.daytonaApiKey.isBlank()) {
                showToast("$repoNote (isi DAYTONA_API_KEY untuk auto-VM)")
                return@onSuccess
            }
            if (sessionRegistry.isDaytonaBusy(targetConvId)) {
                repeat(40) {
                    if (!sessionRegistry.isDaytonaBusy(targetConvId)) return@repeat
                    delay(500)
                }
            }
            if (sessionRegistry.isDaytonaBusy(targetConvId)) {
                showToast("$repoNote (VM sesi ini masih sibuk — klik Sync setelah proses selesai)")
                return@onSuccess
            }

            setDaytonaBusyFor(targetConvId, true, "Menyiapkan & Sync Daytona VM (daytona-large)…")
            val entryId = StudioFormatUtils.generateId()
            val started = System.currentTimeMillis()
            appendTerminalEntry(
                TerminalEntry(
                    id = entryId,
                    kind = "running",
                    command = "daytona provision & sync (${latestGh.owner}/${latestGh.repo})",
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
                if (targetConvId == currentSessionKey()) {
                    _terminalEntries.value = updated
                }
            }

            var provisionedSandboxId: String? = ws.daytonaSandboxId
            val vmRes = try {
                runCatching {
                    val sbId = daytonaClient.ensureSandbox(
                        sandboxId = ws.daytonaSandboxId,
                        projectId = ws.projectId.orEmpty(),
                        apiKey = cfg.daytonaApiKey,
                        apiUrl = cfg.daytonaApiUrl,
                    ).getOrThrow()
                    provisionedSandboxId = sbId

                    val midConv = updateConversationById(targetConvId, fallback = currentConv) { latest ->
                        val baseWs = latest.workspace ?: ws
                        latest.copy(
                            workspace = baseWs.copy(
                                daytonaSandboxId = sbId,
                                vmBacked = baseWs.vmBacked && baseWs.daytonaSandboxId == sbId,
                            ),
                            updatedAt = System.currentTimeMillis(),
                        )
                    } ?: currentConv
                    currentConv = midConv
                    val midWs = midConv.workspace ?: ws

                    updateTerm { it.copy(output = "Sandbox $sbId aktif. Menyinkronkan ${files.size} file ke VM…") }
                    val runnableFiles = withContext(Dispatchers.Default) {
                        WorkspaceEngine.scaffoldRunnableProjectFiles(
                            rawFiles = midWs.files,
                            projectTitle = midWs.plan?.title ?: latestGh.repo,
                            port = midWs.selectedPort,
                        )
                    }
                    val runnablePathSet = runnableFiles.map { it.first.replace('\\', '/').trimStart('/') }.toSet()
                    val staleVmDeletes = previousVmPaths
                        .map { it.replace('\\', '/').trimStart('/') }
                        .filter { p -> p.isNotBlank() && p !in runnablePathSet && !p.startsWith(".adam/") }
                        .distinct()
                    var tb = daytonaClient.resolveToolboxBaseUrl(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    tb = daytonaClient.syncFiles(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        files = runnableFiles,
                        deletedPaths = staleVmDeletes,
                        allowEmpty = staleVmDeletes.isNotEmpty(),
                        projectId = midWs.projectId.orEmpty(),
                        forceFull = true,
                        apiKey = cfg.daytonaApiKey,
                        apiUrl = cfg.daytonaApiUrl,
                    )
                    val spec = detectWorkspaceTopology(runnableFiles)
                    val (criticalOk, verifiedTb, criticalNote) = daytonaClient.ensureCriticalVmFilesSynced(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        spec = spec,
                        files = runnableFiles,
                        deletedPaths = staleVmDeletes,
                        projectId = midWs.projectId.orEmpty(),
                        apiKey = cfg.daytonaApiKey,
                        apiUrl = cfg.daytonaApiUrl,
                    )
                    tb = verifiedTb
                    if (!criticalOk) {
                        throw IllegalStateException(criticalNote)
                    }
                    val (allPaths, _) = runCatching {
                        daytonaClient.listTree(sbId, tb, apiKey = cfg.daytonaApiKey, apiUrl = cfg.daytonaApiUrl)
                    }.getOrDefault(runnableFiles.map { it.first } to tb)

                    updateConversationById(targetConvId, fallback = currentConv) { latest ->
                        val baseWs = latest.workspace ?: midWs
                        latest.copy(
                            workspace = baseWs.copy(
                                daytonaSandboxId = sbId,
                                vmBacked = true,
                                vmFileTree = allPaths.ifEmpty { runnableFiles.map { it.first }.sorted() },
                                vmTotalFiles = if (allPaths.isNotEmpty()) allPaths.size else runnableFiles.size,
                                deletedPaths = emptyList(),
                                updatedAt = System.currentTimeMillis(),
                            ),
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                    sbId to runnableFiles.size
                }
            } finally {
                setDaytonaBusyFor(targetConvId, false)
            }
            val duration = System.currentTimeMillis() - started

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
                inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                provisionedSandboxId?.let { daytonaClient.syncedFileHashes.remove(it) }
                updateConversationById(targetConvId, fallback = currentConv) { latest ->
                    val baseWs = latest.workspace ?: ws
                    latest.copy(
                        workspace = baseWs.copy(
                            daytonaSandboxId = provisionedSandboxId ?: baseWs.daytonaSandboxId,
                            vmBacked = false,
                        ),
                        updatedAt = System.currentTimeMillis(),
                    )
                }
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
            if (err is kotlinx.coroutines.CancellationException) throw err
            showToast(err.message ?: "Gagal klon repo")
        }
    }
}

internal fun StudioViewModel.disconnectGitHubRepoImpl() {
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    viewModelScope.launch {
        updateConversationById(targetConvId, fallback = conv) { latest ->
            latest.copy(githubProject = null)
        }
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
    val conv = activeConversation.value ?: return GitHubPushResult(false, "Belum ada sesi aktif")
    val ws = conv.workspace ?: return GitHubPushResult(false, "Workspace kosong")
    val files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
    val result = gitHubClient.pushWorkspace(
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
    if (result.ok && !result.commitSha.isNullOrBlank()) {
        val targetBranch = result.branch?.takeIf { it.isNotBlank() } ?: branch.ifBlank { "main" }
        val now = System.currentTimeMillis()
        updateConversationById(conv.id, fallback = conv) { latest ->
            val existingGh = latest.githubProject
            val sameRepo = existingGh != null &&
                existingGh.owner.equals(owner, ignoreCase = true) &&
                existingGh.repo.equals(repo, ignoreCase = true)
            val nextGh = if (sameRepo) {
                existingGh.copy(
                    branch = targetBranch,
                    commitSha = result.commitSha,
                    lastSyncedAt = now,
                )
            } else {
                GitHubProjectContext(
                    owner = owner,
                    repo = repo,
                    branch = targetBranch,
                    commitSha = result.commitSha,
                    isPrivate = existingGh?.isPrivate == true,
                    totalFiles = files.size,
                    treePaths = files.map { it.first },
                    pinnedFiles = emptyList(),
                    agenticToolsEnabled = true,
                    attachedAt = now,
                    lastSyncedAt = now,
                )
            }
            latest.copy(githubProject = nextGh, updatedAt = now)
        }
    }
    return result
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
    val targetConvId = conv.id
    val res = WorkspaceGitEngine.loadFilesAtCommit(
        filesDir = getApplication<Application>().filesDir,
        conversationId = targetConvId,
        commitId = commitId,
    )
    return res.mapCatching { filesMap ->
        if (filesMap.isEmpty()) error("Snapshot commit kosong")
        updateConversationById(targetConvId, fallback = conv) { latest ->
            val currentWs = latest.workspace ?: conv.workspace
            val prevPaths = buildSet {
                currentWs?.files?.keys?.forEach { add(WorkspaceEngine.normalizeWorkspacePath(it)) }
                currentWs?.vmFileTree?.forEach { add(WorkspaceEngine.normalizeWorkspacePath(it)) }
            }.filter { it.isNotBlank() }.toSet()
            val normalizedEntries = filesMap.entries
                .map { (p, content) -> WorkspaceEngine.normalizeWorkspacePath(p) to content }
                .filter { (p, _) -> p.isNotBlank() }
            val restoredPaths = normalizedEntries.map { it.first }.toSet()
            val removedPaths = (prevPaths - restoredPaths).sorted()
            val isVm = (currentWs?.vmBacked == true) ||
                !currentWs?.daytonaSandboxId.isNullOrBlank() ||
                !currentWs?.vmFileTree.isNullOrEmpty()
            val mergedDeleted = if (isVm) {
                (currentWs.deletedPaths
                    .map { WorkspaceEngine.normalizeWorkspacePath(it) }
                    .filter { it.isNotBlank() && it !in restoredPaths } + removedPaths)
                    .distinct()
            } else {
                emptyList()
            }

            var ws = WorkspaceEngine.createEmptyWorkspace().copy(
                projectId = currentWs?.projectId ?: WorkspaceEngine.generateWorkspaceProjectId(),
                plan = currentWs?.plan,
                lastBuildError = null,
                daytonaSandboxId = currentWs?.daytonaSandboxId,
                daytonaPreviewUrl = currentWs?.daytonaPreviewUrl,
                daytonaPreviewToken = currentWs?.daytonaPreviewToken,
                vmBacked = currentWs?.vmBacked ?: false,
                vmFileTree = if (isVm) restoredPaths.sorted() else emptyList(),
                vmTotalFiles = if (isVm) restoredPaths.size else 0,
                deletedPaths = mergedDeleted,
                selectedPort = currentWs?.selectedPort ?: 5173,
                deployNonce = currentWs?.deployNonce ?: 0,
            )
            ws = WorkspaceEngine.mergeWorkspaceFiles(ws, normalizedEntries)
            if (isVm) {
                ws = ws.copy(vmTotalFiles = ws.vmFileTree.size)
            }
            latest.copy(workspace = ws, updatedAt = System.currentTimeMillis())
        }
        showToast("Workspace dipulihkan ke snapshot ${commitId.take(7)} (${filesMap.size} file)")
        filesMap.size
    }
}

internal fun StudioViewModel.updateConversationContextConfigImpl(config: ConversationContextConfig) {
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    viewModelScope.launch {
        updateConversationById(targetConvId, fallback = conv) { latest ->
            latest.copy(contextConfig = config)
        }
        showToast("Konfigurasi memori sesi disimpan")
    }
}

internal fun StudioViewModel.compactActiveContextWithAiImpl(keepRecentCount: Int) {
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    if (sessionRegistry.isContextCompacting(targetConvId)) return
    val splitIdx = max(0, conv.messages.size - keepRecentCount)
    if (splitIdx <= 0) {
        showToast("Belum cukup pesan lama untuk dirangkum")
        return
    }
    setContextCompactingFor(targetConvId, true, "Memadatkan konteks sesi…")
    viewModelScope.launch {
        try {
            val cfg = settings.value
            val compactionModel = com.adamstudio.workspace.data.model.ModelCatalog.resolveTieredModel(
                primaryModel = conv.model,
                task = com.adamstudio.workspace.data.model.ModelCatalog.HarnessModelTask.CONTEXT_COMPACTION,
                geminiBaseUrl = cfg.geminiBaseUrl,
                enableTieredRouting = cfg.enableTieredModelRouting,
                fastModelOverride = cfg.tieredFastModel,
                reviewModelOverride = cfg.tieredWorkerModel,
                fallbackModel = cfg.fallbackModel,
            )
            val res = geminiEngine.compactContextIncremental(
                messagesToCompact = conv.messages.take(splitIdx),
                existingSummary = conv.compactedContext?.summaryPrefix,
                model = compactionModel,
                rawApiKeys = cfg.apiKey,
                geminiBaseUrl = cfg.geminiBaseUrl,
                onProgress = { progress ->
                    if (sessionRegistry.isContextCompacting(targetConvId)) {
                        setContextCompactingFor(targetConvId, true, progress)
                    }
                },
            )
            res.onSuccess { summary ->
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    latest.copy(
                        compactedContext = CompactedContextState(
                            mode = "ai-summary",
                            summaryPrefix = summary,
                            keepRecentCount = keepRecentCount,
                            archivedCount = splitIdx,
                            estimatedTokens = StudioFormatUtils.estimateTokens(summary),
                        ),
                        updatedAt = System.currentTimeMillis(),
                    )
                }
                showToast("Konteks berhasil dipadatkan")
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                showToast(err.message ?: "Gagal meringkas konteks")
            }
        } finally {
            setContextCompactingFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.resetCompactedContextImpl() {
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    viewModelScope.launch {
        updateConversationById(targetConvId, fallback = conv) { latest ->
            latest.copy(compactedContext = null)
        }
        showToast("Ringkasan memori dihapus (mode riwayat penuh)")
    }
}

internal fun StudioViewModel.createImportedConversationImpl(parsed: ParsedImportResult) {
    if (!parsed.ok || parsed.messages.isEmpty()) return
    cancelRecording()
    userChangedSessionSinceInit = true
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
    sessionRegistry.selectConversation(conv.id)
    syncActiveSessionUiState()
    viewModelScope.launch {
        repository.saveConversation(StudioRepository.sanitizeImportedConversation(conv))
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
    val sanitized = conv.copy(workspace = conv.workspace?.copy(daytonaPreviewToken = null))
    return repository.json.encodeToString(sanitized)
}

internal fun mergeRestoredSettingsPreservingSecrets(
    restored: AppSettings,
    current: AppSettings,
): AppSettings = restored.copy(
    apiKey = restored.apiKey.ifBlank { current.apiKey },
    githubToken = restored.githubToken.ifBlank { current.githubToken },
    daytonaApiKey = restored.daytonaApiKey.ifBlank { current.daytonaApiKey },
    cloudflareTunnelToken = restored.cloudflareTunnelToken.ifBlank { current.cloudflareTunnelToken },
)

internal suspend fun StudioViewModel.importFullBackupJsonImpl(rawJson: String): Result<Int> {
    return runCatching {
        val (convs, restoredSettings) = repository.importBackupJson(rawJson)
        if (restoredSettings != null) {
            val merged = mergeRestoredSettingsPreservingSecrets(restoredSettings, settings.value)
            settingsStore.saveSettings(merged)
        }
        convs.size
    }
}
