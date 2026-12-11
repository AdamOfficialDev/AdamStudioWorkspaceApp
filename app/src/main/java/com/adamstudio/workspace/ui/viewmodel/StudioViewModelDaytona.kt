package com.adamstudio.workspace.ui.viewmodel

import androidx.lifecycle.viewModelScope
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.launch

private fun StudioViewModel.currentShellKey(): String = activeConversationId.value ?: "__new__"

internal fun StudioViewModel.clearTerminalImpl(convId: String? = null) {
    val key = convId ?: currentShellKey()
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
    if (key == currentShellKey()) {
        _terminalEntries.value = next
    }
}

internal fun StudioViewModel.appendTerminalEntry(entry: TerminalEntry, convId: String? = null) {
    val key = convId ?: currentShellKey()
    val prev = terminalEntriesByConv[key] ?: defaultTerminalWelcomeEntries(terminalCwdByConv[key] ?: "~/adam-app")
    val next = (prev + entry).takeLast(150)
    terminalEntriesByConv[key] = next
    if (key == currentShellKey()) {
        _terminalEntries.value = next
    }
}

private fun StudioViewModel.updateTerminalCwdFor(key: String, nextCwd: String) {
    terminalCwdByConv[key] = nextCwd
    if (key == currentShellKey()) {
        _terminalCwd.value = nextCwd
    }
}

internal fun StudioViewModel.runDaytonaCommandImpl(command: String) {
    val clean = command.trim()
    if (clean.isEmpty() || _daytonaBusy.value) return
    val shellKey = currentShellKey()
    val activeCwd = terminalCwdByConv[shellKey] ?: "~/adam-app"

    if (clean == "clear" || clean == "cls") {
        clearTerminalImpl(shellKey)
        return
    }

    // Record command history per conversation
    val nextHist = ((commandHistoryByConv[shellKey].orEmpty()).filterNot { it == clean } + clean).takeLast(50)
    commandHistoryByConv[shellKey] = nextHist
    if (shellKey == currentShellKey()) _commandHistory.value = nextHist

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

    _daytonaBusy.value = true
    _daytonaCommandLabel.value = clean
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
        if (targetConvId == currentShellKey()) {
            _terminalEntries.value = updated
        }
    }
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        val outRes = runCatching {
            val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
            val midConv = activeConversation.value?.takeIf { it.id == conv.id } ?: conv
            val midWs = midConv.workspace ?: ws
            if (midWs.daytonaSandboxId != sbId || !midWs.vmBacked) {
                repository.saveConversation(
                    midConv.copy(workspace = midWs.copy(daytonaSandboxId = sbId, vmBacked = true))
                )
            }
            var tb = daytonaClient.resolveToolboxBaseUrl(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
            val runnableFiles = if (ws.files.isNotEmpty()) {
                WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = ws.selectedPort)
            } else {
                emptyList()
            }
            if (runnableFiles.isNotEmpty() || ws.deletedPaths.isNotEmpty()) {
                val (deltaFiles, delClean, _) = daytonaClient.computeDeltaSyncPlan(
                    sandboxId = sbId,
                    projectId = ws.projectId.orEmpty(),
                    files = runnableFiles,
                    deletedPaths = ws.deletedPaths,
                    forceFull = false,
                )
                if (deltaFiles.isNotEmpty() || delClean.isNotEmpty()) {
                    updateEntry { it.copy(output = "Menyinkronkan ${deltaFiles.size} perubahan ke VM…") }
                }
                tb = daytonaClient.syncFiles(
                    sandboxId = sbId,
                    toolboxBaseUrl = tb,
                    files = runnableFiles,
                    deletedPaths = ws.deletedPaths,
                    allowEmpty = ws.deletedPaths.isNotEmpty(),
                    projectId = ws.projectId.orEmpty(),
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
            val latestConv = conversations.value.find { it.id == targetConvId } ?: conv
            val latestWs = latestConv.workspace ?: ws
            repository.saveConversation(
                latestConv.copy(
                    workspace = latestWs.copy(
                        daytonaSandboxId = sbId,
                        vmBacked = true,
                        deletedPaths = emptyList(),
                    )
                )
            )
            Triple(exec, activeCwd, nextCwd)
        }
        _daytonaBusy.value = false
        _daytonaCommandLabel.value = ""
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
    }
}

