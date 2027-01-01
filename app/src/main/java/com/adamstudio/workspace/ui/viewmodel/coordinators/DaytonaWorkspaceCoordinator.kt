package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.audio.StudioTtsController
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.RemotionRenderArtifact
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.detectWorkspaceTopology
import com.adamstudio.workspace.data.remote.ensureCriticalVmFilesSynced
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.data.remote.isBinaryMediaDataUri
import com.adamstudio.workspace.data.remote.isReadOnlySandboxCommand
import com.adamstudio.workspace.data.remote.probeVideoInSandbox
import com.adamstudio.workspace.data.remote.renderRemotionVideoInSandbox
import com.adamstudio.workspace.data.remote.resolveSandboxHomeDir
import com.adamstudio.workspace.data.remote.transcribeVideoWithWhisperInSandbox
import com.adamstudio.workspace.domain.GeneratedRemotionAudio
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionCaptionCue
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import com.adamstudio.workspace.ui.viewmodel.computeVmConfirmedFilesForCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * Coordinates Daytona VM workspace synchronization, cloud shell command execution,
 * live preview deployment, Remotion rendering/audio synthesis, and debounced VM syncs.
 */
internal class DaytonaWorkspaceCoordinator(
    private val host: StudioCoordinatorHost,
    private val stateHolder: DaytonaSessionStateHolder,
    private val daytonaClient: DaytonaClient,
    private val geminiEngine: GeminiEngine,
    private val ttsController: StudioTtsController,
    private val isConversationStreaming: (String) -> Boolean,
    private val inspectDaytonaVm: (silent: Boolean, targetConversationId: String?) -> Unit,
) {
    private val debouncedVmSyncJobs = ConcurrentHashMap<String, Job>()

    fun clearTerminal(convId: String? = null) = stateHolder.clearTerminal(convId)

    fun selectWorkspacePort(port: Int) {
        if (port !in 1024..65535) return
        val conv = host.activeConversation.value ?: return
        val ws = conv.workspace ?: return
        if (ws.selectedPort == port) return
        host.scope.launch {
            host.updateConversationById(conv.id, fallback = conv) { latest ->
                val latestWs = latest.workspace ?: return@updateConversationById latest
                latest.copy(workspace = latestWs.copy(selectedPort = port))
            }
        }
    }

    fun runDaytonaCommand(command: String) {
        val clean = command.trim()
        val shellKey = host.currentSessionKey()
        if (clean.isEmpty() || host.sessionRegistry.isDaytonaBusy(shellKey)) return
        val activeCwd = stateHolder.getTerminalCwd(shellKey)

        if (clean == "clear" || clean == "cls") {
            stateHolder.clearTerminal(shellKey)
            return
        }

        val nextHist = stateHolder.recordCommandHistory(shellKey, clean)
        if (clean == "help" || clean == ":help") {
            stateHolder.appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "info",
                    command = clean,
                    cwd = activeCwd,
                    output = """
Adam Studio Cloud Shell — Perintah Lokal & VM:
  clear / cls         Bersihkan output terminal
  history             Tampilkan riwayat perintah sesi ini
  cd <folder>         Pindah direktori kerja persisten di VM
  npm run dev|build   Jalankan script package.json di VM
  ss -tlnp            Lihat port yang aktif di Daytona VM
  df -h && free -m    Cek penggunaan disk & RAM VM
  git status          Status repositori di workspace VM
""".trimIndent(),
                    exitCode = 0,
                ),
                convId = shellKey,
            )
            return
        }

        if (clean == "history") {
            val histOut = nextHist
                .mapIndexed { idx, cmd -> "${(idx + 1).toString().padStart(3, ' ')}  $cmd" }
                .joinToString("\n")
                .ifBlank { "(riwayat masih kosong)" }
            stateHolder.appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "info",
                    command = clean,
                    cwd = activeCwd,
                    output = histOut,
                    exitCode = 0,
                ),
                convId = shellKey,
            )
            return
        }

        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: WorkspaceEngine.createEmptyWorkspace()

        stateHolder.setDaytonaBusyFor(targetConvId, true, clean)
        val entryId = StudioFormatUtils.generateId()
        stateHolder.appendTerminalEntry(
            TerminalEntry(
                id = entryId,
                kind = "running",
                command = clean,
                output = "Menghubungkan ke Daytona VM…",
                cwd = activeCwd,
            ),
            convId = targetConvId,
        )
        host.scope.launch {
            val started = System.currentTimeMillis()
            try {
                val outRes = runCatching {
                    val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                    val latestSnapshot = host.updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: ws
                        if (latestWs.daytonaSandboxId != sbId) {
                            latest.copy(workspace = latestWs.copy(daytonaSandboxId = sbId))
                        } else {
                            latest
                        }
                    }
                    val currentWs = latestSnapshot?.workspace ?: ws
                    var tb = daytonaClient.resolveToolboxBaseUrl(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    val runnableFiles = if (currentWs.files.isNotEmpty()) {
                        WorkspaceEngine.scaffoldRunnableProjectFiles(currentWs.files, currentWs.plan?.title, port = currentWs.selectedPort)
                    } else {
                        emptyList()
                    }
                    if (runnableFiles.isNotEmpty() || currentWs.deletedPaths.isNotEmpty()) {
                        val (deltaFiles, delClean, _) = daytonaClient.computeDeltaSyncPlan(
                            sandboxId = sbId,
                            projectId = currentWs.projectId.orEmpty(),
                            files = runnableFiles,
                            deletedPaths = currentWs.deletedPaths,
                            forceFull = false,
                        )
                        if (deltaFiles.isNotEmpty() || delClean.isNotEmpty()) {
                            stateHolder.updateTerminalEntry(targetConvId, entryId, activeCwd) {
                                it.copy(output = "Menyinkronkan ${deltaFiles.size} perubahan ke VM…")
                            }
                        }
                        tb = daytonaClient.syncFiles(
                            sandboxId = sbId,
                            toolboxBaseUrl = tb,
                            files = runnableFiles,
                            deletedPaths = currentWs.deletedPaths,
                            allowEmpty = currentWs.deletedPaths.isNotEmpty(),
                            projectId = currentWs.projectId.orEmpty(),
                            forceFull = false,
                            apiKey = cfg.daytonaApiKey,
                            apiUrl = cfg.daytonaApiUrl,
                        )
                    }
                    stateHolder.updateTerminalEntry(targetConvId, entryId, activeCwd) {
                        it.copy(output = "Menjalankan perintah di VM…")
                    }
                    val (exec, nextCwd) = daytonaClient.execShellWithCwdStreaming(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        command = clean,
                        currentCwd = activeCwd,
                        apiKey = cfg.daytonaApiKey,
                        apiUrl = cfg.daytonaApiUrl,
                        onProgressOutput = { partial ->
                            stateHolder.updateTerminalEntry(targetConvId, entryId, activeCwd) { entry ->
                                entry.copy(
                                    output = partial.ifBlank { "Menjalankan perintah di VM…" },
                                    durationMs = System.currentTimeMillis() - started,
                                )
                            }
                        },
                    )
                    stateHolder.updateTerminalCwd(targetConvId, nextCwd)
                    var pulledCount = 0
                    var removedCount = 0
                    if (!isReadOnlySandboxCommand(clean)) {
                        val baseWsForPull = host.conversations.value.find { it.id == targetConvId }?.workspace ?: currentWs
                        val knownHashes = baseWsForPull.files.entries
                            .filter { (path, file) -> !isBinaryMediaDataUri(path, file.content) }
                            .associate { (path, file) ->
                                WorkspaceEngine.normalizeWorkspacePath(path) to daytonaClient.contentSha256Hex(file.content)
                            }
                        daytonaClient.pullTreeAndFiles(
                            sandboxId = sbId,
                            toolboxBaseUrl = exec.toolboxBaseUrl,
                            maxFiles = 500,
                            knownFileHashes = knownHashes,
                            apiKey = cfg.daytonaApiKey,
                            apiUrl = cfg.daytonaApiUrl,
                        ).onSuccess { (allPaths, pulledFiles) ->
                            host.updateConversationById(targetConvId, fallback = conv) { latest ->
                                var updatedWs = (latest.workspace ?: baseWsForPull).copy(
                                    daytonaSandboxId = sbId,
                                    vmBacked = true,
                                    deletedPaths = emptyList(),
                                )
                                if (allPaths.isNotEmpty()) {
                                    updatedWs = updatedWs.copy(
                                        vmFileTree = allPaths,
                                        vmTotalFiles = allPaths.size,
                                    )
                                }
                                if (exec.exitCode == 0 && allPaths.isNotEmpty() && allPaths.size < 1950) {
                                    val vmSet = allPaths.toSet()
                                    val toRemove = updatedWs.files.keys.filter { k ->
                                        k !in vmSet && !k.startsWith(".adam/") && k != "ADAM.md" && k != ".cursorrules"
                                    }
                                    if (toRemove.isNotEmpty()) {
                                        val nextMap = updatedWs.files.toMutableMap().apply {
                                            toRemove.forEach { remove(it) }
                                        }
                                        updatedWs = updatedWs.copy(files = nextMap)
                                        removedCount = toRemove.size
                                    }
                                }
                                for ((p, content) in pulledFiles) {
                                    val cleanPath = WorkspaceEngine.normalizeWorkspacePath(p)
                                    if (cleanPath.isNotBlank() && updatedWs.files[cleanPath]?.content != content) {
                                        updatedWs = WorkspaceEngine.upsertWorkspaceFile(updatedWs, cleanPath, content)
                                        daytonaClient.updateSyncedFileHash(sbId, updatedWs.projectId.orEmpty(), cleanPath, content)
                                        pulledCount += 1
                                    }
                                }
                                latest.copy(workspace = updatedWs)
                            }
                        }
                    } else {
                        host.updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: currentWs
                            latest.copy(
                                workspace = latestWs.copy(
                                    daytonaSandboxId = sbId,
                                    vmBacked = true,
                                    deletedPaths = emptyList(),
                                )
                            )
                        }
                    }
                    Triple(exec, activeCwd, Triple(nextCwd, pulledCount, removedCount))
                }
                val duration = System.currentTimeMillis() - started
                outRes.onSuccess { (exec, usedCwd, syncMeta) ->
                    val (nextCwd, pulledCount, removedCount) = syncMeta
                    val syncNote = buildList {
                        if (pulledCount > 0) add("+$pulledCount file di-pull ke IDE")
                        if (removedCount > 0) add("-$removedCount file dihapus di IDE")
                    }.joinToString(", ")
                    val baseBody = when {
                        exec.output.isNotBlank() && syncNote.isNotBlank() -> "${exec.output}\n[Sync VM -> IDE: $syncNote]"
                        exec.output.isNotBlank() -> exec.output
                        syncNote.isNotBlank() -> "[Sync VM -> IDE: $syncNote]"
                        usedCwd != nextCwd -> "Direktori kerja berpindah ke $nextCwd"
                        else -> "(selesai, exit ${exec.exitCode})"
                    }
                    val subfolderHint = if (
                        exec.exitCode != 0 &&
                        exec.output.contains("ENOENT", ignoreCase = true) &&
                        exec.output.contains("package.json", ignoreCase = true)
                    ) {
                        val detectedNodeDir = WorkspaceEngine.detectPrimaryNodeRootDir((host.activeConversation.value?.workspace ?: ws).files)
                        if (detectedNodeDir != null && detectedNodeDir != ".") {
                            "\n\n[Info] package.json ada di subfolder '$detectedNodeDir/'. Coba jalankan: cd $detectedNodeDir && $clean"
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                    val outBody = if (subfolderHint != null) "$baseBody$subfolderHint" else baseBody
                    stateHolder.updateTerminalEntry(targetConvId, entryId, activeCwd) { entry ->
                        entry.copy(
                            kind = if (exec.exitCode == 0) "success" else "error",
                            output = outBody,
                            durationMs = duration,
                            exitCode = exec.exitCode,
                            cwd = usedCwd,
                        )
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    stateHolder.updateTerminalEntry(targetConvId, entryId, activeCwd) { entry ->
                        entry.copy(
                            kind = "error",
                            output = err.message ?: "Daytona command error",
                            durationMs = duration,
                            exitCode = 1,
                            cwd = activeCwd,
                        )
                    }
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun syncFilesToDaytona() {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        if (ws.files.isEmpty() && ws.deletedPaths.isEmpty()) {
            host.showToast("Workspace masih kosong")
            return
        }
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Sinkronisasi ${ws.files.size} file ke Daytona VM")
        host.scope.launch {
            val started = System.currentTimeMillis()
            try {
                val res = runCatching {
                    val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                    val snapshot = host.updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: ws
                        if (latestWs.daytonaSandboxId != sbId) {
                            latest.copy(workspace = latestWs.copy(daytonaSandboxId = sbId, vmBacked = false))
                        } else {
                            latest
                        }
                    }
                    val activeWs = snapshot?.workspace ?: ws
                    val files = WorkspaceEngine.scaffoldRunnableProjectFiles(activeWs.files, activeWs.plan?.title, port = activeWs.selectedPort)
                    var tb = daytonaClient.syncFiles(
                        sandboxId = sbId,
                        files = files,
                        deletedPaths = activeWs.deletedPaths,
                        allowEmpty = activeWs.deletedPaths.isNotEmpty(),
                        projectId = activeWs.projectId.orEmpty(),
                        forceFull = true,
                        apiKey = cfg.daytonaApiKey,
                        apiUrl = cfg.daytonaApiUrl,
                    )
                    val spec = detectWorkspaceTopology(files)
                    val (criticalOk, verifiedTb, criticalNote) = daytonaClient.ensureCriticalVmFilesSynced(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        spec = spec,
                        files = files,
                        deletedPaths = activeWs.deletedPaths,
                        projectId = activeWs.projectId.orEmpty(),
                        apiKey = cfg.daytonaApiKey,
                        apiUrl = cfg.daytonaApiUrl,
                    )
                    tb = verifiedTb
                    if (!criticalOk) throw IllegalStateException(criticalNote)
                    val (allPaths, _) = runCatching {
                        daytonaClient.listTree(sbId, tb, apiKey = cfg.daytonaApiKey, apiUrl = cfg.daytonaApiUrl)
                    }.getOrDefault(files.map { it.first } to tb)
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: activeWs
                        latest.copy(
                            workspace = latestWs.copy(
                                daytonaSandboxId = sbId,
                                vmBacked = true,
                                vmFileTree = allPaths.ifEmpty { files.map { it.first }.sorted() },
                                vmTotalFiles = if (allPaths.isNotEmpty()) allPaths.size else files.size,
                                deletedPaths = emptyList(),
                            )
                        )
                    }
                    files.size
                }
                val duration = System.currentTimeMillis() - started
                res.onSuccess { count ->
                    stateHolder.appendTerminalEntry(
                        TerminalEntry(
                            id = StudioFormatUtils.generateId(),
                            kind = "success",
                            command = "sync-files",
                            output = "Berhasil sinkronisasi $count file (+ konfigurasi runnable) ke Daytona VM.",
                            durationMs = duration,
                            exitCode = 0,
                        ),
                        convId = targetConvId,
                    )
                    host.showToast("$count file disinkronkan ke Daytona VM")
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    stateHolder.appendTerminalEntry(
                        TerminalEntry(
                            id = StudioFormatUtils.generateId(),
                            kind = "error",
                            command = "sync-files",
                            output = err.message ?: "Gagal sinkronisasi file",
                            durationMs = duration,
                            exitCode = 1,
                        ),
                        convId = targetConvId,
                    )
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.DAYTONA,
                        event = "sync_files_fail",
                        message = err.message ?: "Gagal sinkronisasi file ke Daytona VM",
                        durationMs = duration,
                        throwable = err,
                    )
                    host.showToast(err.message ?: "Gagal sinkronisasi ke Daytona")
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    suspend fun pullFilesFromDaytonaSuspend(targetConvId: String) {
        val cfg = host.settings.value
        val conv = host.conversations.value.find { it.id == targetConvId } ?: return
        val ws = conv.workspace ?: return
        val sbId = ws.daytonaSandboxId
        if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
            host.showToast("Hubungkan atau Deploy ke Daytona VM terlebih dahulu")
            return
        }
        val started = System.currentTimeMillis()
        val knownHashes = ws.files.entries.associate { (path, file) ->
            WorkspaceEngine.normalizeWorkspacePath(path) to daytonaClient.contentSha256Hex(file.content)
        }
        val res = daytonaClient.pullTreeAndFiles(
            sandboxId = sbId,
            maxFiles = 500,
            knownFileHashes = knownHashes,
            apiKey = cfg.daytonaApiKey,
            apiUrl = cfg.daytonaApiUrl,
        )
        val duration = System.currentTimeMillis() - started
        res.onSuccess { (allPaths, pulled) ->
            val updatedConv = host.updateConversationById(targetConvId, fallback = conv) { latest ->
                var updatedWs = WorkspaceEngine.mergeWorkspaceFiles(latest.workspace ?: ws, pulled)
                updatedWs = updatedWs.copy(
                    vmBacked = true,
                    vmFileTree = allPaths.ifEmpty { pulled.map { it.first }.sorted() },
                    vmTotalFiles = if (allPaths.isNotEmpty()) allPaths.size else pulled.size,
                )
                latest.copy(workspace = updatedWs, updatedAt = System.currentTimeMillis())
            }
            val finalWs = updatedConv?.workspace ?: ws
            val vmConfirmedFiles = computeVmConfirmedFilesForCache(
                vmAllPaths = allPaths,
                pulledFiles = pulled,
                workspaceFiles = finalWs.files,
            )
            if (vmConfirmedFiles.isEmpty()) {
                daytonaClient.syncedFileHashes.remove(sbId)
            } else {
                daytonaClient.markSyncedFiles(
                    sandboxId = sbId,
                    projectId = finalWs.projectId.orEmpty(),
                    files = vmConfirmedFiles,
                )
            }
            stateHolder.appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "success",
                    command = "pull-from-vm",
                    output = "Berhasil menarik ${pulled.size} file (dari ${finalWs.vmTotalFiles} total path VM) ke IDE lokal.",
                    durationMs = duration,
                    exitCode = 0,
                ),
                convId = targetConvId,
            )
            host.showToast("${pulled.size} file ditarik dari Daytona VM")
        }.onFailure { err ->
            if (err is CancellationException) throw err
            stateHolder.appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "error",
                    command = "pull-from-vm",
                    output = err.message ?: "Gagal mengambil file dari VM",
                    durationMs = duration,
                    exitCode = 1,
                ),
                convId = targetConvId,
            )
            com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                feature = com.adamstudio.workspace.data.model.TrackerFeature.DAYTONA,
                event = "pull_files_fail",
                message = err.message ?: "Gagal menarik file dari Daytona VM",
                durationMs = duration,
                throwable = err,
            )
            host.showToast(err.message ?: "Gagal pull dari VM")
        }
    }

    fun pullFilesFromDaytona() {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        val sbId = ws.daytonaSandboxId
        if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
            host.showToast("Hubungkan atau Deploy ke Daytona VM terlebih dahulu")
            return
        }
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            host.showToast("Masih ada proses Daytona VM yang sedang berjalan…")
            return
        }
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Mengambil file dari Daytona VM")
        host.scope.launch {
            try {
                pullFilesFromDaytonaSuspend(targetConvId)
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun fetchDaytonaDevLogs() {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val sbId = conv.workspace?.daytonaSandboxId
        if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
            host.showToast("Daytona VM belum aktif")
            return
        }
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            host.showToast("Masih ada proses Daytona VM yang sedang berjalan…")
            return
        }
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Membaca log Daytona VM")
        host.scope.launch {
            val started = System.currentTimeMillis()
            try {
                val res = runCatching { daytonaClient.readDevLogs(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl) }
                val duration = System.currentTimeMillis() - started
                res.onSuccess { exec ->
                    stateHolder.appendTerminalEntry(
                        TerminalEntry(
                            id = StudioFormatUtils.generateId(),
                            kind = "info",
                            command = "tail -n 80 /tmp/adam-dev.log",
                            output = exec.output.ifBlank { "(log kosong)" },
                            durationMs = duration,
                            exitCode = exec.exitCode,
                        ),
                        convId = targetConvId,
                    )
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    stateHolder.appendTerminalEntry(
                        TerminalEntry(
                            id = StudioFormatUtils.generateId(),
                            kind = "error",
                            command = "tail -n 80 /tmp/adam-dev.log",
                            output = err.message ?: "Gagal membaca log dev server",
                            durationMs = duration,
                            exitCode = 1,
                        ),
                        convId = targetConvId,
                    )
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun deployDaytonaPreview(port: Int = 5173, preferBundle: Boolean = true) {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        if (ws.files.isEmpty()) {
            host.showToast("Workspace masih kosong")
            return
        }
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        val label = if (preferBundle) "Build & Start Fast Preview :$port" else "Start Live HMR Preview :$port"
        stateHolder.setDaytonaBusyFor(targetConvId, true, label)
        host.scope.launch {
            val started = System.currentTimeMillis()
            try {
                val res = daytonaClient.deployAndPreview(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port),
                    deletedPaths = ws.deletedPaths,
                    port = port,
                    preferBundle = preferBundle,
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                )
                val duration = System.currentTimeMillis() - started
                stateHolder.appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = if (res.ok) "success" else "error",
                        command = "deploy-preview :$port",
                        output = res.output?.ifBlank { res.message } ?: res.message.orEmpty(),
                        durationMs = duration,
                        exitCode = if (res.ok) 0 else 1,
                    ),
                    convId = targetConvId,
                )
                if (res.ok) {
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: ws
                        val portChanged = latestWs.selectedPort != port
                        latest.copy(
                            workspace = latestWs.copy(
                                daytonaSandboxId = res.sandboxId,
                                daytonaPreviewUrl = res.previewUrl,
                                daytonaPreviewToken = res.previewToken,
                                selectedPort = port,
                                deployNonce = latestWs.deployNonce + 1,
                                vmBacked = true,
                                deletedPaths = emptyList(),
                                hostingMode = "dev",
                                hostingTunnelUrl = if (portChanged) null else latestWs.hostingTunnelUrl,
                            )
                        )
                    }
                    host.showToast("Daytona Preview aktif di :$port!")
                    inspectDaytonaVm(true, targetConvId)
                } else {
                    if (!res.sandboxId.isNullOrBlank()) {
                        host.updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: ws
                            latest.copy(
                                workspace = latestWs.copy(
                                    daytonaSandboxId = res.sandboxId,
                                    selectedPort = port,
                                    vmBacked = latestWs.vmBacked && latestWs.daytonaSandboxId == res.sandboxId,
                                )
                            )
                        }
                    }
                    host.showToast(res.message ?: "Gagal start Daytona Preview")
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun renderRemotionVideo(
        compositionId: String = "MainVideo",
        codec: String = "h264",
        renderType: String = "video",
        scale: Double = 1.0,
        muted: Boolean = false,
        frameRange: String? = null,
        propsJson: org.json.JSONObject? = null,
    ) {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        if (!hasRemotionProjectManifest(ws.files, ws.vmFileTree)) {
            host.showToast("Proyek Remotion belum terdeteksi (butuh package.json remotion)")
            return
        }
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            host.showToast("Masih ada proses Daytona VM yang sedang berjalan…")
            return
        }
        val labelFmt = if (renderType == "still") "PNG Still" else codec.uppercase()
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Render Remotion ($labelFmt)…")
        host.scope.launch {
            val started = System.currentTimeMillis()
            try {
                val localCacheOut = File(host.application.cacheDir, "remotion_renders")
                val res = daytonaClient.renderRemotionVideoInSandbox(
                    workspace = ws,
                    compositionId = compositionId,
                    codec = codec,
                    renderType = renderType,
                    scale = scale,
                    muted = muted,
                    frameRange = frameRange,
                    propsJson = propsJson,
                    outputLocalDir = localCacheOut,
                    port = ws.selectedPort,
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                    onStatus = { status -> stateHolder.setDaytonaBusyFor(targetConvId, true, status) },
                )
                val duration = System.currentTimeMillis() - started
                val cliMode = if (res.renderType == "still") "still" else "render"
                stateHolder.appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = if (res.ok) "success" else "error",
                        command = "npx remotion $cliMode ${res.compositionId} --codec=${res.codec}",
                        output = res.output?.ifBlank { res.message } ?: res.message.orEmpty(),
                        durationMs = duration,
                        exitCode = if (res.ok) 0 else 1,
                    ),
                    convId = targetConvId,
                )
                if (res.ok) {
                    val localFile = res.localFilePath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
                    val sizeLabel = StudioFormatUtils.formatBytes(res.sizeBytes)
                    val badge = if (res.renderType == "still") "Remotion Still" else "Remotion ${res.codec.uppercase()}"
                    val savedAtt = when {
                        localFile != null -> host.repository.saveGeneratedFileAttachment(
                            sourceFile = localFile,
                            mimeType = res.mimeType,
                            explicitFileName = res.fileName,
                            badgeLabel = badge,
                            viewport = res.compositionId,
                            comparisonGroup = "remotion_render",
                            qaRoundLabel = if (res.renderType == "still") "Still" else "Render",
                            qaMetricsSummary = "${res.compositionId} • $sizeLabel",
                        ).also { runCatching { localFile.delete() } }
                        !res.base64Data.isNullOrBlank() -> host.repository.saveGeneratedImageAttachment(
                            mimeType = res.mimeType,
                            base64Data = res.base64Data,
                            namePrefix = "remotion_render",
                            explicitFileName = res.fileName,
                            badgeLabel = badge,
                            viewport = res.compositionId,
                            comparisonGroup = "remotion_render",
                            qaRoundLabel = if (res.renderType == "still") "Still" else "Render",
                            qaMetricsSummary = "${res.compositionId} • $sizeLabel",
                        )
                        else -> null
                    }
                    val resolvedPath = savedAtt?.previewUri ?: res.localFilePath
                    val renderArtifact = RemotionRenderArtifact(
                        fileName = res.fileName,
                        mimeType = res.mimeType,
                        compositionId = res.compositionId,
                        codec = res.codec,
                        renderType = res.renderType,
                        sizeBytes = res.sizeBytes,
                        localFilePath = resolvedPath,
                        previewDownloadUrl = res.previewDownloadUrl,
                    )
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: ws
                        val nextMsgs = if (savedAtt != null) {
                            val msgs = latest.messages
                            val lastMsg = msgs.lastOrNull()
                            if (lastMsg != null && lastMsg.role == "assistant" && !lastMsg.isStreaming) {
                                msgs.dropLast(1) + lastMsg.copy(attachments = lastMsg.attachments.orEmpty() + savedAtt)
                            } else {
                                msgs + ChatMessage(
                                    id = StudioFormatUtils.generateId(),
                                    role = "assistant",
                                    content = "Render Remotion selesai: **${res.fileName}** (`${res.compositionId}` • $sizeLabel).",
                                    attachments = listOf(savedAtt),
                                    model = latest.model,
                                )
                            }
                        } else {
                            latest.messages
                        }
                        latest.copy(
                            messages = nextMsgs,
                            workspace = latestWs.copy(
                                daytonaSandboxId = res.sandboxId ?: latestWs.daytonaSandboxId,
                                deployNonce = latestWs.deployNonce + 1,
                                vmBacked = true,
                                latestRemotionRender = renderArtifact,
                            ),
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                    if (res.renderType == "still" && (!res.base64Data.isNullOrBlank() || !resolvedPath.isNullOrBlank())) {
                        host.openDialog(
                            StudioDialog.ImagePreview(
                                dataBase64 = res.base64Data.orEmpty(),
                                mimeType = res.mimeType,
                                title = "${res.fileName} (${res.compositionId})",
                                filePath = resolvedPath,
                                canSaveToWorkspace = savedAtt != null,
                                attachment = savedAtt,
                            )
                        )
                        host.showToast("Snapshot ${res.fileName} siap!")
                    } else if (!res.base64Data.isNullOrBlank() || !resolvedPath.isNullOrBlank()) {
                        host.openDialog(
                            StudioDialog.MediaPreview(
                                dataBase64 = res.base64Data.orEmpty(),
                                mimeType = res.mimeType,
                                title = "${res.fileName} (${res.compositionId})",
                                filePath = resolvedPath,
                                isVideo = true,
                            )
                        )
                        host.showToast("Video ${res.fileName} siap diputar & diunduh!")
                    } else {
                        host.showToast(res.downloadWarning ?: res.message ?: "Render selesai (${res.fileName})! Cek URL preview.")
                    }
                } else {
                    host.showToast(res.message ?: "Gagal merender Remotion di Daytona VM")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                host.showToast(e.message ?: "Gagal merender Remotion")
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun generateQuickRemotionAudio(
        kind: String,
        style: String,
        voiceText: String = "",
        voiceName: String = "Kore",
        durationSec: Double = 8.0,
        deliveryStyle: String = "",
    ) {
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val cleanKind = kind.trim().lowercase().ifBlank { "bgm" }
        val isVoiceover = cleanKind in setOf("voiceover", "tts", "narration")
        val cleanDeliveryStyle = deliveryStyle.trim().takeIf { it.isNotBlank() }
        val cfg = host.settings.value
        host.scope.launch {
            try {
                val rawScript = if (isVoiceover) voiceText.trim() else ""
                val cleanCaptionScript = if (isVoiceover) RemotionAudioGenerator.stripInlineTtsTags(rawScript) else ""
                val generated = withContext(Dispatchers.IO) {
                    when (cleanKind) {
                        "voiceover", "tts", "narration" -> {
                            if (rawScript.isBlank()) error("Teks narasi voiceover tidak boleh kosong")
                            val cacheDir = File(host.application.cacheDir, "remotion_tts").apply { mkdirs() }
                            var usedSource = "gemini-tts:$voiceName"
                            val geminiRes = if (cfg.apiKey.isNotBlank() && !cfg.demoMode) {
                                geminiEngine.generateVoiceoverWav(
                                    scriptText = rawScript,
                                    voiceName = voiceName,
                                    rawApiKeys = cfg.apiKey,
                                    geminiBaseUrl = cfg.geminiBaseUrl,
                                    preferredTtsModel = cfg.ttsModelId.ifBlank { ModelCatalog.DEFAULT_TTS_MODEL_ID },
                                    deliveryStyle = cleanDeliveryStyle,
                                )
                            } else {
                                null
                            }
                            val (audioBytes, audioMime) = geminiRes?.getOrNull() ?: run {
                                val offline = ttsController.synthesizeToWavBytes(
                                    cacheDir,
                                    cleanCaptionScript.ifBlank { rawScript },
                                ) ?: error(
                                    geminiRes?.exceptionOrNull()?.message
                                        ?: "Gagal mensintesis suara (Gemini TTS maupun TTS offline tidak tersedia)",
                                )
                                usedSource = "android-tts:offline"
                                offline to "audio/wav"
                            }
                            val lowerMime = audioMime.lowercase()
                            val ext = when {
                                lowerMime.contains("mpeg") || lowerMime.contains("mp3") -> "mp3"
                                lowerMime.contains("ogg") || lowerMime.contains("opus") -> "ogg"
                                lowerMime.contains("mp4") || lowerMime.contains("aac") || lowerMime.contains("m4a") -> "m4a"
                                lowerMime.contains("webm") -> "webm"
                                else -> "wav"
                            }
                            val path = RemotionAudioGenerator.normalizeAudioPath(null, "voiceover", voiceName, ext)
                            val dur = RemotionAudioGenerator.estimateWavDurationSec(audioBytes, 24_000)
                            val cues = if (dur > 0.0 && cleanCaptionScript.isNotBlank()) {
                                RemotionAudioGenerator.buildWordCaptionCues(cleanCaptionScript, dur, audioBytes)
                            } else {
                                emptyList()
                            }
                            GeneratedRemotionAudio(
                                path = path,
                                publicUrl = "/" + path.removePrefix("public/"),
                                staticFileArg = RemotionAudioGenerator.toStaticFileArg(path),
                                mimeType = audioMime.ifBlank { "audio/wav" },
                                wavBytes = audioBytes,
                                dataUri = RemotionAudioGenerator.buildAudioDataUri(audioBytes, audioMime.ifBlank { "audio/wav" }),
                                durationSec = dur,
                                sampleRate = 24_000,
                                source = usedSource,
                                captions = cues,
                            )
                        }
                        "sfx" -> RemotionAudioGenerator.generateSfxTrack(style = style)
                        else -> RemotionAudioGenerator.generateBgmTrack(style = style, durationSec = durationSec)
                    }
                }
                var actualDurationSec = generated.durationSec
                var finalCaptions = generated.captions
                var captionsCreated = false
                var audioDurationFrames = if (actualDurationSec > 0.0) ceil(actualDurationSec * 30.0).toInt().coerceAtLeast(15) else 0
                host.updateConversationById(targetConvId, fallback = conv) { latest ->
                    var nextWs = WorkspaceEngine.upsertWorkspaceFile(
                        latest.workspace ?: WorkspaceEngine.createEmptyWorkspace(),
                        generated.path,
                        generated.dataUri,
                    )
                    if (finalCaptions.isNotEmpty()) {
                        val capTs = RemotionAudioGenerator.buildCaptionsTsFile(
                            cues = finalCaptions,
                            fps = 30,
                            audioPath = generated.staticFileArg,
                            durationFrames = audioDurationFrames,
                        )
                        nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, "src/remotion/captions.ts", capTs)
                        captionsCreated = true
                    } else if (cleanKind !in setOf("sfx", "voiceover", "tts", "narration")) {
                        val existingTypes = nextWs.files["src/remotion/types.ts"]?.content
                        if (existingTypes != null) {
                            val updatedTypes = RemotionAudioGenerator.updateBgmPathInTypesTs(
                                typesTsContent = existingTypes,
                                bgmStaticFileArg = generated.staticFileArg,
                            )
                            if (updatedTypes != existingTypes) {
                                nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, "src/remotion/types.ts", updatedTypes)
                            }
                        }
                    }
                    latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
                }

                var alignmentStatus = if (captionsCreated) "pcm-phrase-aligned" else null
                var alignmentWarn: String? = null
                val latestConv = host.conversations.value.find { it.id == targetConvId } ?: conv
                val activeSbId = latestConv.workspace?.daytonaSandboxId
                if (isVoiceover && cfg.daytonaApiKey.isNotBlank() && !activeSbId.isNullOrBlank()) {
                    val wsSnapshot = latestConv.workspace
                    run {
                        val syncedResult = withContext(Dispatchers.IO) {
                            runCatching {
                                val runnableFiles = WorkspaceEngine.scaffoldRunnableProjectFiles(
                                    rawFiles = wsSnapshot.files,
                                    projectTitle = wsSnapshot.plan?.title,
                                    port = wsSnapshot.selectedPort,
                                )
                                val tb = daytonaClient.resolveToolboxBaseUrl(activeSbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                                daytonaClient.syncFiles(
                                    sandboxId = activeSbId,
                                    toolboxBaseUrl = tb,
                                    files = runnableFiles,
                                    deletedPaths = wsSnapshot.deletedPaths,
                                    allowEmpty = wsSnapshot.deletedPaths.isNotEmpty(),
                                    projectId = wsSnapshot.projectId.orEmpty(),
                                    forceFull = false,
                                    apiKey = cfg.daytonaApiKey,
                                    apiUrl = cfg.daytonaApiUrl,
                                )
                                val home = daytonaClient.resolveSandboxHomeDir(
                                    sandboxId = activeSbId,
                                    toolboxBaseUrl = tb,
                                    apiKey = cfg.daytonaApiKey,
                                    apiUrl = cfg.daytonaApiUrl,
                                ).getOrThrow()
                                val remoteAudioPath = "$home/adam-app/${generated.path}"
                                if (actualDurationSec <= 0.0) {
                                    val probe = daytonaClient.probeVideoInSandbox(
                                        sandboxId = activeSbId,
                                        remotePath = remoteAudioPath,
                                        toolboxBaseUrl = tb,
                                        apiKey = cfg.daytonaApiKey,
                                        apiUrl = cfg.daytonaApiUrl,
                                    ).getOrNull()
                                    if (probe != null && probe.durationSec > 0.0) {
                                        actualDurationSec = probe.durationSec
                                        audioDurationFrames = ceil(actualDurationSec * 30.0).toInt().coerceAtLeast(15)
                                        if (finalCaptions.isEmpty() && cleanCaptionScript.isNotBlank()) {
                                            finalCaptions = RemotionAudioGenerator.buildWordCaptionCues(cleanCaptionScript, actualDurationSec, generated.wavBytes)
                                        }
                                    }
                                }
                                if (cleanCaptionScript.isNotBlank()) {
                                    val tr = daytonaClient.transcribeVideoWithWhisperInSandbox(
                                        sandboxId = activeSbId,
                                        remotePath = remoteAudioPath,
                                        modelName = "small",
                                        language = null,
                                        initialPrompt = cleanCaptionScript.take(220),
                                        toolboxBaseUrl = tb,
                                        apiKey = cfg.daytonaApiKey,
                                        apiUrl = cfg.daytonaApiUrl,
                                    ).getOrThrow()
                                    if (tr.words.isEmpty()) error("Whisper tidak mendeteksi kata")
                                    val whisperCues = tr.words.map { w ->
                                        val sMs = (w.startSec * 1000.0).toLong().coerceAtLeast(0L)
                                        val eMs = maxOf(sMs + 25L, (w.endSec * 1000.0).toLong())
                                        RemotionCaptionCue(text = w.text, startMs = sMs, endMs = eMs)
                                    }
                                    if (actualDurationSec <= 0.0) {
                                        val derived = maxOf(tr.durationSec, tr.words.last().endSec)
                                        if (derived > 0.0) {
                                            actualDurationSec = derived
                                            audioDurationFrames = ceil(actualDurationSec * 30.0).toInt().coerceAtLeast(15)
                                        }
                                    }
                                    val totalMs = maxOf(500L, if (actualDurationSec > 0.0) (actualDurationSec * 1000.0).toLong() else whisperCues.last().endMs)
                                    RemotionAudioGenerator.alignScriptToWhisperWords(cleanCaptionScript, whisperCues, totalMs)
                                } else {
                                    emptyList()
                                }
                            }
                        }
                        syncedResult.onSuccess { aligned ->
                            if (aligned.isNotEmpty()) {
                                finalCaptions = aligned
                                alignmentStatus = "whisper-aligned"
                                captionsCreated = true
                                val alignedTs = RemotionAudioGenerator.buildCaptionsTsFile(
                                    cues = aligned,
                                    fps = 30,
                                    audioPath = generated.staticFileArg,
                                    durationFrames = audioDurationFrames,
                                )
                                host.updateConversationById(targetConvId, fallback = latestConv) { latest ->
                                    val nextWs = WorkspaceEngine.upsertWorkspaceFile(
                                        latest.workspace ?: WorkspaceEngine.createEmptyWorkspace(),
                                        "src/remotion/captions.ts",
                                        alignedTs,
                                    )
                                    latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
                                }
                                scheduleDebouncedVmSync(targetConvId, delayMs = 300L)
                            }
                        }.onFailure { err ->
                            alignmentWarn = "Whisper gagal (${err.message?.take(60) ?: "fallback PCM"})"
                            if (finalCaptions.isNotEmpty() && !captionsCreated) {
                                val fallbackTs = RemotionAudioGenerator.buildCaptionsTsFile(
                                    cues = finalCaptions,
                                    fps = 30,
                                    audioPath = generated.staticFileArg,
                                    durationFrames = audioDurationFrames,
                                )
                                host.updateConversationById(targetConvId, fallback = latestConv) { latest ->
                                    val nextWs = WorkspaceEngine.upsertWorkspaceFile(
                                        latest.workspace ?: WorkspaceEngine.createEmptyWorkspace(),
                                        "src/remotion/captions.ts",
                                        fallbackTs,
                                    )
                                    latest.copy(workspace = nextWs, updatedAt = System.currentTimeMillis())
                                }
                                captionsCreated = true
                            }
                            scheduleDebouncedVmSync(targetConvId, delayMs = 600L)
                        }
                    }
                } else if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
                    scheduleDebouncedVmSync(targetConvId, delayMs = 600L)
                }

                val msg = buildString {
                    append("Audio tersimpan ke ${generated.path}")
                    if (captionsCreated) append(" + src/remotion/captions.ts")
                    if (alignmentStatus != null) append(" ($alignmentStatus)")
                    if (alignmentWarn != null) append(" — $alignmentWarn")
                }
                host.showToast(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                host.showToast(e.message ?: "Gagal membuat audio Remotion")
            }
        }
    }

    fun scheduleDebouncedVmSync(targetConvId: String, delayMs: Long = 1200L) {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) return
        debouncedVmSyncJobs.remove(targetConvId)?.cancel()
        val job = host.scope.launch {
            delay(delayMs)
            autoSyncWorkspaceToDaytonaIfNeeded(targetConvId, triggerReason = "auto-edit")
        }
        debouncedVmSyncJobs[targetConvId] = job
    }

    suspend fun autoSyncWorkspaceToDaytonaIfNeeded(targetConvId: String, triggerReason: String = "auto") {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) return
        val initialConv = host.conversations.value.find { it.id == targetConvId } ?: return
        val initialWs = initialConv.workspace ?: return
        if (initialWs.files.isEmpty() && initialWs.deletedPaths.isEmpty()) return

        if (isConversationStreaming(targetConvId)) {
            repeat(10) {
                if (!isConversationStreaming(targetConvId)) return@repeat
                delay(100)
            }
        }
        if (isConversationStreaming(targetConvId)) return
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            repeat(20) {
                if (!host.sessionRegistry.isDaytonaBusy(targetConvId)) return@repeat
                delay(500)
            }
        }
        if (host.sessionRegistry.isDaytonaBusy(targetConvId) || isConversationStreaming(targetConvId)) return

        val conv = host.conversations.value.find { it.id == targetConvId } ?: initialConv
        val ws = conv.workspace ?: return
        if (ws.files.isEmpty() && ws.deletedPaths.isEmpty()) return

        stateHolder.setDaytonaBusyFor(targetConvId, true, "Auto-sync file ke Daytona VM…")
        try {
            runCatching {
                val sbId = daytonaClient.ensureSandbox(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                ).getOrThrow()

                val runnableFiles = WorkspaceEngine.scaffoldRunnableProjectFiles(
                    rawFiles = ws.files,
                    projectTitle = ws.plan?.title,
                    port = ws.selectedPort,
                )
                val (deltaFiles, delClean, _) = daytonaClient.computeDeltaSyncPlan(
                    sandboxId = sbId,
                    projectId = ws.projectId.orEmpty(),
                    files = runnableFiles,
                    deletedPaths = ws.deletedPaths,
                    forceFull = !ws.vmBacked || ws.daytonaSandboxId != sbId,
                )
                if (deltaFiles.isNotEmpty() || delClean.isNotEmpty() || !ws.vmBacked || ws.daytonaSandboxId != sbId) {
                    var tb = daytonaClient.resolveToolboxBaseUrl(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    tb = daytonaClient.syncFiles(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        files = runnableFiles,
                        deletedPaths = ws.deletedPaths,
                        allowEmpty = ws.deletedPaths.isNotEmpty(),
                        projectId = ws.projectId.orEmpty(),
                        forceFull = !ws.vmBacked || ws.daytonaSandboxId != sbId,
                        apiKey = cfg.daytonaApiKey,
                        apiUrl = cfg.daytonaApiUrl,
                    )
                    val spec = detectWorkspaceTopology(runnableFiles)
                    val (criticalOk, verifiedTb, _) = daytonaClient.ensureCriticalVmFilesSynced(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        spec = spec,
                        files = runnableFiles,
                        deletedPaths = ws.deletedPaths,
                        projectId = ws.projectId.orEmpty(),
                        apiKey = cfg.daytonaApiKey,
                        apiUrl = cfg.daytonaApiUrl,
                    )
                    tb = verifiedTb
                    if (criticalOk) {
                        val (allPaths, _) = runCatching {
                            daytonaClient.listTree(sbId, tb, apiKey = cfg.daytonaApiKey, apiUrl = cfg.daytonaApiUrl)
                        }.getOrDefault(runnableFiles.map { it.first } to tb)
                        host.updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: ws
                            latest.copy(
                                workspace = latestWs.copy(
                                    daytonaSandboxId = sbId,
                                    vmBacked = true,
                                    vmFileTree = allPaths.ifEmpty { runnableFiles.map { it.first }.sorted() },
                                    vmTotalFiles = if (allPaths.isNotEmpty()) allPaths.size else runnableFiles.size,
                                    deletedPaths = emptyList(),
                                )
                            )
                        }
                        if (triggerReason == "emergent-turn" && (deltaFiles.isNotEmpty() || delClean.isNotEmpty())) {
                            stateHolder.appendTerminalEntry(
                                TerminalEntry(
                                    id = StudioFormatUtils.generateId(),
                                    kind = "success",
                                    command = "auto-sync -> vm",
                                    output = "Auto-sync selesai: ${deltaFiles.size} file & ${delClean.size} hapus tersinkron ke Daytona VM ($sbId).",
                                    exitCode = 0,
                                ),
                                convId = targetConvId,
                            )
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            stateHolder.setDaytonaBusyFor(targetConvId, false)
        }
    }
}
