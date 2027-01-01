package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.CompactedContextState
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ConversationContextConfig
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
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
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import com.adamstudio.workspace.ui.viewmodel.mergeRestoredSettingsPreservingSecrets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlin.math.max

/**
 * Coordinates GitHub repository connections/cloning/push, local JGit workspace snapshots,
 * AI context compaction, conversation import/export, and full backup restore.
 */
internal class GitAndContextCoordinator(
    private val host: StudioCoordinatorHost,
    private val daytonaState: DaytonaSessionStateHolder,
    private val gitHubClient: GitHubClient,
    private val daytonaClient: DaytonaClient,
    private val geminiEngine: GeminiEngine,
    private val inspectDaytonaVm: (silent: Boolean, targetConversationId: String?) -> Unit,
) {
    private val _contextCompacting = MutableStateFlow(false)
    val contextCompacting: StateFlow<Boolean> = _contextCompacting.asStateFlow()

    private val _contextCompactProgress = MutableStateFlow("")
    val contextCompactProgress: StateFlow<String> = _contextCompactProgress.asStateFlow()

    fun syncForActiveSession(sessionKey: String) {
        val compactProgress = host.sessionRegistry.contextCompactProgressByConv[sessionKey]
        _contextCompacting.value = compactProgress != null
        _contextCompactProgress.value = compactProgress.orEmpty()
    }

    private fun setContextCompactingFor(sessionKey: String, compacting: Boolean, progress: String = "") {
        host.sessionRegistry.setContextCompacting(sessionKey, compacting, progress)
        if (sessionKey == host.currentSessionKey()) {
            _contextCompacting.value = compacting
            _contextCompactProgress.value = if (compacting) progress else ""
        }
    }

    suspend fun connectGitHubRepo(owner: String, repo: String, branch: String?): Result<GitHubProjectContext> {
        val originKey = host.currentSessionKey()
        val startConv = host.activeConversation.value?.takeIf { it.id == originKey }
        val originComposer = host.sessionRegistry.getComposerState(originKey)
        val res = gitHubClient.getRepoTree(owner, repo, branch, host.settings.value.githubToken)
        res.onSuccess { ctx ->
            val prevGh = startConv?.githubProject
            val targetConv = if (startConv != null) {
                host.updateConversationById(startConv.id, fallback = startConv) { latest ->
                    latest.copy(githubProject = ctx, updatedAt = System.currentTimeMillis())
                } ?: startConv.copy(githubProject = ctx)
            } else {
                val created = Conversation(
                    id = StudioFormatUtils.generateId(),
                    title = "${ctx.owner}/${ctx.repo}",
                    model = host.activeModelId.value,
                    personaId = host.settings.value.activePersonaId,
                    builderMode = originComposer.builderMode,
                    workspace = if (originComposer.builderMode.usesEmergentHarness) WorkspaceEngine.createEmptyWorkspace() else null,
                    githubProject = ctx,
                    updatedAt = System.currentTimeMillis(),
                )
                host.repository.saveConversation(created)
                host.sessionRegistry.migrateSession(originKey, created.id)
                if (host.currentSessionKey() == originKey) {
                    host.markUserChangedSession()
                    host.sessionRegistry.selectConversation(created.id)
                    host.syncActiveSessionUiState()
                    host.settingsStore.saveActiveConversationId(created.id)
                }
                created
            }

            val repoChanged = prevGh?.owner != ctx.owner || prevGh.repo != ctx.repo || prevGh.branch != ctx.branch
            if (targetConv.builderMode.usesEmergentHarness && (repoChanged || targetConv.workspace?.files.isNullOrEmpty())) {
                cloneGitHubRepoIntoEmergentWorkspace(targetConvIdOverride = targetConv.id, openWorkspaceSheet = false)
            }
        }
        return res
    }

    fun pinGitHubFilesToContext(paths: List<String>) {
        val conv = host.activeConversation.value ?: return
        val gh = conv.githubProject ?: return
        val targetConvId = conv.id
        host.scope.launch {
            val fetched = gitHubClient.readFiles(gh.owner, gh.repo, gh.branch, paths, host.settings.value.githubToken)
            host.updateConversationById(targetConvId, fallback = conv) { latest ->
                val curGh = latest.githubProject ?: gh
                val merged = (curGh.pinnedFiles.filterNot { existing -> fetched.any { it.path == existing.path } } + fetched).take(16)
                latest.copy(githubProject = curGh.copy(pinnedFiles = merged))
            }
            host.showToast("${fetched.size} file disematkan ke konteks AI")
        }
    }

    fun cloneGitHubRepoIntoEmergentWorkspace(targetConvIdOverride: String? = null, openWorkspaceSheet: Boolean = true) {
        val conv = if (targetConvIdOverride != null) {
            host.conversations.value.find { it.id == targetConvIdOverride } ?: host.activeConversation.value
        } else {
            host.activeConversation.value
        } ?: return
        val targetConvId = conv.id
        host.scope.launch {
            awaitDaytonaIdle(targetConvId)
            val latestConv = host.conversations.value.find { it.id == targetConvId } ?: conv
            val gh = latestConv.githubProject ?: return@launch
            val wsSnapshot = latestConv.workspace ?: WorkspaceEngine.createEmptyWorkspace()
            val cfg = host.settings.value

            if (cfg.daytonaApiKey.isNotBlank() && !host.sessionRegistry.isDaytonaBusy(targetConvId)) {
                if (tryDirectVmClone(targetConvId, latestConv, gh, wsSnapshot, cfg, openWorkspaceSheet)) {
                    return@launch
                }
            }
            cloneViaZipballAndSyncToVm(targetConvId, latestConv, gh, cfg, openWorkspaceSheet)
        }
    }

    private suspend fun awaitDaytonaIdle(convId: String) {
        if (!host.sessionRegistry.isDaytonaBusy(convId)) return
        repeat(40) {
            if (!host.sessionRegistry.isDaytonaBusy(convId)) return
            delay(500)
        }
    }

    private suspend fun tryDirectVmClone(
        targetConvId: String,
        conv: Conversation,
        gh: GitHubProjectContext,
        wsSnapshot: VirtualWorkspace,
        cfg: AppSettings,
        openWorkspaceSheet: Boolean,
    ): Boolean {
        host.showToast("Meng-clone ${gh.owner}/${gh.repo} langsung di Daytona VM…")
        if (openWorkspaceSheet) host.setWorkspaceSheetOpenFor(targetConvId, true)
        daytonaState.setDaytonaBusyFor(targetConvId, true, "Clone ${gh.owner}/${gh.repo} di Daytona VM…")
        val entryId = StudioFormatUtils.generateId()
        val started = System.currentTimeMillis()
        daytonaState.appendTerminalEntry(
            TerminalEntry(
                id = entryId,
                kind = "running",
                command = "git clone ${gh.owner}/${gh.repo} (${gh.branch})",
                output = "Menyiapkan sandbox Daytona & menjalankan git clone di ~/adam-app…",
                cwd = "~/adam-app",
            ),
            convId = targetConvId,
        )
        val vmCloneOut = try {
            daytonaClient.cloneGitHubIntoSandbox(
                sandboxId = wsSnapshot.daytonaSandboxId,
                projectId = wsSnapshot.projectId.orEmpty(),
                owner = gh.owner,
                repo = gh.repo,
                branch = gh.branch,
                githubToken = cfg.githubToken,
                maxWorkspaceFiles = 1500,
                apiKey = cfg.daytonaApiKey,
                apiUrl = cfg.daytonaApiUrl,
            )
        } finally {
            daytonaState.setDaytonaBusyFor(targetConvId, false)
        }
        val duration = System.currentTimeMillis() - started
        if (vmCloneOut.ok && vmCloneOut.files.isNotEmpty()) {
            withContext(Dispatchers.Default) {
                host.updateConversationById(targetConvId, fallback = conv) { latest ->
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
                        builderMode = if (latest.builderMode.usesEmergentHarness) latest.builderMode else BuilderMode.EMERGENT,
                        workspace = mergedWs,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
            }
            daytonaState.updateTerminalEntry(targetConvId, entryId) { entry ->
                entry.copy(
                    kind = "success",
                    output = "Daytona VM ${vmCloneOut.sandboxId} clone selesai: ${vmCloneOut.files.size}/${vmCloneOut.totalFiles} file siap di VM & Emergent IDE.",
                    durationMs = duration,
                    exitCode = 0,
                )
            }
            host.showToast("${vmCloneOut.files.size} file tersinkron di Daytona VM & IDE!")
            inspectDaytonaVm(true, targetConvId)
            return true
        }
        daytonaState.updateTerminalEntry(targetConvId, entryId) { entry ->
            entry.copy(
                kind = "info",
                output = "Clone langsung di VM gagal (${vmCloneOut.message ?: "error"}); mencoba fallback zipball GitHub…",
                durationMs = duration,
            )
        }
        return false
    }

    private suspend fun cloneViaZipballAndSyncToVm(
        targetConvId: String,
        conv: Conversation,
        gh: GitHubProjectContext,
        cfg: AppSettings,
        openWorkspaceSheet: Boolean,
    ) {
        host.showToast("Mengklon ${gh.owner}/${gh.repo} ke Workspace…")
        val res = gitHubClient.cloneRepoFiles(gh.owner, gh.repo, gh.branch, cfg.githubToken, maxFiles = 1500)
        res.onSuccess { files ->
            var previousVmPaths: List<String> = emptyList()
            val savedConv = withContext(Dispatchers.Default) {
                host.updateConversationById(targetConvId, fallback = conv) { latest ->
                    val oldWs = latest.workspace
                    if (oldWs != null) {
                        previousVmPaths = (oldWs.vmFileTree + oldWs.files.keys).distinct()
                        oldWs.daytonaSandboxId?.takeIf { it.isNotBlank() }?.let { daytonaClient.syncedFileHashes.remove(it) }
                    }
                    val mergedWs = WorkspaceEngine.mergeWorkspaceFiles(oldWs, files, clearDeletedPaths = true, replaceProjectFiles = true)
                        .copy(vmBacked = false)
                    latest.copy(
                        builderMode = if (latest.builderMode.usesEmergentHarness) latest.builderMode else BuilderMode.EMERGENT,
                        workspace = mergedWs,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
            } ?: return@onSuccess

            var currentConv = savedConv
            val ws = currentConv.workspace ?: WorkspaceEngine.createEmptyWorkspace()
            if (openWorkspaceSheet) host.setWorkspaceSheetOpenFor(targetConvId, true)

            val repoNote = if (gh.totalFiles > files.size) "${files.size}/${gh.totalFiles} file siap di Emergent IDE" else "${files.size} file siap di Emergent IDE"
            if (cfg.daytonaApiKey.isBlank()) {
                host.showToast("$repoNote (isi DAYTONA_API_KEY untuk auto-VM)")
                return@onSuccess
            }
            awaitDaytonaIdle(targetConvId)
            if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
                host.showToast("$repoNote (VM sesi ini masih sibuk — klik Sync setelah proses selesai)")
                return@onSuccess
            }

            daytonaState.setDaytonaBusyFor(targetConvId, true, "Menyiapkan & Sync Daytona VM (daytona-large)…")
            val entryId = StudioFormatUtils.generateId()
            val started = System.currentTimeMillis()
            daytonaState.appendTerminalEntry(
                TerminalEntry(
                    id = entryId,
                    kind = "running",
                    command = "daytona provision & sync (${gh.owner}/${gh.repo})",
                    output = "Membuat / menyambungkan sandbox Daytona (daytona-large)…",
                    cwd = "~/adam-app",
                ),
                convId = targetConvId,
            )
            var provisionedSandboxId: String? = ws.daytonaSandboxId
            val vmRes = try {
                runCatching {
                    val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                    provisionedSandboxId = sbId
                    val midConv = host.updateConversationById(targetConvId, fallback = currentConv) { latest ->
                        val baseWs = latest.workspace ?: ws
                        latest.copy(
                            workspace = baseWs.copy(daytonaSandboxId = sbId, vmBacked = baseWs.vmBacked && baseWs.daytonaSandboxId == sbId),
                            updatedAt = System.currentTimeMillis(),
                        )
                    } ?: currentConv
                    currentConv = midConv
                    val midWs = midConv.workspace ?: ws

                    daytonaState.updateTerminalEntry(targetConvId, entryId) { it.copy(output = "Sandbox $sbId aktif. Menyinkronkan ${files.size} file ke VM…") }
                    val runnableFiles = withContext(Dispatchers.Default) {
                        WorkspaceEngine.scaffoldRunnableProjectFiles(midWs.files, midWs.plan?.title ?: gh.repo, port = midWs.selectedPort)
                    }
                    val runnablePathSet = runnableFiles.map { it.first.replace('\\', '/').trimStart('/') }.toSet()
                    val staleVmDeletes = previousVmPaths.map { it.replace('\\', '/').trimStart('/') }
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
                    if (!criticalOk) throw IllegalStateException(criticalNote)
                    val (allPaths, _) = runCatching {
                        daytonaClient.listTree(sbId, tb, apiKey = cfg.daytonaApiKey, apiUrl = cfg.daytonaApiUrl)
                    }.getOrDefault(runnableFiles.map { it.first } to tb)

                    host.updateConversationById(targetConvId, fallback = currentConv) { latest ->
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
                daytonaState.setDaytonaBusyFor(targetConvId, false)
            }
            val duration = System.currentTimeMillis() - started
            vmRes.onSuccess { (sbId, syncedCount) ->
                daytonaState.updateTerminalEntry(targetConvId, entryId) { entry ->
                    entry.copy(
                        kind = "success",
                        output = "Daytona VM $sbId (daytona-large) aktif & $syncedCount file tersinkron. Siap Run in Daytona atau Sandbox lokal.",
                        durationMs = duration,
                        exitCode = 0,
                    )
                }
                host.showToast("$repoNote • Daytona VM siap!")
                inspectDaytonaVm(true, targetConvId)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                provisionedSandboxId?.let { daytonaClient.syncedFileHashes.remove(it) }
                host.updateConversationById(targetConvId, fallback = currentConv) { latest ->
                    val baseWs = latest.workspace ?: ws
                    latest.copy(
                        workspace = baseWs.copy(daytonaSandboxId = provisionedSandboxId ?: baseWs.daytonaSandboxId, vmBacked = false),
                        updatedAt = System.currentTimeMillis(),
                    )
                }
                val note = err.message ?: "Gagal menyiapkan Daytona VM"
                daytonaState.updateTerminalEntry(targetConvId, entryId) { entry ->
                    entry.copy(
                        kind = "error",
                        output = "File tersimpan di IDE lokal, namun sync VM gagal${provisionedSandboxId?.let { " (VM: $it)" } ?: ""}: $note",
                        durationMs = duration,
                        exitCode = 1,
                    )
                }
                host.showToast("$repoNote • VM: $note")
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                feature = com.adamstudio.workspace.data.model.TrackerFeature.GIT,
                event = "github_clone_fail",
                message = err.message ?: "Gagal klon repo GitHub",
                throwable = err,
            )
            host.showToast(err.message ?: "Gagal klon repo")
        }
    }

    fun disconnectGitHubRepo() {
        val conv = host.activeConversation.value ?: return
        host.scope.launch {
            host.updateConversationById(conv.id, fallback = conv) { latest -> latest.copy(githubProject = null) }
            host.showToast("Repository GitHub dilepas dari sesi ini")
        }
    }

    suspend fun analyzeGitHubPushDiff(owner: String, repo: String, branch: String, includeWorkflows: Boolean, createBranch: Boolean): Result<GitHubDiffSummary> {
        val ws = host.activeConversation.value?.workspace ?: return Result.failure(IllegalStateException("Workspace kosong"))
        val files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
        return gitHubClient.analyzeWorkspaceDiff(host.settings.value.githubToken, owner, repo, branch, files, ws.deletedPaths, includeWorkflows, createBranch)
    }

    suspend fun generateAiCommitMessage(diff: GitHubDiffSummary, detailMode: Boolean): Result<String> =
        geminiEngine.generateCommitMessage(
            owner = diff.owner,
            repo = diff.repo,
            branch = diff.targetBranch,
            addedPaths = diff.addedPaths,
            modifiedPaths = diff.modifiedPaths,
            deletedPaths = diff.deletedPaths,
            detailMode = detailMode,
            rawApiKeys = host.settings.value.apiKey,
            model = host.activeConversation.value?.model ?: host.activeModelId.value,
            geminiBaseUrl = host.settings.value.geminiBaseUrl,
        )

    suspend fun executeGitHubPush(owner: String, repo: String, branch: String, commitMessage: String, includeWorkflows: Boolean, createBranch: Boolean): GitHubPushResult {
        val conv = host.activeConversation.value ?: return GitHubPushResult(false, "Belum ada sesi aktif")
        val ws = conv.workspace ?: return GitHubPushResult(false, "Workspace kosong")
        val files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
        val result = gitHubClient.pushWorkspace(host.settings.value.githubToken, owner, repo, branch, commitMessage, files, ws.deletedPaths, includeWorkflows, createBranch)
        if (result.ok && !result.commitSha.isNullOrBlank()) {
            val targetBranch = result.branch?.takeIf { it.isNotBlank() } ?: branch.ifBlank { "main" }
            val now = System.currentTimeMillis()
            host.updateConversationById(conv.id, fallback = conv) { latest ->
                val existingGh = latest.githubProject
                val sameRepo = existingGh != null && existingGh.owner.equals(owner, true) && existingGh.repo.equals(repo, true)
                val nextGh = if (sameRepo) {
                    existingGh.copy(branch = targetBranch, commitSha = result.commitSha, lastSyncedAt = now)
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

    suspend fun commitLocalWorkspaceSnapshot(message: String): Result<LocalGitCommitInfo> {
        val conv = host.activeConversation.value ?: return Result.failure(IllegalStateException("Belum ada sesi aktif"))
        val ws = conv.workspace ?: return Result.failure(IllegalStateException("Workspace masih kosong"))
        return WorkspaceGitEngine.commitWorkspaceSnapshot(host.application.filesDir, conv.id, ws.files, message)
    }

    suspend fun loadLocalGitHistory(): List<LocalGitCommitInfo> {
        val convId = host.activeConversationId.value ?: return emptyList()
        return WorkspaceGitEngine.getCommitHistory(host.application.filesDir, convId)
    }

    suspend fun loadLocalGitCommitDiff(commitId: String): List<UnifiedFileDiff> {
        val convId = host.activeConversationId.value ?: return emptyList()
        return WorkspaceGitEngine.getCommitUnifiedDiffs(host.application.filesDir, convId, commitId)
    }

    suspend fun restoreLocalGitCommit(commitId: String): Result<Int> {
        val conv = host.activeConversation.value ?: return Result.failure(IllegalStateException("Belum ada sesi aktif"))
        val targetConvId = conv.id
        return WorkspaceGitEngine.loadFilesAtCommit(host.application.filesDir, targetConvId, commitId).mapCatching { filesMap ->
            if (filesMap.isEmpty()) error("Snapshot commit kosong")
            host.updateConversationById(targetConvId, fallback = conv) { latest ->
                val currentWs = latest.workspace ?: conv.workspace
                val prevPaths = buildSet {
                    currentWs?.files?.keys?.forEach { add(WorkspaceEngine.normalizeWorkspacePath(it)) }
                    currentWs?.vmFileTree?.forEach { add(WorkspaceEngine.normalizeWorkspacePath(it)) }
                }.filter { it.isNotBlank() }.toSet()
                val normalizedEntries = filesMap.entries.map { (p, c) -> WorkspaceEngine.normalizeWorkspacePath(p) to c }.filter { (p, _) -> p.isNotBlank() }
                val restoredPaths = normalizedEntries.map { it.first }.toSet()
                val removedPaths = (prevPaths - restoredPaths).sorted()
                val isVm = (currentWs?.vmBacked == true) || !currentWs?.daytonaSandboxId.isNullOrBlank() || !currentWs?.vmFileTree.isNullOrEmpty()
                val mergedDeleted = if (isVm) {
                    (currentWs.deletedPaths.map { WorkspaceEngine.normalizeWorkspacePath(it) }.filter { it.isNotBlank() && it !in restoredPaths } + removedPaths).distinct()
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
                if (isVm) ws = ws.copy(vmTotalFiles = ws.vmFileTree.size)
                latest.copy(workspace = ws, updatedAt = System.currentTimeMillis())
            }
            host.showToast("Workspace dipulihkan ke snapshot ${commitId.take(7)} (${filesMap.size} file)")
            filesMap.size
        }
    }

    fun updateConversationContextConfig(config: ConversationContextConfig) {
        val conv = host.activeConversation.value ?: return
        host.scope.launch {
            host.updateConversationById(conv.id, fallback = conv) { latest -> latest.copy(contextConfig = config) }
            host.showToast("Konfigurasi memori sesi disimpan")
        }
    }

    fun compactActiveContextWithAi(keepRecentCount: Int) {
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        if (host.sessionRegistry.isContextCompacting(targetConvId)) return
        val splitIdx = max(0, conv.messages.size - keepRecentCount)
        if (splitIdx <= 0) {
            host.showToast("Belum cukup pesan lama untuk dirangkum")
            return
        }
        setContextCompactingFor(targetConvId, true, "Memadatkan konteks sesi…")
        host.scope.launch {
            try {
                val cfg = host.settings.value
                val compactionModel = ModelCatalog.resolveTieredModel(
                    primaryModel = conv.model,
                    task = ModelCatalog.HarnessModelTask.CONTEXT_COMPACTION,
                    geminiBaseUrl = cfg.geminiBaseUrl,
                    enableTieredRouting = cfg.enableTieredModelRouting,
                    fastModelOverride = cfg.tieredFastModel,
                    reviewModelOverride = cfg.tieredWorkerModel,
                    fallbackModel = cfg.fallbackModel,
                )
                geminiEngine.compactContextIncremental(
                    messagesToCompact = conv.messages.take(splitIdx),
                    existingSummary = conv.compactedContext?.summaryPrefix,
                    model = compactionModel,
                    rawApiKeys = cfg.apiKey,
                    geminiBaseUrl = cfg.geminiBaseUrl,
                    onProgress = { p -> if (host.sessionRegistry.isContextCompacting(targetConvId)) setContextCompactingFor(targetConvId, true, p) },
                ).onSuccess { summary ->
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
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
                    host.showToast("Konteks berhasil dipadatkan")
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    host.showToast(err.message ?: "Gagal meringkas konteks")
                }
            } finally {
                setContextCompactingFor(targetConvId, false)
            }
        }
    }

    fun resetCompactedContext() {
        val conv = host.activeConversation.value ?: return
        host.scope.launch {
            host.updateConversationById(conv.id, fallback = conv) { latest -> latest.copy(compactedContext = null) }
            host.showToast("Ringkasan memori dihapus (mode riwayat penuh)")
        }
    }

    fun createImportedConversation(parsed: ParsedImportResult) {
        if (!parsed.ok || parsed.messages.isEmpty()) return
        host.cancelRecording()
        host.markUserChangedSession()
        val now = System.currentTimeMillis()
        val conv = Conversation(
            id = StudioFormatUtils.generateId(),
            title = parsed.title ?: "Imported Session",
            model = parsed.model ?: host.activeModelId.value,
            importedSource = parsed.sourceLabel,
            sessionSystemInstruction = parsed.sessionSystemInstruction,
            messages = parsed.messages,
            createdAt = now,
            updatedAt = now,
        )
        host.sessionRegistry.selectConversation(conv.id)
        host.syncActiveSessionUiState()
        host.scope.launch {
            host.repository.saveConversation(StudioRepository.sanitizeImportedConversation(conv))
            host.settingsStore.saveActiveConversationId(conv.id)
            host.showToast("Sesi diimpor (${parsed.messages.size} pesan)")
        }
    }

    fun exportActiveConversationMarkdown(): String {
        val conv = host.activeConversation.value ?: return ""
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

    fun exportActiveConversationJson(): String {
        val conv = host.activeConversation.value ?: return "{}"
        val sanitized = conv.copy(workspace = conv.workspace?.copy(daytonaPreviewToken = null))
        return host.repository.json.encodeToString(sanitized)
    }

    suspend fun importFullBackupJson(rawJson: String): Result<Int> = runCatching {
        val (convs, restoredSettings) = host.repository.importBackupJson(rawJson)
        if (restoredSettings != null) {
            val merged = mergeRestoredSettingsPreservingSecrets(restoredSettings, host.settings.value)
            host.settingsStore.saveSettings(merged)
        }
        convs.size
    }
}