internal fun StudioViewModel.syncFilesToDaytonaImpl() {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) {
        showToast("DAYTONA_API_KEY belum diisi di Settings")
        return
    }
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    if (ws.files.isEmpty() && ws.deletedPaths.isEmpty()) {
        showToast("Workspace masih kosong")
        return
    }
    if (_daytonaBusy.value) return
    _daytonaBusy.value = true
    _daytonaCommandLabel.value = "Sinkronisasi ${ws.files.size} file ke Daytona VM"
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        val res = runCatching {
            val sbId = daytonaClient.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
            val midConv = activeConversation.value?.takeIf { it.id == conv.id } ?: conv
            val midWs = midConv.workspace ?: ws
            if (midWs.daytonaSandboxId != sbId || !midWs.vmBacked) {
                repository.saveConversation(
                    midConv.copy(workspace = midWs.copy(daytonaSandboxId = sbId, vmBacked = true))
                )
            }
            val files = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = ws.selectedPort)
            daytonaClient.syncFiles(
                sandboxId = sbId,
                files = files,
                deletedPaths = ws.deletedPaths,
                allowEmpty = ws.deletedPaths.isNotEmpty(),
                projectId = ws.projectId.orEmpty(),
                forceFull = true,
                apiKey = cfg.daytonaApiKey,
                apiUrl = cfg.daytonaApiUrl,
            )
            val latestConv = conversations.value.find { it.id == conv.id } ?: conv
            val latestWs = latestConv.workspace ?: ws
            repository.saveConversation(
                latestConv.copy(
                    workspace = latestWs.copy(
                        daytonaSandboxId = sbId,
                        vmBacked = true,
                        deletedPaths = emptyList(),
                    )
                )
            )
            files.size
        }
        _daytonaBusy.value = false
        _daytonaCommandLabel.value = ""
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
                convId = conv.id,
            )
            showToast("$count file disinkronkan ke Daytona VM")
        }.onFailure { err ->
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "error",
                    command = "sync-files",
                    output = err.message ?: "Gagal sinkronisasi file",
                    durationMs = duration,
                    exitCode = 1,
                ),
                convId = conv.id,
            )
            showToast(err.message ?: "Gagal sinkronisasi ke Daytona")
        }
    }
}

internal fun StudioViewModel.pullFilesFromDaytonaImpl() {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val ws = conv.workspace ?: return
    val sbId = ws.daytonaSandboxId
    if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
        showToast("Hubungkan atau Deploy ke Daytona VM terlebih dahulu")
        return
    }
    if (_daytonaBusy.value) return
    _daytonaBusy.value = true
    _daytonaCommandLabel.value = "Mengambil file dari Daytona VM"
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        val res = daytonaClient.pullTreeAndFiles(
            sandboxId = sbId,
            maxFiles = 500,
            apiKey = cfg.daytonaApiKey,
            apiUrl = cfg.daytonaApiUrl,
        )
        _daytonaBusy.value = false
        _daytonaCommandLabel.value = ""
        val duration = System.currentTimeMillis() - started
        res.onSuccess { (allPaths, pulled) ->
            val latestConv = conversations.value.find { it.id == conv.id } ?: conv
            var updatedWs = WorkspaceEngine.mergeWorkspaceFiles(latestConv.workspace ?: ws, pulled)
            updatedWs = updatedWs.copy(
                vmBacked = true,
                vmFileTree = allPaths.ifEmpty { pulled.map { it.first }.sorted() },
                vmTotalFiles = if (allPaths.isNotEmpty()) allPaths.size else pulled.size,
            )
            repository.saveConversation(latestConv.copy(workspace = updatedWs, updatedAt = System.currentTimeMillis()))
            daytonaClient.markSyncedFiles(
                sandboxId = sbId,
                projectId = updatedWs.projectId.orEmpty(),
                files = WorkspaceEngine.scaffoldRunnableProjectFiles(
                    updatedWs.files,
                    updatedWs.plan?.title,
                    port = updatedWs.selectedPort,
                ),
            )
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "success",
                    command = "pull-from-vm",
                    output = "Berhasil menarik ${pulled.size} file (dari ${updatedWs.vmTotalFiles} total path VM) ke IDE lokal.",
                    durationMs = duration,
                    exitCode = 0,
                ),
                convId = conv.id,
            )
            showToast("${pulled.size} file ditarik dari Daytona VM")
        }.onFailure { err ->
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "error",
                    command = "pull-from-vm",
                    output = err.message ?: "Gagal mengambil file dari VM",
                    durationMs = duration,
                    exitCode = 1,
                ),
                convId = conv.id,
            )
            showToast(err.message ?: "Gagal pull dari VM")
        }
    }
}

