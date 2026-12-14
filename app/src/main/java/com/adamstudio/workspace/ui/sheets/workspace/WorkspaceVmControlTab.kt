package com.adamstudio.workspace.ui.sheets.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.data.remote.DaytonaHostingHealth
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.components.EmergentPlanCard
import com.adamstudio.workspace.ui.components.studioVerticalScrollbar
import com.adamstudio.workspace.ui.dialogs.DaytonaCustomSandboxDialog
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun WorkspaceVmControlTab(
    workspace: VirtualWorkspace,
    vmTelemetry: DaytonaVmTelemetry?,
    vmTelemetryHistory: List<DaytonaVmTelemetry> = emptyList(),
    vmTelemetryLoading: Boolean,
    vmTelemetryError: String? = null,
    daytonaBusy: Boolean,
    hasDaytonaKey: Boolean,
    selectedPort: Int,
    totalLines: Int,
    onSelectPort: (Int) -> Unit,
    onDeployPreview: (Int) -> Unit,
    onSyncToDaytona: () -> Unit,
    onPullFromDaytona: () -> Unit,
    onStopSandbox: () -> Unit,
    onInspectVm: () -> Unit,
    onOpenDaytonaSettings: () -> Unit,
    onListSandboxes: suspend () -> List<DaytonaSandboxSummary>,
    onAttachSandbox: (String, Int) -> Unit,
    onStartSandbox: suspend (String) -> Boolean,
    onDeleteSandbox: suspend (String) -> Boolean,
    onReadVmEnv: suspend () -> Result<String>,
    onSaveVmEnv: suspend (String) -> Result<Unit>,
    onDeployProductionHost: (Int, Boolean, Boolean, Boolean) -> Unit = { port, _, _, _ -> onDeployPreview(port) },
    onRestartHostingService: (Int) -> Unit = {},
    onStopHostingService: (Int) -> Unit = {},
    onFetchHostLogs: () -> Unit = {},
    onStartQuickTunnel: (Int) -> Unit = {},
    onStopQuickTunnel: () -> Unit = {},
    onCheckHostingHealth: (suspend (Int) -> Result<DaytonaHostingHealth>)? = null,
    onUpdateAutoStop: (Int) -> Unit = {},
    onUpdateAutoArchive: (Int) -> Unit = {},
    onUpdateAutoDelete: (Int) -> Unit = {},
    onUpdateSandboxPublic: (Boolean) -> Unit = {},
    onStartActiveSandbox: () -> Unit = {},
    onRestartSandbox: () -> Unit = {},
    onArchiveSandbox: () -> Unit = {},
    onDetachSandbox: () -> Unit = {},
    onArchiveSandboxById: (suspend (String) -> Boolean)? = null,
    onStopIdleSandboxes: (suspend (List<String>) -> Int)? = null,
    onGenerateSignedUrl: suspend (Int) -> Result<Pair<String, String?>> = { Result.failure(UnsupportedOperationException("Belum tersedia")) },
    onResolvePortUrl: suspend (Int) -> Result<String> = { Result.failure(UnsupportedOperationException("Belum tersedia")) },
    onCreateCustomSandbox: suspend (DaytonaCreateSandboxRequest) -> Result<String> = { Result.failure(UnsupportedOperationException("Belum tersedia")) },
    onListSandboxesResult: (suspend () -> Result<List<DaytonaSandboxSummary>>)? = null,
    onStopSandboxById: (suspend (String) -> Boolean)? = null,
    cloudflareTunnelToken: String = "",
    cloudflareTunnelUrl: String = "",
    cloudflareTunnelFallback: Boolean = true,
    onUpdateTunnelConfig: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onOpenFilesTab: () -> Unit = {},
    onShowToast: (String) -> Unit = {},
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val hasVmActive = !workspace.daytonaSandboxId.isNullOrBlank()

    var sandboxes by remember { mutableStateOf<List<DaytonaSandboxSummary>>(emptyList()) }
    var loadingSandboxes by remember { mutableStateOf(false) }
    var sandboxesLoadedOnce by remember(hasDaytonaKey) { mutableStateOf(false) }
    var sandboxesError by remember(hasDaytonaKey) { mutableStateOf<String?>(null) }
    var busySandboxIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDeleteSandbox by remember { mutableStateOf<String?>(null) }

    var showCustomVmDialog by remember { mutableStateOf(false) }
    var customVmInitialSeed by remember { mutableStateOf<DaytonaCreateSandboxRequest?>(null) }
    var creatingCustomVm by remember { mutableStateOf(false) }
    var createCustomVmError by remember { mutableStateOf<String?>(null) }

    var showEnvEditor by remember(workspace.daytonaSandboxId) { mutableStateOf(false) }
    var envText by remember(workspace.daytonaSandboxId) { mutableStateOf("") }
    var envLoading by remember(workspace.daytonaSandboxId) { mutableStateOf(false) }
    var envSaving by remember(workspace.daytonaSandboxId) { mutableStateOf(false) }
    var envSaved by remember(workspace.daytonaSandboxId) { mutableStateOf(false) }
    var envLoadedOnce by remember(workspace.daytonaSandboxId) { mutableStateOf(false) }
    var envError by remember(workspace.daytonaSandboxId) { mutableStateOf<String?>(null) }
    var copiedPortUrl by remember { mutableStateOf(false) }

    LaunchedEffect(copiedPortUrl) {
        if (copiedPortUrl) {
            delay(1800)
            copiedPortUrl = false
        }
    }

    suspend fun fetchSandboxesList(): Result<List<DaytonaSandboxSummary>> {
        return onListSandboxesResult?.invoke() ?: runCatching { onListSandboxes() }
    }

    suspend fun refreshSandboxes() {
        if (loadingSandboxes) return
        loadingSandboxes = true
        sandboxesError = null
        fetchSandboxesList()
            .onSuccess { list ->
                sandboxes = list
                sandboxesError = null
            }
            .onFailure { err ->
                sandboxesError = err.message ?: "Gagal memuat daftar VM Daytona"
            }
        sandboxesLoadedOnce = true
        loadingSandboxes = false
    }

    fun loadVmEnvFromSandbox() {
        if (envLoading) return
        scope.launch {
            envLoading = true
            envError = null
            envSaved = false
            onReadVmEnv()
                .onSuccess {
                    envText = it
                    envLoadedOnce = true
                }
                .onFailure { envError = it.message ?: "Gagal membaca .env dari VM" }
            envLoading = false
        }
    }

    LaunchedEffect(
        hasDaytonaKey,
        workspace.daytonaSandboxId,
        workspace.deployNonce,
        workspace.hostingMode,
        workspace.hostingAlwaysOn,
        workspace.hostingPublic,
    ) {
        if (hasDaytonaKey) {
            refreshSandboxes()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .studioVerticalScrollbar(
                scrollState = scrollState,
                thumbColor = colors.emerald,
                trackColor = colors.border.copy(alpha = 0.3f),
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!hasDaytonaKey) {
            DaytonaUnconfiguredBanner(onOpenDaytonaSettings = onOpenDaytonaSettings)
        } else {
            DaytonaHostingAndControlCard(
                workspace = workspace,
                hasVmActive = hasVmActive,
                vmTelemetry = vmTelemetry,
                daytonaBusy = daytonaBusy,
                selectedPort = selectedPort,
                onSelectPort = onSelectPort,
                onDeployProductionHost = onDeployProductionHost,
                onDeployDevPreview = onDeployPreview,
                onRestartHostingService = onRestartHostingService,
                onStopHostingService = onStopHostingService,
                onFetchHostLogs = onFetchHostLogs,
                onStartQuickTunnel = onStartQuickTunnel,
                onStopQuickTunnel = onStopQuickTunnel,
                onCheckHostingHealth = onCheckHostingHealth,
                onUpdateAutoStop = onUpdateAutoStop,
                onUpdateAutoArchive = onUpdateAutoArchive,
                onUpdateAutoDelete = onUpdateAutoDelete,
                onUpdateSandboxPublic = onUpdateSandboxPublic,
                onStartActiveSandbox = onStartActiveSandbox,
                onRestartSandbox = onRestartSandbox,
                onArchiveSandbox = onArchiveSandbox,
                onStopSandbox = onStopSandbox,
                onDetachSandbox = onDetachSandbox,
                onGenerateSignedUrl = onGenerateSignedUrl,
                cloudflareTunnelToken = cloudflareTunnelToken,
                cloudflareTunnelUrl = cloudflareTunnelUrl,
                cloudflareTunnelFallback = cloudflareTunnelFallback,
                onUpdateTunnelConfig = onUpdateTunnelConfig,
                onShowToast = onShowToast,
            )

            DaytonaTelemetryDashboardCard(
                workspace = workspace,
                hasVmActive = hasVmActive,
                vmTelemetry = vmTelemetry,
                vmTelemetryHistory = vmTelemetryHistory,
                vmTelemetryLoading = vmTelemetryLoading,
                vmTelemetryError = vmTelemetryError,
                daytonaBusy = daytonaBusy,
                selectedPort = selectedPort,
                showEnvEditor = showEnvEditor,
                envText = envText,
                envLoading = envLoading,
                envSaving = envSaving,
                envError = envError,
                onSelectPort = onSelectPort,
                onDeployPreview = onDeployPreview,
                onSyncToDaytona = onSyncToDaytona,
                onPullFromDaytona = onPullFromDaytona,
                onStopSandbox = onStopSandbox,
                onInspectVm = onInspectVm,
                onToggleEnvEditor = {
                    showEnvEditor = !showEnvEditor
                    if (showEnvEditor && !envLoadedOnce && !envLoading) {
                        loadVmEnvFromSandbox()
                    }
                },
                onEnvTextChange = {
                    envText = it
                    envError = null
                    envSaved = false
                },
                onSaveEnv = {
                    if (!envSaving && !envLoading && !daytonaBusy) {
                        scope.launch {
                            envSaving = true
                            envError = null
                            envSaved = false
                            onSaveVmEnv(envText)
                                .onSuccess {
                                    envSaved = true
                                    onShowToast("File .env disimpan ke VM")
                                }
                                .onFailure { envError = it.message ?: "Gagal menyimpan .env ke VM" }
                            envSaving = false
                        }
                    }
                },
                onRefreshEnv = { loadVmEnvFromSandbox() },
                onCopyPortUrl = { port ->
                    scope.launch {
                        onResolvePortUrl(port)
                            .onSuccess { url ->
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("daytona-port-$port", url))
                                copiedPortUrl = true
                                onShowToast("URL port :$port disalin")
                            }
                            .onFailure { err ->
                                onShowToast(err.message ?: "Gagal menyalin URL port :$port")
                            }
                    }
                },
                onOpenPortUrl = { port ->
                    scope.launch {
                        onResolvePortUrl(port)
                            .onSuccess { url ->
                                runCatching { uriHandler.openUri(url) }
                                    .onFailure { err ->
                                        onShowToast(err.message ?: "Gagal membuka URL port :$port")
                                    }
                            }
                            .onFailure { err ->
                                onShowToast(err.message ?: "Gagal menyelesaikan URL port :$port")
                            }
                    }
                },
                copiedPortUrl = copiedPortUrl,
                envSaved = envSaved,
            )

            DaytonaVmFleetCard(
                workspace = workspace,
                sandboxes = sandboxes,
                loadingSandboxes = loadingSandboxes,
                sandboxesLoadedOnce = sandboxesLoadedOnce,
                sandboxesError = sandboxesError,
                busySandboxIds = busySandboxIds,
                daytonaBusy = daytonaBusy,
                selectedPort = selectedPort,
                onRefreshSandboxes = {
                    scope.launch { refreshSandboxes() }
                },
                onStartSandbox = { sbId ->
                    if (sbId !in busySandboxIds) {
                        scope.launch {
                            busySandboxIds = busySandboxIds + sbId
                            val ok = runCatching { onStartSandbox(sbId) }.getOrDefault(false)
                            if (ok) {
                                refreshSandboxes()
                            }
                            busySandboxIds = busySandboxIds - sbId
                        }
                    }
                },
                onStopSandbox = onStopSandboxById?.let { stopFn ->
                    { sbId: String ->
                        if (sbId !in busySandboxIds) {
                            scope.launch {
                                busySandboxIds = busySandboxIds + sbId
                                val ok = runCatching { stopFn(sbId) }.getOrDefault(false)
                                if (ok) {
                                    refreshSandboxes()
                                }
                                busySandboxIds = busySandboxIds - sbId
                            }
                        }
                    }
                },
                onArchiveSandbox = onArchiveSandboxById?.let { archiveFn ->
                    { sbId: String ->
                        if (sbId !in busySandboxIds) {
                            scope.launch {
                                busySandboxIds = busySandboxIds + sbId
                                val ok = runCatching { archiveFn(sbId) }.getOrDefault(false)
                                if (ok) {
                                    refreshSandboxes()
                                }
                                busySandboxIds = busySandboxIds - sbId
                            }
                        }
                    }
                },
                onAttachSandbox = onAttachSandbox,
                onDetachSandbox = if (hasVmActive) onDetachSandbox else null,
                onCloneSandbox = { sb ->
                    customVmInitialSeed = DaytonaCreateSandboxRequest(
                        name = sb.name?.takeIf { it.isNotBlank() }?.let { "$it-copy" },
                        snapshot = sb.snapshot,
                        isPublic = sb.isPublic,
                        autoStopInterval = sb.autoStopInterval ?: 0,
                        autoArchiveInterval = sb.autoArchiveInterval,
                        autoDeleteInterval = sb.autoDeleteInterval ?: -1,
                        cpu = sb.cpu,
                        memory = sb.memory,
                        disk = sb.disk,
                    )
                    createCustomVmError = null
                    showCustomVmDialog = true
                },
                onStopIdleSandboxes = onStopIdleSandboxes?.let { stopIdleFn ->
                    { ids: List<String> ->
                        if (ids.isNotEmpty()) {
                            scope.launch {
                                busySandboxIds = busySandboxIds + ids
                                val count = runCatching { stopIdleFn(ids) }.getOrDefault(0)
                                if (count > 0) {
                                    refreshSandboxes()
                                }
                                busySandboxIds = busySandboxIds - ids.toSet()
                            }
                        }
                    }
                },
                onRequestDeleteSandbox = { confirmDeleteSandbox = it },
                onOpenCreateCustomSandbox = {
                    customVmInitialSeed = null
                    createCustomVmError = null
                    showCustomVmDialog = true
                },
            )
        }

        // Emergent Blueprint & Environment Summary
        workspace.plan?.let { plan ->
            EmergentPlanCard(
                plan = plan,
                hasWorkspaceFiles = workspace.files.isNotEmpty(),
                onOpenIde = onOpenFilesTab,
            )
        } ?: Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.card,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Belum ada Blueprint Emergent pada workspace ini. Aktifkan mode Emergent E1 lalu minta AI membangun aplikasi.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
                modifier = Modifier.padding(14.dp),
            )
        }

        WorkspaceEnvironmentMetadataCard(
            workspace = workspace,
            hasVmActive = hasVmActive,
            totalLines = totalLines,
        )
    }

    DaytonaCustomSandboxDialog(
        visible = showCustomVmDialog,
        creating = creatingCustomVm,
        errorMessage = createCustomVmError,
        initialSeed = customVmInitialSeed,
        onDismiss = { if (!creatingCustomVm) showCustomVmDialog = false },
        onCreate = { req ->
            if (!creatingCustomVm) {
                scope.launch {
                    creatingCustomVm = true
                    createCustomVmError = null
                    onCreateCustomSandbox(req)
                        .onSuccess {
                            showCustomVmDialog = false
                            refreshSandboxes()
                        }
                        .onFailure { err ->
                            createCustomVmError = err.message ?: "Gagal membuat Daytona VM custom."
                        }
                    creatingCustomVm = false
                }
            }
        },
    )

    ConfirmDeleteSandboxDialog(
        targetId = confirmDeleteSandbox,
        deleting = confirmDeleteSandbox != null && confirmDeleteSandbox in busySandboxIds,
        onDismiss = { confirmDeleteSandbox = null },
        onConfirmDelete = { targetId ->
            if (targetId !in busySandboxIds) {
                scope.launch {
                    busySandboxIds = busySandboxIds + targetId
                    val ok = runCatching { onDeleteSandbox(targetId) }.getOrDefault(false)
                    if (ok) {
                        sandboxes = sandboxes.filterNot { it.id == targetId }
                    }
                    busySandboxIds = busySandboxIds - targetId
                    confirmDeleteSandbox = null
                }
            }
        },
    )
}
