package com.adamstudio.workspace.ui.viewmodel

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.data.remote.DaytonaHostingHealth
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.data.remote.detectWorkspaceTopology
import com.adamstudio.workspace.data.remote.ensureCriticalVmFilesSynced
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.data.remote.isBinaryMediaDataUri
import com.adamstudio.workspace.data.remote.isReadOnlySandboxCommand
import com.adamstudio.workspace.data.remote.renderRemotionVideoInSandbox
import com.adamstudio.workspace.data.remote.resumeHostingOnBootIfConfiguredImpl
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun StudioViewModel.clearTerminalImpl(convId: String? = null) {
    val key = convId ?: currentSessionKey()
    val cwd = terminalCwdByConv[key] ?: "~/adam-app"
    val next = listOf(
        TerminalEntry(
            id = StudioFormatUtils.generateId(),
            kind = "system",
            output = "Terminal dibersihkan. Direktori kerja aktif: $cwd",
            cwd = cwd,
        )
    )
    terminalEntriesByConv[key] = next
    if (key == currentSessionKey()) {
        _terminalEntries.value = next
    }
}

internal fun StudioViewModel.appendTerminalEntry(entry: TerminalEntry, convId: String? = null) {
    val key = convId ?: currentSessionKey()
    val prev = terminalEntriesByConv[key] ?: defaultTerminalWelcomeEntries(terminalCwdByConv[key] ?: "~/adam-app")
    val next = (prev + entry).takeLast(150)
    terminalEntriesByConv[key] = next
    if (key == currentSessionKey()) {
        _terminalEntries.value = next
    }
}

private fun StudioViewModel.updateTerminalCwdFor(key: String, nextCwd: String) {
    terminalCwdByConv[key] = nextCwd
    if (key == currentSessionKey()) {
        _terminalCwd.value = nextCwd
    }
}

