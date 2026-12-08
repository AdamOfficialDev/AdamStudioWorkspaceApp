package com.adamstudio.workspace.ui.sheets

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WebAsset
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaSandboxSummary
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.components.EmergentPlanCard
import com.adamstudio.workspace.ui.components.IdeCodeEditor
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder

private data class WorkspaceConsoleEntry(
    val id: String,
    val level: String,
    val message: String,
)

private class AdamWorkspaceJsBridge(
    private val mainHandler: Handler,
    private val onBuildError: (String) -> Unit,
    private val onBuildOk: () -> Unit,
    private val onConsole: (String, String) -> Unit,
) {
    @JavascriptInterface
    fun onMessage(raw: String) {
        runCatching {
            val obj = JSONObject(raw)
            val type = obj.optString("type")
            val payload = obj.optJSONObject("payload") ?: JSONObject()
            mainHandler.post {
                when (type) {
                    "build-error" -> onBuildError(payload.optString("error", "Runtime/build error"))
                    "build-ok" -> onBuildOk()
                    "console" -> {
                        val level = payload.optString("level", "log")
                        val msg = payload.optString("message", "")
                        if (msg.isNotBlank()) onConsole(level, msg)
                    }
                }
            }
        }
    }
}

private enum class IdeViewport(val label: String, val badge: String) {
    FULL("Full", "100% Responsive"),
    TABLET("Tablet", "768×1024"),
    MOBILE("375px", "375×812 Mobile"),
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WorkspacePanelSheet(
    workspace: VirtualWorkspace,
    terminalEntries: List<TerminalEntry>,
    daytonaBusy: Boolean,
    daytonaCommandLabel: String,
    hasDaytonaKey: Boolean,
    onClose: () -> Unit,
    onSelectActiveFile: (String) -> Unit,
    onEditFile: (String, String) -> Unit,
    onCreateFile: (String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onExportZip: () -> Unit,
    onOpenGitHubPush: () -> Unit,
    onRunCommand: (String) -> Unit,
    onDeployPreview: (Int) -> Unit,
    onStopSandbox: () -> Unit,
    onClearTerminal: () -> Unit,
    onFixWithAi: (String, String) -> Unit,
    onSyncToDaytona: () -> Unit = {},
    onPullFromDaytona: () -> Unit = {},
    onFetchDevLogs: () -> Unit = {},
    onScaffoldConfigs: () -> Unit = {},
    onListSandboxes: suspend () -> List<DaytonaSandboxSummary> = { emptyList() },
    onAttachSandbox: (String, Int) -> Unit = { _, _ -> },
    onDeleteSandbox: suspend (String) -> Boolean = { false },
) {
    BackHandler { onClose() }

    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var selectedTab by remember { mutableIntStateOf(0) }
    var useCloudVmPreview by remember(workspace.daytonaPreviewUrl) {
        mutableStateOf(!workspace.daytonaPreviewUrl.isNullOrBlank())
    }
    var selectedPort by remember { mutableIntStateOf(5173) }
    var showPortMenu by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IdeViewport.FULL) }
    var buildError by remember(workspace.updatedAt) { mutableStateOf(workspace.lastBuildError) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var showSandboxConsole by remember { mutableStateOf(false) }
    val sandboxLogs = remember(workspace.projectId) { mutableStateListOf<WorkspaceConsoleEntry>() }

    var showCreateFileDialog by remember { mutableStateOf(false) }
    var newFilePath by remember { mutableStateOf("src/components/Widget.tsx") }
    var showFileSearch by remember { mutableStateOf(false) }
    var fileSearchQuery by remember { mutableStateOf("") }
    var copiedActiveFile by remember(workspace.activePath) { mutableStateOf(false) }
    var copiedPreviewUrl by remember { mutableStateOf(false) }
    var copiedTerminalId by remember { mutableStateOf<String?>(null) }
    var terminalInput by remember { mutableStateOf("") }
    val terminalListState = rememberLazyListState()

    var sandboxes by remember { mutableStateOf<List<DaytonaSandboxSummary>>(emptyList()) }
    var loadingSandboxes by remember { mutableStateOf(false) }
    var sandboxesLoadedOnce by remember { mutableStateOf(false) }

    LaunchedEffect(copiedActiveFile) {
        if (copiedActiveFile) {
            delay(1800)
            copiedActiveFile = false
        }
    }
    LaunchedEffect(copiedPreviewUrl) {
        if (copiedPreviewUrl) {
            delay(1800)
            copiedPreviewUrl = false
        }
    }
    LaunchedEffect(copiedTerminalId) {
        if (copiedTerminalId != null) {
            delay(1800)
            copiedTerminalId = null
        }
    }
    LaunchedEffect(terminalEntries.size, selectedTab) {
        if (selectedTab == 2 && terminalEntries.isNotEmpty()) {
            terminalListState.animateScrollToItem(terminalEntries.lastIndex)
        }
    }

    val sortedPaths = remember(workspace.files) { workspace.files.keys.sorted() }
    val filteredPaths = remember(sortedPaths, fileSearchQuery) {
        if (fileSearchQuery.isBlank()) sortedPaths
        else sortedPaths.filter { it.contains(fileSearchQuery.trim(), ignoreCase = true) }
    }
    val activePath = remember(workspace.activePath, sortedPaths) {
        if (workspace.activePath.isNotBlank() && workspace.files.containsKey(workspace.activePath)) {
            workspace.activePath
        } else {
            sortedPaths.firstOrNull().orEmpty()
        }
    }
    val activeFile = workspace.files[activePath]
    val hasVmActive = !workspace.daytonaSandboxId.isNullOrBlank()
    val totalLines = remember(workspace.files) {
        workspace.files.values.sumOf { it.content.lines().size }
    }
    val sandboxErrorCount = sandboxLogs.count { it.level == "error" }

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
                            .padding(horizontal = 10.dp, vertical = 8.dp),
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
                                .size(38.dp)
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

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = workspace.plan?.title ?: "Emergent Multi-File IDE",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                                    fontSize = 10.sp,
                                    color = colors.mutedForeground,
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (hasVmActive) colors.emerald.copy(alpha = 0.14f) else colors.secondary,
                                    border = BorderStroke(
                                        1.dp,
                                        if (hasVmActive) colors.emerald.copy(alpha = 0.35f) else colors.border,
                                    ),
                                ) {
                                    Text(
                                        text = when {
                                            daytonaBusy -> "VM Proses…"
                                            !workspace.daytonaPreviewUrl.isNullOrBlank() -> "Daytona Live :$selectedPort"
                                            hasVmActive -> "Daytona VM"
                                            else -> "Sandbox"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (hasVmActive || daytonaBusy) colors.emerald else colors.mutedForeground,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }

                        StudioInteractiveSurface(
                            onClick = onExportZip,
                            shape = CircleShape,
                            color = colors.secondary,
                            borderColor = colors.border,
                            pressedScale = 0.9f,
                            modifier = Modifier
                                .size(38.dp)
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
                                .size(38.dp)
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
                        StudioTabItem(3, "Plan", Icons.Filled.RocketLaunch, testTag = "workspace_tab_3"),
                    ),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                    accent = colors.emerald,
                )
            }

