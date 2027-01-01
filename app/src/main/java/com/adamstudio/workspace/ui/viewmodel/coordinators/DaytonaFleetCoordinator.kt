package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.data.remote.resumeHostingOnBootIfConfiguredImpl
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder

/**
 * Coordinates Daytona sandbox fleet management: VM inspection/telemetry, attach/detach,
 * start/stop/restart/archive/delete, custom sandbox creation, .env editing, and signed URLs.
 */
internal class DaytonaFleetCoordinator(
    private val host: StudioCoordinatorHost,
    private val stateHolder: DaytonaSessionStateHolder,
    private val daytonaClient: DaytonaClient,
    private val pullFilesFromDaytonaSuspend: suspend (String) -> Unit,
    private val scheduleDebouncedVmSync: (String, Long) -> Unit,
) {

    fun stopDaytonaSandbox() {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val sbId = conv.workspace?.daytonaSandboxId ?: return
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Menghentikan Daytona VM")
        host.scope.launch {
            val started = System.currentTimeMillis()
            try {
                val ok = runCatching {
                    daytonaClient.stopSandbox(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                }.getOrDefault(false)
                val duration = System.currentTimeMillis() - started
                if (ok) {
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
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
                    stateHolder.appendTerminalEntry(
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
                    host.showToast("Daytona VM dihentikan (hemat kredit)")
                    stateHolder.clearTelemetry(targetConvId, clearHistory = false)
                } else {
                    host.showToast("Gagal menghentikan Daytona VM")
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun attachDaytonaSandbox(sandboxId: String, port: Int = 5173) {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            host.showToast("Masih ada proses Daytona VM yang sedang berjalan…")
            return
        }
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Menghubungkan VM $sandboxId")
        host.scope.launch {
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
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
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
                        stateHolder.recordTelemetry(targetConvId, tele)
                    } else {
                        inspectDaytonaVm(silent = true, targetConversationId = targetConvId)
                    }
                    host.showToast("Terhubung ke VM $activeId")
                    val latestFiles = host.conversations.value.find { it.id == targetConvId }?.workspace?.files.orEmpty()
                    if (latestFiles.isEmpty()) {
                        stateHolder.setDaytonaBusyFor(targetConvId, true, "Mengambil file dari VM $activeId")
                        pullFilesFromDaytonaSuspend(targetConvId)
                    } else {
                        shouldAutoSync = true
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.FLEET,
                        event = "vm_connect_fail",
                        message = err.message ?: "Gagal menghubungkan Daytona VM",
                        throwable = err,
                    )
                    host.showToast(err.message ?: "Gagal menghubungkan VM")
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
            if (shouldAutoSync) {
                scheduleDebouncedVmSync(targetConvId, 250L)
            }
        }
    }

    suspend fun deleteDaytonaSandbox(sandboxId: String): Boolean {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return false
        }
        val delRes = daytonaClient.deleteSandboxResult(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        if (delRes.isFailure) {
            host.showToast(delRes.exceptionOrNull()?.message ?: "Gagal menghapus sandbox $sandboxId")
            return false
        }
        val affectedConvs = host.conversations.value.filter { it.workspace?.daytonaSandboxId == sandboxId }
        affectedConvs.forEach { targetConv ->
            host.updateConversationById(targetConv.id, fallback = targetConv) { latest ->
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
            stateHolder.clearTelemetry(targetConv.id, clearHistory = true)
        }
        host.showToast("Sandbox $sandboxId dihapus")
        return true
    }

    suspend fun listDaytonaSandboxesResult(): Result<List<DaytonaSandboxSummary>> {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi di Settings"))
        }
        return daytonaClient.listSandboxesResult(cfg.daytonaApiKey, cfg.daytonaApiUrl)
    }

    suspend fun listDaytonaSandboxes(): List<DaytonaSandboxSummary> =
        listDaytonaSandboxesResult().getOrDefault(emptyList())

    fun inspectDaytonaVm(silent: Boolean = false, targetConversationId: String? = null) {
        val cfg = host.settings.value
        val targetConvId = targetConversationId ?: host.activeConversationId.value ?: return
        val conv = host.conversations.value.find { it.id == targetConvId } ?: return
        val ws = conv.workspace
        val sbId = ws?.daytonaSandboxId
        if (cfg.daytonaApiKey.isBlank() || sbId.isNullOrBlank()) {
            if (!silent) host.showToast("Daytona VM belum terhubung")
            return
        }
        if (host.sessionRegistry.isVmTelemetryLoading(targetConvId)) return
        val cwdForConv = stateHolder.getTerminalCwd(targetConvId)
        stateHolder.setVmTelemetryLoadingFor(targetConvId, true)
        stateHolder.setTelemetryError(targetConvId, null)
        host.scope.launch {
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
                    stateHolder.recordTelemetry(targetConvId, tele)
                    val serverAlive = tele.devServerRunning || tele.hostingSupervisorAlive || ws.selectedPort in tele.listeningPorts
                    val missingPreviewPair = if (serverAlive && ws.daytonaPreviewUrl.isNullOrBlank()) {
                        runCatching {
                            daytonaClient.getPreviewUrl(tele.sandboxId, ws.selectedPort, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                        }.getOrNull()
                    } else {
                        null
                    }
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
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
                        stateHolder.appendTerminalEntry(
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
                    stateHolder.setTelemetryError(targetConvId, msg)
                    if (!silent) host.showToast(msg)
                }
            } finally {
                stateHolder.setVmTelemetryLoadingFor(targetConvId, false)
            }
        }
    }

    suspend fun startDaytonaSandboxById(sandboxId: String): Boolean {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return false
        }
        val startRes = daytonaClient.startSandboxResult(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        if (startRes.isFailure) {
            host.showToast(startRes.exceptionOrNull()?.message ?: "Gagal memulai sandbox $sandboxId")
            return false
        }
        host.showToast("Memulai sandbox $sandboxId…")
        val targetConv = host.conversations.value.find { it.workspace?.daytonaSandboxId == sandboxId }
            ?: host.activeConversation.value
        val ensureRes = daytonaClient.ensureSandbox(
            sandboxId,
            targetConv?.workspace?.projectId.orEmpty(),
            cfg.daytonaApiKey,
            cfg.daytonaApiUrl,
        )
        if (ensureRes.isFailure) {
            host.showToast(ensureRes.exceptionOrNull()?.message ?: "Sandbox $sandboxId gagal aktif")
            return false
        }
        if (targetConv?.workspace?.daytonaSandboxId == sandboxId) {
            val port = targetConv.workspace.selectedPort
            runCatching { daytonaClient.resumeHostingOnBootIfConfiguredImpl(sandboxId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl) }
            val preview = runCatching { daytonaClient.getPreviewUrl(sandboxId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrNull()
            if (preview != null) {
                host.updateConversationById(targetConv.id, fallback = targetConv) { latest ->
                    val latestWs = latest.workspace ?: return@updateConversationById latest
                    latest.copy(workspace = latestWs.copy(daytonaPreviewUrl = preview.first, daytonaPreviewToken = preview.second))
                }
            }
            inspectDaytonaVm(silent = true, targetConversationId = targetConv.id)
        }
        host.showToast("Sandbox $sandboxId aktif!")
        return true
    }

    suspend fun stopDaytonaSandboxById(sandboxId: String): Boolean {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return false
        }
        val stopRes = daytonaClient.stopSandboxResult(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        if (stopRes.isFailure) {
            host.showToast(stopRes.exceptionOrNull()?.message ?: "Gagal menghentikan sandbox $sandboxId")
            return false
        }
        repeat(15) {
            val st = runCatching {
                daytonaClient.getSandboxSummary(sandboxId, cfg.daytonaApiKey, cfg.daytonaApiUrl).getOrNull()?.state?.lowercase()
            }.getOrNull()
            if (st in setOf("stopped", "archived")) return@repeat
            delay(1000)
        }
        val affectedConvs = host.conversations.value.filter { it.workspace?.daytonaSandboxId == sandboxId }
        affectedConvs.forEach { targetConv ->
            host.updateConversationById(targetConv.id, fallback = targetConv) { latest ->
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
            stateHolder.clearTelemetry(targetConv.id, clearHistory = false)
        }
        host.showToast("Sandbox $sandboxId dihentikan")
        return true
    }

    suspend fun stopIdleDaytonaSandboxes(sandboxIds: List<String>): Int {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank() || sandboxIds.isEmpty()) return 0
        var stoppedCount = 0
        for (sbId in sandboxIds.distinct()) {
            if (stopDaytonaSandboxById(sbId)) stoppedCount += 1
        }
        if (stoppedCount > 0) {
            host.showToast("$stoppedCount VM idle dihentikan untuk menghemat kredit")
        }
        return stoppedCount
    }

    fun startActiveSandbox() {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val sbId = conv.workspace?.daytonaSandboxId ?: return
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Menyalakan VM $sbId")
        host.scope.launch {
            try {
                startDaytonaSandboxById(sbId)
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun restartActiveSandbox() {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        val sbId = ws.daytonaSandboxId ?: return
        if (cfg.daytonaApiKey.isBlank() || host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Restart Daytona VM $sbId")
        host.scope.launch {
            try {
                daytonaClient.restartSandboxAndResumeHosting(sbId, ws.selectedPort, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    .onSuccess { resumed ->
                        val preview = runCatching { daytonaClient.getPreviewUrl(sbId, ws.selectedPort, cfg.daytonaApiKey, cfg.daytonaApiUrl) }.getOrNull()
                        host.updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: ws
                            latest.copy(
                                workspace = latestWs.copy(
                                    daytonaPreviewUrl = preview?.first ?: latestWs.daytonaPreviewUrl,
                                    daytonaPreviewToken = preview?.second ?: latestWs.daytonaPreviewToken,
                                    deployNonce = if (preview != null) latestWs.deployNonce + 1 else latestWs.deployNonce,
                                    hostingTunnelUrl = null,
                                    hostingTunnelProvider = null,
                                )
                            )
                        }
                        stateHolder.currentTelemetry(targetConvId)?.takeIf { it.sandboxId == sbId }?.let { cur ->
                            stateHolder.recordTelemetry(targetConvId, cur.copy(hostingTunnelUrl = null, hostingTunnelProvider = null), appendHistory = false)
                        }
                        host.showToast(if (resumed) "VM di-restart & hosting otomatis aktif kembali!" else "Daytona VM berhasil di-restart")
                        inspectDaytonaVm(silent = true, targetConversationId = targetConvId)
                    }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        host.showToast(err.message ?: "Gagal me-restart Daytona VM")
                    }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun detachDaytonaSandbox() {
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        val oldId = ws.daytonaSandboxId ?: return
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            host.showToast("Masih ada proses Daytona VM yang sedang berjalan…")
            return
        }
        host.scope.launch {
            host.updateConversationById(targetConvId, fallback = conv) { latest ->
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
                    )
                )
            }
            stateHolder.clearTelemetry(targetConvId, clearHistory = true)
            host.showToast("VM $oldId dilepas dari workspace (tetap aktif di Fleet)")
        }
    }

    suspend fun archiveDaytonaSandboxById(sandboxId: String): Boolean {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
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
                host.showToast(archiveRes.exceptionOrNull()?.message ?: "Gagal mengarsipkan sandbox $sandboxId")
                return false
            }
        }
        val affectedConvs = host.conversations.value.filter { it.workspace?.daytonaSandboxId == sandboxId }
        affectedConvs.forEach { targetConv ->
            host.updateConversationById(targetConv.id, fallback = targetConv) { latest ->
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
            stateHolder.clearTelemetry(targetConv.id, clearHistory = false)
        }
        host.showToast("Sandbox $sandboxId diarsipkan")
        return true
    }

    fun archiveActiveSandbox() {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val sbId = conv.workspace?.daytonaSandboxId ?: return
        if (cfg.daytonaApiKey.isBlank() || host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Mengarsipkan Daytona VM")
        host.scope.launch {
            try {
                archiveDaytonaSandboxById(sbId)
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    suspend fun createCustomDaytonaSandbox(request: DaytonaCreateSandboxRequest): Result<String> {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi di Settings"))
        }
        val conv = host.activeConversation.value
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
            val hasLocalFiles = (host.conversations.value.find { it.id == conv.id }?.workspace?.files ?: ws.files).isNotEmpty()
            host.updateConversationById(conv.id, fallback = conv) { latest ->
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
                    )
                )
            }
            stateHolder.clearTelemetry(conv.id, clearHistory = true)
            host.showToast("VM Custom $newId siap & terhubung!")
            inspectDaytonaVm(true, conv.id)
            if (hasLocalFiles) {
                scheduleDebouncedVmSync(conv.id, 200L)
            }
        }
        return res
    }

    suspend fun readDaytonaEnv(): Result<String> {
        val cfg = host.settings.value
        val sbId = host.activeConversation.value?.workspace?.daytonaSandboxId
            ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
        if (cfg.daytonaApiKey.isBlank()) return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
        return daytonaClient.readEnvFile(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
    }

    suspend fun saveDaytonaEnv(content: String): Result<Unit> {
        val cfg = host.settings.value
        val conv = host.activeConversation.value
            ?: return Result.failure(IllegalStateException("Percakapan belum aktif"))
        val sbId = conv.workspace?.daytonaSandboxId
            ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
        if (cfg.daytonaApiKey.isBlank()) return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
        val res = daytonaClient.writeEnvFile(sbId, content, cfg.daytonaApiKey, cfg.daytonaApiUrl)
        res.onSuccess {
            stateHolder.appendTerminalEntry(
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
            host.showToast(".env disimpan ke Daytona VM")
        }
        return res
    }

    suspend fun generateSignedPreviewUrl(port: Int = 5173, expiresInSeconds: Int = 3600): Result<Pair<String, String?>> {
        val cfg = host.settings.value
        val sbId = host.activeConversation.value?.workspace?.daytonaSandboxId
            ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
        if (cfg.daytonaApiKey.isBlank()) {
            return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
        }
        return daytonaClient.getSignedPreviewUrl(sbId, port, expiresInSeconds, cfg.daytonaApiKey, cfg.daytonaApiUrl)
            .onSuccess { host.showToast("Signed URL disalin (berlaku 1 jam)") }
    }

    suspend fun resolveDaytonaPortUrl(port: Int): Result<String> {
        val cfg = host.settings.value
        val sbId = host.activeConversation.value?.workspace?.daytonaSandboxId
            ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
        if (cfg.daytonaApiKey.isBlank()) {
            return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
        }
        return try {
            val (url, token) = daytonaClient.getPreviewUrl(sbId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl)
            val full = if (token.isNullOrBlank()) {
                url
            } else {
                val sep = if (url.contains('?')) '&' else '?'
                "${url}${sep}token=${URLEncoder.encode(token, "UTF-8")}"
            }
            Result.success(full)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }
}
