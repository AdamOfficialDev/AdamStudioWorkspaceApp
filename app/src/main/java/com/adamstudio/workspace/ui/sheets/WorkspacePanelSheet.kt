package com.adamstudio.workspace.ui.sheets

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.data.remote.DaytonaCreateSandboxRequest
import com.adamstudio.workspace.data.remote.DaytonaHostingHealth
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.domain.LocalGitCommitInfo
import com.adamstudio.workspace.domain.UnifiedFileDiff
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.dialogs.LocalGitSnapshotsDialog
import com.adamstudio.workspace.ui.dialogs.RemotionRenderDialog
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
import com.adamstudio.workspace.ui.sheets.workspace.WorkspaceFilesTab
import com.adamstudio.workspace.ui.sheets.workspace.WorkspacePreviewTab
import com.adamstudio.workspace.ui.sheets.workspace.WorkspaceTerminalTab
import com.adamstudio.workspace.ui.sheets.workspace.WorkspaceVmControlTab
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import kotlinx.coroutines.delay

@Composable
fun WorkspacePanelSheet(
    workspace: VirtualWorkspace,
    terminalEntries: List<TerminalEntry>,
    terminalCwd: String = "~/adam-app",
    commandHistory: List<String> = emptyList(),
    vmTelemetry: DaytonaVmTelemetry? = null,
    vmTelemetryHistory: List<DaytonaVmTelemetry> = emptyList(),
    vmTelemetryLoading: Boolean = false,
    vmTelemetryError: String? = null,
    daytonaBusy: Boolean,
    daytonaCommandLabel: String,
    hasDaytonaKey: Boolean,
    onClose: () -> Unit,
    onSelectActiveFile: (String) -> Unit,
    onEditFile: (String, String) -> Unit,
    onCreateFile: (String) -> Unit,
    onRenameFile: (String, String) -> Unit = { _, _ -> },
    onDeleteFile: (String) -> Unit,
    onExportZip: () -> Unit,
    onOpenGitHubPush: () -> Unit,
    onCommitLocalSnapshot: suspend (String) -> Result<LocalGitCommitInfo> = { Result.failure(IllegalStateException("Unavailable")) },
    onLoadLocalGitHistory: suspend () -> List<LocalGitCommitInfo> = { emptyList() },
    onLoadLocalGitCommitDiff: suspend (String) -> List<UnifiedFileDiff> = { emptyList() },
    onRestoreLocalGitCommit: suspend (String) -> Result<Int> = { Result.failure(IllegalStateException("Unavailable")) },
    onRunCommand: (String) -> Unit,
    onDeployPreview: (Int) -> Unit,
    onDeployPreviewMode: (Int, Boolean) -> Unit = { port, _ -> onDeployPreview(port) },
    onRenderRemotionMp4: () -> Unit = {},
    onRenderRemotionWithOptions: (String, String, String, Double, Boolean, String?, org.json.JSONObject?) -> Unit = { _, _, _, _, _, _, _ -> onRenderRemotionMp4() },
    onQuickGenerateRemotionAudio: (String, String, String, String, Double, String) -> Unit = { _, _, _, _, _, _ -> },
    onOpenRenderedMedia: (com.adamstudio.workspace.data.model.RemotionRenderArtifact) -> Unit = {},
    onStopSandbox: () -> Unit,
    onClearTerminal: () -> Unit,
    onFixWithAi: (String, String) -> Unit,
    onAskAiAboutFile: (String) -> Unit = {},
    onSyncToDaytona: () -> Unit = {},
    onPullFromDaytona: () -> Unit = {},
    onFetchDevLogs: () -> Unit = {},
    onInspectVm: () -> Unit = {},
    onOpenDaytonaSettings: () -> Unit = {},
    onScaffoldConfigs: () -> Unit = {},
    onListSandboxes: suspend () -> List<DaytonaSandboxSummary> = { emptyList() },
    onAttachSandbox: (String, Int) -> Unit = { _, _ -> },
    onStartSandbox: suspend (String) -> Boolean = { false },
    onDeleteSandbox: suspend (String) -> Boolean = { false },
    onReadVmEnv: suspend () -> Result<String> = { Result.success("") },
    onSaveVmEnv: suspend (String) -> Result<Unit> = { Result.success(Unit) },
    onDeployProductionHost: (Int, Boolean, Boolean, Boolean) -> Unit = { port, _, _, _ -> onDeployPreview(port) },
    onRestartHostingService: (Int) -> Unit = {},
    onStopHostingService: (Int) -> Unit = {},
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
    onSelectWorkspacePort: (Int) -> Unit = {},
    onListSandboxesResult: (suspend () -> Result<List<DaytonaSandboxSummary>>)? = null,
    onStopSandboxById: (suspend (String) -> Boolean)? = null,
    cloudflareTunnelToken: String = "",
    cloudflareTunnelUrl: String = "",
    cloudflareTunnelFallback: Boolean = true,
    onUpdateTunnelConfig: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onAttachVisualTarget: (VisualTarget) -> Unit = {},
    onShowToast: (String) -> Unit = {},
) {
    BackHandler { onClose() }

    val colors = LocalStudioColors.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedPort by remember(workspace.projectId) { mutableIntStateOf(workspace.selectedPort) }
    LaunchedEffect(workspace.selectedPort) {
        selectedPort = workspace.selectedPort
    }

    var showCreateFileDialog by remember { mutableStateOf(false) }
    var showLocalGitDialog by remember { mutableStateOf(false) }
    var showRemotionStudioDialog by remember { mutableStateOf(false) }
    var newFilePath by remember { mutableStateOf("src/components/Widget.tsx") }
    var busyElapsedSec by remember { mutableIntStateOf(0) }

    LaunchedEffect(daytonaBusy) {
        if (!daytonaBusy) {
            busyElapsedSec = 0
        } else {
            busyElapsedSec = 0
            while (true) {
                delay(1000)
                busyElapsedSec += 1
            }
        }
    }

    val hasVmActive = !workspace.daytonaSandboxId.isNullOrBlank()
    var autoProbedKey by remember(workspace.projectId) { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedTab, workspace.daytonaSandboxId, workspace.daytonaPreviewUrl, selectedPort, hasDaytonaKey, daytonaBusy) {
        val sbId = workspace.daytonaSandboxId
        val shouldProbe = (selectedTab == 3) || (selectedTab == 0 && !workspace.daytonaPreviewUrl.isNullOrBlank())
        if (!shouldProbe) {
            return@LaunchedEffect
        }
        val probeKey = "$selectedTab|$sbId|$selectedPort|${workspace.daytonaPreviewUrl.orEmpty()}"
        if (
            hasDaytonaKey &&
            !sbId.isNullOrBlank() &&
            !daytonaBusy &&
            !vmTelemetryLoading &&
            autoProbedKey != probeKey
        ) {
            autoProbedKey = probeKey
            onInspectVm()
        }
    }
    val totalLines = remember(workspace.files) {
        workspace.files.values.sumOf { it.content.lines().size }
    }

    Surface(
        color = colors.background,
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top IDE Header
            Surface(color = colors.card) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StudioGradientHairline(accent = colors.emerald, alpha = 0.7f)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StudioInteractiveSurface(
                            onClick = onClose,
                            shape = CircleShape,
                            color = colors.secondary,
                            borderColor = colors.border,
                            pressedScale = 0.9f,
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("workspace_close_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Tutup Emergent IDE",
                                    tint = colors.foreground,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        Text(
                            text = workspace.plan?.title ?: "Emergent Multi-File IDE",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            StudioInteractiveSurface(
                                onClick = { showLocalGitDialog = true },
                                shape = CircleShape,
                                color = colors.emerald.copy(alpha = 0.14f),
                                borderColor = colors.emerald.copy(alpha = 0.4f),
                                pressedScale = 0.9f,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("workspace_local_git_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Filled.History,
                                        contentDescription = "Snapshot Git Lokal",
                                        tint = colors.emerald,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }

                            StudioInteractiveSurface(
                                onClick = onExportZip,
                                shape = CircleShape,
                                color = colors.secondary,
                                borderColor = colors.border,
                                pressedScale = 0.9f,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("workspace_export_zip_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Filled.FolderZip,
                                        contentDescription = "Ekspor ZIP",
                                        tint = colors.foreground,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }

                            StudioInteractiveSurface(
                                onClick = onOpenGitHubPush,
                                shape = CircleShape,
                                color = colors.primary.copy(alpha = 0.14f),
                                borderColor = colors.primary.copy(alpha = 0.4f),
                                pressedScale = 0.9f,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("workspace_github_push_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Filled.Source,
                                        contentDescription = "Push ke GitHub",
                                        tint = colors.primary,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            PulsingStatusDot(
                                color = if (hasVmActive) colors.emerald else colors.primary,
                                active = hasVmActive || daytonaBusy,
                                size = 6.5.dp,
                            )
                            Text(
                                text = "${workspace.files.size} file • $totalLines ln",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        val isLivePreview = hasVmActive && !workspace.daytonaPreviewUrl.isNullOrBlank()
                        val portDownInTelemetry = vmTelemetry != null &&
                            vmTelemetry.sandboxId == workspace.daytonaSandboxId &&
                            (vmTelemetry.state.equals("started", true) || vmTelemetry.state.equals("running", true)) &&
                            isLivePreview &&
                            !vmTelemetry.listeningPorts.contains(selectedPort)
                        val vmSyncPending = hasVmActive && !workspace.vmBacked && !daytonaBusy
                        val pillActive = (hasVmActive && workspace.vmBacked && !portDownInTelemetry) || daytonaBusy
                        val pillAccent = when {
                            daytonaBusy -> colors.emerald
                            portDownInTelemetry || vmSyncPending -> colors.amber
                            pillActive -> colors.emerald
                            else -> colors.mutedForeground
                        }
                        val pillLabel = when {
                            daytonaBusy -> "VM Proses…"
                            portDownInTelemetry -> "Port :$selectedPort DOWN"
                            isLivePreview -> "Daytona Live :$selectedPort"
                            vmSyncPending -> "VM Sync Pending"
                            hasVmActive -> "Daytona VM"
                            hasDaytonaKey -> "Daytona Idle"
                            else -> "Setup Daytona"
                        }
                        StudioInteractiveSurface(
                            onClick = {
                                selectedTab = if (isLivePreview && !portDownInTelemetry) 0 else 3
                            },
                            shape = RoundedCornerShape(50),
                            color = if (pillActive || portDownInTelemetry || vmSyncPending) pillAccent.copy(alpha = 0.13f) else colors.secondary.copy(alpha = 0.8f),
                            borderColor = if (pillActive || portDownInTelemetry || vmSyncPending) pillAccent.copy(alpha = 0.38f) else colors.border,
                            pressedScale = 0.95f,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (pillActive || portDownInTelemetry || vmSyncPending) {
                                    PulsingStatusDot(
                                        color = pillAccent,
                                        active = pillActive,
                                        size = 5.5.dp,
                                    )
                                }
                                Text(
                                    text = pillLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (pillActive || portDownInTelemetry || vmSyncPending) pillAccent else colors.mutedForeground,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // IDE Segmented Tabs
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.card)
                    .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
            ) {
                StudioSegmentedTabBar(
                    tabs = listOf(
                        StudioTabItem(0, "Preview", Icons.Filled.Visibility, testTag = "workspace_tab_0"),
                        StudioTabItem(
                            index = 1,
                            label = "Files",
                            icon = Icons.Filled.Code,
                            badge = workspace.files.size.toString(),
                            testTag = "workspace_tab_1",
                        ),
                        StudioTabItem(
                            index = 2,
                            label = "Terminal",
                            icon = Icons.Filled.Terminal,
                            badge = terminalEntries.size.takeIf { it > 0 }?.toString(),
                            testTag = "workspace_tab_2",
                        ),
                        StudioTabItem(
                            index = 3,
                            label = "Cloud VM",
                            icon = Icons.Filled.Cloud,
                            testTag = "workspace_tab_3",
                        ),
                    ),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                    accent = colors.emerald,
                    compactStacked = true,
                )
            }

            HorizontalDivider(color = colors.border)

            // Live Daytona VM Progress Banner with Elapsed Timer
            AnimatedVisibility(visible = daytonaBusy) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.card),
                ) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.emerald,
                        trackColor = colors.secondary,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PulsingStatusDot(color = colors.emerald, size = 6.dp)
                            Text(
                                text = "Daytona VM: ${daytonaCommandLabel.ifBlank { "Menjalankan proses…" }}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = colors.emerald,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "${busyElapsedSec}s",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.mutedForeground,
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                WorkspacePreviewTab(
                    workspace = workspace,
                    daytonaBusy = daytonaBusy,
                    hasDaytonaKey = hasDaytonaKey,
                    selectedPort = selectedPort,
                    isTabVisible = selectedTab == 0,
                    onSelectPort = {
                        selectedPort = it
                        onSelectWorkspacePort(it)
                    },
                    onDeployPreview = onDeployPreview,
                    onDeployPreviewMode = onDeployPreviewMode,
                    onRenderRemotionMp4 = { showRemotionStudioDialog = true },
                    onOpenRenderedMedia = onOpenRenderedMedia,
                    onFetchDevLogsAndOpenTerminal = {
                        selectedTab = 2
                        onFetchDevLogs()
                    },
                    onOpenVmTab = { selectedTab = 3 },
                    onOpenDaytonaSettings = onOpenDaytonaSettings,
                    onCloseSheet = onClose,
                    onFixWithAi = onFixWithAi,
                    onAttachVisualTarget = onAttachVisualTarget,
                )

                if (selectedTab != 0) {
                    Surface(
                        color = colors.background,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        AnimatedContent(
                            targetState = selectedTab,
                            transitionSpec = {
                                fadeIn(tween(170)) togetherWith fadeOut(tween(120))
                            },
                            modifier = Modifier.fillMaxSize(),
                            label = "workspace_tab_body",
                        ) { tabIndex ->
                            when (tabIndex) {
                                1 -> WorkspaceFilesTab(
                                    workspace = workspace,
                                    daytonaBusy = daytonaBusy,
                                    hasDaytonaKey = hasDaytonaKey,
                                    onSelectActiveFile = onSelectActiveFile,
                                    onEditFile = onEditFile,
                                    onRequestCreateFile = { suggestedPath ->
                                        newFilePath = suggestedPath
                                        showCreateFileDialog = true
                                    },
                                    onRenameFile = onRenameFile,
                                    onDeleteFile = onDeleteFile,
                                    onScaffoldConfigs = onScaffoldConfigs,
                                    onSyncToDaytona = onSyncToDaytona,
                                    onPullFromDaytona = onPullFromDaytona,
                                    onAskAiAboutFile = onAskAiAboutFile,
                                )

                                2 -> WorkspaceTerminalTab(
                                    workspace = workspace,
                                    terminalEntries = terminalEntries,
                                    terminalCwd = terminalCwd,
                                    commandHistory = commandHistory,
                                    vmTelemetry = vmTelemetry,
                                    daytonaBusy = daytonaBusy,
                                    hasDaytonaKey = hasDaytonaKey,
                                    selectedPort = selectedPort,
                                    onDeployPreview = onDeployPreview,
                                    onSyncToDaytona = onSyncToDaytona,
                                    onPullFromDaytona = onPullFromDaytona,
                                    onFetchDevLogs = onFetchDevLogs,
                                    onInspectVm = onInspectVm,
                                    onStopSandbox = onStopSandbox,
                                    onClearTerminal = onClearTerminal,
                                    onRunCommand = onRunCommand,
                                    onFixWithAi = { err, title ->
                                        onClose()
                                        onFixWithAi(err, title)
                                    },
                                )

                                else -> WorkspaceVmControlTab(
                                    workspace = workspace,
                                    vmTelemetry = vmTelemetry,
                                    vmTelemetryHistory = vmTelemetryHistory,
                                    vmTelemetryLoading = vmTelemetryLoading,
                                    vmTelemetryError = vmTelemetryError,
                                    daytonaBusy = daytonaBusy,
                                    hasDaytonaKey = hasDaytonaKey,
                                    selectedPort = selectedPort,
                                    totalLines = totalLines,
                                    onSelectPort = {
                                        selectedPort = it
                                        onSelectWorkspacePort(it)
                                    },
                                    onDeployPreview = onDeployPreview,
                                    onSyncToDaytona = onSyncToDaytona,
                                    onPullFromDaytona = onPullFromDaytona,
                                    onStopSandbox = onStopSandbox,
                                    onInspectVm = onInspectVm,
                                    onOpenDaytonaSettings = onOpenDaytonaSettings,
                                    onListSandboxes = onListSandboxes,
                                    onAttachSandbox = onAttachSandbox,
                                    onStartSandbox = onStartSandbox,
                                    onDeleteSandbox = onDeleteSandbox,
                                    onReadVmEnv = onReadVmEnv,
                                    onSaveVmEnv = onSaveVmEnv,
                                    onDeployProductionHost = onDeployProductionHost,
                                    onRestartHostingService = onRestartHostingService,
                                    onStopHostingService = onStopHostingService,
                                    onFetchHostLogs = {
                                        onFetchDevLogs()
                                        selectedTab = 2
                                    },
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
                                    onDetachSandbox = onDetachSandbox,
                                    onArchiveSandboxById = onArchiveSandboxById,
                                    onStopIdleSandboxes = onStopIdleSandboxes,
                                    onGenerateSignedUrl = onGenerateSignedUrl,
                                    onResolvePortUrl = onResolvePortUrl,
                                    onCreateCustomSandbox = onCreateCustomSandbox,
                                    onListSandboxesResult = onListSandboxesResult,
                                    onStopSandboxById = onStopSandboxById,
                                    cloudflareTunnelToken = cloudflareTunnelToken,
                                    cloudflareTunnelUrl = cloudflareTunnelUrl,
                                    cloudflareTunnelFallback = cloudflareTunnelFallback,
                                    onUpdateTunnelConfig = onUpdateTunnelConfig,
                                    onOpenFilesTab = { selectedTab = 1 },
                                    onShowToast = onShowToast,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateFileDialog) {
        StudioAnimatedDialogShell(
            onDismiss = { showCreateFileDialog = false },
            maxWidth = 440.dp,
            maxHeight = 360.dp,
            accentColor = colors.emerald,
        ) {
            StudioDialogHeader(
                icon = Icons.Filled.Code,
                title = "Buat File Workspace",
                subtitle = "Tambahkan file baru langsung ke virtual workspace IDE.",
                accent = colors.emerald,
                onDismiss = { showCreateFileDialog = false },
            )
            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                StudioInputField(
                    value = newFilePath,
                    onValueChange = { newFilePath = it },
                    label = "Path Relatif",
                    placeholder = "src/App.tsx",
                    leadingIcon = Icons.Filled.Code,
                    monospace = true,
                    singleLine = true,
                    accent = colors.emerald,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StudioSecondaryButton(
                        text = "Batal",
                        onClick = { showCreateFileDialog = false },
                        modifier = Modifier.weight(1f),
                    )
                    StudioPrimaryButton(
                        text = "Buat File",
                        icon = Icons.Filled.Add,
                        accent = colors.emerald,
                        enabled = WorkspaceEngine.normalizeWorkspacePath(newFilePath).isNotEmpty(),
                        onClick = {
                            val clean = WorkspaceEngine.normalizeWorkspacePath(newFilePath)
                            if (clean.isNotEmpty()) {
                                onCreateFile(clean)
                                showCreateFileDialog = false
                            }
                        },
                        modifier = Modifier.weight(1.25f),
                    )
                }
            }
        }
    }

    if (showLocalGitDialog) {
        LocalGitSnapshotsDialog(
            onCommitSnapshot = onCommitLocalSnapshot,
            onLoadHistory = onLoadLocalGitHistory,
            onLoadCommitDiff = onLoadLocalGitCommitDiff,
            onRestoreCommit = onRestoreLocalGitCommit,
            onDismiss = { showLocalGitDialog = false },
        )
    }

    if (showRemotionStudioDialog) {
        RemotionRenderDialog(
            workspace = workspace,
            daytonaBusy = daytonaBusy,
            onRender = onRenderRemotionWithOptions,
            onQuickGenerateAudio = onQuickGenerateRemotionAudio,
            onOpenRenderedMedia = { render ->
                showRemotionStudioDialog = false
                onOpenRenderedMedia(render)
            },
            onDismiss = { showRemotionStudioDialog = false },
        )
    }
}