            HorizontalDivider(color = colors.border)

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
                    if (daytonaCommandLabel.isNotBlank()) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PulsingStatusDot(color = colors.emerald, size = 6.dp)
                            Text(
                                text = "Daytona VM: $daytonaCommandLabel",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = colors.emerald,
                            )
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    fadeIn(tween(170)) togetherWith fadeOut(tween(120))
                },
                modifier = Modifier.weight(1f),
                label = "workspace_tab_body",
            ) { tabIndex ->
                when (tabIndex) {
                    0 -> {
                        val compiledHtml = remember(workspace.files, workspace.updatedAt, reloadNonce) {
                            WorkspaceEngine.compileWorkspaceToHtml(workspace).first
                        }
                        val cloudUrlWithToken = remember(workspace.daytonaPreviewUrl, workspace.daytonaPreviewToken, reloadNonce) {
                            val base = workspace.daytonaPreviewUrl ?: return@remember null
                            val token = workspace.daytonaPreviewToken
                            if (token.isNullOrBlank()) {
                                base
                            } else {
                                val sep = if (base.contains('?')) '&' else '?'
                                "${base}${sep}token=${URLEncoder.encode(token, "UTF-8")}"
                            }
                        }

                        Column(modifier = Modifier.fillMaxSize()) {
                            // Preview Controls Strip
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.cardElevated)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                // Sandbox toggle
                                val sandboxBg by animateColorAsState(
                                    targetValue = if (!useCloudVmPreview) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "sandbox_bg",
                                )
                                val sandboxBorder by animateColorAsState(
                                    targetValue = if (!useCloudVmPreview) colors.emerald.copy(alpha = 0.6f) else colors.border,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "sandbox_border",
                                )
                                StudioInteractiveSurface(
                                    onClick = { useCloudVmPreview = false },
                                    shape = RoundedCornerShape(9.dp),
                                    color = sandboxBg,
                                    borderColor = sandboxBorder,
                                    pressedScale = 0.94f,
                                ) {
                                    Text(
                                        text = "Sandbox",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (!useCloudVmPreview) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (!useCloudVmPreview) colors.emerald else colors.foreground,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }

                                if (!workspace.daytonaPreviewUrl.isNullOrBlank()) {
                                    val vmBg by animateColorAsState(
                                        targetValue = if (useCloudVmPreview) colors.primary.copy(alpha = 0.18f) else colors.secondary,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "vm_bg",
                                    )
                                    val vmBorder by animateColorAsState(
                                        targetValue = if (useCloudVmPreview) colors.primary.copy(alpha = 0.6f) else colors.border,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "vm_border",
                                    )
                                    StudioInteractiveSurface(
                                        onClick = { useCloudVmPreview = true },
                                        shape = RoundedCornerShape(9.dp),
                                        color = vmBg,
                                        borderColor = vmBorder,
                                        pressedScale = 0.94f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            PulsingStatusDot(
                                                color = colors.emerald,
                                                active = useCloudVmPreview,
                                                size = 6.dp,
                                            )
                                            Icon(Icons.Filled.Cloud, null, modifier = Modifier.size(13.dp), tint = colors.primary)
                                            Text(
                                                text = "Daytona VM",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.primary,
                                            )
                                        }
                                    }
                                }

                                if (hasDaytonaKey) {
                                    Box {
                                        StudioInteractiveSurface(
                                            onClick = { showPortMenu = true },
                                            shape = RoundedCornerShape(9.dp),
                                            color = colors.secondary,
                                            borderColor = colors.border,
                                            pressedScale = 0.94f,
                                        ) {
                                            Text(
                                                text = ":$selectedPort",
                                                fontFamily = JetBrainsMonoFontFamily,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.foreground,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = showPortMenu,
                                            onDismissRequest = { showPortMenu = false },
                                            containerColor = colors.popover,
                                        ) {
                                            listOf(5173, 3000, 8000, 8080, 4321).forEach { port ->
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            text = "Port :$port",
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            color = if (port == selectedPort) colors.emerald else colors.foreground,
                                                            fontWeight = if (port == selectedPort) FontWeight.SemiBold else FontWeight.Normal,
                                                        )
                                                    },
                                                    onClick = {
                                                        selectedPort = port
                                                        showPortMenu = false
                                                    },
                                                )
                                            }
                                        }
                                    }

                                    StudioInteractiveSurface(
                                        onClick = { onDeployPreview(selectedPort) },
                                        enabled = !daytonaBusy,
                                        shape = RoundedCornerShape(9.dp),
                                        color = colors.primary.copy(alpha = 0.14f),
                                        borderColor = colors.primary.copy(alpha = 0.45f),
                                        pressedScale = 0.94f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(13.dp), tint = colors.primary)
                                            Text(
                                                text = if (workspace.daytonaPreviewUrl.isNullOrBlank()) "Run in Daytona" else "Redeploy",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.primary,
                                            )
                                        }
                                    }
                                }

                                IdeViewport.entries.forEach { vp ->
                                    val active = viewport == vp
                                    val vpBg by animateColorAsState(
                                        targetValue = if (active) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "ide_vp_bg",
                                    )
                                    val vpBorder by animateColorAsState(
                                        targetValue = if (active) colors.primary.copy(alpha = 0.55f) else colors.border,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "ide_vp_border",
                                    )
                                    StudioInteractiveSurface(
                                        onClick = { viewport = vp },
                                        shape = RoundedCornerShape(9.dp),
                                        color = vpBg,
                                        borderColor = vpBorder,
                                        pressedScale = 0.94f,
                                    ) {
                                        val icon = when (vp) {
                                            IdeViewport.FULL -> Icons.Filled.WebAsset
                                            IdeViewport.TABLET -> Icons.Filled.TabletAndroid
                                            IdeViewport.MOBILE -> Icons.Filled.PhoneAndroid
                                        }
                                        Row(
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                icon,
                                                contentDescription = null,
                                                modifier = Modifier.size(13.dp),
                                                tint = if (active) colors.primary else colors.mutedForeground,
                                            )
                                            Text(
                                                text = vp.label,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (active) colors.primary else colors.foreground,
                                            )
                                        }
                                    }
                                }

                                val consoleTint = if (sandboxErrorCount > 0) colors.destructive else colors.emerald
                                StudioInteractiveSurface(
                                    onClick = { showSandboxConsole = !showSandboxConsole },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (showSandboxConsole) consoleTint.copy(alpha = 0.16f) else colors.secondary,
                                    borderColor = if (showSandboxConsole || sandboxErrorCount > 0) consoleTint.copy(alpha = 0.5f) else colors.border,
                                    pressedScale = 0.94f,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.Terminal,
                                            contentDescription = null,
                                            modifier = Modifier.size(13.dp),
                                            tint = if (showSandboxConsole || sandboxErrorCount > 0) consoleTint else colors.foreground,
                                        )
                                        Text(
                                            text = if (sandboxLogs.isNotEmpty()) "Console (${sandboxLogs.size})" else "Console",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = if (showSandboxConsole || sandboxErrorCount > 0) consoleTint else colors.foreground,
                                        )
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = {
                                        buildError = null
                                        reloadNonce += 1
                                    },
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                    pressedScale = 0.94f,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(13.dp), tint = colors.foreground)
                                        Text("Reload", style = MaterialTheme.typography.labelSmall, color = colors.foreground)
                                    }
                                }
                            }

                            // Active Daytona Cloud VM URL Bar
                            AnimatedVisibility(visible = useCloudVmPreview && cloudUrlWithToken != null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(colors.card)
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    PulsingStatusDot(color = colors.emerald, size = 6.dp)
                                    Icon(Icons.Filled.Link, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = workspace.daytonaPreviewUrl.orEmpty(),
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.sp,
                                        color = colors.mutedForeground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    StudioAnimatedCopyPill(
                                        copied = copiedPreviewUrl,
                                        idleLabel = "URL",
                                        copiedLabel = "Copied",
                                        onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("daytona-preview-url", cloudUrlWithToken.orEmpty()))
                                            copiedPreviewUrl = true
                                        },
                                    )
                                    StudioInteractiveSurface(
                                        onClick = {
                                            runCatching { uriHandler.openUri(cloudUrlWithToken.orEmpty()) }
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.primary.copy(alpha = 0.14f),
                                        borderColor = colors.primary.copy(alpha = 0.4f),
                                        pressedScale = 0.94f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(12.dp), tint = colors.primary)
                                            Text(
                                                text = "Browser",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.primary,
                                            )
                                        }
                                    }
                                }
                            }

                            AnimatedVisibility(visible = buildError != null) {
                                Surface(
                                    color = colors.destructive.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.45f)),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        StudioGradientHairline(accent = colors.destructive, alpha = 0.55f)
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Icon(Icons.Filled.Error, null, tint = colors.destructive, modifier = Modifier.size(18.dp))
                                            Text(
                                                text = buildError.orEmpty(),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.foreground,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            StudioInteractiveSurface(
                                                onClick = {
                                                    val err = buildError.orEmpty()
                                                    onClose()
                                                    onFixWithAi(err, workspace.plan?.title ?: "Emergent Workspace")
                                                },
                                                shape = RoundedCornerShape(10.dp),
                                                color = colors.primary,
                                                borderColor = colors.primary,
                                                pressedScale = 0.95f,
                                                modifier = Modifier.testTag("workspace_fix_error_button"),
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    Icon(Icons.Filled.AutoFixHigh, null, modifier = Modifier.size(14.dp), tint = colors.primaryForeground)
                                                    Text(
                                                        text = "Auto-Fix",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.primaryForeground,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            BoxWithConstraints(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .background(colors.background)
                                    .padding(if (viewport == IdeViewport.FULL) 0.dp else 12.dp),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                val targetWidth = when (viewport) {
                                    IdeViewport.FULL -> maxWidth
                                    IdeViewport.TABLET -> minOf(maxWidth, 560.dp)
                                    IdeViewport.MOBILE -> minOf(maxWidth, 360.dp)
                                }
                                val animatedWidth by animateDpAsState(
                                    targetValue = targetWidth,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "workspace_vp_width",
                                )
                                val frameShape = if (viewport == IdeViewport.FULL) RoundedCornerShape(0.dp) else RoundedCornerShape(22.dp)

                                val targetTag = if (useCloudVmPreview && cloudUrlWithToken != null) {
                                    "url:$cloudUrlWithToken:$reloadNonce"
                                } else {
                                    "html:$compiledHtml"
                                }
                                val previewHeaders = remember(workspace.daytonaPreviewToken) {
                                    buildMap {
                                        put("x-daytona-skip-preview-warning", "true")
                                        workspace.daytonaPreviewToken?.takeIf { it.isNotBlank() }?.let {
                                            put("x-daytona-preview-token", it)
                                        }
                                    }
                                }
                                Surface(
                                    shape = frameShape,
                                    color = colors.card,
                                    border = if (viewport == IdeViewport.FULL) null else BorderStroke(1.5.dp, colors.border),
                                    shadowElevation = if (viewport == IdeViewport.FULL) 0.dp else 12.dp,
                                    modifier = Modifier
                                        .width(animatedWidth)
                                        .fillMaxHeight()
                                        .clip(frameShape),
                                ) {
                                    Column(modifier = Modifier.fillMaxSize()) {
                                        if (viewport != IdeViewport.FULL) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(colors.cardElevated)
                                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = viewport.badge,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 10.sp,
                                                    color = colors.mutedForeground,
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .width(34.dp)
                                                        .height(4.dp)
                                                        .background(colors.border, CircleShape),
                                                )
                                                Text(
                                                    text = if (useCloudVmPreview) "DAYTONA" else "SANDBOX",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.sp,
                                                    color = if (useCloudVmPreview) colors.primary else colors.emerald,
                                                )
                                            }
                                            HorizontalDivider(color = colors.border)
                                        }
                                        AndroidView(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxWidth(),
                                            factory = { ctx ->
                                                WebView(ctx).apply {
                                                    settings.javaScriptEnabled = true
                                                    settings.domStorageEnabled = true
                                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                                    settings.useWideViewPort = true
                                                    settings.loadWithOverviewMode = true
                                                    webChromeClient = WebChromeClient()
                                                    webViewClient = object : WebViewClient() {
                                                        override fun shouldOverrideUrlLoading(
                                                            view: WebView?,
                                                            request: WebResourceRequest?,
                                                        ): Boolean = false
                                                    }
                                                    addJavascriptInterface(
                                                        AdamWorkspaceJsBridge(
                                                            mainHandler = mainHandler,
                                                            onBuildError = { err ->
                                                                buildError = err
                                                                sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), "error", err))
                                                            },
                                                            onBuildOk = { buildError = null },
                                                            onConsole = { lvl, msg ->
                                                                sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), lvl, msg))
                                                            },
                                                        ),
                                                        "AdamBridge",
                                                    )
                                                    tag = targetTag
                                                    if (useCloudVmPreview && cloudUrlWithToken != null) {
                                                        loadUrl(cloudUrlWithToken, previewHeaders)
                                                    } else {
                                                        loadDataWithBaseURL("https://adamstudio.local/", compiledHtml, "text/html", "UTF-8", null)
                                                    }
                                                }
                                            },
                                            update = { wv ->
                                                if (wv.tag != targetTag) {
                                                    wv.tag = targetTag
                                                    if (useCloudVmPreview && cloudUrlWithToken != null) {
                                                        wv.loadUrl(cloudUrlWithToken, previewHeaders)
                                                    } else {
                                                        wv.loadDataWithBaseURL("https://adamstudio.local/", compiledHtml, "text/html", "UTF-8", null)
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                            }

                            // Collapsible Live Sandbox Console Drawer
                            AnimatedVisibility(visible = showSandboxConsole) {
                                Surface(
                                    color = colors.codeBackground,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(175.dp),
                                ) {
                                    Column(modifier = Modifier.fillMaxSize()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(colors.cardElevated)
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Icon(Icons.Filled.Terminal, null, tint = colors.emerald, modifier = Modifier.size(14.dp))
                                                Text(
                                                    text = "Live Sandbox Console",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.foreground,
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                if (hasDaytonaKey && hasVmActive) {
                                                    StudioInteractiveSurface(
                                                        onClick = {
                                                            selectedTab = 2
                                                            onFetchDevLogs()
                                                        },
                                                        shape = RoundedCornerShape(7.dp),
                                                        color = colors.primary.copy(alpha = 0.14f),
                                                        borderColor = colors.primary.copy(alpha = 0.4f),
                                                        pressedScale = 0.94f,
                                                    ) {
                                                        Text(
                                                            text = "VM Logs",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontSize = 10.sp,
                                                            color = colors.primary,
                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                        )
                                                    }
                                                }
                                                StudioInteractiveSurface(
                                                    onClick = { sandboxLogs.clear() },
                                                    shape = RoundedCornerShape(7.dp),
                                                    color = colors.secondary,
                                                    borderColor = colors.border,
                                                    pressedScale = 0.94f,
                                                ) {
                                                    Text(
                                                        text = "Clear",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontSize = 10.sp,
                                                        color = colors.mutedForeground,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                    )
                                                }
                                            }
                                        }
                                        HorizontalDivider(color = colors.border)
                                        if (sandboxLogs.isEmpty()) {
                                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = "Menunggu output console.log / runtime preview…",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.mutedForeground,
                                                )
                                            }
                                        } else {
                                            LazyColumn(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .padding(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                items(sandboxLogs, key = { it.id }) { log ->
                                                    val logTint = when (log.level) {
                                                        "error" -> colors.destructive
                                                        "warn" -> colors.amber
                                                        else -> colors.emerald
                                                    }
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.Top,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Text(
                                                            text = "[${log.level.uppercase()}]",
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            fontSize = 10.5.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = logTint,
                                                        )
                                                        Text(
                                                            text = log.message,
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            fontSize = 11.sp,
                                                            color = colors.foreground,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Horizontal file action & tab strip
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.cardElevated)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                StudioInteractiveSurface(
                                    onClick = { showCreateFileDialog = true },
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.primary.copy(alpha = 0.16f),
                                    borderColor = colors.primary.copy(alpha = 0.45f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier.testTag("workspace_add_file_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.Add, null, modifier = Modifier.size(14.dp), tint = colors.primary)
                                        Text(
                                            text = "File",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primary,
                                        )
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onScaffoldConfigs,
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                    pressedScale = 0.94f,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.Build, null, modifier = Modifier.size(13.dp), tint = colors.amber)
                                        Text(
                                            text = "Config",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.foreground,
                                        )
                                    }
                                }

                                if (hasDaytonaKey) {
                                    StudioInteractiveSurface(
                                        onClick = onSyncToDaytona,
                                        enabled = !daytonaBusy,
                                        shape = RoundedCornerShape(9.dp),
                                        color = colors.emerald.copy(alpha = 0.13f),
                                        borderColor = colors.emerald.copy(alpha = 0.4f),
                                        pressedScale = 0.94f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.CloudUpload, null, modifier = Modifier.size(13.dp), tint = colors.emerald)
                                            Text(
                                                text = "Sync VM",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.emerald,
                                            )
                                        }
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = { showFileSearch = !showFileSearch },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (showFileSearch) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                                    borderColor = if (showFileSearch) colors.primary.copy(alpha = 0.5f) else colors.border,
                                    pressedScale = 0.94f,
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Filled.Search,
                                            contentDescription = "Cari file",
                                            modifier = Modifier.size(14.dp),
                                            tint = if (showFileSearch) colors.primary else colors.foreground,
                                        )
                                    }
                                }

                                filteredPaths.forEach { path ->
                                    val selected = path == activePath
                                    val isEntry = path == workspace.entryPath
                                    val dotColor = fileExtensionDotColor(path, colors)
                                    val pillBg by animateColorAsState(
                                        targetValue = if (selected) colors.secondary else colors.background,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "file_bg",
                                    )
                                    val pillBorder by animateColorAsState(
                                        targetValue = if (selected) colors.emerald.copy(alpha = 0.7f) else colors.border,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "file_border",
                                    )
                                    StudioInteractiveSurface(
                                        onClick = { onSelectActiveFile(path) },
                                        shape = RoundedCornerShape(9.dp),
                                        color = pillBg,
                                        borderColor = pillBorder,
                                        pressedScale = 0.95f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(6.dp)
                                                    .background(dotColor, CircleShape),
                                            )
                                            Text(
                                                text = path,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (selected) colors.emerald else colors.foreground,
                                            )
                                            if (isEntry) {
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = colors.primary.copy(alpha = 0.16f),
                                                ) {
                                                    Text(
                                                        text = "ENTRY",
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 8.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = colors.primary,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            AnimatedVisibility(visible = showFileSearch) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(colors.card)
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    StudioInputField(
                                        value = fileSearchQuery,
                                        onValueChange = { fileSearchQuery = it },
                                        placeholder = "Filter nama atau path file…",
                                        leadingIcon = Icons.Filled.Search,
                                        monospace = true,
                                        singleLine = true,
                                        accent = colors.emerald,
                                    )
                                }
                            }

                            if (activeFile == null) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = colors.card,
                                        border = BorderStroke(1.dp, colors.border),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(24.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Text(
                                                text = "Belum ada file di workspace.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.mutedForeground,
                                            )
                                            StudioInteractiveSurface(
                                                onClick = { showCreateFileDialog = true },
                                                shape = RoundedCornerShape(12.dp),
                                                color = colors.primary,
                                                borderColor = colors.primary,
                                                pressedScale = 0.96f,
                                            ) {
                                                Text(
                                                    text = "Buat File Baru",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primaryForeground,
                                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(colors.card)
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .background(fileExtensionDotColor(activeFile.path, colors), CircleShape),
                                        )
                                        Text(
                                            text = activeFile.path,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = colors.foreground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = colors.secondary,
                                            border = BorderStroke(1.dp, colors.border),
                                        ) {
                                            Text(
                                                text = "${activeFile.language.uppercase()} • ${activeFile.content.lines().size} ln",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.5.sp,
                                                color = colors.mutedForeground,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        StudioAnimatedCopyPill(
                                            copied = copiedActiveFile,
                                            onClick = {
                                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                cm.setPrimaryClip(ClipData.newPlainText(activeFile.path, activeFile.content))
                                                copiedActiveFile = true
                                            },
                                        )
                                        StudioInteractiveSurface(
                                            onClick = { onDeleteFile(activeFile.path) },
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.destructive.copy(alpha = 0.12f),
                                            borderColor = colors.destructive.copy(alpha = 0.35f),
                                            pressedScale = 0.92f,
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    Icons.Filled.Delete,
                                                    contentDescription = "Hapus file",
                                                    tint = colors.destructive,
                                                    modifier = Modifier.size(15.dp),
                                                )
                                            }
                                        }
                                    }
                                }

                                IdeCodeEditor(
                                    value = activeFile.content,
                                    onValueChange = { onEditFile(activeFile.path, it) },
                                    language = activeFile.language,
                                    editorTestTag = "workspace_file_editor",
                                    accentColor = colors.emerald,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    2 -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Daytona VM Control Bar
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.cardElevated)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                StudioInteractiveSurface(
                                    onClick = { onDeployPreview(selectedPort) },
                                    enabled = !daytonaBusy,
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (!daytonaBusy) colors.emerald else colors.secondary,
                                    borderColor = if (!daytonaBusy) colors.emerald else colors.border,
                                    pressedScale = 0.95f,
                                    modifier = Modifier.testTag("workspace_deploy_daytona_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.PlayArrow,
                                            contentDescription = null,
                                            tint = if (!daytonaBusy) colors.primaryForeground else colors.mutedForeground,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Text(
                                            text = "Deploy :$selectedPort",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (!daytonaBusy) colors.primaryForeground else colors.mutedForeground,
                                        )
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onSyncToDaytona,
                                    enabled = !daytonaBusy && hasDaytonaKey,
                                    shape = RoundedCornerShape(10.dp),
                                    color = colors.primary.copy(alpha = 0.14f),
                                    borderColor = colors.primary.copy(alpha = 0.4f),
                                    pressedScale = 0.95f,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.CloudUpload, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                                        Text(
                                            text = "Sync Files",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primary,
                                        )
                                    }
                                }

                                if (hasVmActive) {
                                    StudioInteractiveSurface(
                                        onClick = onPullFromDaytona,
                                        enabled = !daytonaBusy,
                                        shape = RoundedCornerShape(10.dp),
                                        color = colors.secondary,
                                        borderColor = colors.border,
                                        pressedScale = 0.95f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.CloudDownload, null, tint = colors.foreground, modifier = Modifier.size(14.dp))
                                            Text(
                                                text = "Pull VM",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium,
                                                color = colors.foreground,
                                            )
                                        }
                                    }

                                    StudioInteractiveSurface(
                                        onClick = onFetchDevLogs,
                                        enabled = !daytonaBusy,
                                        shape = RoundedCornerShape(10.dp),
                                        color = colors.secondary,
                                        borderColor = colors.border,
                                        pressedScale = 0.95f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.Description, null, tint = colors.amber, modifier = Modifier.size(14.dp))
                                            Text(
                                                text = "Dev Logs",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium,
                                                color = colors.foreground,
                                            )
                                        }
                                    }

                                    StudioInteractiveSurface(
                                        onClick = onStopSandbox,
                                        shape = RoundedCornerShape(10.dp),
                                        color = colors.destructive.copy(alpha = 0.14f),
                                        borderColor = colors.destructive.copy(alpha = 0.4f),
                                        pressedScale = 0.95f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.Stop, null, tint = colors.destructive, modifier = Modifier.size(14.dp))
                                            Text(
                                                text = "Stop VM",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.destructive,
                                            )
                                        }
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onClearTerminal,
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                    pressedScale = 0.92f,
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Filled.DeleteOutline,
                                            contentDescription = "Bersihkan Terminal",
                                            tint = colors.mutedForeground,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }

                            // Quick Commands Row
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.card)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listOf(
                                    "npm install",
                                    "npm run build",
                                    "npx tsc --noEmit",
                                    "ls -la",
                                    "cat package.json",
                                ).forEach { cmd ->
                                    StudioInteractiveSurface(
                                        onClick = { onRunCommand(cmd) },
                                        enabled = !daytonaBusy,
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.secondary.copy(alpha = 0.7f),
                                        borderColor = colors.border,
                                        pressedScale = 0.94f,
                                    ) {
                                        Text(
                                            text = cmd,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.5.sp,
                                            color = if (!daytonaBusy) colors.foreground else colors.mutedForeground,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            }

                            if (terminalEntries.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .background(colors.codeBackground),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .background(colors.secondary, RoundedCornerShape(14.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Filled.Terminal, null, tint = colors.mutedForeground, modifier = Modifier.size(22.dp))
                                        }
                                        Text(
                                            text = "Terminal Daytona siap menerima perintah bash atau klik Deploy :$selectedPort.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.mutedForeground,
                                        )
                                    }
                                }
                            } else {
                                LazyColumn(
                                    state = terminalListState,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .background(colors.codeBackground)
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(terminalEntries, key = { it.id }) { entry ->
                                        val tint = when (entry.kind) {
                                            "error" -> colors.destructive
                                            "success" -> colors.emerald
                                            "info" -> colors.primary
                                            else -> colors.mutedForeground
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = colors.card,
                                            border = BorderStroke(1.dp, tint.copy(alpha = 0.28f)),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .animateItem(),
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Row(
                                                        modifier = Modifier.weight(1f),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(6.dp)
                                                                .background(tint, CircleShape),
                                                        )
                                                        Text(
                                                            text = if (!entry.command.isNullOrBlank()) "$ ${entry.command}" else entry.kind.uppercase(),
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            fontSize = 12.sp,
                                                            color = tint,
                                                            fontWeight = FontWeight.SemiBold,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        val meta = listOfNotNull(
                                                            entry.exitCode?.let { "exit $it" },
                                                            entry.durationMs?.let { "${it}ms" },
                                                        ).joinToString(" • ")
                                                        if (meta.isNotEmpty()) {
                                                            Surface(
                                                                shape = RoundedCornerShape(6.dp),
                                                                color = colors.secondary,
                                                            ) {
                                                                Text(
                                                                    text = meta,
                                                                    fontFamily = JetBrainsMonoFontFamily,
                                                                    fontSize = 10.sp,
                                                                    color = colors.mutedForeground,
                                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                                )
                                                            }
                                                        }
                                                        StudioInteractiveSurface(
                                                            onClick = {
                                                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                                cm.setPrimaryClip(ClipData.newPlainText("terminal-output", entry.output))
                                                                copiedTerminalId = entry.id
                                                            },
                                                            shape = RoundedCornerShape(6.dp),
                                                            color = colors.secondary,
                                                            borderColor = colors.border,
                                                            pressedScale = 0.9f,
                                                            modifier = Modifier.size(24.dp),
                                                        ) {
                                                            Box(contentAlignment = Alignment.Center) {
                                                                Icon(
                                                                    Icons.Filled.ContentCopy,
                                                                    contentDescription = "Salin output",
                                                                    tint = if (copiedTerminalId == entry.id) colors.emerald else colors.mutedForeground,
                                                                    modifier = Modifier.size(12.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                Text(
                                                    text = entry.output,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 11.5.sp,
                                                    color = colors.foreground,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = colors.border)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.card)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                StudioInputField(
                                    value = terminalInput,
                                    onValueChange = { terminalInput = it },
                                    placeholder = "Perintah bash di Daytona VM…",
                                    leadingIcon = Icons.Filled.Terminal,
                                    monospace = true,
                                    singleLine = true,
                                    inputTestTag = "workspace_terminal_input",
                                    accent = colors.emerald,
                                    modifier = Modifier.weight(1f),
                                )
                                val canRun = !daytonaBusy && terminalInput.isNotBlank()
                                val sendBg by animateColorAsState(
                                    targetValue = if (canRun) colors.primary else colors.secondary,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "term_send_bg",
                                )
                                StudioInteractiveSurface(
                                    onClick = {
                                        val cmd = terminalInput.trim()
                                        if (cmd.isNotEmpty()) {
                                            terminalInput = ""
                                            onRunCommand(cmd)
                                        }
                                    },
                                    enabled = canRun,
                                    shape = RoundedCornerShape(14.dp),
                                    color = sendBg,
                                    borderColor = if (canRun) colors.primary else colors.border,
                                    pressedScale = 0.92f,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("workspace_terminal_run_button"),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.Send,
                                            contentDescription = "Jalankan Perintah",
                                            tint = if (canRun) colors.primaryForeground else colors.mutedForeground,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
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

                            // Environment Telemetry Card
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = colors.card,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    StudioGradientHairline(accent = colors.emerald, alpha = 0.55f)
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                PulsingStatusDot(
                                                    color = if (hasVmActive) colors.emerald else colors.primary,
                                                    active = hasVmActive,
                                                    size = 7.dp,
                                                )
                                                Text(
                                                    text = "Environment Telemetry",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.foreground,
                                                )
                                            }
                                            Text(
                                                text = "${workspace.files.size} file • $totalLines ln",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                color = colors.mutedForeground,
                                            )
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            WorkspaceTelemetryTile(
                                                label = "Project ID",
                                                value = workspace.projectId ?: "local-sandbox",
                                                accent = colors.foreground,
                                                modifier = Modifier.weight(1f),
                                            )
                                            WorkspaceTelemetryTile(
                                                label = "Entry File",
                                                value = workspace.entryPath.ifBlank { "-" },
                                                accent = colors.primary,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            WorkspaceTelemetryTile(
                                                label = "Daytona Sandbox",
                                                value = workspace.daytonaSandboxId ?: "Belum terhubung",
                                                accent = if (hasVmActive) colors.emerald else colors.mutedForeground,
                                                modifier = Modifier.weight(1f),
                                            )
                                            WorkspaceTelemetryTile(
                                                label = "Preview URL",
                                                value = workspace.daytonaPreviewUrl ?: "In-App Sandbox",
                                                accent = if (!workspace.daytonaPreviewUrl.isNullOrBlank()) colors.primary else colors.mutedForeground,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                            }

                            // Daytona Cloud VM Sandbox Manager
                            if (hasDaytonaKey) {
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = colors.card,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        StudioGradientHairline(accent = colors.primary, alpha = 0.55f)
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Icon(Icons.Filled.Cloud, null, tint = colors.primary, modifier = Modifier.size(18.dp))
                                                    Text(
                                                        text = "Daytona Cloud VM Manager",
                                                        style = MaterialTheme.typography.titleSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.foreground,
                                                    )
                                                }
                                                StudioInteractiveSurface(
                                                    onClick = {
                                                        if (!loadingSandboxes) {
                                                            scope.launch {
                                                                loadingSandboxes = true
                                                                sandboxes = runCatching { onListSandboxes() }.getOrDefault(emptyList())
                                                                sandboxesLoadedOnce = true
                                                                loadingSandboxes = false
                                                            }
                                                        }
                                                    },
                                                    shape = RoundedCornerShape(9.dp),
                                                    color = colors.primary.copy(alpha = 0.14f),
                                                    borderColor = colors.primary.copy(alpha = 0.4f),
                                                    pressedScale = 0.94f,
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                    ) {
                                                        if (loadingSandboxes) {
                                                            CircularProgressIndicator(
                                                                modifier = Modifier.size(12.dp),
                                                                strokeWidth = 1.8.dp,
                                                                color = colors.primary,
                                                            )
                                                        } else {
                                                            Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(13.dp), tint = colors.primary)
                                                        }
                                                        Text(
                                                            text = if (sandboxesLoadedOnce) "Refresh VM" else "Muat Daftar VM",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = colors.primary,
                                                        )
                                                    }
                                                }
                                            }

                                            if (!sandboxesLoadedOnce && sandboxes.isEmpty()) {
                                                Text(
                                                    text = "Muat daftar sandbox Daytona Anda untuk menghubungkan ulang VM yang sudah ada atau menghapus VM yang tidak terpakai.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.mutedForeground,
                                                )
                                            } else if (sandboxes.isEmpty()) {
                                                Text(
                                                    text = "Tidak ada sandbox aktif di akun Daytona Anda.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.mutedForeground,
                                                )
                                            } else {
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    sandboxes.forEach { sb ->
                                                        val isCurrent = sb.id == workspace.daytonaSandboxId
                                                        val isRunning = sb.state.equals("started", ignoreCase = true) || sb.state.equals("running", ignoreCase = true)
                                                        Surface(
                                                            shape = RoundedCornerShape(12.dp),
                                                            color = colors.background.copy(alpha = 0.75f),
                                                            border = BorderStroke(
                                                                1.dp,
                                                                if (isCurrent) colors.emerald.copy(alpha = 0.55f) else colors.border,
                                                            ),
                                                            modifier = Modifier.fillMaxWidth(),
                                                        ) {
                                                            Row(
                                                                modifier = Modifier
                                                                    .fillMaxWidth()
                                                                    .padding(10.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                            ) {
                                                                PulsingStatusDot(
                                                                    color = if (isRunning) colors.emerald else colors.amber,
                                                                    active = isRunning,
                                                                    size = 7.dp,
                                                                )
                                                                Column(
                                                                    modifier = Modifier.weight(1f),
                                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                                ) {
                                                                    Text(
                                                                        text = sb.id,
                                                                        fontFamily = JetBrainsMonoFontFamily,
                                                                        fontSize = 11.sp,
                                                                        fontWeight = FontWeight.SemiBold,
                                                                        color = if (isCurrent) colors.emerald else colors.foreground,
                                                                        maxLines = 1,
                                                                        overflow = TextOverflow.Ellipsis,
                                                                    )
                                                                    val spec = listOfNotNull(
                                                                        sb.state.uppercase(),
                                                                        sb.cpu?.let { "${it} vCPU" },
                                                                        sb.memory?.let { "${it} GB" },
                                                                    ).joinToString(" • ")
                                                                    Text(
                                                                        text = spec,
                                                                        fontFamily = JetBrainsMonoFontFamily,
                                                                        fontSize = 10.sp,
                                                                        color = colors.mutedForeground,
                                                                    )
                                                                }
                                                                if (!isCurrent) {
                                                                    StudioInteractiveSurface(
                                                                        onClick = { onAttachSandbox(sb.id, selectedPort) },
                                                                        shape = RoundedCornerShape(8.dp),
                                                                        color = colors.primary.copy(alpha = 0.14f),
                                                                        borderColor = colors.primary.copy(alpha = 0.4f),
                                                                        pressedScale = 0.94f,
                                                                    ) {
                                                                        Text(
                                                                            text = "Hubungkan",
                                                                            style = MaterialTheme.typography.labelSmall,
                                                                            fontWeight = FontWeight.SemiBold,
                                                                            color = colors.primary,
                                                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                                                        )
                                                                    }
                                                                } else {
                                                                    Surface(
                                                                        shape = RoundedCornerShape(8.dp),
                                                                        color = colors.emerald.copy(alpha = 0.14f),
                                                                    ) {
                                                                        Text(
                                                                            text = "Terhubung",
                                                                            style = MaterialTheme.typography.labelSmall,
                                                                            fontWeight = FontWeight.SemiBold,
                                                                            color = colors.emerald,
                                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                                        )
                                                                    }
                                                                }
                                                                StudioInteractiveSurface(
                                                                    onClick = {
                                                                        scope.launch {
                                                                            if (onDeleteSandbox(sb.id)) {
                                                                                sandboxes = sandboxes.filterNot { it.id == sb.id }
                                                                            }
                                                                        }
                                                                    },
                                                                    shape = RoundedCornerShape(8.dp),
                                                                    color = colors.destructive.copy(alpha = 0.12f),
                                                                    borderColor = colors.destructive.copy(alpha = 0.35f),
                                                                    pressedScale = 0.92f,
                                                                    modifier = Modifier.size(30.dp),
                                                                ) {
                                                                    Box(contentAlignment = Alignment.Center) {
                                                                        Icon(
                                                                            Icons.Filled.DeleteOutline,
                                                                            contentDescription = "Hapus Sandbox",
                                                                            tint = colors.destructive,
                                                                            modifier = Modifier.size(15.dp),
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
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
}

@Composable
private fun WorkspaceTelemetryTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.background.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, colors.border),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = colors.mutedForeground,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = accent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun fileExtensionDotColor(
    path: String,
    colors: com.adamstudio.workspace.ui.theme.StudioColors,
): Color {
    val lower = path.lowercase()
    return when {
        lower.endsWith(".tsx") || lower.endsWith(".ts") || lower.endsWith(".jsx") || lower.endsWith(".js") -> colors.primary
        lower.endsWith(".html") || lower.endsWith(".css") || lower.endsWith(".scss") -> colors.emerald
        lower.endsWith(".json") || lower.endsWith(".md") || lower.endsWith(".yml") -> colors.amber
        else -> colors.mutedForeground
    }
}