internal fun StudioViewModel.fetchDaytonaDevLogsImpl() {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val sbId = conv.workspace?.daytonaSandboxId
    if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
        showToast("Daytona VM belum aktif")
        return
    }
    if (_daytonaBusy.value) return
    _daytonaBusy.value = true
    _daytonaCommandLabel.value = "Membaca /tmp/adam-dev.log"
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        val res = runCatching { daytonaClient.readDevLogs(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl) }
        _daytonaBusy.value = false
        _daytonaCommandLabel.value = ""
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
                convId = conv.id,
            )
        }.onFailure { err ->
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "error",
                    command = "tail -n 80 /tmp/adam-dev.log",
                    output = err.message ?: "Gagal membaca log dev server",
                    durationMs = duration,
                    exitCode = 1,
                ),
                convId = conv.id,
            )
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
    val ws = conv.workspace ?: return
    if (ws.files.isEmpty()) {
        showToast("Workspace masih kosong")
        return
    }
    if (_daytonaBusy.value) return
    _daytonaBusy.value = true
    _daytonaCommandLabel.value = if (preferBundle) {
        "Build & Start Fast Preview :$port"
    } else {
        "Start Live HMR Preview :$port"
    }
    viewModelScope.launch {
        val started = System.currentTimeMillis()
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
        _daytonaBusy.value = false
        _daytonaCommandLabel.value = ""
        appendTerminalEntry(
            TerminalEntry(
                id = StudioFormatUtils.generateId(),
                kind = if (res.ok) "success" else "error",
                command = "deploy-preview :$port",
                output = res.output?.ifBlank { res.message } ?: res.message.orEmpty(),
                durationMs = duration,
                exitCode = if (res.ok) 0 else 1,
            ),
            convId = conv.id,
        )

        val latestConv = conversations.value.find { it.id == conv.id } ?: conv
        val latestWs = latestConv.workspace ?: ws
        if (res.ok) {
            repository.saveConversation(
                latestConv.copy(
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
            )
            showToast("Daytona Preview aktif di :$port!")
            inspectDaytonaVm(silent = true)
        } else {
            if (!res.sandboxId.isNullOrBlank()) {
                repository.saveConversation(
                    latestConv.copy(
                        workspace = latestWs.copy(daytonaSandboxId = res.sandboxId, selectedPort = port, vmBacked = true)
                    )
                )
            }
            showToast(res.message ?: "Gagal start Daytona Preview")
        }
    }
}

