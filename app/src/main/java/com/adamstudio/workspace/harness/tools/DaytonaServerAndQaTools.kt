package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.RemotionRenderArtifact
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaE2eApiCheck
import com.adamstudio.workspace.data.remote.DaytonaE2eAssertion
import com.adamstudio.workspace.data.remote.DaytonaE2eStep
import com.adamstudio.workspace.data.remote.DaytonaScreenshotAction
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.data.remote.renderRemotionVideoInSandbox
import com.adamstudio.workspace.data.remote.resolveRequestedRemotionRenderScale
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.StudioImageCompressor
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.automation.buildPolyglotVmCheckCommand
import com.adamstudio.workspace.harness.automation.sanitizeVmSubdir
import com.adamstudio.workspace.harness.automation.toCompactSummary
import com.adamstudio.workspace.harness.automation.toJson
import com.adamstudio.workspace.harness.core.AgentMultimodalImage
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.toolDecl
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal suspend fun runSandboxStartPreviewImpl(
    runtime: HarnessRuntime,
    args: JSONObject,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult {
    if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
    val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
    val mode = args.optString("mode", "dev").trim().lowercase().ifBlank { "dev" }
    val filesToDeploy = WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
    val dc = runtime.daytonaClient
    return if (mode == "production") {
        val alwaysOn = args.optBoolean("alwaysOn", true)
        val makePublic = args.optBoolean("makePublic", true)
        val startTunnel = args.optBoolean("startTunnel", false)
        onStatus("Menjalankan Direct Production Hosting Daytona port $port…")
        val status = dc.deployProductionHost(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            files = filesToDeploy,
            deletedPaths = ws.deletedPaths,
            port = port,
            alwaysOn = alwaysOn,
            makePublic = makePublic,
            startTunnel = startTunnel,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        if (status.ok && !status.hostingUrl.isNullOrBlank()) {
            onWorkspaceUpdate(
                ws.copy(
                    daytonaSandboxId = status.sandboxId,
                    daytonaPreviewUrl = status.hostingUrl,
                    daytonaPreviewToken = status.previewToken,
                    selectedPort = port,
                    deployNonce = ws.deployNonce + 1,
                    vmBacked = true,
                    deletedPaths = emptyList(),
                    hostingMode = "production",
                    hostingAlwaysOn = alwaysOn,
                    hostingPublic = makePublic,
                    hostingTunnelUrl = status.tunnelUrl ?: ws.hostingTunnelUrl,
                ),
            )
        }
        AgentToolResult(
            status.ok,
            JSONObject()
                .put("ok", status.ok)
                .put("mode", "production")
                .put("previewUrl", status.hostingUrl)
                .put("hostingUrl", status.hostingUrl)
                .put("tunnelUrl", status.tunnelUrl)
                .put("supervisorAlive", status.supervisorAlive)
                .put("alwaysOn", status.alwaysOnEnabled)
                .put("isPublic", status.isPublic)
                .put("stackSummary", status.stackSummary)
                .put("output", status.output?.takeLast(4000))
                .put("summary", status.message ?: "Production Host"),
        )
    } else {
        onStatus("Menjalankan Daytona Live Preview port $port…")
        val out = dc.deployAndPreview(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            files = filesToDeploy,
            deletedPaths = ws.deletedPaths,
            port = port,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        if (out.ok && !out.previewUrl.isNullOrBlank()) {
            onWorkspaceUpdate(
                ws.copy(
                    daytonaSandboxId = out.sandboxId,
                    daytonaPreviewUrl = out.previewUrl,
                    daytonaPreviewToken = out.previewToken,
                    selectedPort = port,
                    deployNonce = ws.deployNonce + 1,
                    vmBacked = true,
                    deletedPaths = emptyList(),
                    hostingMode = "dev",
                ),
            )
        }
        AgentToolResult(
            out.ok,
            JSONObject()
                .put("ok", out.ok)
                .put("mode", "dev")
                .put("previewUrl", out.previewUrl)
                .put("output", out.output?.takeLast(4000))
                .put("summary", out.message ?: "Preview"),
        )
    }
}

internal suspend fun runSandboxCheckProjectImpl(
    runtime: HarnessRuntime,
    args: JSONObject,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult {
    if (settings.daytonaApiKey.isBlank()) return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
    val checkType = args.optString("checkType", "all").trim().lowercase().ifBlank { "all" }
    val rawSubdir = args.optString("subdir", "").trim()
    val cleanSubdir = if (rawSubdir.isNotBlank()) {
        sanitizeVmSubdir(rawSubdir) ?: return AgentToolResult(
            false,
            JSONObject().put("ok", false).put("error", "Subdir tidak valid: '$rawSubdir'.").put("summary", "Subdir tidak valid"),
        )
    } else {
        null
    }
    val customCmd = args.optString("command").trim()
    onStatus("Menjalankan check ($checkType${cleanSubdir?.let { " • $it" }.orEmpty()}) di Daytona VM…")
    val dc = runtime.daytonaClient
    val sbId = dc.ensureSandbox(
        sandboxId = ws.daytonaSandboxId,
        projectId = ws.projectId.orEmpty(),
        apiKey = settings.daytonaApiKey,
        apiUrl = settings.daytonaApiUrl,
    ).getOrElse { e ->
        val msg = e.message ?: "Sandbox Daytona tidak tersedia"
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("checkType", checkType)
                .put("error", msg)
                .put("summary", msg.take(80)),
        )
    }
    val hasRunnableOrWebFiles = ws.files.keys.any { p ->
        val norm = p.lowercase()
        norm == "package.json" || norm.endsWith("/package.json") ||
            norm == "requirements.txt" || norm.endsWith("/requirements.txt") ||
            norm == "pyproject.toml" || norm.endsWith("/pyproject.toml") ||
            norm.endsWith(".tsx") || norm.endsWith(".jsx") ||
            norm.endsWith(".html") || norm.endsWith(".htm") ||
            norm.endsWith(".py")
    }
    val filesToSync = when {
        ws.files.isEmpty() -> emptyList()
        hasRunnableOrWebFiles -> WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = ws.selectedPort)
        else -> ws.files.values.map { it.path to it.content }
    }
    val tb = try {
        if (filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty()) {
            dc.syncFiles(
                sandboxId = sbId,
                files = filesToSync,
                deletedPaths = ws.deletedPaths,
                allowEmpty = ws.deletedPaths.isNotEmpty(),
                projectId = ws.projectId.orEmpty(),
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
        } else {
            dc.resolveToolboxBaseUrl(sbId, settings.daytonaApiKey, settings.daytonaApiUrl)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        val msg = t.message ?: "Gagal menyinkronkan file sebelum check ($checkType)"
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("checkType", checkType)
                .put("sandboxId", sbId)
                .put("error", msg)
                .put("summary", msg.take(80)),
        )
    }
    val nodeRoots = WorkspaceEngine.detectAllNodeRootDirs(ws.files, ws.vmFileTree)
    val pythonRoots = WorkspaceEngine.detectAllPythonRootDirs(ws.files, ws.vmFileTree)
    val checkCmd = buildPolyglotVmCheckCommand(
        nodeRoots = nodeRoots,
        pythonRoots = pythonRoots,
        checkType = checkType,
        subdirFilter = cleanSubdir,
        customCmd = customCmd,
        okMarker = "__ADAM_CHECK_OK__",
    )
    val exec = try {
        dc.execCommandResilient(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            command = checkCmd,
            cwd = "\$HOME/adam-app",
            timeoutSec = 180,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        val msg = t.message ?: "Gagal menjalankan check ($checkType) di Daytona VM"
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("checkType", checkType)
                .put("sandboxId", sbId)
                .put("error", msg)
                .put("summary", msg.take(80)),
        )
    }
    val parsedDiagnostics = WorkspaceToolHelpers.parseProjectDiagnostics(exec.output)
    val bundleReport = WorkspaceToolHelpers.parseProductionBundleStats(exec.output)
    val passed = exec.exitCode == 0 && (customCmd.isNotBlank() || exec.output.contains("__ADAM_CHECK_OK__"))
    val nextBuildError = if (passed) {
        null
    } else {
        parsedDiagnostics.firstOrNull()?.let { "${it.file}:${it.line}: ${it.message}" }
            ?: exec.output.takeLast(400).ifBlank { "Check $checkType gagal (exit ${exec.exitCode})" }
    }
    val didSyncCheckFiles = filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty()
    val nextVmBacked = if (didSyncCheckFiles) true else ws.vmBacked
    val nextDeletedPaths = if (didSyncCheckFiles) emptyList() else ws.deletedPaths
    if (ws.vmBacked != nextVmBacked || ws.daytonaSandboxId != sbId || ws.lastBuildError != nextBuildError || ws.deletedPaths != nextDeletedPaths) {
        onWorkspaceUpdate(ws.copy(daytonaSandboxId = sbId, vmBacked = nextVmBacked, deletedPaths = nextDeletedPaths, lastBuildError = nextBuildError))
    }
    val diagArr = JSONArray().apply {
        parsedDiagnostics.forEach { d ->
            put(
                JSONObject()
                    .put("file", d.file)
                    .put("line", d.line)
                    .put("column", d.column)
                    .put("code", d.code ?: "")
                    .put("severity", d.severity)
                    .put("message", d.message),
            )
        }
    }
    val bundleSuffix = bundleReport.toCompactSummary().takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
    val summary = if (passed) {
        "Check $checkType lolos$bundleSuffix"
    } else if (parsedDiagnostics.isNotEmpty()) {
        "Check $checkType gagal (${parsedDiagnostics.size} diagnostik)"
    } else {
        "Check $checkType gagal (exit ${exec.exitCode})"
    }
    val resultJson = JSONObject()
        .put("ok", passed)
        .put("checkType", checkType)
        .put("vmBuildRan", checkType in setOf("all", "build", ""))
        .put("exitCode", exec.exitCode)
        .put("diagnosticCount", parsedDiagnostics.size)
        .put("diagnostics", diagArr)
        .put("output", exec.output.takeLast(5000))
        .put("summary", summary)
    if (bundleReport.available) {
        resultJson.put("bundleStats", bundleReport.toJson())
        bundleReport.toCompactSummary().takeIf { it.isNotBlank() }?.let {
            resultJson.put("bundleStatsSummary", it)
        }
    }
    return AgentToolResult(passed, resultJson)
}

internal suspend fun runSandboxProcessControlImpl(
    runtime: HarnessRuntime,
    action: String,
    args: JSONObject,
    ws: VirtualWorkspace,
    settings: AppSettings,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult {
    if (settings.daytonaApiKey.isBlank()) {
        return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
    }
    val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
    onStatus("Kontrol proses server ($action, port $port) di Daytona VM…")
    val dc = runtime.daytonaClient
    val sbId = dc.ensureSandbox(
        sandboxId = ws.daytonaSandboxId,
        projectId = ws.projectId.orEmpty(),
        apiKey = settings.daytonaApiKey,
        apiUrl = settings.daytonaApiUrl,
    ).getOrElse { e ->
        return AgentToolResult(
            false,
            JSONObject().put("ok", false).put("error", e.message ?: "Sandbox tidak tersedia").put("summary", "Sandbox error"),
        )
    }
    return when (action) {
        "status" -> {
            val telemetry = dc.inspectVmTelemetry(
                sandboxId = sbId,
                targetPort = port,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            ).getOrElse { e ->
                return AgentToolResult(
                    false,
                    JSONObject().put("ok", false).put("error", e.message ?: "Telemetry gagal").put("summary", "Status gagal"),
                )
            }
            val serverAlive = telemetry.devServerRunning || telemetry.hostingSupervisorAlive || port in telemetry.listeningPorts
            val previewPair = if (serverAlive) {
                runCatching {
                    dc.getPreviewUrl(
                        sandboxId = sbId,
                        port = port,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                }.getOrNull()
            } else {
                null
            }
            val resolvedPreviewUrl = previewPair?.first?.takeIf { it.isNotBlank() }
            val resolvedPreviewToken = previewPair?.second
            val previewChanged = resolvedPreviewUrl != null &&
                (resolvedPreviewUrl != ws.daytonaPreviewUrl || resolvedPreviewToken != ws.daytonaPreviewToken || ws.selectedPort != port)
            val resolvedHostingMode = telemetry.hostingMode?.takeIf { it.isNotBlank() }
                ?: if (serverAlive) ws.hostingMode.ifBlank { "dev" } else ws.hostingMode
            val resolvedTunnelUrl = telemetry.hostingTunnelUrl ?: ws.hostingTunnelUrl
            if (ws.daytonaSandboxId != sbId ||
                previewChanged ||
                resolvedHostingMode != ws.hostingMode ||
                resolvedTunnelUrl != ws.hostingTunnelUrl
            ) {
                onWorkspaceUpdate(
                    ws.copy(
                        daytonaSandboxId = sbId,
                        daytonaPreviewUrl = resolvedPreviewUrl ?: ws.daytonaPreviewUrl,
                        daytonaPreviewToken = if (resolvedPreviewUrl != null) resolvedPreviewToken else ws.daytonaPreviewToken,
                        selectedPort = if (resolvedPreviewUrl != null) port else ws.selectedPort,
                        deployNonce = if (previewChanged) ws.deployNonce + 1 else ws.deployNonce,
                        vmBacked = if (serverAlive) true else ws.vmBacked,
                        hostingMode = resolvedHostingMode,
                        hostingTunnelUrl = resolvedTunnelUrl,
                    ),
                )
            }
            AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("sandboxId", sbId)
                    .put("port", port)
                    .apply {
                        val effectiveUrl = resolvedPreviewUrl ?: ws.daytonaPreviewUrl
                        if (!effectiveUrl.isNullOrBlank()) {
                            put("previewUrl", effectiveUrl)
                        }
                    }
                    .put("devServerRunning", telemetry.devServerRunning)
                    .put("devServerPid", telemetry.devServerPid ?: "")
                    .put("listeningPorts", JSONArray(telemetry.listeningPorts))
                    .put("hostingMode", resolvedHostingMode)
                    .put("hostingSupervisorAlive", telemetry.hostingSupervisorAlive)
                    .put("hostingRestartCount", telemetry.hostingRestartCount)
                    .put("hostingTunnelUrl", telemetry.hostingTunnelUrl ?: "")
                    .put("memoryUsedMb", telemetry.memoryUsedMb)
                    .put("memoryTotalMb", telemetry.memoryTotalMb)
                    .put("diskUsedPct", telemetry.diskUsedPct)
                    .put(
                        "summary",
                        "Server ${if (serverAlive) "aktif" else "mati"} • port=${telemetry.listeningPorts.joinToString(",")}",
                    ),
            )
        }

        "stop" -> {
            val status = dc.stopHostingService(
                sandboxId = sbId,
                port = port,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            onWorkspaceUpdate(
                ws.copy(
                    daytonaSandboxId = sbId,
                    vmBacked = ws.vmBacked,
                    hostingMode = "stopped",
                    hostingTunnelUrl = null,
                ),
            )
            AgentToolResult(
                status.ok,
                JSONObject()
                    .put("ok", status.ok)
                    .put("sandboxId", sbId)
                    .put("mode", status.mode)
                    .put("port", port)
                    .put("supervisorAlive", status.supervisorAlive)
                    .put("summary", status.message ?: "Service dihentikan"),
            )
        }

        "restart" -> {
            val restarted = dc.restartHostingService(
                sandboxId = sbId,
                port = port,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            if (restarted.ok) {
                onWorkspaceUpdate(
                    ws.copy(
                        daytonaSandboxId = sbId,
                        daytonaPreviewUrl = restarted.hostingUrl ?: ws.daytonaPreviewUrl,
                        daytonaPreviewToken = restarted.previewToken ?: ws.daytonaPreviewToken,
                        selectedPort = port,
                        deployNonce = ws.deployNonce + 1,
                        vmBacked = ws.vmBacked,
                        hostingMode = restarted.mode,
                        hostingTunnelUrl = restarted.tunnelUrl ?: ws.hostingTunnelUrl,
                    ),
                )
                AgentToolResult(
                    true,
                    JSONObject()
                        .put("ok", true)
                        .put("sandboxId", sbId)
                        .put("mode", restarted.mode)
                        .put("port", port)
                        .put("previewUrl", restarted.hostingUrl)
                        .put("tunnelUrl", restarted.tunnelUrl)
                        .put("supervisorAlive", restarted.supervisorAlive)
                        .put("summary", restarted.message ?: "Production Host direstart"),
                )
            } else {
                val filesToDeploy = if (ws.files.isNotEmpty()) {
                    WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
                } else {
                    emptyList()
                }
                val dep = dc.deployAndPreview(
                    sandboxId = sbId,
                    projectId = ws.projectId.orEmpty(),
                    files = filesToDeploy,
                    deletedPaths = ws.deletedPaths,
                    port = port,
                    preferBundle = false,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                if (dep.ok && !dep.previewUrl.isNullOrBlank()) {
                    onWorkspaceUpdate(
                        ws.copy(
                            daytonaSandboxId = dep.sandboxId ?: sbId,
                            daytonaPreviewUrl = dep.previewUrl,
                            daytonaPreviewToken = dep.previewToken,
                            selectedPort = port,
                            deployNonce = ws.deployNonce + 1,
                            vmBacked = true,
                            deletedPaths = emptyList(),
                            hostingMode = "dev",
                        ),
                    )
                }
                AgentToolResult(
                    dep.ok,
                    JSONObject()
                        .put("ok", dep.ok)
                        .put("sandboxId", dep.sandboxId ?: sbId)
                        .put("mode", "dev")
                        .put("port", port)
                        .put("previewUrl", dep.previewUrl)
                        .put("output", dep.output?.takeLast(2500))
                        .put("summary", dep.message ?: "Dev server direstart di :$port"),
                )
            }
        }

        "tunnel" -> {
            val tunnelRes = dc.startQuickTunnelDetailed(
                sandboxId = sbId,
                port = port,
                tunnelToken = settings.cloudflareTunnelToken.takeIf { it.isNotBlank() },
                customPublicUrl = settings.cloudflareTunnelUrl.takeIf { it.isNotBlank() },
                allowFallbackTunnel = settings.cloudflareTunnelFallback,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            tunnelRes.fold(
                onSuccess = { result ->
                    onWorkspaceUpdate(
                        ws.copy(
                            daytonaSandboxId = sbId,
                            vmBacked = ws.vmBacked,
                            hostingTunnelUrl = result.url,
                            hostingTunnelProvider = result.provider,
                        ),
                    )
                    AgentToolResult(
                        true,
                        JSONObject()
                            .put("ok", true)
                            .put("sandboxId", sbId)
                            .put("port", port)
                            .put("tunnelUrl", result.url)
                            .put("provider", result.provider)
                            .put("summary", "Tunnel (${result.provider}) aktif: ${result.url}"),
                    )
                },
                onFailure = { e ->
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("sandboxId", sbId)
                            .put("error", e.message ?: "Gagal membuka tunnel")
                            .put("summary", "Tunnel gagal"),
                    )
                },
            )
        }

        "stop_tunnel" -> {
            val stopRes = dc.stopQuickTunnel(
                sandboxId = sbId,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
            onWorkspaceUpdate(
                ws.copy(
                    daytonaSandboxId = sbId,
                    vmBacked = ws.vmBacked,
                    hostingTunnelUrl = null,
                    hostingTunnelProvider = null,
                ),
            )
            stopRes.fold(
                onSuccess = {
                    AgentToolResult(
                        true,
                        JSONObject()
                            .put("ok", true)
                            .put("sandboxId", sbId)
                            .put("summary", "Tunnel dihentikan"),
                    )
                },
                onFailure = { e ->
                    AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("sandboxId", sbId)
                            .put("error", e.message ?: "Gagal menghentikan tunnel")
                            .put("summary", "Stop tunnel gagal"),
                    )
                },
            )
        }

        else -> AgentToolResult(
            false,
            JSONObject().put("ok", false).put("error", "Action tidak dikenal: '$action'.").put("summary", "Action tidak valid"),
        )
    }
}

internal object SandboxServerTool : HarnessTool {
    override val name: String = "sandbox_server"
    override val aliases: Set<String> = setOf("sandbox_start_preview", "sandbox_process_control", "sandbox_check_project")

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent && caps.daytonaActive

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_server",
        "Kelola server Live Preview, Production Hosting (reverse proxy + supervisor), dan proses/port VM: `start_dev` (Live HMR), `start_production` (build + reverse proxy + auto-restart + Always-On/Public/Tunnel), `status` (telemetry/PID/ports), `restart`, `stop`, atau `tunnel` (Cloudflare Quick Tunnel).",
        """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["start_dev","start_production","status","restart","stop","tunnel"],"description":"Operasi server/hosting di Daytona VM."},"port":{"type":"INTEGER","description":"Port server (default 5173)."},"alwaysOn":{"type":"BOOLEAN","description":"Untuk action='start_production': atur Daytona VM Always-On (autoStopInterval=0). Default true."},"makePublic":{"type":"BOOLEAN","description":"Agar URL preview Daytona dapat diakses publik."},"startTunnel":{"type":"BOOLEAN","description":"Untuk action='start_production': sekalian buka Cloudflare Quick Tunnel."}},"required":["action"]}""",
    )

    override fun isReadOnly(toolName: String, args: JSONObject): Boolean =
        toolName == "sandbox_server" && args.optString("action").trim().lowercase() == "status"

    override fun isParallelizable(toolName: String, args: JSONObject): Boolean = isReadOnly(toolName, args)
    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String = when (toolName) {
        "sandbox_start_preview" -> {
            val mode = args.optString("mode", "dev").ifBlank { "dev" }
            val port = args.optInt("port", 5173)
            if (mode == "production") "prod :$port" else "port $port"
        }
        "sandbox_process_control" -> {
            val act = args.optString("action", "status").ifBlank { "status" }
            val port = if (args.has("port")) " :${args.optInt("port")}" else ""
            "$act$port"
        }
        "sandbox_check_project" -> {
            val ct = args.optString("checkType", "all").ifBlank { "all" }
            val sub = args.optString("subdir").trim()
            if (sub.isNotBlank()) "$ct ($sub)" else ct
        }
        else -> {
            val act = args.optString("action").trim().lowercase().ifBlank {
                if (args.optString("mode").equals("production", ignoreCase = true)) "start_production" else "start_dev"
            }
            val port = if (args.has("port")) " :${args.optInt("port")}" else ""
            "$act$port"
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return when (toolName) {
            "sandbox_start_preview" -> runSandboxStartPreviewImpl(
                runtime = ctx.runtime,
                args = args,
                ws = ws,
                settings = ctx.settings,
                onWorkspaceUpdate = ctx.onWorkspaceUpdate,
                onStatus = ctx.onStatus,
            )
            "sandbox_check_project" -> runSandboxCheckProjectImpl(
                runtime = ctx.runtime,
                args = args,
                ws = ws,
                settings = ctx.settings,
                onWorkspaceUpdate = ctx.onWorkspaceUpdate,
                onStatus = ctx.onStatus,
            )
            "sandbox_process_control" -> runSandboxProcessControlImpl(
                runtime = ctx.runtime,
                action = args.optString("action", "status").trim().lowercase(),
                args = args,
                ws = ws,
                settings = ctx.settings,
                onWorkspaceUpdate = ctx.onWorkspaceUpdate,
                onStatus = ctx.onStatus,
            )
            else -> {
                val action = args.optString("action").trim().lowercase().ifBlank {
                    if (args.optString("mode").equals("production", ignoreCase = true)) "start_production" else "start_dev"
                }
                when (action) {
                    "start_dev" -> runSandboxStartPreviewImpl(
                        runtime = ctx.runtime,
                        args = JSONObject(args.toString()).put("mode", "dev"),
                        ws = ws,
                        settings = ctx.settings,
                        onWorkspaceUpdate = ctx.onWorkspaceUpdate,
                        onStatus = ctx.onStatus,
                    )
                    "start_production" -> runSandboxStartPreviewImpl(
                        runtime = ctx.runtime,
                        args = JSONObject(args.toString()).put("mode", "production"),
                        ws = ws,
                        settings = ctx.settings,
                        onWorkspaceUpdate = ctx.onWorkspaceUpdate,
                        onStatus = ctx.onStatus,
                    )
                    "status", "restart", "stop", "tunnel", "stop_tunnel" -> runSandboxProcessControlImpl(
                        runtime = ctx.runtime,
                        action = action,
                        args = args,
                        ws = ws,
                        settings = ctx.settings,
                        onWorkspaceUpdate = ctx.onWorkspaceUpdate,
                        onStatus = ctx.onStatus,
                    )
                    else -> AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("error", "Action sandbox_server tidak dikenal: '$action'. Gunakan start_dev, start_production, status, restart, stop, atau tunnel.")
                            .put("summary", "Action server tidak valid"),
                    )
                }
            }
        }
    }
}

internal object SandboxCaptureScreenshotTool : HarnessTool {
    override val name: String = "sandbox_capture_screenshot"

    override fun isExposed(caps: HarnessCapabilities): Boolean =
        caps.isEmergent &&
            caps.daytonaActive &&
            (!caps.isReanimate || caps.allowReanimateShellOverride || caps.touchedNonRemotionWebUi) &&
            (!caps.isHarnessBuilder || caps.harnessHasWebUi)

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_capture_screenshot",
        "Tangkap screenshot visual asli di Daytona VM (default Desktop 1440x900 + varian tema alternatif/scroll tengah bila relevan & Mobile 390x844) lewat Playwright terkompresi WebP plus cek console/pageerror/httpErrors, horizontal overflow, kontrol HTML mentah, scrollbar, kontras WCAG (termasuk oklch/color-mix), dan peta section halaman (`discoveredSections`) untuk kritik estetika & UX perfeksionis. Panggil HANYA jika ada pembangunan/perubahan UI web, investigasi bug visual, atau permintaan screenshot/audit tampilan dari user (lewati untuk tugas backend/logika/tanya-jawab non-UI).",
        """{"type":"OBJECT","properties":{"port":{"type":"INTEGER","description":"Port server preview di VM (default 5173)."},"route":{"type":"STRING","description":"Path halaman yang akan difoto (default '/')."},"viewports":{"type":"ARRAY","items":{"type":"STRING","enum":["desktop","mobile","tablet"]},"description":"Default ['desktop','mobile']. Tambahkan 'tablet' hanya saat mengaudit responsivitas tablet atau diminta user."},"phase":{"type":"STRING","enum":["before","after","check"],"description":"Gunakan 'before' sebelum perbaikan UI, 'after' sesudah perbaikan UI agar user mendapat perbandingan Before-After, atau 'check' untuk audit."},"comparisonGroup":{"type":"STRING","description":"ID grup opsional agar foto before & after berpasangan di UI."},"selector":{"type":"STRING","description":"CSS selector target section/komponen (mis. '#pricing', 'section.hero', '[role=dialog]'). Otomatis di-scroll ke tengah & tunggu animasi sebelum difoto."},"textTarget":{"type":"STRING","description":"Judul/teks section yang ingin dibidik (mis. 'Section A', 'Paket Harga', 'Testimoni'). Playwright otomatis mencari container section-nya dan men-scroll ke sana."},"scrollPercent":{"type":"INTEGER","description":"Alternatif scroll vertikal 0-100 persen bila ingin membidik area tengah/bawah halaman tanpa selector."},"captureScope":{"type":"STRING","enum":["auto","viewport","element","fullpage"],"description":"Default 'auto' (otomatis fokus ke target atau crop container bila lebih tinggi dari layar; 'element' = crop khusus elemen target; 'fullpage' = seluruh panjang halaman)."},"actions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["click","hover","fill","scroll_to","wait"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"value":{"type":"STRING"},"ms":{"type":"INTEGER"}}},"description":"Aksi interaksi pra-foto (mis. klik tab/tombol/modal sebelum screenshot diambil)."},"fullPage":{"type":"BOOLEAN","description":"Alias untuk captureScope='fullpage' (default false agar detail section tetap tajam)."},"auditVariants":{"type":"BOOLEAN","description":"Default true: pada desktop audit awal tanpa target, otomatis tangkap juga preview tema alternatif (Light/Dark) dan scroll area tengah halaman agar seluruh komposisi teraudit."},"reason":{"type":"STRING"}},"required":[]}""",
    )

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val phase = args.optString("phase", "check").ifBlank { "check" }
        val vps = args.optJSONArray("viewports")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }.joinToString("+")
        }.orEmpty().ifBlank { "desktop+mobile" }
        return "$phase ($vps)"
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(
                false,
                JSONObject().put("error", "DAYTONA_API_KEY belum diisi. Fitur screenshot Chromium VM membutuhkan Daytona VM aktif."),
            )
        }
        val forbidGradients = WorkspaceToolHelpers.isGradientForbiddenByUser(ctx.latestUserPrompt)
        val allowMultiStopGradients = !forbidGradients &&
            WorkspaceToolHelpers.isGradientRequestedByUser(ctx.latestUserPrompt)
        val allowGradients = !forbidGradients

        val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
        val route = args.optString("route", "/").ifBlank { "/" }
        val phase = args.optString("phase", "check").trim().lowercase().ifBlank { "check" }
        val compGroup = args.optString("comparisonGroup").trim().ifBlank {
            ctx.qaComparisonGroupOverride?.takeIf { it.isNotBlank() } ?: "qa-${ws.projectId ?: "app"}"
        }
        val fullPage = args.optBoolean("fullPage", false)
        val auditVariants = args.optBoolean("auditVariants", true)
        val selector = args.optString("selector", "").trim().takeIf { it.isNotBlank() }
        val textTarget = args.optString("textTarget", "").trim().takeIf { it.isNotBlank() }
        val scrollPercent = if (args.has("scrollPercent")) args.optInt("scrollPercent", -1).takeIf { it in 0..100 } else null
        val captureScope = args.optString("captureScope", "auto").trim().lowercase().ifBlank { "auto" }
        val actionsList = args.optJSONArray("actions")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                val type = obj.optString("type", "").trim().lowercase()
                if (type.isBlank()) return@mapNotNull null
                DaytonaScreenshotAction(
                    type = type,
                    selector = obj.optString("selector", "").trim().takeIf { it.isNotBlank() },
                    text = obj.optString("text", "").trim().takeIf { it.isNotBlank() },
                    value = if (obj.has("value")) obj.optString("value", "") else null,
                    ms = if (obj.has("ms")) obj.optInt("ms", 500) else null,
                )
            }
        }.orEmpty()

        val vpArr = args.optJSONArray("viewports")
        val viewports = if (vpArr != null && vpArr.length() > 0) {
            (0 until vpArr.length()).mapNotNull { vpArr.optString(it).takeIf { s -> s.isNotBlank() } }
        } else {
            listOf("desktop", "mobile")
        }

        val targetHint = selector ?: textTarget ?: scrollPercent?.let { "scroll $it%" }
        ctx.onStatus(
            buildString {
                append("Mengambil screenshot ${viewports.joinToString("+")} ($phase)")
                if (targetHint != null) append(" • target: $targetHint")
                append(" di Daytona VM…")
            },
        )
        val filesToSync = if (ws.files.isNotEmpty()) {
            WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
        } else {
            emptyList()
        }
        val res = ctx.runtime.daytonaClient.capturePreviewScreenshots(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            files = filesToSync,
            deletedPaths = ws.deletedPaths,
            port = port,
            route = route,
            viewports = viewports,
            fullPage = fullPage,
            selector = selector,
            textTarget = textTarget,
            scrollPercent = scrollPercent,
            captureScope = captureScope,
            actions = actionsList,
            allowGradients = allowGradients,
            allowMultiStopGradients = allowMultiStopGradients,
            auditVariants = auditVariants,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        val nextPreviewUrl = res.previewUrl?.takeIf { it.isNotBlank() } ?: ws.daytonaPreviewUrl
        val nextPreviewToken = if (!res.previewUrl.isNullOrBlank()) res.previewToken else ws.daytonaPreviewToken
        val previewChanged = !res.previewUrl.isNullOrBlank() &&
            (res.previewUrl != ws.daytonaPreviewUrl || res.previewToken != ws.daytonaPreviewToken || ws.selectedPort != port)
        val nextHostingMode = res.hostingMode?.takeIf { it.isNotBlank() } ?: ws.hostingMode.ifBlank { "dev" }
        if (res.sandboxId != null && (
                ws.daytonaSandboxId != res.sandboxId ||
                    previewChanged ||
                    (res.ok && (!ws.vmBacked || ws.deletedPaths.isNotEmpty()))
                )
        ) {
            ctx.onWorkspaceUpdate(
                ws.copy(
                    daytonaSandboxId = res.sandboxId,
                    daytonaPreviewUrl = nextPreviewUrl,
                    daytonaPreviewToken = nextPreviewToken,
                    selectedPort = if (!res.previewUrl.isNullOrBlank()) port else ws.selectedPort,
                    deployNonce = if (previewChanged) ws.deployNonce + 1 else ws.deployNonce,
                    vmBacked = if (res.ok || !res.previewUrl.isNullOrBlank()) true else ws.vmBacked,
                    deletedPaths = if (res.ok) emptyList() else ws.deletedPaths,
                    hostingMode = if (!res.previewUrl.isNullOrBlank()) nextHostingMode else ws.hostingMode,
                ),
            )
        }
        if (!res.ok || res.captures.isEmpty()) {
            return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", res.message ?: "Gagal menangkap screenshot.")
                    .put("output", res.output?.takeLast(1200).orEmpty())
                    .put("summary", res.message?.take(70) ?: "Screenshot gagal"),
            )
        }

        val phaseBadge = when (phase) {
            "before" -> "Before"
            "after" -> "After"
            else -> "Preview"
        }
        val metricsArr = JSONArray()
        val multimodalList = mutableListOf<AgentMultimodalImage>()
        var totalBytes = 0L

        for (cap in res.captures) {
            val webp = runCatching {
                StudioImageCompressor.compressBase64ImageToWebp(
                    base64Data = cap.base64Data,
                    sourceMime = cap.mimeType,
                    maxLongestSidePx = 1600,
                    maxTargetBytes = 750_000,
                )
            }.getOrNull()
            val finalMime = webp?.mimeType ?: cap.mimeType
            val finalB64 = webp?.base64 ?: cap.base64Data
            val finalSize = webp?.bytes?.size?.toLong() ?: ((cap.base64Data.length * 3L) / 4L)
            totalBytes += finalSize
            val ext = if (finalMime.equals("image/webp", ignoreCase = true)) "webp" else "jpg"
            val vpLabel = "${cap.viewport.replaceFirstChar { it.uppercase() }} ${cap.width}x${cap.height}"
            val fileName = "vm_${cap.viewport}_${phase}_${cap.width}x${cap.height}.$ext"
            val qaTargetLabel = cap.matchedTarget
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.replace(Regex("""\s+"""), " ")
                ?.take(56)
                ?: selector?.take(48)
                ?: textTarget?.take(48)
                ?: scrollPercent?.let { "Scroll $it%" }
                ?: actionsList.lastOrNull()?.let { act -> act.text ?: act.selector }?.take(48)
            val qaRoundLabel = when (phase) {
                "before" -> "Before Edit"
                "after" -> "After Fix"
                else -> if (qaTargetLabel != null) "Audit UI" else "Preview UI"
            }

            val qaMetricsBadge = buildString {
                val issueBadges = mutableListOf<String>()
                if (cap.horizontalOverflowPx > 0) issueBadges.add("Overflow ${cap.horizontalOverflowPx}px")
                if (cap.brokenImageCount > 0) issueBadges.add("Img rusak ${cap.brokenImageCount}")
                if (cap.distortedImageCount > 0) issueBadges.add("Img distorsi ${cap.distortedImageCount}")
                if (cap.overlapIssueCount > 0) issueBadges.add("Overlap ${cap.overlapIssueCount}")
                if (cap.smallTapTargetCount > 0) issueBadges.add("Tap<44px ${cap.smallTapTargetCount}")
                if (cap.clippedElementCount > 0) issueBadges.add("Clip ${cap.clippedElementCount}")
                if (cap.unloadedFontCount > 0) issueBadges.add("Font err ${cap.unloadedFontCount}")
                if (cap.wcagContrastIssueCount > 0) issueBadges.add("WCAG ${cap.wcagContrastIssueCount}")
                if (cap.placeholderTextCount > 0) issueBadges.add("Placeholder ${cap.placeholderTextCount}")
                if (cap.rawHtmlControlCount > 0) issueBadges.add("RawHTML ${cap.rawHtmlControlCount}")
                if (cap.stuckHiddenCount > 0) issueBadges.add("StuckHidden ${cap.stuckHiddenCount}")
                if (!allowGradients && cap.gradientCount > 0) issueBadges.add("Gradasi ${cap.gradientCount}")
                if (!allowMultiStopGradients && cap.garishGradientCount > 0) issueBadges.add("Gradasi>=3 ${cap.garishGradientCount}")
                if (!cap.hasCustomScrollbar) issueBadges.add("OS-Scrollbar")
                if (cap.maxLongTaskMs >= 200 || cap.longTaskCount >= 3) issueBadges.add("Jank ${cap.maxLongTaskMs}ms")
                if (cap.consoleErrors.isNotEmpty() || cap.pageErrors.isNotEmpty()) {
                    issueBadges.add("Err ${cap.consoleErrors.size + cap.pageErrors.size}")
                }
                if (issueBadges.isEmpty()) {
                    append("Overflow 0px • Img OK • Clip 0")
                } else {
                    append(issueBadges.joinToString(" • "))
                }
                append(" • CLS ${String.format(Locale.US, "%.2f", cap.clsScore)}")
                if (cap.lcpMs > 0L) append(" • LCP ${cap.lcpMs}ms")
                if (cap.loadTimeMs > 0L) append(" • ${cap.loadTimeMs}ms")
            }

            if (ctx.onScreenshotCapturedWithMeta != null) {
                ctx.onScreenshotCapturedWithMeta.invoke(
                    finalMime,
                    finalB64,
                    fileName,
                    phaseBadge,
                    vpLabel,
                    "$compGroup:${cap.viewport}",
                    route,
                    qaTargetLabel,
                    qaRoundLabel,
                    qaMetricsBadge,
                )
            } else {
                ctx.onScreenshotCaptured(
                    finalMime,
                    finalB64,
                    fileName,
                    phaseBadge,
                    vpLabel,
                    "$compGroup:${cap.viewport}",
                )
            }

            val targetDesc = cap.matchedTarget?.let { " | target=$it" }.orEmpty()
            val caption = "[Screenshot $phaseBadge • $vpLabel ($finalMime, ${finalSize / 1024} KB) | route=$route | mode=${cap.captureMode}$targetDesc | scrollY=${cap.scrollY}/${cap.documentHeight} | overflowPx=${cap.horizontalOverflowPx} | brokenImg=${cap.brokenImageCount} | distortedImg=${cap.distortedImageCount} | overlap=${cap.overlapIssueCount} | smallTap=${cap.smallTapTargetCount} | clipped=${cap.clippedElementCount} | wcagLow=${cap.wcagContrastIssueCount} | stuckHidden=${cap.stuckHiddenCount} | cls=${cap.clsScore} | lcpMs=${cap.lcpMs} | longTasks=${cap.longTaskCount}(max=${cap.maxLongTaskMs}ms) | loadMs=${cap.loadTimeMs} | consoleErrors=${cap.consoleErrors.size} | pageErrors=${cap.pageErrors.size} | httpErrors=${cap.httpErrors.size}]"
            multimodalList.add(
                AgentMultimodalImage(
                    mimeType = finalMime,
                    base64Data = finalB64,
                    caption = caption,
                ),
            )

            metricsArr.put(
                JSONObject()
                    .put("viewport", cap.viewport)
                    .put("width", cap.width)
                    .put("height", cap.height)
                    .put("mimeType", finalMime)
                    .put("sizeBytes", finalSize)
                    .put("documentTitle", cap.documentTitle)
                    .put("captureMode", cap.captureMode)
                    .put("matchedTarget", cap.matchedTarget ?: "")
                    .put("scrollY", cap.scrollY)
                    .put("documentHeight", cap.documentHeight)
                    .put("horizontalOverflowPx", cap.horizontalOverflowPx)
                    .put("rootTextLength", cap.rootTextLength)
                    .put("brokenImageCount", cap.brokenImageCount)
                    .put("brokenImageUrls", JSONArray(cap.brokenImageUrls))
                    .put("distortedImageCount", cap.distortedImageCount)
                    .put("smallTapTargetCount", cap.smallTapTargetCount)
                    .put("overlapIssueCount", cap.overlapIssueCount)
                    .put("emptySvgCount", cap.emptySvgCount)
                    .put("clippedElementCount", cap.clippedElementCount)
                    .put("clippedDetails", JSONArray(cap.clippedDetails))
                    .put("deadControlCount", cap.deadControlCount)
                    .put("missingLabelCount", cap.missingLabelCount)
                    .put("unloadedFontCount", cap.unloadedFontCount)
                    .put("wcagContrastIssueCount", cap.wcagContrastIssueCount)
                    .put("wcagContrastDetails", JSONArray(cap.wcagContrastDetails))
                    .put("placeholderTextCount", cap.placeholderTextCount)
                    .put("rawHtmlControlCount", cap.rawHtmlControlCount)
                    .put("gradientCount", if (allowGradients) 0 else cap.gradientCount)
                    .put("garishGradientCount", if (allowMultiStopGradients) 0 else cap.garishGradientCount)
                    .put("stuckHiddenCount", cap.stuckHiddenCount)
                    .put("hasCustomScrollbar", cap.hasCustomScrollbar)
                    .put("clsScore", cap.clsScore)
                    .put("loadTimeMs", cap.loadTimeMs)
                    .put("lcpMs", cap.lcpMs)
                    .put("longTaskCount", cap.longTaskCount)
                    .put("maxLongTaskMs", cap.maxLongTaskMs)
                    .put("domNodeCount", cap.domNodeCount)
                    .put("heavyAssetCount", cap.heavyAssetCount)
                    .put("interactiveProbeNote", cap.interactiveProbeNote ?: "")
                    .put("themeProbeNote", cap.themeProbeNote ?: "")
                    .put("domAuditWarnings", JSONArray(cap.domAuditWarnings))
                    .put("qaMetricsSummary", qaMetricsBadge)
                    .put("consoleErrors", JSONArray(cap.consoleErrors))
                    .put("pageErrors", JSONArray(cap.pageErrors))
                    .put("httpErrors", JSONArray(cap.httpErrors))
                    .put("actionErrors", JSONArray(cap.actionErrors))
                    .put("discoveredSections", JSONArray(cap.discoveredSections)),
            )
        }

        val hasIssues = res.captures.any {
            it.horizontalOverflowPx > 0 ||
                it.consoleErrors.isNotEmpty() ||
                it.pageErrors.isNotEmpty() ||
                it.httpErrors.isNotEmpty() ||
                it.actionErrors.isNotEmpty() ||
                it.rootTextLength == 0 ||
                it.brokenImageCount > 0 ||
                it.distortedImageCount > 0 ||
                it.overlapIssueCount > 0 ||
                it.emptySvgCount >= 2 ||
                it.clippedElementCount > 0 ||
                it.deadControlCount >= 2 ||
                it.unloadedFontCount > 0 ||
                it.wcagContrastIssueCount > 0 ||
                it.placeholderTextCount > 0 ||
                it.rawHtmlControlCount > 0 ||
                it.stuckHiddenCount > 0 ||
                (!allowGradients && it.gradientCount > 0) ||
                (!allowMultiStopGradients && it.garishGradientCount > 0) ||
                !it.hasCustomScrollbar ||
                it.clsScore > 0.25 ||
                it.maxLongTaskMs >= 200 ||
                it.longTaskCount >= 3
        }
        val firstSections = res.captures.firstOrNull { it.discoveredSections.isNotEmpty() }?.discoveredSections.orEmpty()
        val matchedSummary = res.captures.firstOrNull { !it.matchedTarget.isNullOrBlank() }?.matchedTarget
        val maxOverflow = res.captures.maxOfOrNull { it.horizontalOverflowPx } ?: 0
        val maxBrokenImg = res.captures.maxOfOrNull { it.brokenImageCount } ?: 0
        val maxCls = res.captures.maxOfOrNull { it.clsScore } ?: 0.0
        val maxLcp = res.captures.maxOfOrNull { it.lcpMs } ?: 0L
        val avgLoadMs = res.captures.map { it.loadTimeMs }.filter { it > 0L }.average().takeIf { !it.isNaN() }?.toLong() ?: 0L
        val qaAuditHeadline = "overflow=${maxOverflow}px, brokenImg=$maxBrokenImg, cls=${String.format(Locale.US, "%.2f", maxCls)}" +
            (if (maxLcp > 0L) ", lcp=${maxLcp}ms" else "") +
            (if (avgLoadMs > 0L) ", load=${avgLoadMs}ms" else "")
        val critiqueDirective = if (phase == "before" || phase == "check" || hasIssues) {
            "Evaluasi visual screenshot secara perfeksionis (bukan sekadar metrik hijau): cek apakah tipografi, depth, spacing, custom controls, dan micro-interaction sudah berkelas flagship. Bila terasa masih datar/standar atau butuh komponen kaya fitur (chart, tabel, motion, popover/drawer/toast), kamu bebas penuh memasang library via `sandbox_install_packages` lalu polish sebelum screenshot `after`."
        } else {
            ""
        }
        val resultJson = JSONObject()
            .put("ok", true)
            .put("phase", phase)
            .put("route", route)
            .put("comparisonGroup", compGroup)
            .put("matchedTarget", matchedSummary ?: "")
            .put("discoveredSections", JSONArray(firstSections))
            .put("hasVisualOrRuntimeIssues", hasIssues)
            .put("qaAuditHeadline", qaAuditHeadline)
            .put("captures", metricsArr)
            .apply {
                if (!res.previewUrl.isNullOrBlank()) {
                    put("previewUrl", res.previewUrl)
                }
                if (critiqueDirective.isNotBlank()) {
                    put("perfectionistVisualDirective", critiqueDirective)
                }
            }
            .put(
                "summary",
                "$phaseBadge ${res.captures.size} viewport ${if (multimodalList.any { it.mimeType.contains("webp", true) }) "WebP" else "JPEG"} (${totalBytes / 1024} KB) • $qaAuditHeadline${matchedSummary?.let { " • $it" }.orEmpty()}",
            )
        return AgentToolResult(true, resultJson, multimodalList)
    }
}

