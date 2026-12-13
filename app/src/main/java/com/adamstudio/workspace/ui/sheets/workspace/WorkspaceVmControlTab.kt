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
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.components.EmergentPlanCard
import com.adamstudio.workspace.ui.components.studioVerticalScrollbar
import com.adamstudio.workspace.ui.dialogs.DaytonaCustomSandboxDialog
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
    onUpdateAutoStop: (Int) -> Unit = {},
    onUpdateAutoArchive: (Int) -> Unit = {},
    onUpdateAutoDelete: (Int) -> Unit = {},
    onUpdateSandboxPublic: (Boolean) -> Unit = {},
    onRestartSandbox: () -> Unit = {},
    onArchiveSandbox: () -> Unit = {},
    onGenerateSignedUrl: suspend (Int) -> Result<Pair<String, String?>> = { Result.failure(UnsupportedOperationException("Belum tersedia")) },
    onResolvePortUrl: suspend (Int) -> Result<String> = { Result.failure(UnsupportedOperationException("Belum tersedia")) },
    onCreateCustomSandbox: suspend (DaytonaCreateSandboxRequest) -> Result<String> = { Result.failure(UnsupportedOperationException("Belum tersedia")) },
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
    var confirmDeleteSandbox by remember { mutableStateOf<String?>(null) }

    var showCustomVmDialog by remember { mutableStateOf(false) }
    var creatingCustomVm by remember { mutableStateOf(false) }
    var createCustomVmError by remember { mutableStateOf<String?>(null) }

    var showEnvEditor by remember(workspace.daytonaSandboxId) { mutableStateOf(false) }
    var envText by remember(workspace.daytonaSandboxId) { mutableStateOf("") }
    var envLoading by remember(workspace.daytonaSandboxId) { mutableStateOf(false) }
    var envSaving by remember(workspace.daytonaSandboxId) { mutableStateOf(false) }
    var envError by remember(workspace.daytonaSandboxId) { mutableStateOf<String?>(null) }

    LaunchedEffect(hasDaytonaKey, workspace.daytonaSandboxId) {
        if (hasDaytonaKey && !sandboxesLoadedOnce && !loadingSandboxes) {
            loadingSandboxes = true
            sandboxes = runCatching { onListSandboxes() }.getOrDefault(emptyList())
            sandboxesLoadedOnce = true
            loadingSandboxes = false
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
                onDeployProductionHost = onDeployProductionHost,
                onDeployDevPreview = onDeployPreview,
                onRestartHostingService = onRestartHostingService,
                onStopHostingService = onStopHostingService,
                onFetchHostLogs = onFetchHostLogs,
                onStartQuickTunnel = onStartQuickTunnel,
                onUpdateAutoStop = onUpdateAutoStop,
                onUpdateAutoArchive = onUpdateAutoArchive,
                onUpdateAutoDelete = onUpdateAutoDelete,
                onUpdateSandboxPublic = onUpdateSandboxPublic,
                onRestartSandbox = onRestartSandbox,
                onArchiveSandbox = onArchiveSandbox,
                onStopSandbox = onStopSandbox,
                onGenerateSignedUrl = onGenerateSignedUrl,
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
                    if (showEnvEditor && envText.isEmpty() && !envLoading) {
                        scope.launch {
                            envLoading = true
                            envError = null
                            onReadVmEnv()
                                .onSuccess { envText = it }
                                .onFailure { envError = it.message }
                            envLoading = false
                        }
                    }
                },
                onEnvTextChange = { envText = it },
                onSaveEnv = {
                    if (!envSaving) {
                        scope.launch {
                            envSaving = true
                            envError = null
                            onSaveVmEnv(envText).onFailure { envError = it.message }
                            envSaving = false
                        }
                    }
                },
                onCopyPortUrl = { port ->
                    scope.launch {
                        onResolvePortUrl(port).onSuccess { url ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("daytona-port-$port", url))
                        }
                    }
                },
                onOpenPortUrl = { port ->
                    scope.launch {
                        onResolvePortUrl(port).onSuccess { url ->
                            runCatching { uriHandler.openUri(url) }
                        }
                    }
                },
            )

            DaytonaVmFleetCard(
                workspace = workspace,
                sandboxes = sandboxes,
                loadingSandboxes = loadingSandboxes,
                sandboxesLoadedOnce = sandboxesLoadedOnce,
                selectedPort = selectedPort,
                onRefreshSandboxes = {
                    if (!loadingSandboxes) {
                        scope.launch {
                            loadingSandboxes = true
                            sandboxes = runCatching { onListSandboxes() }.getOrDefault(emptyList())
                            sandboxesLoadedOnce = true
                            loadingSandboxes = false
                        }
                    }
                },
                onStartSandbox = { sbId ->
                    scope.launch {
                        if (onStartSandbox(sbId)) {
                            sandboxes = runCatching { onListSandboxes() }.getOrDefault(sandboxes)
                        }
                    }
                },
                onAttachSandbox = onAttachSandbox,
                onRequestDeleteSandbox = { confirmDeleteSandbox = it },
                onOpenCreateCustomSandbox = {
                    createCustomVmError = null
                    showCustomVmDialog = true
                },
            )
        }

        // Emergent Blueprint & Environment Summary
        workspace.plan?.let { plan ->
            EmergentPlanCard(
                plan = plan,
                hasWorkspaceFiles = false,
                onOpenIde = {},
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
        onDismiss = { if (!creatingCustomVm) showCustomVmDialog = false },
        onCreate = { req ->
            if (!creatingCustomVm) {
                scope.launch {
                    creatingCustomVm = true
                    createCustomVmError = null
                    onCreateCustomSandbox(req)
                        .onSuccess {
                            showCustomVmDialog = false
                            sandboxes = runCatching { onListSandboxes() }.getOrDefault(sandboxes)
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
        onDismiss = { confirmDeleteSandbox = null },
        onConfirmDelete = { targetId ->
            scope.launch {
                if (onDeleteSandbox(targetId)) {
                    sandboxes = sandboxes.filterNot { it.id == targetId }
                }
                confirmDeleteSandbox = null
            }
        },
    )
}