internal fun StudioViewModel.runDaytonaCommandImpl(command: String) {
    val clean = command.trim()
    val shellKey = currentSessionKey()
    if (clean.isEmpty() || sessionRegistry.isDaytonaBusy(shellKey)) return
    val activeCwd = terminalCwdByConv[shellKey] ?: "~/adam-app"

    if (clean == "clear" || clean == "cls") {
        clearTerminalImpl(shellKey)
        return
    }

    val nextHist = ((commandHistoryByConv[shellKey].orEmpty()).filterNot { it == clean } + clean).takeLast(50)
    commandHistoryByConv[shellKey] = nextHist
    if (shellKey == currentSessionKey()) _commandHistory.value = nextHist

    if (clean == "help" || clean == ":help") {
        appendTerminalEntry(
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
        appendTerminalEntry(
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

    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: WorkspaceEngine.createEmptyWorkspace()

    setDaytonaBusyFor(targetConvId, true, clean)
    val entryId = StudioFormatUtils.generateId()
    appendTerminalEntry(
        TerminalEntry(
            id = entryId,
            kind = "running",
            command = clean,
            output = "Menghubungkan ke Daytona VM…",
            cwd = activeCwd,
        ),
        convId = targetConvId,
    )
    fun updateEntry(transform: (TerminalEntry) -> TerminalEntry) {
        val updated = (terminalEntriesByConv[targetConvId] ?: defaultTerminalWelcomeEntries(activeCwd)).map { entry ->
            if (entry.id == entryId) transform(entry) else entry
        }
        terminalEntriesByConv[targetConvId] = updated
        if (targetConvId == currentSessionKey()) {
            _terminalEntries.value = updated
        }
    }
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            val outRes = runCatching {
                val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                val latestSnapshot = updateConversationById(targetConvId, fallback = conv) { latest ->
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
                        updateEntry { it.copy(output = "Menyinkronkan ${deltaFiles.size} perubahan ke VM…") }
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
                updateEntry { it.copy(output = "Menjalankan perintah di VM…") }
                val (exec, nextCwd) = daytonaClient.execShellWithCwdStreaming(
                    sandboxId = sbId,
                    toolboxBaseUrl = tb,
                    command = clean,
                    currentCwd = activeCwd,
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                    onProgressOutput = { partial ->
                        updateEntry { entry ->
                            entry.copy(
                                output = partial.ifBlank { "Menjalankan perintah di VM…" },
                                durationMs = System.currentTimeMillis() - started,
                            )
                        }
                    },
                )
                updateTerminalCwdFor(targetConvId, nextCwd)
                var pulledCount = 0
                var removedCount = 0
                if (!isReadOnlySandboxCommand(clean)) {
                    val baseWsForPull = conversations.value.find { it.id == targetConvId }?.workspace ?: currentWs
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
                        updateConversationById(targetConvId, fallback = conv) { latest ->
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
                    updateConversationById(targetConvId, fallback = conv) { latest ->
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
                    val detectedNodeDir = WorkspaceEngine.detectPrimaryNodeRootDir((activeConversation.value?.workspace ?: ws).files)
                    if (detectedNodeDir != null && detectedNodeDir != ".") {
                        "\n\n[Info] package.json ada di subfolder '$detectedNodeDir/'. Coba jalankan: cd $detectedNodeDir && $clean"
                    } else {
                        null
                    }
                } else {
                    null
                }
                val outBody = if (subfolderHint != null) "$baseBody$subfolderHint" else baseBody
                updateEntry { entry ->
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
                updateEntry { entry ->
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
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.syncFilesToDaytonaImpl() {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    if (ws.files.isEmpty() && ws.deletedPaths.isEmpty()) {
        showToast("Workspace masih kosong")
        return
    }
    if (sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Sinkronisasi ${ws.files.size} file ke Daytona VM")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            val res = runCatching {
                val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                val snapshot = updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: ws
                    if (latestWs.daytonaSandboxId != sbId) {
                        latest.copy(
                            workspace = latestWs.copy(
                                daytonaSandboxId = sbId,
                                vmBacked = false,
                            )
                        )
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
                if (!criticalOk) {
                    throw IllegalStateException(criticalNote)
                }
                val (allPaths, _) = runCatching {
                    daytonaClient.listTree(sbId, tb, apiKey = cfg.daytonaApiKey, apiUrl = cfg.daytonaApiUrl)
                }.getOrDefault(files.map { it.first } to tb)
                updateConversationById(targetConvId, fallback = conv) { latest ->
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
                appendTerminalEntry(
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
                showToast("$count file disinkronkan ke Daytona VM")
            }.onFailure { err ->
                if (err is CancellationException) throw err
                appendTerminalEntry(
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
                showToast(err.message ?: "Gagal sinkronisasi ke Daytona")
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal suspend fun StudioViewModel.pullFilesFromDaytonaSuspend(targetConvId: String) {
    val cfg = settings.value
    val conv = conversations.value.find { it.id == targetConvId } ?: return
    val ws = conv.workspace ?: return
    val sbId = ws.daytonaSandboxId
    if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
        showToast("Hubungkan atau Deploy ke Daytona VM terlebih dahulu")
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
        val updatedConv = updateConversationById(targetConvId, fallback = conv) { latest ->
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
        appendTerminalEntry(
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
        showToast("${pulled.size} file ditarik dari Daytona VM")
    }.onFailure { err ->
        if (err is CancellationException) throw err
        appendTerminalEntry(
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
        showToast(err.message ?: "Gagal pull dari VM")
    }
}

internal fun StudioViewModel.pullFilesFromDaytonaImpl() {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    val sbId = ws.daytonaSandboxId
    if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
        showToast("Hubungkan atau Deploy ke Daytona VM terlebih dahulu")
        return
    }
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        showToast("Masih ada proses Daytona VM yang sedang berjalan…")
        return
    }
    setDaytonaBusyFor(targetConvId, true, "Mengambil file dari Daytona VM")
    viewModelScope.launch {
        try {
            pullFilesFromDaytonaSuspend(targetConvId)
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.fetchDaytonaDevLogsImpl() {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val sbId = conv.workspace?.daytonaSandboxId
    if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
        showToast("Daytona VM belum aktif")
        return
    }
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        showToast("Masih ada proses Daytona VM yang sedang berjalan…")
        return
    }
    setDaytonaBusyFor(targetConvId, true, "Membaca log Daytona VM")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            val res = runCatching { daytonaClient.readDevLogs(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl) }
            val duration = System.currentTimeMillis() - started
            res.onSuccess { exec ->
                appendTerminalEntry(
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
                appendTerminalEntry(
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
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.deployDaytonaPreviewImpl(port: Int = 5173, preferBundle: Boolean = true) {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    if (ws.files.isEmpty()) {
        showToast("Workspace masih kosong")
        return
    }
    if (sessionRegistry.isDaytonaBusy(targetConvId)) return
    val label = if (preferBundle) {
        "Build & Start Fast Preview :$port"
    } else {
        "Start Live HMR Preview :$port"
    }
    setDaytonaBusyFor(targetConvId, true, label)
    viewModelScope.launch {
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
            appendTerminalEntry(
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
                updateConversationById(targetConvId, fallback = conv) { latest ->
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
                showToast("Daytona Preview aktif di :$port!")
                inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
            } else {
                if (!res.sandboxId.isNullOrBlank()) {
                    updateConversationById(targetConvId, fallback = conv) { latest ->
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
                showToast(res.message ?: "Gagal start Daytona Preview")
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.renderRemotionVideoImpl(
    compositionId: String = "MainVideo",
    codec: String = "h264",
    renderType: String = "video",
    scale: Double = 1.0,
    muted: Boolean = false,
    frameRange: String? = null,
    propsJson: org.json.JSONObject? = null,
) {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    if (!hasRemotionProjectManifest(ws.files, ws.vmFileTree)) {
        showToast("Proyek Remotion belum terdeteksi (butuh package.json remotion)")
        return
    }
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        showToast("Masih ada proses Daytona VM yang sedang berjalan…")
        return
    }
    val labelFmt = if (renderType == "still") "PNG Still" else codec.uppercase()
    setDaytonaBusyFor(targetConvId, true, "Render Remotion ($labelFmt)…")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            val localCacheOut = File(getApplication<Application>().cacheDir, "remotion_renders")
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
                onStatus = { status ->
                    setDaytonaBusyFor(targetConvId, true, status)
                },
            )
            val duration = System.currentTimeMillis() - started
            val cliMode = if (res.renderType == "still") "still" else "render"
            appendTerminalEntry(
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
                    localFile != null -> repository.saveGeneratedFileAttachment(
                        sourceFile = localFile,
                        mimeType = res.mimeType,
                        explicitFileName = res.fileName,
                        badgeLabel = badge,
                        viewport = res.compositionId,
                        comparisonGroup = "remotion_render",
                        qaRoundLabel = if (res.renderType == "still") "Still" else "Render",
                        qaMetricsSummary = "${res.compositionId} • $sizeLabel",
                    ).also {
                        runCatching { localFile.delete() }
                    }
                    !res.base64Data.isNullOrBlank() -> repository.saveGeneratedImageAttachment(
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
                val renderArtifact = com.adamstudio.workspace.data.model.RemotionRenderArtifact(
                    fileName = res.fileName,
                    mimeType = res.mimeType,
                    compositionId = res.compositionId,
                    codec = res.codec,
                    renderType = res.renderType,
                    sizeBytes = res.sizeBytes,
                    localFilePath = resolvedPath,
                    previewDownloadUrl = res.previewDownloadUrl,
                )
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: ws
                    val nextMsgs = if (savedAtt != null) {
                        val msgs = latest.messages
                        val lastMsg = msgs.lastOrNull()
                        if (lastMsg != null && lastMsg.role == "assistant" && !lastMsg.isStreaming) {
                            val updatedLast = lastMsg.copy(
                                attachments = (lastMsg.attachments.orEmpty() + savedAtt),
                            )
                            msgs.dropLast(1) + updatedLast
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
                    openDialog(
                        StudioDialog.ImagePreview(
                            dataBase64 = res.base64Data.orEmpty(),
                            mimeType = res.mimeType,
                            title = "${res.fileName} (${res.compositionId})",
                            filePath = resolvedPath,
                            canSaveToWorkspace = savedAtt != null,
                            attachment = savedAtt,
                        )
                    )
                    showToast("Snapshot ${res.fileName} siap!")
                } else if (!res.base64Data.isNullOrBlank() || !resolvedPath.isNullOrBlank()) {
                    openDialog(
                        StudioDialog.MediaPreview(
                            dataBase64 = res.base64Data.orEmpty(),
                            mimeType = res.mimeType,
                            title = "${res.fileName} (${res.compositionId})",
                            filePath = resolvedPath,
                            isVideo = true,
                        )
                    )
                    showToast("Video ${res.fileName} siap diputar & diunduh!")
                } else {
                    showToast(res.downloadWarning ?: res.message ?: "Render selesai (${res.fileName})! Cek URL preview.")
                }
            } else {
                showToast(res.message ?: "Gagal merender Remotion di Daytona VM")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            showToast(e.message ?: "Gagal merender Remotion")
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.generateQuickRemotionAudioImpl(
    kind: String,
    style: String,
    voiceText: String = "",
    voiceName: String = "Kore",
    durationSec: Double = 8.0,
) {
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val cleanKind = kind.trim().lowercase().ifBlank { "bgm" }
    val cfg = settings.value
    viewModelScope.launch {
        try {
            val generated = withContext(Dispatchers.IO) {
                when (cleanKind) {
                    "voiceover", "tts", "narration" -> {
                        val script = voiceText.trim()
                        if (script.isBlank()) {
                            error("Teks narasi voiceover tidak boleh kosong")
                        }
                        val cacheDir = File(getApplication<Application>().cacheDir, "remotion_tts").apply { mkdirs() }
                        val wavBytes = if (cfg.apiKey.isNotBlank() && !cfg.demoMode) {
                            geminiEngine.generateVoiceoverWav(
                                scriptText = script,
                                voiceName = voiceName,
                                rawApiKeys = cfg.apiKey,
                                geminiBaseUrl = cfg.geminiBaseUrl,
                            ).getOrNull()?.first
                        } else {
                            null
                        } ?: ttsController.synthesizeToWavBytes(cacheDir, script)
                            ?: error("Gagal mensintesis suara (Gemini TTS maupun TTS offline tidak tersedia)")

                        val path = com.adamstudio.workspace.domain.RemotionAudioGenerator.normalizeAudioPath(
                            rawPath = null,
                            kind = "voiceover",
                            styleOrName = voiceName,
                            ext = "wav",
                        )
                        val dur = com.adamstudio.workspace.domain.RemotionAudioGenerator.estimateWavDurationSec(wavBytes, 24_000)
                        val cues = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildWordCaptionCues(script, dur, wavBytes)
                        com.adamstudio.workspace.domain.GeneratedRemotionAudio(
                            path = path,
                            publicUrl = "/" + path.removePrefix("public/"),
                            staticFileArg = com.adamstudio.workspace.domain.RemotionAudioGenerator.toStaticFileArg(path),
                            mimeType = "audio/wav",
                            wavBytes = wavBytes,
                            dataUri = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildAudioDataUri(wavBytes, "audio/wav"),
                            durationSec = dur,
                            sampleRate = 24_000,
                            source = "tts:$voiceName",
                            captions = cues,
                        )
                    }
                    "sfx" -> com.adamstudio.workspace.domain.RemotionAudioGenerator.generateSfxTrack(style = style)
                    else -> com.adamstudio.workspace.domain.RemotionAudioGenerator.generateBgmTrack(
                        style = style,
                        durationSec = durationSec,
                    )
                }
            }
            var captionsCreated = false
            val audioDurationFrames = kotlin.math.ceil(generated.durationSec * 30.0).toInt().coerceAtLeast(15)
            updateConversationById(targetConvId, fallback = conv) { latest ->
                var nextWs = WorkspaceEngine.upsertWorkspaceFile(
                    latest.workspace ?: WorkspaceEngine.createEmptyWorkspace(),
                    generated.path,
                    generated.dataUri,
                )
                if (generated.captions.isNotEmpty()) {
                    val capTs = com.adamstudio.workspace.domain.RemotionAudioGenerator.buildCaptionsTsFile(
                        cues = generated.captions,
                        fps = 30,
                        audioPath = generated.staticFileArg,
                        durationFrames = audioDurationFrames,
                    )
                    nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, "src/remotion/captions.ts", capTs)
                    captionsCreated = true
                } else if (cleanKind !in setOf("sfx", "voiceover", "tts", "narration")) {
                    val existingTypes = nextWs.files["src/remotion/types.ts"]?.content
                    if (existingTypes != null) {
                        val updatedTypes = com.adamstudio.workspace.domain.RemotionAudioGenerator.updateBgmPathInTypesTs(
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
            if (conv.workspace?.daytonaSandboxId != null || conv.builderMode.usesEmergentHarness) {
                scheduleDebouncedVmSyncImpl(targetConvId, delayMs = 600L)
            }
            val msg = buildString {
                append("Audio tersimpan ke ${generated.path}")
                if (captionsCreated) append(" + src/remotion/captions.ts")
            }
            showToast(msg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            showToast(e.message ?: "Gagal membuat audio Remotion")
        }
    }
}

internal fun StudioViewModel.stopDaytonaSandboxImpl() {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val sbId = conv.workspace?.daytonaSandboxId ?: return
    if (sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Menghentikan Daytona VM")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            val ok = runCatching {
                daytonaClient.stopSandbox(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
            }.getOrDefault(false)
            val duration = System.currentTimeMillis() - started
            if (ok) {
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: return@updateConversationById latest
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaPreviewUrl = null,
                            daytonaPreviewToken = null,
                            hostingTunnelUrl = null,
                            hostingTunnelProvider = null,
                            hostingMode = if (latestWs.hostingMode == "production") "stopped" else latestWs.hostingMode,
                        )
                    )
                }
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "info",
                        command = "daytona stop $sbId",
                        output = "Sandbox VM dihentikan untuk menghemat kredit.",
                        durationMs = duration,
                        exitCode = 0,
                    ),
                    convId = targetConvId,
                )
                showToast("Daytona VM dihentikan (hemat kredit)")
                vmTelemetryByConv.remove(targetConvId)
                vmTelemetryErrorByConv.remove(targetConvId)
                if (targetConvId == currentSessionKey()) {
                    _vmTelemetry.value = null
                    _vmTelemetryError.value = null
                }
            } else {
                showToast("Gagal menghentikan Daytona VM")
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.selectWorkspacePortImpl(port: Int) {
    if (port !in 1024..65535) return
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    if (ws.selectedPort == port) return
    viewModelScope.launch {
        updateConversationById(conv.id, fallback = conv) { latest ->
            val latestWs = latest.workspace ?: return@updateConversationById latest
            latest.copy(workspace = latestWs.copy(selectedPort = port))
        }
    }
}

internal fun StudioViewModel.attachDaytonaSandboxImpl(sandboxId: String, port: Int = 5173) {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        showToast("Masih ada proses Daytona VM yang sedang berjalan…")
        return
    }
    setDaytonaBusyFor(targetConvId, true, "Menghubungkan VM $sandboxId")
    viewModelScope.launch {
        var shouldAutoSync = false
        try {
            val res = runCatching {
                daytonaClient.invalidateSandboxCache(sandboxId)
                val activeId = daytonaClient.ensureSandbox(sandboxId, conv.workspace?.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                runCatching { daytonaClient.resumeHostingOnBootIfConfiguredImpl(activeId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl) }
                val preview = runCatching { daytonaClient.getPreviewUrl(activeId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrNull()
                val tele = daytonaClient.inspectVmTelemetry(activeId, targetPort = port, apiKey = cfg.daytonaApiKey, apiUrl = cfg.daytonaApiUrl).getOrNull()
                Triple(activeId, preview, tele)
            }
            res.onSuccess { (activeId, preview, tele) ->
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: WorkspaceEngine.createEmptyWorkspace()
                    val switchedSandbox = latestWs.daytonaSandboxId != activeId
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaSandboxId = activeId,
                            daytonaPreviewUrl = preview?.first,
                            daytonaPreviewToken = preview?.second,
                            selectedPort = port,
                            vmBacked = latestWs.vmBacked && !switchedSandbox,
                            vmFileTree = if (switchedSandbox) emptyList() else latestWs.vmFileTree,
                            vmTotalFiles = if (switchedSandbox) 0 else latestWs.vmTotalFiles,
                            hostingMode = tele?.hostingMode ?: if (switchedSandbox) "dev" else latestWs.hostingMode,
                            hostingAlwaysOn = tele?.autoStopInterval?.let { it == 0 }
                                ?: if (switchedSandbox) false else latestWs.hostingAlwaysOn,
                            hostingPublic = tele?.isPublic ?: if (switchedSandbox) true else latestWs.hostingPublic,
                            hostingTunnelUrl = if (tele != null) tele.hostingTunnelUrl else if (switchedSandbox) null else latestWs.hostingTunnelUrl,
                            hostingTunnelProvider = if (tele != null) tele.hostingTunnelProvider else if (switchedSandbox) null else latestWs.hostingTunnelProvider,
                        )
                    )
                }
                if (tele != null) {
                    val prevHist = vmTelemetryHistoryByConv[targetConvId].orEmpty().filter { it.sandboxId == tele.sandboxId }
                    val nextHist = (prevHist + tele).takeLast(18)
                    vmTelemetryByConv[targetConvId] = tele
                    vmTelemetryHistoryByConv[targetConvId] = nextHist
                    vmTelemetryErrorByConv.remove(targetConvId)
                    if (targetConvId == currentSessionKey()) {
                        _vmTelemetry.value = tele
                        _vmTelemetryHistory.value = nextHist
                        _vmTelemetryError.value = null
                    }
                } else {
                    inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
                }
                showToast("Terhubung ke VM $activeId")
                val latestFiles = conversations.value.find { it.id == targetConvId }?.workspace?.files.orEmpty()
                if (latestFiles.isEmpty()) {
                    setDaytonaBusyFor(targetConvId, true, "Mengambil file dari VM $activeId")
                    pullFilesFromDaytonaSuspend(targetConvId)
                } else {
                    shouldAutoSync = true
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                showToast(err.message ?: "Gagal menghubungkan VM")
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
        if (shouldAutoSync) {
            scheduleDebouncedVmSyncImpl(targetConvId, delayMs = 250L)
        }
    }
}

internal suspend fun StudioViewModel.deleteDaytonaSandboxImpl(sandboxId: String): Boolean {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return false
    }
    val delRes = daytonaClient.deleteSandboxResult(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
    if (delRes.isFailure) {
        showToast(delRes.exceptionOrNull()?.message ?: "Gagal menghapus sandbox $sandboxId")
        return false
    }
    val affectedConvs = conversations.value.filter { it.workspace?.daytonaSandboxId == sandboxId }
    affectedConvs.forEach { targetConv ->
        updateConversationById(targetConv.id, fallback = targetConv) { latest ->
            val latestWs = latest.workspace ?: return@updateConversationById latest
            if (latestWs.daytonaSandboxId != sandboxId) return@updateConversationById latest
            latest.copy(
                workspace = latestWs.copy(
                    daytonaSandboxId = null,
                    daytonaPreviewUrl = null,
                    daytonaPreviewToken = null,
                    hostingTunnelUrl = null,
                    hostingTunnelProvider = null,
                    hostingMode = "dev",
                    vmFileTree = emptyList(),
                    vmTotalFiles = 0,
                    vmBacked = false,
                )
            )
        }
        vmTelemetryByConv.remove(targetConv.id)
        vmTelemetryHistoryByConv.remove(targetConv.id)
        vmTelemetryErrorByConv.remove(targetConv.id)
        if (targetConv.id == currentSessionKey()) {
            _vmTelemetry.value = null
            _vmTelemetryHistory.value = emptyList()
            _vmTelemetryError.value = null
        }
    }
    showToast("Sandbox $sandboxId dihapus")
    return true
}

internal suspend fun StudioViewModel.listDaytonaSandboxesResultImpl(): Result<List<DaytonaSandboxSummary>> {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi di Settings"))
    }
    return daytonaClient.listSandboxesResult(cfg.daytonaApiKey, cfg.daytonaApiUrl)
}

internal suspend fun StudioViewModel.listDaytonaSandboxesImpl(): List<DaytonaSandboxSummary> =
    listDaytonaSandboxesResultImpl().getOrDefault(emptyList())

internal fun StudioViewModel.inspectDaytonaVmImpl(
    silent: Boolean = false,
    targetConversationId: String? = null,
) {
    val cfg = settings.value
    val targetConvId = targetConversationId ?: activeConversationId.value ?: return
    val conv = conversations.value.find { it.id == targetConvId } ?: return
    val ws = conv.workspace
    val sbId = ws?.daytonaSandboxId
    if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
        if (!silent) showToast("Daytona VM belum terhubung")
        return
    }
    if (sessionRegistry.isVmTelemetryLoading(targetConvId)) return
    val cwdForConv = terminalCwdByConv[targetConvId] ?: "~/adam-app"
    setVmTelemetryLoadingFor(targetConvId, true)
    vmTelemetryErrorByConv.remove(targetConvId)
    if (targetConvId == currentSessionKey()) _vmTelemetryError.value = null
    viewModelScope.launch {
        try {
            val started = System.currentTimeMillis()
            val res = daytonaClient.inspectVmTelemetry(
                sandboxId = sbId,
                currentCwd = cwdForConv,
                targetPort = ws.selectedPort,
                apiKey = cfg.daytonaApiKey,
                apiUrl = cfg.daytonaApiUrl,
            )
            val duration = System.currentTimeMillis() - started
            res.onSuccess { tele ->
                val prevHist = vmTelemetryHistoryByConv[targetConvId].orEmpty().filter { it.sandboxId == tele.sandboxId }
                val nextHist = (prevHist + tele).takeLast(18)
                vmTelemetryByConv[targetConvId] = tele
                vmTelemetryHistoryByConv[targetConvId] = nextHist
                vmTelemetryErrorByConv.remove(targetConvId)
                if (targetConvId == currentSessionKey()) {
                    _vmTelemetry.value = tele
                    _vmTelemetryHistory.value = nextHist
                    _vmTelemetryError.value = null
                }
                val serverAlive = tele.devServerRunning || tele.hostingSupervisorAlive || ws.selectedPort in tele.listeningPorts
                val missingPreviewPair = if (serverAlive && ws.daytonaPreviewUrl.isNullOrBlank()) {
                    runCatching {
                        daytonaClient.getPreviewUrl(tele.sandboxId, ws.selectedPort, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    }.getOrNull()
                } else {
                    null
                }
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: return@updateConversationById latest
                    if (latestWs.daytonaSandboxId != tele.sandboxId) return@updateConversationById latest
                    val resolvedUrl = if (latestWs.daytonaPreviewUrl.isNullOrBlank()) {
                        missingPreviewPair?.first?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaPreviewUrl = resolvedUrl ?: latestWs.daytonaPreviewUrl,
                            daytonaPreviewToken = if (resolvedUrl != null) missingPreviewPair?.second else latestWs.daytonaPreviewToken,
                            deployNonce = if (resolvedUrl != null) latestWs.deployNonce + 1 else latestWs.deployNonce,
                            vmBacked = if (serverAlive) true else latestWs.vmBacked,
                            hostingMode = tele.hostingMode ?: if (serverAlive && latestWs.hostingMode.isBlank()) "dev" else latestWs.hostingMode,
                            hostingAlwaysOn = tele.autoStopInterval?.let { it == 0 } ?: latestWs.hostingAlwaysOn,
                            hostingPublic = tele.isPublic,
                            hostingTunnelUrl = tele.hostingTunnelUrl,
                            hostingTunnelProvider = tele.hostingTunnelProvider,
                            vmTotalFiles = if (tele.workspaceFileCount > 0) tele.workspaceFileCount else latestWs.vmTotalFiles,
                        )
                    )
                }
                if (!silent) {
                    val portsLabel = if (tele.listeningPorts.isEmpty()) "tidak ada" else tele.listeningPorts.joinToString(", ") { ":$it" }
                    appendTerminalEntry(
                        TerminalEntry(
                            id = StudioFormatUtils.generateId(),
                            kind = "info",
                            command = "daytona inspect $sbId",
                            cwd = cwdForConv,
                            durationMs = duration,
                            exitCode = 0,
                            output = buildString {
                                appendLine("Sandbox : ${tele.sandboxId} (${tele.state.uppercase()})")
                                appendLine("Runtime : Node ${tele.nodeVersion} • npm ${tele.npmVersion} • Python ${tele.pythonVersion} • Git ${tele.gitVersion}")
                                appendLine("Resource: Load ${tele.cpuLoad} • RAM ${tele.memoryUsedMb}/${tele.memoryTotalMb} MB • Disk ${tele.diskSummary} (${tele.diskUsedPct}%)")
                                appendLine("Server  : ${if (tele.devServerRunning) (tele.devServerPid?.let { "RUNNING PID $it" } ?: "RUNNING :${ws.selectedPort}") else "STOPPED"} • Ports: $portsLabel")
                                append("Files   : ${tele.workspaceFileCount} file di ~/adam-app")
                            },
                        ),
                        convId = targetConvId,
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val msg = err.message ?: "Gagal memeriksa telemetri VM"
                vmTelemetryErrorByConv[targetConvId] = msg
                if (targetConvId == currentSessionKey()) _vmTelemetryError.value = msg
                if (!silent) showToast(msg)
            }
        } finally {
            setVmTelemetryLoadingFor(targetConvId, false)
        }
    }
}

internal suspend fun StudioViewModel.startDaytonaSandboxByIdImpl(sandboxId: String): Boolean {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return false
    }
    val startRes = daytonaClient.startSandboxResult(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
    if (startRes.isFailure) {
        showToast(startRes.exceptionOrNull()?.message ?: "Gagal memulai sandbox $sandboxId")
        return false
    }
    showToast("Memulai sandbox $sandboxId…")
    val targetConv = conversations.value.find { it.workspace?.daytonaSandboxId == sandboxId }
        ?: activeConversation.value
    val ensureRes = daytonaClient.ensureSandbox(
        sandboxId,
        targetConv?.workspace?.projectId.orEmpty(),
        cfg.daytonaApiKey,
        cfg.daytonaApiUrl,
    )
    if (ensureRes.isFailure) {
        showToast(ensureRes.exceptionOrNull()?.message ?: "Sandbox $sandboxId gagal aktif")
        return false
    }
    if (targetConv?.workspace?.daytonaSandboxId == sandboxId) {
        val port = targetConv.workspace.selectedPort
        runCatching { daytonaClient.resumeHostingOnBootIfConfiguredImpl(sandboxId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl) }
        val preview = runCatching { daytonaClient.getPreviewUrl(sandboxId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrNull()
        if (preview != null) {
            updateConversationById(targetConv.id, fallback = targetConv) { latest ->
                val latestWs = latest.workspace ?: return@updateConversationById latest
                latest.copy(
                    workspace = latestWs.copy(
                        daytonaPreviewUrl = preview.first,
                        daytonaPreviewToken = preview.second,
                    )
                )
            }
        }
        inspectDaytonaVmImpl(silent = true, targetConversationId = targetConv.id)
    }
    showToast("Sandbox $sandboxId aktif!")
    return true
}

internal suspend fun StudioViewModel.stopDaytonaSandboxByIdImpl(sandboxId: String): Boolean {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return false
    }
    val stopRes = daytonaClient.stopSandboxResult(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
    if (stopRes.isFailure) {
        showToast(stopRes.exceptionOrNull()?.message ?: "Gagal menghentikan sandbox $sandboxId")
        return false
    }
    repeat(15) {
        val st = runCatching {
            daytonaClient.getSandboxSummary(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrNull()?.state?.lowercase()
        }.getOrNull()
        if (st in setOf("stopped", "archived")) return@repeat
        delay(1000)
    }
    val affectedConvs = conversations.value.filter { it.workspace?.daytonaSandboxId == sandboxId }
    affectedConvs.forEach { targetConv ->
        updateConversationById(targetConv.id, fallback = targetConv) { latest ->
            val latestWs = latest.workspace ?: return@updateConversationById latest
            latest.copy(
                workspace = latestWs.copy(
                    daytonaPreviewUrl = null,
                    daytonaPreviewToken = null,
                    hostingTunnelUrl = null,
                    hostingTunnelProvider = null,
                    hostingMode = if (latestWs.hostingMode == "production") "stopped" else latestWs.hostingMode,
                )
            )
        }
        vmTelemetryByConv.remove(targetConv.id)
        vmTelemetryErrorByConv.remove(targetConv.id)
        if (targetConv.id == currentSessionKey()) {
            _vmTelemetry.value = null
            _vmTelemetryError.value = null
        }
    }
    showToast("Sandbox $sandboxId dihentikan")
    return true
}

internal suspend fun StudioViewModel.readDaytonaEnvImpl(): Result<String> {
    val cfg = settings.value
    val sbId = activeConversation.value?.workspace?.daytonaSandboxId
        ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
    if (cfg.daytonaApiKey.isBlank()) return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
    return daytonaClient.readEnvFile(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
}

internal suspend fun StudioViewModel.saveDaytonaEnvImpl(content: String): Result<Unit> {
    val cfg = settings.value
    val conv = activeConversation.value
        ?: return Result.failure(IllegalStateException("Percakapan belum aktif"))
    val sbId = conv.workspace?.daytonaSandboxId
        ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
    if (cfg.daytonaApiKey.isBlank()) return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
    val res = daytonaClient.writeEnvFile(sbId, content, cfg.daytonaApiKey, cfg.daytonaApiUrl)
    res.onSuccess {
        appendTerminalEntry(
            TerminalEntry(
                id = StudioFormatUtils.generateId(),
                kind = "success",
                command = "write ~/.adam-app/.env",
                cwd = "~/adam-app",
                output = "Environment variables (.env) disimpan ke Daytona VM (${content.lines().count { it.contains('=') && !it.trimStart().startsWith('#') }} key).",
                exitCode = 0,
            ),
            convId = conv.id,
        )
        showToast(".env disimpan ke Daytona VM")
    }
    return res
}

internal fun StudioViewModel.deployProductionHostImpl(
    port: Int = 5173,
    alwaysOn: Boolean = true,
    makePublic: Boolean = true,
    startTunnel: Boolean = false,
) {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    if (ws.files.isEmpty()) {
        showToast("Workspace masih kosong")
        return
    }
    if (sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Deploy Production Host :$port")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            val status = daytonaClient.deployProductionHost(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port),
                deletedPaths = ws.deletedPaths,
                port = port,
                alwaysOn = alwaysOn,
                makePublic = makePublic,
                startTunnel = startTunnel,
                tunnelToken = cfg.cloudflareTunnelToken.takeIf { it.isNotBlank() },
                tunnelPublicUrl = cfg.cloudflareTunnelUrl.takeIf { it.isNotBlank() },
                allowFallbackTunnel = cfg.cloudflareTunnelFallback,
                apiKey = cfg.daytonaApiKey,
                apiUrl = cfg.daytonaApiUrl,
            )
            val duration = System.currentTimeMillis() - started
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = if (status.ok) "success" else "error",
                    command = "deploy-production-host :$port${if (alwaysOn) " --always-on" else ""}",
                    output = status.output?.ifBlank { status.message } ?: status.message.orEmpty(),
                    durationMs = duration,
                    exitCode = if (status.ok) 0 else 1,
                ),
                convId = targetConvId,
            )
            if (status.ok) {
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: ws
                    val portChanged = latestWs.selectedPort != port
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaSandboxId = status.sandboxId,
                            daytonaPreviewUrl = status.hostingUrl,
                            daytonaPreviewToken = status.previewToken,
                            selectedPort = port,
                            deployNonce = latestWs.deployNonce + 1,
                            vmBacked = true,
                            deletedPaths = emptyList(),
                            hostingMode = "production",
                            hostingAlwaysOn = alwaysOn,
                            hostingPublic = makePublic,
                            hostingTunnelUrl = status.tunnelUrl ?: if (portChanged) null else latestWs.hostingTunnelUrl,
                            hostingTunnelProvider = status.tunnelProvider ?: if (portChanged) null else latestWs.hostingTunnelProvider,
                        ),
                    )
                }
                showToast("Production Host aktif (${status.stackSummary})!")
                inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
            } else {
                if (!status.sandboxId.isNullOrBlank()) {
                    updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: ws
                        latest.copy(
                            workspace = latestWs.copy(
                                daytonaSandboxId = status.sandboxId,
                                vmBacked = latestWs.vmBacked && latestWs.daytonaSandboxId == status.sandboxId,
                            )
                        )
                    }
                }
                showToast(status.message ?: "Gagal menjalankan Production Host")
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.restartHostingServiceImpl(port: Int = 5173) {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val sbId = conv.workspace?.daytonaSandboxId ?: return
    if (cfg.daytonaApiKey.isBlank()) return
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        showToast("Masih ada proses Daytona VM yang sedang berjalan…")
        return
    }
    setDaytonaBusyFor(targetConvId, true, "Restart Production Service :$port")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            val status = daytonaClient.restartHostingService(sbId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl)
            val duration = System.currentTimeMillis() - started
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = if (status.ok) "success" else "error",
                    command = "restart-hosting-service :$port",
                    output = status.output?.ifBlank { status.message } ?: status.message.orEmpty(),
                    durationMs = duration,
                    exitCode = if (status.ok) 0 else 1,
                ),
                convId = targetConvId,
            )
            if (status.ok) {
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: return@updateConversationById latest
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaPreviewUrl = status.hostingUrl ?: latestWs.daytonaPreviewUrl,
                            daytonaPreviewToken = status.previewToken ?: latestWs.daytonaPreviewToken,
                            selectedPort = status.port,
                            deployNonce = latestWs.deployNonce + 1,
                            hostingMode = "production",
                            hostingAlwaysOn = status.alwaysOnEnabled,
                            hostingPublic = status.isPublic,
                            hostingTunnelUrl = status.tunnelUrl,
                            hostingTunnelProvider = status.tunnelProvider,
                        ),
                    )
                }
                showToast("Production Service di-restart di :${status.port}")
                inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
            } else {
                showToast(status.message ?: "Restart service gagal")
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.stopHostingServiceImpl(port: Int = 5173) {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val sbId = conv.workspace?.daytonaSandboxId ?: return
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        showToast("Masih ada proses Daytona VM yang sedang berjalan…")
        return
    }
    setDaytonaBusyFor(targetConvId, true, "Menghentikan Service Hosting :$port")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            val status = daytonaClient.stopHostingService(sbId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl)
            val duration = System.currentTimeMillis() - started
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = if (status.ok) "info" else "error",
                    command = "stop-hosting-service :$port",
                    output = status.output?.ifBlank { status.message } ?: status.message.orEmpty(),
                    durationMs = duration,
                    exitCode = if (status.ok) 0 else 1,
                ),
                convId = targetConvId,
            )
            if (status.ok) {
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: return@updateConversationById latest
                    latest.copy(
                        workspace = latestWs.copy(
                            hostingMode = "stopped",
                            hostingTunnelUrl = null,
                            hostingTunnelProvider = null,
                        ),
                    )
                }
                vmTelemetryByConv[targetConvId]?.takeIf { it.sandboxId == sbId }?.let { cur ->
                    val next = cur.copy(
                        hostingMode = "stopped",
                        hostingSupervisorAlive = false,
                        hostingTunnelUrl = null,
                        hostingTunnelProvider = null,
                    )
                    vmTelemetryByConv[targetConvId] = next
                    if (targetConvId == currentSessionKey()) _vmTelemetry.value = next
                }
                showToast("Service hosting dihentikan (VM tetap aktif)")
                inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
            } else {
                showToast(status.message ?: "Gagal menghentikan service hosting")
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.startQuickTunnelImpl(port: Int = 5173) {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val sbId = conv.workspace?.daytonaSandboxId ?: return
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        showToast("Masih ada proses Daytona VM yang sedang berjalan…")
        return
    }
    setDaytonaBusyFor(targetConvId, true, "Membuka Tunnel :$port")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            val res = daytonaClient.startQuickTunnelDetailed(
                sandboxId = sbId,
                port = port,
                tunnelToken = cfg.cloudflareTunnelToken.takeIf { it.isNotBlank() },
                customPublicUrl = cfg.cloudflareTunnelUrl.takeIf { it.isNotBlank() },
                allowFallbackTunnel = cfg.cloudflareTunnelFallback,
                apiKey = cfg.daytonaApiKey,
                apiUrl = cfg.daytonaApiUrl,
            )
            val duration = System.currentTimeMillis() - started
            res.onSuccess { tunnel ->
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: return@updateConversationById latest
                    latest.copy(
                        workspace = latestWs.copy(
                            hostingTunnelUrl = tunnel.url,
                            hostingTunnelProvider = tunnel.provider,
                        ),
                    )
                }
                vmTelemetryByConv[targetConvId]?.takeIf { it.sandboxId == sbId }?.let { cur ->
                    val next = cur.copy(
                        hostingTunnelUrl = tunnel.url,
                        hostingTunnelProvider = tunnel.provider,
                    )
                    vmTelemetryByConv[targetConvId] = next
                    if (targetConvId == currentSessionKey()) _vmTelemetry.value = next
                }
                val providerLabel = when (tunnel.provider) {
                    "cloudflare-named" -> "Cloudflare Named Tunnel"
                    "localhost.run" -> "Fallback Tunnel (localhost.run)"
                    "pinggy" -> "Fallback Tunnel (pinggy)"
                    else -> "Cloudflare Quick Tunnel"
                }
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "success",
                        command = "cloudflared tunnel :$port (${tunnel.provider})",
                        output = "$providerLabel aktif: ${tunnel.url}",
                        durationMs = duration,
                        exitCode = 0,
                    ),
                    convId = targetConvId,
                )
                showToast("$providerLabel aktif!")
                inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val errMsg = err.message ?: "Gagal membuka Cloudflare Tunnel"
                appendTerminalEntry(
                    TerminalEntry(
                        id = StudioFormatUtils.generateId(),
                        kind = "error",
                        command = "cloudflared tunnel :$port",
                        output = errMsg,
                        durationMs = duration,
                        exitCode = 1,
                    ),
                    convId = targetConvId,
                )
                showToast(errMsg)
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.stopQuickTunnelImpl() {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val sbId = conv.workspace?.daytonaSandboxId ?: return
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        showToast("Masih ada proses Daytona VM yang sedang berjalan…")
        return
    }
    setDaytonaBusyFor(targetConvId, true, "Menghentikan Tunnel")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
            daytonaClient.stopQuickTunnel(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                .onSuccess {
                    updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: return@updateConversationById latest
                        latest.copy(
                            workspace = latestWs.copy(
                                hostingTunnelUrl = null,
                                hostingTunnelProvider = null,
                            ),
                        )
                    }
                    vmTelemetryByConv[targetConvId]?.takeIf { it.sandboxId == sbId }?.let { cur ->
                        val next = cur.copy(
                            hostingTunnelUrl = null,
                            hostingTunnelProvider = null,
                        )
                        vmTelemetryByConv[targetConvId] = next
                        if (targetConvId == currentSessionKey()) _vmTelemetry.value = next
                    }
                    appendTerminalEntry(
                        TerminalEntry(
                            id = StudioFormatUtils.generateId(),
                            kind = "info",
                            command = "stop-tunnel",
                            output = "Tunnel dihentikan.",
                            durationMs = System.currentTimeMillis() - started,
                            exitCode = 0,
                        ),
                        convId = targetConvId,
                    )
                    showToast("Tunnel dihentikan")
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    showToast(err.message ?: "Gagal menghentikan tunnel")
                }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal suspend fun StudioViewModel.checkHostingHealthImpl(port: Int = 5173): Result<DaytonaHostingHealth> {
    val cfg = settings.value
    val sbId = activeConversation.value?.workspace?.daytonaSandboxId
        ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
    if (cfg.daytonaApiKey.isBlank()) {
        return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
    }
    return daytonaClient.checkHostingHealth(sbId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl)
}

internal fun StudioViewModel.updateCloudflareTunnelConfigImpl(
    token: String,
    customUrl: String,
    allowFallback: Boolean,
) {
    val current = settings.value
    updateSettings(
        current.copy(
            cloudflareTunnelToken = token.trim(),
            cloudflareTunnelUrl = customUrl.trim(),
            cloudflareTunnelFallback = allowFallback,
        ),
    )
    showToast("Konfigurasi Tunnel disimpan")
}

internal fun StudioViewModel.updateSandboxAutoStopImpl(intervalMinutes: Int) {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    val sbId = ws.daytonaSandboxId ?: return
    if (cfg.daytonaApiKey.isBlank() || sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Atur Auto-Stop ${intervalMinutes}m")
    viewModelScope.launch {
        try {
            daytonaClient.setAutoStopInterval(sbId, intervalMinutes, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                .onSuccess {
                    val isAlways = intervalMinutes == 0
                    updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: return@updateConversationById latest
                        latest.copy(workspace = latestWs.copy(hostingAlwaysOn = isAlways))
                    }
                    val cur = vmTelemetryByConv[targetConvId] ?: DaytonaVmTelemetry(
                        sandboxId = sbId,
                        isPublic = ws.hostingPublic,
                        hostingMode = ws.hostingMode,
                    )
                    val next = cur.copy(autoStopInterval = intervalMinutes)
                    vmTelemetryByConv[targetConvId] = next
                    if (targetConvId == currentSessionKey()) _vmTelemetry.value = next
                    showToast(if (isAlways) "Always-On VM aktif (Auto-Stop = 0m)" else "Auto-Stop diatur ke ${intervalMinutes}m")
                }
                .onFailure { showToast(it.message ?: "Gagal mengatur Auto-Stop") }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.updateSandboxAutoArchiveImpl(intervalMinutes: Int) {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    val sbId = ws.daytonaSandboxId ?: return
    if (cfg.daytonaApiKey.isBlank() || sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Atur Auto-Archive ${intervalMinutes}m")
    viewModelScope.launch {
        try {
            daytonaClient.setAutoArchiveInterval(sbId, intervalMinutes, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                .onSuccess {
                    val cur = vmTelemetryByConv[targetConvId] ?: DaytonaVmTelemetry(
                        sandboxId = sbId,
                        isPublic = ws.hostingPublic,
                        autoStopInterval = if (ws.hostingAlwaysOn) 0 else 15,
                        hostingMode = ws.hostingMode,
                    )
                    val next = cur.copy(autoArchiveInterval = intervalMinutes)
                    vmTelemetryByConv[targetConvId] = next
                    if (targetConvId == currentSessionKey()) _vmTelemetry.value = next
                    showToast("Auto-Archive diatur ke ${intervalMinutes}m")
                }
                .onFailure { showToast(it.message ?: "Gagal mengatur Auto-Archive") }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.updateSandboxAutoDeleteImpl(intervalMinutes: Int) {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    val sbId = ws.daytonaSandboxId ?: return
    if (cfg.daytonaApiKey.isBlank() || sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Atur Auto-Delete $intervalMinutes")
    viewModelScope.launch {
        try {
            daytonaClient.setAutoDeleteInterval(sbId, intervalMinutes, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                .onSuccess {
                    val cur = vmTelemetryByConv[targetConvId] ?: DaytonaVmTelemetry(
                        sandboxId = sbId,
                        isPublic = ws.hostingPublic,
                        autoStopInterval = if (ws.hostingAlwaysOn) 0 else 15,
                        hostingMode = ws.hostingMode,
                    )
                    val next = cur.copy(autoDeleteInterval = intervalMinutes)
                    vmTelemetryByConv[targetConvId] = next
                    if (targetConvId == currentSessionKey()) _vmTelemetry.value = next
                    showToast(if (intervalMinutes < 0) "Auto-Delete dinonaktifkan (-1)" else "Auto-Delete diatur ke ${intervalMinutes}m")
                }
                .onFailure { showToast(it.message ?: "Gagal mengatur Auto-Delete") }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.updateSandboxPublicImpl(isPublic: Boolean) {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    val sbId = ws.daytonaSandboxId ?: return
    if (cfg.daytonaApiKey.isBlank() || sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, if (isPublic) "Ubah VM ke Public" else "Ubah VM ke Private")
    viewModelScope.launch {
        try {
            daytonaClient.setSandboxPublic(sbId, isPublic, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                .onSuccess {
                    updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: return@updateConversationById latest
                        latest.copy(workspace = latestWs.copy(hostingPublic = isPublic))
                    }
                    val cur = vmTelemetryByConv[targetConvId] ?: DaytonaVmTelemetry(
                        sandboxId = sbId,
                        autoStopInterval = if (ws.hostingAlwaysOn) 0 else 15,
                        hostingMode = ws.hostingMode,
                    )
                    val next = cur.copy(isPublic = isPublic)
                    vmTelemetryByConv[targetConvId] = next
                    if (targetConvId == currentSessionKey()) _vmTelemetry.value = next
                    showToast(if (isPublic) "Preview VM sekarang Public" else "Preview VM sekarang Private")
                }
                .onFailure { showToast(it.message ?: "Gagal mengubah visibilitas VM") }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.restartActiveSandboxImpl() {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    val sbId = ws.daytonaSandboxId ?: return
    if (cfg.daytonaApiKey.isBlank() || sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Restart Daytona VM $sbId")
    viewModelScope.launch {
        try {
            daytonaClient.restartSandboxAndResumeHosting(sbId, ws.selectedPort, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                .onSuccess { resumed ->
                    val preview = runCatching { daytonaClient.getPreviewUrl(sbId, ws.selectedPort, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrNull()
                    if (preview != null) {
                        updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: ws
                            latest.copy(
                                workspace = latestWs.copy(
                                    daytonaPreviewUrl = preview.first,
                                    daytonaPreviewToken = preview.second,
                                    deployNonce = latestWs.deployNonce + 1,
                                    hostingTunnelUrl = null,
                                    hostingTunnelProvider = null,
                                ),
                            )
                        }
                    } else {
                        updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: ws
                            latest.copy(
                                workspace = latestWs.copy(
                                    hostingTunnelUrl = null,
                                    hostingTunnelProvider = null,
                                ),
                            )
                        }
                    }
                    vmTelemetryByConv[targetConvId]?.takeIf { it.sandboxId == sbId }?.let { cur ->
                        val next = cur.copy(hostingTunnelUrl = null, hostingTunnelProvider = null)
                        vmTelemetryByConv[targetConvId] = next
                        if (targetConvId == currentSessionKey()) _vmTelemetry.value = next
                    }
                    showToast(if (resumed) "VM di-restart & hosting otomatis aktif kembali!" else "Daytona VM berhasil di-restart")
                    inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    showToast(err.message ?: "Gagal me-restart Daytona VM")
                }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.startActiveSandboxImpl() {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val sbId = conv.workspace?.daytonaSandboxId ?: return
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    if (sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Menyalakan VM $sbId")
    viewModelScope.launch {
        try {
            startDaytonaSandboxByIdImpl(sbId)
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal fun StudioViewModel.detachDaytonaSandboxImpl() {
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val ws = conv.workspace ?: return
    val oldId = ws.daytonaSandboxId ?: return
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        showToast("Masih ada proses Daytona VM yang sedang berjalan…")
        return
    }
    viewModelScope.launch {
        updateConversationById(targetConvId, fallback = conv) { latest ->
            val latestWs = latest.workspace ?: return@updateConversationById latest
            latest.copy(
                workspace = latestWs.copy(
                    daytonaSandboxId = null,
                    daytonaPreviewUrl = null,
                    daytonaPreviewToken = null,
                    hostingTunnelUrl = null,
                    hostingTunnelProvider = null,
                    hostingMode = "dev",
                    vmFileTree = emptyList(),
                    vmTotalFiles = 0,
                    vmBacked = false,
                ),
            )
        }
        vmTelemetryByConv.remove(targetConvId)
        vmTelemetryHistoryByConv.remove(targetConvId)
        vmTelemetryErrorByConv.remove(targetConvId)
        if (targetConvId == currentSessionKey()) {
            _vmTelemetry.value = null
            _vmTelemetryHistory.value = emptyList()
            _vmTelemetryError.value = null
        }
        showToast("VM $oldId dilepas dari workspace (tetap aktif di Fleet)")
    }
}

internal suspend fun StudioViewModel.archiveDaytonaSandboxByIdImpl(sandboxId: String): Boolean {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return false
    }
    val curState = runCatching {
        daytonaClient.getSandboxSummary(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrNull()?.state?.lowercase()
    }.getOrNull()
    if (curState != "archived") {
        if (curState !in setOf("stopped", "stopping")) {
            daytonaClient.stopSandboxResult(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        }
        repeat(20) {
            val st = runCatching {
                daytonaClient.getSandboxSummary(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrNull()?.state?.lowercase()
            }.getOrNull()
            if (st in setOf("stopped", "archived")) return@repeat
            delay(1000)
        }
        val archiveRes = daytonaClient.archiveSandboxResult(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        if (archiveRes.isFailure) {
            showToast(archiveRes.exceptionOrNull()?.message ?: "Gagal mengarsipkan sandbox $sandboxId")
            return false
        }
    }
    val affectedConvs = conversations.value.filter { it.workspace?.daytonaSandboxId == sandboxId }
    affectedConvs.forEach { targetConv ->
        updateConversationById(targetConv.id, fallback = targetConv) { latest ->
            val latestWs = latest.workspace ?: return@updateConversationById latest
            latest.copy(
                workspace = latestWs.copy(
                    daytonaPreviewUrl = null,
                    daytonaPreviewToken = null,
                    hostingTunnelUrl = null,
                    hostingTunnelProvider = null,
                    hostingMode = if (latestWs.hostingMode == "production") "stopped" else latestWs.hostingMode,
                ),
            )
        }
        vmTelemetryByConv.remove(targetConv.id)
        vmTelemetryErrorByConv.remove(targetConv.id)
        if (targetConv.id == currentSessionKey()) {
            _vmTelemetry.value = null
            _vmTelemetryError.value = null
        }
    }
    showToast("Sandbox $sandboxId diarsipkan")
    return true
}

internal suspend fun StudioViewModel.stopIdleDaytonaSandboxesImpl(sandboxIds: List<String>): Int {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank() || sandboxIds.isEmpty()) return 0
    var stoppedCount = 0
    for (sbId in sandboxIds.distinct()) {
        val ok = stopDaytonaSandboxByIdImpl(sbId)
        if (ok) stoppedCount += 1
    }
    if (stoppedCount > 0) {
        showToast("$stoppedCount VM idle dihentikan untuk menghemat kredit")
    }
    return stoppedCount
}

internal fun StudioViewModel.archiveActiveSandboxImpl() {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    val sbId = conv.workspace?.daytonaSandboxId ?: return
    if (cfg.daytonaApiKey.isBlank() || sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Mengarsipkan Daytona VM")
    viewModelScope.launch {
        try {
            val curState = runCatching {
                daytonaClient.getSandboxSummary(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrNull()?.state?.lowercase()
            }.getOrNull()
            if (curState == "archived") {
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: return@updateConversationById latest
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaPreviewUrl = null,
                            daytonaPreviewToken = null,
                            hostingTunnelUrl = null,
                            hostingTunnelProvider = null,
                            hostingMode = if (latestWs.hostingMode == "production") "stopped" else latestWs.hostingMode,
                        )
                    )
                }
                vmTelemetryByConv.remove(targetConvId)
                vmTelemetryErrorByConv.remove(targetConvId)
                if (targetConvId == currentSessionKey()) {
                    _vmTelemetry.value = null
                    _vmTelemetryError.value = null
                }
                showToast("Daytona VM diarsipkan")
                return@launch
            }
            if (curState !in setOf("stopped", "stopping")) {
                daytonaClient.stopSandboxResult(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
            }
            repeat(25) {
                val st = runCatching {
                    daytonaClient.getSandboxSummary(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrNull()?.state?.lowercase()
                }.getOrNull()
                if (st in setOf("stopped", "archived")) return@repeat
                delay(1000)
            }
            val archiveRes = daytonaClient.archiveSandboxResult(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
            archiveRes.onSuccess {
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: return@updateConversationById latest
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaPreviewUrl = null,
                            daytonaPreviewToken = null,
                            hostingTunnelUrl = null,
                            hostingTunnelProvider = null,
                            hostingMode = if (latestWs.hostingMode == "production") "stopped" else latestWs.hostingMode,
                        )
                    )
                }
                vmTelemetryByConv.remove(targetConvId)
                vmTelemetryErrorByConv.remove(targetConvId)
                if (targetConvId == currentSessionKey()) {
                    _vmTelemetry.value = null
                    _vmTelemetryError.value = null
                }
                showToast("Daytona VM diarsipkan")
            }.onFailure { err ->
                if (err is CancellationException) throw err
                showToast(err.message ?: "Gagal mengarsipkan VM (pastikan VM sudah berhenti)")
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal suspend fun StudioViewModel.createCustomDaytonaSandboxImpl(request: DaytonaCreateSandboxRequest): Result<String> {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi di Settings"))
    }
    val conv = activeConversation.value
        ?: return Result.failure(IllegalStateException("Percakapan belum aktif"))
    val ws = conv.workspace ?: WorkspaceEngine.createEmptyWorkspace()
    val res = daytonaClient.createCustomSandbox(
        request = request,
        projectId = ws.projectId.orEmpty(),
        apiKey = cfg.daytonaApiKey,
        apiUrl = cfg.daytonaApiUrl,
    )
    res.onSuccess { newId ->
        daytonaClient.syncedFileHashes.remove(newId)
        val preview = runCatching { daytonaClient.getPreviewUrl(newId, ws.selectedPort, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrNull()
        val hasLocalFiles = (conversations.value.find { it.id == conv.id }?.workspace?.files ?: ws.files).isNotEmpty()
        updateConversationById(conv.id, fallback = conv) { latest ->
            val latestWs = latest.workspace ?: ws
            latest.copy(
                workspace = latestWs.copy(
                    daytonaSandboxId = newId,
                    daytonaPreviewUrl = preview?.first,
                    daytonaPreviewToken = preview?.second,
                    vmBacked = !hasLocalFiles,
                    vmFileTree = emptyList(),
                    vmTotalFiles = 0,
                    hostingMode = "dev",
                    hostingTunnelUrl = null,
                    hostingAlwaysOn = request.autoStopInterval == 0,
                    hostingPublic = request.isPublic,
                ),
            )
        }
        vmTelemetryByConv.remove(conv.id)
        vmTelemetryHistoryByConv.remove(conv.id)
        vmTelemetryErrorByConv.remove(conv.id)
        if (conv.id == currentSessionKey()) {
            _vmTelemetry.value = null
            _vmTelemetryHistory.value = emptyList()
            _vmTelemetryError.value = null
        }
        showToast("VM Custom $newId siap & terhubung!")
        inspectDaytonaVmImpl(silent = true, targetConversationId = conv.id)
        if (hasLocalFiles) {
            scheduleDebouncedVmSyncImpl(conv.id, delayMs = 200L)
        }
    }
    return res
}

internal fun computeVmConfirmedFilesForCache(
    vmAllPaths: List<String>,
    pulledFiles: List<Pair<String, String>>,
    workspaceFiles: Map<String, WorkspaceFile>,
): List<Pair<String, String>> {
    val pulledMap = LinkedHashMap<String, String>(pulledFiles.size)
    for ((rawPath, content) in pulledFiles) {
        val norm = WorkspaceEngine.normalizeWorkspacePath(rawPath)
        if (norm.isNotBlank() && !norm.contains("..")) {
            pulledMap[norm] = content
        }
    }
    val vmPathSet = vmAllPaths
        .map { WorkspaceEngine.normalizeWorkspacePath(it) }
        .filter { it.isNotBlank() && !it.contains("..") }
        .toSet()

    val confirmed = LinkedHashMap<String, String>(pulledMap.size + vmPathSet.size)
    confirmed.putAll(pulledMap)
    for (vmPath in vmPathSet) {
        if (!confirmed.containsKey(vmPath)) {
            val localFile = workspaceFiles[vmPath]
            if (localFile != null) {
                confirmed[vmPath] = localFile.content
            }
        }
    }
    return confirmed.entries.map { it.key to it.value }
}

internal suspend fun StudioViewModel.generateSignedPreviewUrlImpl(
    port: Int = 5173,
    expiresInSeconds: Int = 3600,
): Result<Pair<String, String?>> {
    val cfg = settings.value
    val sbId = activeConversation.value?.workspace?.daytonaSandboxId
        ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
    if (cfg.daytonaApiKey.isBlank()) {
        return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
    }
    return daytonaClient.getSignedPreviewUrl(sbId, port, expiresInSeconds, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        .onSuccess { showToast("Signed URL disalin (berlaku 1 jam)") }
}

internal suspend fun StudioViewModel.resolveDaytonaPortUrlImpl(port: Int): Result<String> {
    val cfg = settings.value
    val sbId = activeConversation.value?.workspace?.daytonaSandboxId
        ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
    if (cfg.daytonaApiKey.isBlank()) {
        return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
    }
    return suspendRunCatchingResult {
        val (url, token) = daytonaClient.getPreviewUrl(sbId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        if (token.isNullOrBlank()) {
            url
        } else {
            val sep = if (url.contains('?')) '&' else '?'
            "${url}${sep}token=${java.net.URLEncoder.encode(token, "UTF-8")}"
        }
    }
}

private suspend inline fun <T> suspendRunCatchingResult(crossinline block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

internal fun StudioViewModel.scheduleDebouncedVmSyncImpl(
    targetConvId: String,
    delayMs: Long = 1200L,
) {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) return
    debouncedVmSyncJobs.remove(targetConvId)?.cancel()
    val job = viewModelScope.launch {
        delay(delayMs)
        autoSyncWorkspaceToDaytonaIfNeededImpl(targetConvId, triggerReason = "auto-edit")
    }
    debouncedVmSyncJobs[targetConvId] = job
}

internal suspend fun StudioViewModel.autoSyncWorkspaceToDaytonaIfNeededImpl(
    targetConvId: String,
    triggerReason: String = "auto",
) {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) return
    val initialConv = conversations.value.find { it.id == targetConvId } ?: return
    val initialWs = initialConv.workspace ?: return
    if (initialWs.files.isEmpty() && initialWs.deletedPaths.isEmpty()) return

    if (sessionRegistry.isStreaming(targetConvId) || streamHandles.containsKey(targetConvId)) {
        repeat(10) {
            if (!sessionRegistry.isStreaming(targetConvId) && !streamHandles.containsKey(targetConvId)) return@repeat
            delay(100)
        }
    }
    if (sessionRegistry.isStreaming(targetConvId) || streamHandles.containsKey(targetConvId)) return
    if (sessionRegistry.isDaytonaBusy(targetConvId)) {
        repeat(20) {
            if (!sessionRegistry.isDaytonaBusy(targetConvId)) return@repeat
            delay(500)
        }
    }
    if (sessionRegistry.isDaytonaBusy(targetConvId)) return
    if (sessionRegistry.isStreaming(targetConvId) || streamHandles.containsKey(targetConvId)) return

    val conv = conversations.value.find { it.id == targetConvId } ?: initialConv
    val ws = conv.workspace ?: return
    if (ws.files.isEmpty() && ws.deletedPaths.isEmpty()) return

    setDaytonaBusyFor(targetConvId, true, "Auto-sync file ke Daytona VM…")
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
                    updateConversationById(targetConvId, fallback = conv) { latest ->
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
                        appendTerminalEntry(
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
        setDaytonaBusyFor(targetConvId, false)
    }
}

