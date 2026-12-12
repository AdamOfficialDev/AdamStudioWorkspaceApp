package com.adamstudio.workspace.ui.viewmodel

import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
                    if (latestWs.daytonaSandboxId != sbId || !latestWs.vmBacked) {
                        latest.copy(workspace = latestWs.copy(daytonaSandboxId = sbId, vmBacked = true))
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
                Triple(exec, activeCwd, nextCwd)
            }
            val duration = System.currentTimeMillis() - started
            outRes.onSuccess { (exec, usedCwd, nextCwd) ->
                val outBody = when {
                    exec.output.isNotBlank() -> exec.output
                    usedCwd != nextCwd -> "Direktori kerja berpindah ke $nextCwd"
                    else -> "(selesai, exit ${exec.exitCode})"
                }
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
                    if (latestWs.daytonaSandboxId != sbId || !latestWs.vmBacked) {
                        latest.copy(workspace = latestWs.copy(daytonaSandboxId = sbId, vmBacked = true))
                    } else {
                        latest
                    }
                }
                val activeWs = snapshot?.workspace ?: ws
                val files = WorkspaceEngine.scaffoldRunnableProjectFiles(activeWs.files, activeWs.plan?.title, port = activeWs.selectedPort)
                daytonaClient.syncFiles(
                    sandboxId = sbId,
                    files = files,
                    deletedPaths = activeWs.deletedPaths,
                    allowEmpty = activeWs.deletedPaths.isNotEmpty(),
                    projectId = activeWs.projectId.orEmpty(),
                    forceFull = true,
                    apiKey = cfg.daytonaApiKey,
                    apiUrl = cfg.daytonaApiUrl,
                )
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: activeWs
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaSandboxId = sbId,
                            vmBacked = true,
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
    if (sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Mengambil file dari Daytona VM")
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        try {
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
                daytonaClient.markSyncedFiles(
                    sandboxId = sbId,
                    projectId = finalWs.projectId.orEmpty(),
                    files = WorkspaceEngine.scaffoldRunnableProjectFiles(
                        finalWs.files,
                        finalWs.plan?.title,
                        port = finalWs.selectedPort,
                    ),
                )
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
    if (sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Membaca /tmp/adam-dev.log")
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
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaSandboxId = res.sandboxId,
                            daytonaPreviewUrl = res.previewUrl,
                            daytonaPreviewToken = res.previewToken,
                            selectedPort = port,
                            deployNonce = latestWs.deployNonce + 1,
                            vmBacked = true,
                            deletedPaths = emptyList(),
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
                            workspace = latestWs.copy(daytonaSandboxId = res.sandboxId, selectedPort = port, vmBacked = true)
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
                        workspace = latestWs.copy(daytonaPreviewUrl = null, daytonaPreviewToken = null)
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

internal fun StudioViewModel.attachDaytonaSandboxImpl(sandboxId: String, port: Int = 5173) {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val targetConvId = conv.id
    if (cfg.daytonaApiKey.isBlank() || sessionRegistry.isDaytonaBusy(targetConvId)) return
    setDaytonaBusyFor(targetConvId, true, "Menghubungkan VM $sandboxId")
    viewModelScope.launch {
        try {
            val res = runCatching {
                val activeId = daytonaClient.ensureSandbox(sandboxId, conv.workspace?.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
                val preview = runCatching { daytonaClient.getPreviewUrl(activeId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrNull()
                activeId to preview
            }
            res.onSuccess { (activeId, preview) ->
                updateConversationById(targetConvId, fallback = conv) { latest ->
                    val latestWs = latest.workspace ?: WorkspaceEngine.createEmptyWorkspace()
                    latest.copy(
                        workspace = latestWs.copy(
                            daytonaSandboxId = activeId,
                            daytonaPreviewUrl = preview?.first,
                            daytonaPreviewToken = preview?.second,
                            vmBacked = true,
                        )
                    )
                }
                showToast("Terhubung ke VM $activeId")
                inspectDaytonaVmImpl(silent = true, targetConversationId = targetConvId)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                showToast(err.message ?: "Gagal menghubungkan VM")
            }
        } finally {
            setDaytonaBusyFor(targetConvId, false)
        }
    }
}

internal suspend fun StudioViewModel.deleteDaytonaSandboxImpl(sandboxId: String): Boolean {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) return false
    val ok = runCatching { daytonaClient.deleteSandbox(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrDefault(false)
    if (ok) {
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
                        vmBacked = false,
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
        showToast("Sandbox $sandboxId dihapus")
    }
    return ok
}

internal suspend fun StudioViewModel.listDaytonaSandboxesImpl(): List<DaytonaSandboxSummary> {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) return emptyList()
    return daytonaClient.listSandboxes(cfg.daytonaApiKey, cfg.daytonaApiUrl)
}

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
    if (cfg.daytonaApiKey.isBlank()) return false
    val ok = runCatching { daytonaClient.startSandbox(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrDefault(false)
    if (ok) showToast("Memulai sandbox $sandboxId…")
    return ok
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