internal fun StudioViewModel.stopDaytonaSandboxImpl() {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val sbId = conv.workspace?.daytonaSandboxId ?: return
    if (_daytonaBusy.value) return
    _daytonaBusy.value = true
    _daytonaCommandLabel.value = "Menghentikan Daytona VM"
    viewModelScope.launch {
        val started = System.currentTimeMillis()
        val ok = runCatching {
            daytonaClient.stopSandbox(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        }.getOrDefault(false)
        val duration = System.currentTimeMillis() - started
        _daytonaBusy.value = false
        _daytonaCommandLabel.value = ""
        if (ok) {
            val latestConv = conversations.value.find { it.id == conv.id } ?: conv
            val latestWs = latestConv.workspace ?: return@launch
            repository.saveConversation(
                latestConv.copy(
                    workspace = latestWs.copy(daytonaPreviewUrl = null, daytonaPreviewToken = null)
                )
            )
            appendTerminalEntry(
                TerminalEntry(
                    id = StudioFormatUtils.generateId(),
                    kind = "info",
                    command = "daytona stop $sbId",
                    output = "Sandbox VM dihentikan untuk menghemat kredit.",
                    durationMs = duration,
                    exitCode = 0,
                ),
                convId = conv.id,
            )
            showToast("Daytona VM dihentikan (hemat kredit)")
            vmTelemetryByConv.remove(conv.id)
            vmTelemetryErrorByConv.remove(conv.id)
            if (conv.id == currentShellKey()) {
                _vmTelemetry.value = null
                _vmTelemetryError.value = null
            }
        } else {
            showToast("Gagal menghentikan Daytona VM")
        }
    }
}

internal fun StudioViewModel.attachDaytonaSandboxImpl(sandboxId: String, port: Int = 5173) {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    if (cfg.daytonaApiKey.isBlank() || _daytonaBusy.value) return
    _daytonaBusy.value = true
    _daytonaCommandLabel.value = "Menghubungkan VM $sandboxId"
    viewModelScope.launch {
        val res = runCatching {
            val activeId = daytonaClient.ensureSandbox(sandboxId, conv.workspace?.projectId.orEmpty(), cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrThrow()
            val preview = runCatching { daytonaClient.getPreviewUrl(activeId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrNull()
            activeId to preview
        }
        _daytonaBusy.value = false
        _daytonaCommandLabel.value = ""
        res.onSuccess { (activeId, preview) ->
            val latestConv = activeConversation.value ?: conv
            val latestWs = latestConv.workspace ?: WorkspaceEngine.createEmptyWorkspace()
            repository.saveConversation(
                latestConv.copy(
                    workspace = latestWs.copy(
                        daytonaSandboxId = activeId,
                        daytonaPreviewUrl = preview?.first,
                        daytonaPreviewToken = preview?.second,
                        vmBacked = true,
                    )
                )
            )
            showToast("Terhubung ke VM $activeId")
            inspectDaytonaVm(silent = true)
        }.onFailure { err ->
            showToast(err.message ?: "Gagal menghubungkan VM")
        }
    }
}

internal suspend fun StudioViewModel.deleteDaytonaSandboxImpl(sandboxId: String): Boolean {
    val cfg = settings.value
    if (cfg.daytonaApiKey.isBlank()) return false
    val ok = runCatching { daytonaClient.deleteSandbox(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrDefault(false)
    if (ok) {
        val conv = activeConversation.value
        val ws = conv?.workspace
        if (conv != null && ws != null && ws.daytonaSandboxId == sandboxId) {
            repository.saveConversation(
                conv.copy(
                    workspace = ws.copy(
                        daytonaSandboxId = null,
                        daytonaPreviewUrl = null,
                        daytonaPreviewToken = null,
                        vmBacked = false,
                    )
                )
            )
            vmTelemetryByConv.remove(conv.id)
            vmTelemetryErrorByConv.remove(conv.id)
            if (conv.id == currentShellKey()) {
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

internal fun StudioViewModel.inspectDaytonaVmImpl(silent: Boolean = false) {
    val cfg = settings.value
    val conv = activeConversation.value ?: return
    val ws = conv.workspace
    val sbId = ws?.daytonaSandboxId
    if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
        if (!silent) showToast("Daytona VM belum terhubung")
        return
    }
    if (_vmTelemetryLoading.value) return
    val targetConvId = conv.id
    val cwdForConv = terminalCwdByConv[targetConvId] ?: "~/adam-app"
    _vmTelemetryLoading.value = true
    vmTelemetryErrorByConv.remove(targetConvId)
    if (targetConvId == currentShellKey()) _vmTelemetryError.value = null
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
                if (targetConvId == currentShellKey()) {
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
                val msg = err.message ?: "Gagal memeriksa telemetri VM"
                vmTelemetryErrorByConv[targetConvId] = msg
                if (targetConvId == currentShellKey()) _vmTelemetryError.value = msg
                if (!silent) showToast(msg)
            }
        } finally {
            _vmTelemetryLoading.value = false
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