internal object SandboxReadLogsTool : HarnessTool {
    override val name: String = "sandbox_read_logs"

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent && caps.daytonaActive

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_read_logs",
        "Baca log dev server, backend, listening ports, dan status PID proses aplikasi di Daytona VM untuk mendiagnosis crash runtime, port bentrok, atau error 500.",
        """{"type":"OBJECT","properties":{"lines":{"type":"INTEGER","description":"Jumlah baris log terakhir per file (10-400, default 120)."},"source":{"type":"STRING","enum":["all","dev","backend","npm"],"description":"Sumber log: 'all', 'dev' (/tmp/adam-dev.log), 'backend', atau 'npm'."}},"required":[]}""",
    )

    override fun isReadOnly(toolName: String, args: JSONObject): Boolean = true
    override fun isParallelizable(toolName: String, args: JSONObject): Boolean = true
    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String =
        "${args.optString("source", "all")} (${args.optInt("lines", 120)} baris)"

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(
                false,
                JSONObject().put("error", "DAYTONA_API_KEY belum diisi. Pembacaan log server membutuhkan Daytona VM aktif."),
            )
        }
        val lines = args.optInt("lines", 120).coerceIn(10, 400)
        val source = args.optString("source", "all").trim().lowercase().ifBlank { "all" }
        ctx.onStatus("Membaca log server ($source, $lines baris terakhir) di Daytona VM…")
        val res = ctx.runtime.daytonaClient.readServerLogs(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            lines = lines,
            source = source,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        if (res.sandboxId != null && ws.daytonaSandboxId != res.sandboxId) {
            ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = res.sandboxId))
        }
        val extraObj = JSONObject().apply {
            res.extraLogs.forEach { (k, v) -> put(k, v) }
        }
        return AgentToolResult(
            res.ok,
            JSONObject()
                .put("ok", res.ok)
                .put("serverAlive", res.serverAlive)
                .put("activePids", JSONArray(res.activePids))
                .put("listeningPorts", JSONArray(res.listeningPorts))
                .put("devLogTail", res.devLogTail)
                .put("extraLogs", extraObj)
                .put("summary", res.message ?: "Log VM dibaca"),
        )
    }
}

