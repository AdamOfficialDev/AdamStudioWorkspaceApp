package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.DaytonaHostingHealth
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Coordinates production hosting supervisor actions, Cloudflare Quick/Named tunnels,
 * hosting health checks, and VM auto-stop / auto-archive / auto-delete / public visibility policies.
 */
internal class DaytonaHostingCoordinator(
    private val host: StudioCoordinatorHost,
    private val stateHolder: DaytonaSessionStateHolder,
    private val daytonaClient: DaytonaClient,
    private val inspectDaytonaVm: (silent: Boolean, targetConversationId: String?) -> Unit,
) {

    fun deployProductionHost(
        port: Int = 5173,
        alwaysOn: Boolean = true,
        makePublic: Boolean = true,
        startTunnel: Boolean = false,
    ) {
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
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Deploy Production Host :$port")
        host.scope.launch {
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
                stateHolder.appendTerminalEntry(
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
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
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
                            )
                        )
                    }
                    host.showToast("Production Host aktif (${status.stackSummary})!")
                    inspectDaytonaVm(true, targetConvId)
                } else {
                    if (!status.sandboxId.isNullOrBlank()) {
                        host.updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: ws
                            latest.copy(
                                workspace = latestWs.copy(
                                    daytonaSandboxId = status.sandboxId,
                                    vmBacked = latestWs.vmBacked && latestWs.daytonaSandboxId == status.sandboxId,
                                )
                            )
                        }
                    }
                    com.adamstudio.workspace.data.local.UniversalTracker.shared.error(
                        feature = com.adamstudio.workspace.data.model.TrackerFeature.HOSTING,
                        event = "host_start_fail",
                        message = status.message ?: "Gagal menjalankan Production Host",
                        details = mapOf("sandboxId" to status.sandboxId.orEmpty()),
                    )
                    host.showToast(status.message ?: "Gagal menjalankan Production Host")
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun restartHostingService(port: Int = 5173) {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val sbId = conv.workspace?.daytonaSandboxId ?: return
        if (cfg.daytonaApiKey.isBlank()) return
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            host.showToast("Masih ada proses Daytona VM yang sedang berjalan…")
            return
        }
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Restart Production Service :$port")
        host.scope.launch {
            val started = System.currentTimeMillis()
            try {
                val status = daytonaClient.restartHostingService(sbId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                val duration = System.currentTimeMillis() - started
                stateHolder.appendTerminalEntry(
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
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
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
                            )
                        )
                    }
                    host.showToast("Production Service di-restart di :${status.port}")
                    inspectDaytonaVm(true, targetConvId)
                } else {
                    host.showToast(status.message ?: "Restart service gagal")
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun stopHostingService(port: Int = 5173) {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val sbId = conv.workspace?.daytonaSandboxId ?: return
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            host.showToast("Masih ada proses Daytona VM yang sedang berjalan…")
            return
        }
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Menghentikan Service Hosting :$port")
        host.scope.launch {
            val started = System.currentTimeMillis()
            try {
                val status = daytonaClient.stopHostingService(sbId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                val duration = System.currentTimeMillis() - started
                stateHolder.appendTerminalEntry(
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
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: return@updateConversationById latest
                        latest.copy(
                            workspace = latestWs.copy(
                                hostingMode = "stopped",
                                hostingTunnelUrl = null,
                                hostingTunnelProvider = null,
                            )
                        )
                    }
                    stateHolder.currentTelemetry(targetConvId)?.takeIf { it.sandboxId == sbId }?.let { cur ->
                        stateHolder.recordTelemetry(
                            targetConvId,
                            cur.copy(
                                hostingMode = "stopped",
                                hostingSupervisorAlive = false,
                                hostingTunnelUrl = null,
                                hostingTunnelProvider = null,
                            ),
                            appendHistory = false,
                        )
                    }
                    host.showToast("Service hosting dihentikan (VM tetap aktif)")
                    inspectDaytonaVm(true, targetConvId)
                } else {
                    host.showToast(status.message ?: "Gagal menghentikan service hosting")
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun startQuickTunnel(port: Int = 5173) {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val sbId = conv.workspace?.daytonaSandboxId ?: return
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            host.showToast("Masih ada proses Daytona VM yang sedang berjalan…")
            return
        }
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Membuka Tunnel :$port")
        host.scope.launch {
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
                    host.updateConversationById(targetConvId, fallback = conv) { latest ->
                        val latestWs = latest.workspace ?: return@updateConversationById latest
                        latest.copy(
                            workspace = latestWs.copy(
                                hostingTunnelUrl = tunnel.url,
                                hostingTunnelProvider = tunnel.provider,
                            )
                        )
                    }
                    stateHolder.currentTelemetry(targetConvId)?.takeIf { it.sandboxId == sbId }?.let { cur ->
                        stateHolder.recordTelemetry(
                            targetConvId,
                            cur.copy(hostingTunnelUrl = tunnel.url, hostingTunnelProvider = tunnel.provider),
                            appendHistory = false,
                        )
                    }
                    val providerLabel = when (tunnel.provider) {
                        "cloudflare-named" -> "Cloudflare Named Tunnel"
                        "localhost.run" -> "Fallback Tunnel (localhost.run)"
                        "pinggy" -> "Fallback Tunnel (pinggy)"
                        else -> "Cloudflare Quick Tunnel"
                    }
                    stateHolder.appendTerminalEntry(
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
                    host.showToast("$providerLabel aktif!")
                    inspectDaytonaVm(true, targetConvId)
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    val errMsg = err.message ?: "Gagal membuka Cloudflare Tunnel"
                    stateHolder.appendTerminalEntry(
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
                    host.showToast(errMsg)
                }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun stopQuickTunnel() {
        val cfg = host.settings.value
        if (cfg.daytonaApiKey.isBlank()) {
            host.showToast("DAYTONA_API_KEY belum diisi di Settings")
            return
        }
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val sbId = conv.workspace?.daytonaSandboxId ?: return
        if (host.sessionRegistry.isDaytonaBusy(targetConvId)) {
            host.showToast("Masih ada proses Daytona VM yang sedang berjalan…")
            return
        }
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Menghentikan Tunnel")
        host.scope.launch {
            val started = System.currentTimeMillis()
            try {
                daytonaClient.stopQuickTunnel(sbId, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    .onSuccess {
                        host.updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: return@updateConversationById latest
                            latest.copy(workspace = latestWs.copy(hostingTunnelUrl = null, hostingTunnelProvider = null))
                        }
                        stateHolder.currentTelemetry(targetConvId)?.takeIf { it.sandboxId == sbId }?.let { cur ->
                            stateHolder.recordTelemetry(targetConvId, cur.copy(hostingTunnelUrl = null, hostingTunnelProvider = null), appendHistory = false)
                        }
                        stateHolder.appendTerminalEntry(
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
                        host.showToast("Tunnel dihentikan")
                    }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        host.showToast(err.message ?: "Gagal menghentikan tunnel")
                    }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    suspend fun checkHostingHealth(port: Int = 5173): Result<DaytonaHostingHealth> {
        val cfg = host.settings.value
        val sbId = host.activeConversation.value?.workspace?.daytonaSandboxId
            ?: return Result.failure(IllegalStateException("Daytona VM belum terhubung"))
        if (cfg.daytonaApiKey.isBlank()) {
            return Result.failure(IllegalStateException("DAYTONA_API_KEY belum diisi"))
        }
        return daytonaClient.checkHostingHealth(sbId, port, cfg.daytonaApiKey, cfg.daytonaApiUrl)
    }

    fun updateCloudflareTunnelConfig(token: String, customUrl: String, allowFallback: Boolean) {
        val current = host.settings.value
        host.updateSettings(
            current.copy(
                cloudflareTunnelToken = token.trim(),
                cloudflareTunnelUrl = customUrl.trim(),
                cloudflareTunnelFallback = allowFallback,
            ),
        )
        host.showToast("Konfigurasi Tunnel disimpan")
    }

    fun updateSandboxAutoStop(intervalMinutes: Int) {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        val sbId = ws.daytonaSandboxId ?: return
        if (cfg.daytonaApiKey.isBlank() || host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Atur Auto-Stop ${intervalMinutes}m")
        host.scope.launch {
            try {
                daytonaClient.setAutoStopInterval(sbId, intervalMinutes, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    .onSuccess {
                        val isAlways = intervalMinutes == 0
                        host.updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: return@updateConversationById latest
                            latest.copy(workspace = latestWs.copy(hostingAlwaysOn = isAlways))
                        }
                        val cur = stateHolder.currentTelemetry(targetConvId) ?: DaytonaVmTelemetry(
                            sandboxId = sbId,
                            isPublic = ws.hostingPublic,
                            hostingMode = ws.hostingMode,
                        )
                        stateHolder.recordTelemetry(targetConvId, cur.copy(autoStopInterval = intervalMinutes), appendHistory = false)
                        host.showToast(if (isAlways) "Always-On VM aktif (Auto-Stop = 0m)" else "Auto-Stop diatur ke ${intervalMinutes}m")
                    }
                    .onFailure { host.showToast(it.message ?: "Gagal mengatur Auto-Stop") }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun updateSandboxAutoArchive(intervalMinutes: Int) {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        val sbId = ws.daytonaSandboxId ?: return
        if (cfg.daytonaApiKey.isBlank() || host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Atur Auto-Archive ${intervalMinutes}m")
        host.scope.launch {
            try {
                daytonaClient.setAutoArchiveInterval(sbId, intervalMinutes, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    .onSuccess {
                        val cur = stateHolder.currentTelemetry(targetConvId) ?: DaytonaVmTelemetry(
                            sandboxId = sbId,
                            isPublic = ws.hostingPublic,
                            autoStopInterval = if (ws.hostingAlwaysOn) 0 else 15,
                            hostingMode = ws.hostingMode,
                        )
                        stateHolder.recordTelemetry(targetConvId, cur.copy(autoArchiveInterval = intervalMinutes), appendHistory = false)
                        host.showToast("Auto-Archive diatur ke ${intervalMinutes}m")
                    }
                    .onFailure { host.showToast(it.message ?: "Gagal mengatur Auto-Archive") }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun updateSandboxAutoDelete(intervalMinutes: Int) {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        val sbId = ws.daytonaSandboxId ?: return
        if (cfg.daytonaApiKey.isBlank() || host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        stateHolder.setDaytonaBusyFor(targetConvId, true, "Atur Auto-Delete $intervalMinutes")
        host.scope.launch {
            try {
                daytonaClient.setAutoDeleteInterval(sbId, intervalMinutes, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    .onSuccess {
                        val cur = stateHolder.currentTelemetry(targetConvId) ?: DaytonaVmTelemetry(
                            sandboxId = sbId,
                            isPublic = ws.hostingPublic,
                            autoStopInterval = if (ws.hostingAlwaysOn) 0 else 15,
                            hostingMode = ws.hostingMode,
                        )
                        stateHolder.recordTelemetry(targetConvId, cur.copy(autoDeleteInterval = intervalMinutes), appendHistory = false)
                        host.showToast(if (intervalMinutes < 0) "Auto-Delete dinonaktifkan (-1)" else "Auto-Delete diatur ke ${intervalMinutes}m")
                    }
                    .onFailure { host.showToast(it.message ?: "Gagal mengatur Auto-Delete") }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }

    fun updateSandboxPublic(isPublic: Boolean) {
        val cfg = host.settings.value
        val conv = host.activeConversation.value ?: return
        val targetConvId = conv.id
        val ws = conv.workspace ?: return
        val sbId = ws.daytonaSandboxId ?: return
        if (cfg.daytonaApiKey.isBlank() || host.sessionRegistry.isDaytonaBusy(targetConvId)) return
        stateHolder.setDaytonaBusyFor(targetConvId, true, if (isPublic) "Ubah VM ke Public" else "Ubah VM ke Private")
        host.scope.launch {
            try {
                daytonaClient.setSandboxPublic(sbId, isPublic, cfg.daytonaApiKey, cfg.daytonaApiUrl)
                    .onSuccess {
                        host.updateConversationById(targetConvId, fallback = conv) { latest ->
                            val latestWs = latest.workspace ?: return@updateConversationById latest
                            latest.copy(workspace = latestWs.copy(hostingPublic = isPublic))
                        }
                        val cur = stateHolder.currentTelemetry(targetConvId) ?: DaytonaVmTelemetry(
                            sandboxId = sbId,
                            autoStopInterval = if (ws.hostingAlwaysOn) 0 else 15,
                            hostingMode = ws.hostingMode,
                        )
                        stateHolder.recordTelemetry(targetConvId, cur.copy(isPublic = isPublic), appendHistory = false)
                        host.showToast(if (isPublic) "Preview VM sekarang Public" else "Preview VM sekarang Private")
                    }
                    .onFailure { host.showToast(it.message ?: "Gagal mengubah visibilitas VM") }
            } finally {
                stateHolder.setDaytonaBusyFor(targetConvId, false)
            }
        }
    }
}
