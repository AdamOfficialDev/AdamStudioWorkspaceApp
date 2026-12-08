package com.adamstudio.workspace.ui.sheets

import android.annotation.SuppressLint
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WebAsset
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.components.EmergentPlanCard
import com.adamstudio.workspace.ui.components.IdeCodeEditor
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
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import org.json.JSONObject
import java.net.URLEncoder

private class AdamWorkspaceJsBridge(
    private val mainHandler: Handler,
    private val onBuildError: (String) -> Unit,
    private val onBuildOk: () -> Unit,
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
                }
            }
        }
    }
}

private enum class IdeViewport(val label: String) {
    FULL("Full"),
    TABLET("Tablet"),
    MOBILE("375px"),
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
    onDeployPreview: () -> Unit,
    onStopSandbox: () -> Unit,
    onClearTerminal: () -> Unit,
    onFixWithAi: (String, String) -> Unit,
) {
    BackHandler { onClose() }

    val colors = LocalStudioColors.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var selectedTab by remember { mutableIntStateOf(0) }
    var useCloudVmPreview by remember(workspace.daytonaPreviewUrl) {
        mutableStateOf(!workspace.daytonaPreviewUrl.isNullOrBlank())
    }
    var viewport by remember { mutableStateOf(IdeViewport.FULL) }
    var buildError by remember(workspace.updatedAt) { mutableStateOf(workspace.lastBuildError) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    var showCreateFileDialog by remember { mutableStateOf(false) }
    var newFilePath by remember { mutableStateOf("src/components/Widget.tsx") }
    var terminalInput by remember { mutableStateOf("") }

    val sortedPaths = remember(workspace.files) { workspace.files.keys.sorted() }
    val activePath = remember(workspace.activePath, sortedPaths) {
        if (workspace.activePath.isNotBlank() && workspace.files.containsKey(workspace.activePath)) {
            workspace.activePath
        } else {
            sortedPaths.firstOrNull().orEmpty()
        }
    }
    val activeFile = workspace.files[activePath]
    val hasVmActive = !workspace.daytonaSandboxId.isNullOrBlank()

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
                    StudioGradientHairline(accent = colors.emerald, alpha = 0.65f)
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
                                .size(40.dp)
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
                                    active = hasVmActive,
                                    size = 6.5.dp,
                                )
                                Text(
                                    text = "${workspace.files.size} file",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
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
                                        text = if (hasVmActive) "VM Aktif" else "Android Sandbox",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (hasVmActive) colors.emerald else colors.mutedForeground,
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
                                .size(40.dp)
                                .testTag("workspace_export_zip_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.FolderZip,
                                    contentDescription = "Ekspor ZIP",
                                    tint = colors.foreground,
                                    modifier = Modifier.size(18.dp),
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
                                .size(40.dp)
                                .testTag("workspace_github_push_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.Source,
                                    contentDescription = "Push ke GitHub",
                                    tint = colors.primary,
                                    modifier = Modifier.size(18.dp),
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
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.cardElevated)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                // Runtime switch: Sandbox vs Cloud VM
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
                                } else if (hasDaytonaKey) {
                                    StudioInteractiveSurface(
                                        onClick = onDeployPreview,
                                        shape = RoundedCornerShape(9.dp),
                                        color = colors.primary.copy(alpha = 0.12f),
                                        borderColor = colors.primary.copy(alpha = 0.4f),
                                        pressedScale = 0.94f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(13.dp), tint = colors.primary)
                                            Text(
                                                text = "Run in Daytona",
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
                                val frameShape = if (viewport == IdeViewport.FULL) RoundedCornerShape(0.dp) else RoundedCornerShape(18.dp)

                                val targetTag = if (useCloudVmPreview && cloudUrlWithToken != null) {
                                    "url:$cloudUrlWithToken:$reloadNonce"
                                } else {
                                    "html:$compiledHtml"
                                }
                                Surface(
                                    shape = frameShape,
                                    color = colors.card,
                                    border = if (viewport == IdeViewport.FULL) null else BorderStroke(1.dp, colors.border),
                                    shadowElevation = if (viewport == IdeViewport.FULL) 0.dp else 10.dp,
                                    modifier = Modifier
                                        .width(animatedWidth)
                                        .fillMaxHeight()
                                        .clip(frameShape),
                                ) {
                                    AndroidView(
                                        modifier = Modifier.fillMaxSize(),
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
                                                        onBuildError = { err -> buildError = err },
                                                        onBuildOk = { buildError = null },
                                                    ),
                                                    "AdamBridge",
                                                )
                                                tag = targetTag
                                                if (useCloudVmPreview && cloudUrlWithToken != null) {
                                                    val headers = workspace.daytonaPreviewToken?.takeIf { it.isNotBlank() }?.let {
                                                        mapOf("x-daytona-preview-token" to it)
                                                    } ?: emptyMap()
                                                    loadUrl(cloudUrlWithToken, headers)
                                                } else {
                                                    loadDataWithBaseURL("https://adamstudio.local/", compiledHtml, "text/html", "UTF-8", null)
                                                }
                                            }
                                        },
                                        update = { wv ->
                                            if (wv.tag != targetTag) {
                                                wv.tag = targetTag
                                                if (useCloudVmPreview && cloudUrlWithToken != null) {
                                                    val headers = workspace.daytonaPreviewToken?.takeIf { it.isNotBlank() }?.let {
                                                        mapOf("x-daytona-preview-token" to it)
                                                    } ?: emptyMap()
                                                    wv.loadUrl(cloudUrlWithToken, headers)
                                                } else {
                                                    wv.loadDataWithBaseURL("https://adamstudio.local/", compiledHtml, "text/html", "UTF-8", null)
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    1 -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Horizontal file selector bar + Create action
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

                                sortedPaths.forEach { path ->
                                    val selected = path == activePath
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
                                        }
                                    }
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
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                                text = activeFile.language.uppercase(),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.5.sp,
                                                color = colors.mutedForeground,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    StudioInteractiveSurface(
                                        onClick = { onDeleteFile(activeFile.path) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.destructive.copy(alpha = 0.12f),
                                        borderColor = colors.destructive.copy(alpha = 0.35f),
                                        pressedScale = 0.92f,
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Filled.Delete,
                                                contentDescription = "Hapus file",
                                                tint = colors.destructive,
                                                modifier = Modifier.size(16.dp),
                                            )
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
                                    onClick = onDeployPreview,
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
                                            text = "Deploy :5173",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (!daytonaBusy) colors.primaryForeground else colors.mutedForeground,
                                        )
                                    }
                                }

                                if (hasVmActive) {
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

                                listOf("npm install", "npm run build", "npx tsc --noEmit", "ls -la").forEach { cmd ->
                                    StudioInteractiveSurface(
                                        onClick = { onRunCommand(cmd) },
                                        enabled = !daytonaBusy,
                                        shape = RoundedCornerShape(9.dp),
                                        color = colors.secondary,
                                        borderColor = colors.border,
                                        pressedScale = 0.94f,
                                    ) {
                                        Text(
                                            text = cmd,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 11.sp,
                                            color = if (!daytonaBusy) colors.foreground else colors.mutedForeground,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.5.dp),
                                        )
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

                            AnimatedVisibility(visible = daytonaBusy) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(colors.card),
                                ) {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth(),
                                        color = colors.primary,
                                        trackColor = colors.secondary,
                                    )
                                    if (daytonaCommandLabel.isNotBlank()) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            PulsingStatusDot(color = colors.primary, size = 6.dp)
                                            Text(
                                                text = "Menjalankan: $daytonaCommandLabel",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                color = colors.primary,
                                            )
                                        }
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
                                            text = "Terminal Daytona siap menerima perintah bash.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.mutedForeground,
                                        )
                                    }
                                }
                            } else {
                                LazyColumn(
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
                                                if (!entry.command.isNullOrBlank()) {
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
                                                                text = "$ ${entry.command}",
                                                                fontFamily = JetBrainsMonoFontFamily,
                                                                fontSize = 12.sp,
                                                                color = tint,
                                                                fontWeight = FontWeight.SemiBold,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        }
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