internal object SandboxE2eVerifyTool : HarnessTool {
    override val name: String = "sandbox_e2e_verify"

    override fun isExposed(caps: HarnessCapabilities): Boolean =
        caps.isEmergent &&
            caps.daytonaActive &&
            (!caps.isReanimate || caps.allowReanimateShellOverride || caps.touchedNonRemotionWebUi) &&
            (!caps.isHarnessBuilder || caps.harnessHasWebUi)

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_e2e_verify",
        "Jalankan verifikasi fungsional End-to-End (E2E) di browser Chromium Playwright nyata (desktop/mobile, alur klik/isi/reload/goto/assert mid-flow, cek DOM/teks/jumlah elemen/atribut/CSS/error runtime, token isolasi {{runId}}/{{viewport}}) serta smoke-test API lokal berantai (cookie jar otomatis, headers, JSON keys/subset match, & ekstraksi token/ID {{var}}). Otomatis melampirkan log server jika terjadi error 500/API.",
        """{"type":"OBJECT","properties":{"port":{"type":"INTEGER","description":"Port frontend/app di VM (default 5173)."},"apiPort":{"type":"INTEGER","description":"Port backend API lokal opsional jika berbeda dari port frontend."},"route":{"type":"STRING","description":"Path halaman awal yang diuji (default '/')."},"mode":{"type":"STRING","enum":["auto","full","api_only"],"description":"Default 'auto' (otomatis melewati browser jika hanya mengirim apiChecks tanpa steps/assertions). Gunakan 'api_only' khusus backend murni atau 'full' untuk browser + API."},"viewports":{"type":"ARRAY","items":{"type":"STRING","enum":["desktop","mobile","tablet"]},"description":"Default ['desktop']. Isi ['desktop','mobile'] untuk menguji alur E2E di kedua ukuran layar."},"steps":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["click","fill","clear","check","uncheck","hover","scroll_to","wait","wait_for","select","press","goto","reload","assert"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"value":{"type":"STRING","description":"Nilai input/key/url, mendukung placeholder {{runId}}, {{timestamp}}, {{viewport}}."},"ms":{"type":"INTEGER"},"assertType":{"type":"STRING","enum":["textVisible","textAbsent","selectorVisible","selectorHidden","urlContains","valueEquals","elementCount","hasClass","attributeEquals"],"description":"Khusus untuk step type='assert' (interleaved assertion di tengah alur)."},"expected":{"type":"STRING","description":"Nilai pembanding untuk step type='assert'."}},"required":["type"]},"description":"Urutan aksi E2E (mendukung 'reload', 'goto', serta 'assert' mid-flow dan placeholder {{runId}}/{{viewport}})."},"assertions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"type":{"type":"STRING","enum":["textVisible","textAbsent","selectorVisible","selectorHidden","urlContains","valueEquals","elementCount","hasClass","attributeEquals"]},"selector":{"type":"STRING"},"text":{"type":"STRING"},"expected":{"type":"STRING"}},"required":["type"]},"description":"Assertion UI/DOM akhir (elementCount mendukung '3' atau '>=1', attributeEquals memakai text=nama atribut)."},"apiChecks":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"method":{"type":"STRING","enum":["GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS"]},"path":{"type":"STRING","description":"Path relatif API lokal mulai '/', mendukung interpolasi '{{varName}}' dan '{{runId}}'."},"expectedStatus":{"type":"INTEGER","description":"Kode HTTP yang diharapkan (default 200; <=0 berarti 2xx apa saja)."},"headers":{"type":"OBJECT","description":"Header HTTP opsional (mis. Authorization: Bearer {{token}}); Set-Cookie otomatis diteruskan antar-langkah."},"bodyContains":{"type":"STRING"},"jsonBody":{"type":"STRING"},"jsonHasKeys":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar dot-path key JSON yang wajib ada di respons (mis. ['token','user.id'])."},"jsonContains":{"type":"STRING","description":"String JSON berisi pasangan key-value yang wajib cocok pada respons JSON."},"extract":{"type":"OBJECT","description":"Ekstrak nilai dari respons JSON ke variabel untuk langkah berikutnya (mis. {'token':'accessToken','itemId':'data.id'})."}},"required":["path"]},"description":"Daftar smoke-test & chaining endpoint HTTP API lokal VM."},"failOnBrowserErrors":{"type":"BOOLEAN","description":"Default true: gagalkan E2E jika ada console.error, uncaught pageerror, atau HTTP >=400."},"failOnDomIssues":{"type":"BOOLEAN","description":"Default true: gagalkan E2E browser jika ditemukan gambar rusak, overflow horizontal, atau CLS > 0.25."},"stopOnActionError":{"type":"BOOLEAN","description":"Default true: hentikan sisa langkah aksi pada viewport yang sama bila ada langkah yang gagal."}},"required":[]}""",
    )

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String =
        args.optString("route", "/").ifBlank { "/" }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(
                false,
                JSONObject().put("error", "DAYTONA_API_KEY belum diisi. Verifikasi E2E browser & API lokal membutuhkan Daytona VM aktif."),
            )
        }
        val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)
        val apiPort = if (args.has("apiPort")) args.optInt("apiPort", port).coerceIn(1024, 65535) else null
        val route = args.optString("route", "/").ifBlank { "/" }
        val mode = args.optString("mode", "auto").trim().lowercase().ifBlank { "auto" }
        val viewports = buildList {
            args.optJSONArray("viewports")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().lowercase().takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
            if (isEmpty() && args.has("viewport")) {
                args.optString("viewport", "").trim().lowercase().takeIf { it.isNotBlank() }?.let { add(it) }
            }
            if (isEmpty()) add("desktop")
        }
        val failOnBrowserErrors = args.optBoolean("failOnBrowserErrors", true)
        val failOnDomIssues = args.optBoolean("failOnDomIssues", true)
        val stopOnActionError = args.optBoolean("stopOnActionError", true)
        fun JSONObject.optCleanStr(key: String): String? =
            if (has(key) && !isNull(key)) optString(key, "").trim().takeIf { it.isNotBlank() } else null

        val steps = args.optJSONArray("steps")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                val t = o.optCleanStr("type")?.lowercase() ?: return@mapNotNull null
                DaytonaE2eStep(
                    type = t,
                    selector = o.optCleanStr("selector"),
                    text = o.optCleanStr("text"),
                    value = if (o.has("value") && !o.isNull("value")) o.optString("value", "") else null,
                    ms = if (o.has("ms") && !o.isNull("ms")) o.optInt("ms", 500) else null,
                    assertType = o.optCleanStr("assertType"),
                    expected = if (o.has("expected") && !o.isNull("expected")) o.optString("expected", "") else null,
                )
            }
        }.orEmpty()
        val assertions = args.optJSONArray("assertions")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                val t = o.optCleanStr("type") ?: return@mapNotNull null
                DaytonaE2eAssertion(
                    type = t,
                    selector = o.optCleanStr("selector"),
                    text = o.optCleanStr("text"),
                    expected = if (o.has("expected") && !o.isNull("expected")) o.optString("expected", "") else null,
                )
            }
        }.orEmpty()
        val apiChecks = args.optJSONArray("apiChecks")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                val p = o.optCleanStr("path") ?: return@mapNotNull null
                val hdrMap = buildMap {
                    val hObj = o.optJSONObject("headers")
                    if (hObj != null) {
                        val keys = hObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            put(k, hObj.optString(k, ""))
                        }
                    }
                }
                val hasKeysList = o.optJSONArray("jsonHasKeys")?.let { kArr ->
                    (0 until kArr.length()).mapNotNull { kIdx -> kArr.optString(kIdx).trim().takeIf { it.isNotBlank() } }
                }.orEmpty()
                val jsonContainsRaw = when (val jc = o.opt("jsonContains")) {
                    is JSONObject -> jc.toString()
                    is String -> jc.trim().takeIf { it.isNotBlank() }
                    else -> null
                }
                val extractMap = buildMap {
                    val eObj = o.optJSONObject("extract")
                    if (eObj != null) {
                        val keys = eObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = eObj.optString(k, "").trim()
                            if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                        }
                    }
                }
                DaytonaE2eApiCheck(
                    method = o.optCleanStr("method")?.uppercase() ?: "GET",
                    path = p,
                    expectedStatus = if (o.has("expectedStatus") && !o.isNull("expectedStatus")) o.optInt("expectedStatus", 200) else 200,
                    bodyContains = o.optCleanStr("bodyContains"),
                    jsonBody = o.optCleanStr("jsonBody"),
                    headers = hdrMap,
                    jsonHasKeys = hasKeysList,
                    jsonContains = jsonContainsRaw,
                    extract = extractMap,
                )
            }
        }.orEmpty()

        ctx.onStatus("Menjalankan verifikasi E2E & API ($route) di Daytona VM…")
        val filesToSync = if (ws.files.isNotEmpty()) {
            WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title, port = port)
        } else {
            emptyList()
        }
        val dc = ctx.runtime.daytonaClient
        val res = dc.verifyE2eInSandbox(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            files = filesToSync,
            deletedPaths = ws.deletedPaths,
            port = port,
            apiPort = apiPort,
            route = route,
            mode = mode,
            viewports = viewports,
            steps = steps,
            assertions = assertions,
            apiChecks = apiChecks,
            failOnBrowserErrors = failOnBrowserErrors,
            failOnDomIssues = failOnDomIssues,
            stopOnActionError = stopOnActionError,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        val nextPreviewUrl = res.previewUrl?.takeIf { it.isNotBlank() } ?: ws.daytonaPreviewUrl
        val nextPreviewToken = if (!res.previewUrl.isNullOrBlank()) res.previewToken else ws.daytonaPreviewToken
        val previewChanged = !res.previewUrl.isNullOrBlank() &&
            (res.previewUrl != ws.daytonaPreviewUrl || res.previewToken != ws.daytonaPreviewToken || ws.selectedPort != port)
        val nextHostingMode = res.hostingMode?.takeIf { it.isNotBlank() } ?: ws.hostingMode.ifBlank { "dev" }
        if (res.sandboxId != null && (
                ws.daytonaSandboxId != res.sandboxId ||
                    previewChanged ||
                    (res.ok && (!ws.vmBacked || ws.deletedPaths.isNotEmpty()))
                )
        ) {
            ctx.onWorkspaceUpdate(
                ws.copy(
                    daytonaSandboxId = res.sandboxId,
                    daytonaPreviewUrl = nextPreviewUrl,
                    daytonaPreviewToken = nextPreviewToken,
                    selectedPort = if (!res.previewUrl.isNullOrBlank()) port else ws.selectedPort,
                    deployNonce = if (previewChanged) ws.deployNonce + 1 else ws.deployNonce,
                    vmBacked = if (res.ok || !res.previewUrl.isNullOrBlank()) true else ws.vmBacked,
                    deletedPaths = if (res.ok) emptyList() else ws.deletedPaths,
                    hostingMode = if (!res.previewUrl.isNullOrBlank()) nextHostingMode else ws.hostingMode,
                ),
            )
        }

        var autoServerLogTail: String? = null
        var autoListeningPorts: List<Int> = emptyList()
        val isPreFlightValidationFailure = res.message?.contains("tidak valid", ignoreCase = true) == true &&
            res.httpErrors.isEmpty() && res.pageErrors.isEmpty()
        val shouldPullFailureLogs = !res.ok && !isPreFlightValidationFailure && !res.sandboxId.isNullOrBlank() && (
            res.failedApiChecks > 0 ||
                res.httpErrors.any { it.contains(" 5") || it.startsWith("5") } ||
                res.pageErrors.isNotEmpty() ||
                res.message?.contains("Dev server gagal", ignoreCase = true) == true
            )
        if (shouldPullFailureLogs) {
            val logsRes = runCatching {
                dc.readServerLogs(
                    sandboxId = res.sandboxId,
                    projectId = ws.projectId.orEmpty(),
                    lines = 50,
                    source = "all",
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
            }.getOrNull()
            if (logsRes != null && logsRes.ok) {
                autoListeningPorts = logsRes.listeningPorts
                val combinedLogs = buildString {
                    if (logsRes.devLogTail.isNotBlank()) appendLine(logsRes.devLogTail.takeLast(1800))
                    logsRes.extraLogs.entries.take(2).forEach { (k, v) ->
                        appendLine("--- $k ---")
                        appendLine(v.takeLast(1000))
                    }
                }.trim()
                if (combinedLogs.isNotBlank()) autoServerLogTail = combinedLogs.takeLast(2600)
            }
        }

        val resArr = JSONArray().apply {
            res.results.forEach { item ->
                put(
                    JSONObject()
                        .put("kind", item.kind)
                        .put("target", item.target)
                        .put("passed", item.passed)
                        .put("detail", item.detail),
                )
            }
        }
        val respJson = JSONObject()
            .put("ok", res.ok)
            .put("url", res.url)
            .apply {
                if (!res.previewUrl.isNullOrBlank()) {
                    put("previewUrl", res.previewUrl)
                }
            }
            .put("browserRan", res.browserRan)
            .put("viewportsTested", JSONArray(res.viewportsTested))
            .put("passedAssertions", res.passedAssertions)
            .put("failedAssertions", res.failedAssertions)
            .put("passedApiChecks", res.passedApiChecks)
            .put("failedApiChecks", res.failedApiChecks)
            .put("results", resArr)
            .put("consoleErrors", JSONArray(res.consoleErrors))
            .put("pageErrors", JSONArray(res.pageErrors))
            .put("httpErrors", JSONArray(res.httpErrors))
            .put("actionErrors", JSONArray(res.actionErrors))
            .put("pageTextPreview", res.pageTextPreview)
            .put("brokenImageCount", res.brokenImageCount)
            .put("clippedElementCount", res.clippedElementCount)
            .put("horizontalOverflowPx", res.horizontalOverflowPx)
            .put("wcagContrastIssueCount", res.wcagContrastIssueCount)
            .put("placeholderTextCount", res.placeholderTextCount)
            .put("rawHtmlControlCount", res.rawHtmlControlCount)
            .put("hasCustomScrollbar", res.hasCustomScrollbar)
            .put("clsScore", res.clsScore)
            .put("loadTimeMs", res.loadTimeMs)
            .put("domAuditWarnings", JSONArray(res.domAuditWarnings))
            .put("output", res.output?.takeLast(1200).orEmpty())
            .put("summary", res.message ?: if (res.ok) "E2E lolos" else "E2E gagal")
        if (!autoServerLogTail.isNullOrBlank()) {
            respJson.put("serverLogTail", autoServerLogTail)
        }
        if (autoListeningPorts.isNotEmpty()) {
            respJson.put("listeningPorts", JSONArray(autoListeningPorts))
        }
        return AgentToolResult(res.ok, respJson)
    }
}

internal object SandboxRenderRemotionTool : HarnessTool {
    override val name: String = "sandbox_render_remotion"

    override fun isExposed(caps: HarnessCapabilities): Boolean {
        if (!caps.isEmergent || !caps.daytonaActive) return false
        val ws = caps.workspace
        return caps.isReanimate || (ws != null && hasRemotionProjectManifest(ws.files, ws.vmFileTree))
    }

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_render_remotion",
        "Render komposisi Remotion (`npx remotion render` atau `npx remotion still`) di Daytona Cloud VM menjadi file video lengkap dengan audio (`.mp4`, `.webm`, `.gif`) atau snapshot frame PNG/JPEG (`renderType='still'`), salin ke `public/renders/`, serta kirim hasilnya langsung ke chat.",
        """{"type":"OBJECT","properties":{"compositionId":{"type":"STRING","description":"ID <Composition> Remotion yang akan dirender (default 'MainVideo')."},"entryPoint":{"type":"STRING","description":"File entry registerRoot Remotion (default 'src/remotion/index.ts')."},"outputFileName":{"type":"STRING","description":"Nama file output di out/ dan public/renders/ (mis. 'reel.mp4' atau 'cover.png')."},"renderType":{"type":"STRING","enum":["video","still"],"description":"'video' (default, render MP4/WebM/GIF dengan trek audio) atau 'still' (render 1 frame gambar PNG/JPEG untuk cover/QA cepat)."},"codec":{"type":"STRING","enum":["h264","vp8","gif","png","jpeg"],"description":"Untuk video: 'h264' (MP4+Audio, default), 'vp8' (WebM), atau 'gif'. Untuk still: 'png' atau 'jpeg'."},"scale":{"type":"NUMBER","description":"Faktor skala resolusi render 0.25-2.0. WAJIB 1.0 (Full HD 1080p) untuk render video final! Nilai < 1.0 (mis. 0.5) hanya diizinkan untuk renderType='still' cepat atau jika user secara eksplisit meminta draft/resolusi rendah."},"muted":{"type":"BOOLEAN","description":"Default false (suara BGM/SFX/Voiceover ikut dirender). Set true hanya jika ingin bisu (--muted)."},"props":{"type":"OBJECT","description":"Opsional: JSON inputProps override yang dikirim ke --props=... saat render."},"frameRange":{"type":"STRING","description":"Opsional: rentang frame 'start-end' (mis. '0-90') untuk video, atau angka frame (mis. '45') untuk still."},"port":{"type":"INTEGER","description":"Port Vite preview untuk menyusun URL unduhan langsung (default 5173)."}},"required":[]}""",
    )

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val comp = args.optString("compositionId", "MainVideo").ifBlank { "MainVideo" }
        val rtype = args.optString("renderType", "video").lowercase()
        val fmt = if (rtype == "still") "still png" else args.optString("codec", "h264").ifBlank { "h264" }
        return "$comp ($fmt)"
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
        }
        val compId = args.optString("compositionId", "MainVideo").ifBlank { "MainVideo" }
        val entryPoint = args.optString("entryPoint", "src/remotion/index.ts").ifBlank { "src/remotion/index.ts" }
        val outName = args.optString("outputFileName").takeIf { it.isNotBlank() }
        val renderType = args.optString("renderType", "video").ifBlank { "video" }
        val codec = args.optString("codec", if (renderType == "still") "png" else "h264").ifBlank { "h264" }
        val rawScale = if (args.has("scale") && !args.isNull("scale")) args.optDouble("scale", 1.0) else 1.0
        val scale = resolveRequestedRemotionRenderScale(
            requestedScale = rawScale,
            renderType = renderType,
            codec = codec,
            latestUserPrompt = ctx.latestUserPrompt,
        )
        val muted = args.optBoolean("muted", false)
        val frameRange = args.optString("frameRange").takeIf { it.isNotBlank() }
        val propsObj = args.optJSONObject("props")
        val port = args.optInt("port", ws.selectedPort).coerceIn(1024, 65535)

        val renderRes = ctx.runtime.daytonaClient.renderRemotionVideoInSandbox(
            workspace = ws,
            compositionId = compId,
            entryPoint = entryPoint,
            outputFileName = outName,
            codec = codec,
            renderType = renderType,
            scale = scale,
            muted = muted,
            frameRange = frameRange,
            propsJson = propsObj,
            outputLocalDir = ctx.renderCacheDir,
            port = port,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
            onStatus = ctx.onStatus,
        )

        var persistedLocalPath: String? = renderRes.localFilePath
        var attachedToChat = false
        val sizeLabel = StudioFormatUtils.formatBytes(renderRes.sizeBytes)
        val badge = if (renderRes.renderType == "still") "Remotion Still" else "Remotion ${renderRes.codec.uppercase()}"
        val metrics = "$compId • $sizeLabel"

        if (renderRes.ok) {
            val localPath = renderRes.localFilePath?.takeIf { it.isNotBlank() }
            if (localPath != null) {
                val savedPath = ctx.onMediaFileGenerated?.invoke(
                    renderRes.mimeType,
                    localPath,
                    renderRes.fileName,
                    badge,
                    compId,
                    "remotion_render",
                    if (renderRes.renderType == "still") "Still" else "Render",
                    metrics,
                )
                if (!savedPath.isNullOrBlank()) {
                    persistedLocalPath = savedPath
                }
                attachedToChat = true
            } else if (!renderRes.base64Data.isNullOrBlank()) {
                if (ctx.onScreenshotCapturedWithMeta != null) {
                    ctx.onScreenshotCapturedWithMeta.invoke(
                        renderRes.mimeType,
                        renderRes.base64Data,
                        renderRes.fileName,
                        badge,
                        compId,
                        "remotion_render",
                        null,
                        compId,
                        if (renderRes.renderType == "still") "Still" else "Render",
                        metrics,
                    )
                } else {
                    ctx.onScreenshotCaptured(
                        renderRes.mimeType,
                        renderRes.base64Data,
                        renderRes.fileName,
                        badge,
                        compId,
                        "remotion_render",
                    )
                }
                attachedToChat = true
            }

            ctx.onWorkspaceUpdate(
                ws.copy(
                    daytonaSandboxId = renderRes.sandboxId ?: ws.daytonaSandboxId,
                    vmBacked = true,
                    latestRemotionRender = RemotionRenderArtifact(
                        fileName = renderRes.fileName,
                        mimeType = renderRes.mimeType,
                        compositionId = renderRes.compositionId,
                        codec = renderRes.codec,
                        renderType = renderRes.renderType,
                        sizeBytes = renderRes.sizeBytes,
                        localFilePath = persistedLocalPath,
                        previewDownloadUrl = renderRes.previewDownloadUrl,
                    ),
                ),
            )
        } else if (!renderRes.sandboxId.isNullOrBlank() && renderRes.sandboxId != ws.daytonaSandboxId) {
            ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = renderRes.sandboxId, vmBacked = true))
        }

        val jsonOut = JSONObject()
            .put("ok", renderRes.ok)
            .put("sandboxId", renderRes.sandboxId.orEmpty())
            .put("compositionId", renderRes.compositionId)
            .put("renderType", renderRes.renderType)
            .put("codec", renderRes.codec)
            .put("scale", renderRes.scale)
            .put("muted", renderRes.muted)
            .put("mimeType", renderRes.mimeType)
            .put("fileName", renderRes.fileName)
            .put("outputPath", renderRes.outputPath)
            .put("publicRenderPath", renderRes.publicRenderPath)
            .put("sizeBytes", renderRes.sizeBytes)
            .put("attachedToChat", attachedToChat)
            .put("localFilePath", persistedLocalPath.orEmpty())
            .put("previewDownloadUrl", renderRes.previewDownloadUrl.orEmpty())
            .put("summary", renderRes.message ?: "Remotion render")
        if (!renderRes.downloadWarning.isNullOrBlank()) {
            jsonOut.put("downloadWarning", renderRes.downloadWarning)
        }
        if (!renderRes.output.isNullOrBlank()) {
            jsonOut.put("output", renderRes.output)
        }
        if (!renderRes.ok) {
            jsonOut.put("error", renderRes.message ?: "Render Remotion gagal")
        }
        val multimodalImages = buildList {
            val thB64 = renderRes.thumbnailBase64?.takeIf { it.isNotBlank() }
            val stillB64 = if (renderRes.renderType == "still") {
                renderRes.base64Data?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val effectiveB64 = thB64 ?: stillB64
            if (effectiveB64 != null) {
                val effectiveMime = if (thB64 != null) "image/jpeg" else renderRes.mimeType
                val caption = if (renderRes.renderType == "still") {
                    "Still QA frame ${frameRange ?: "0"} render Remotion (${renderRes.compositionId})"
                } else {
                    "Keyframe render Remotion (${renderRes.compositionId})"
                }
                add(
                    AgentMultimodalImage(
                        mimeType = effectiveMime,
                        base64Data = effectiveB64,
                        caption = caption,
                    ),
                )
            }
        }
        return AgentToolResult(renderRes.ok, jsonOut, multimodalImages = multimodalImages)
    }
}
