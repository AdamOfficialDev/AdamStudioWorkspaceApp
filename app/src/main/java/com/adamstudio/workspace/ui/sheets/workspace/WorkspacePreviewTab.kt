package com.adamstudio.workspace.ui.sheets.workspace

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdsClick
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.data.remote.listRemotionAudioTracks
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.sheets.dispatchArtifactBridgeMessage
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay
import android.content.Context
import okhttp3.Cache
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WorkspacePreviewTab(
    workspace: VirtualWorkspace,
    daytonaBusy: Boolean,
    hasDaytonaKey: Boolean,
    selectedPort: Int,
    isTabVisible: Boolean = true,
    onSelectPort: (Int) -> Unit,
    onDeployPreview: (Int) -> Unit,
    onDeployPreviewMode: (Int, Boolean) -> Unit = { port, _ -> onDeployPreview(port) },
    onRenderRemotionMp4: () -> Unit = {},
    onOpenRenderedMedia: (com.adamstudio.workspace.data.model.RemotionRenderArtifact) -> Unit = {},
    onFetchDevLogsAndOpenTerminal: () -> Unit,
    onOpenVmTab: () -> Unit,
    onOpenDaytonaSettings: () -> Unit = {},
    onCloseSheet: () -> Unit,
    onFixWithAi: (String, String) -> Unit,
    onAttachVisualTarget: (VisualTarget) -> Unit = {},
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val previewHttpClient = remember(context.applicationContext) {
        getDaytonaPreviewHttpClient(context.applicationContext)
    }
    val uriHandler = LocalUriHandler.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var preferBundlePreview by remember(workspace.projectId) { mutableStateOf(true) }
    var showPortMenu by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IdeViewport.FULL) }
    var inspectorEnabled by remember(workspace.projectId) { mutableStateOf(false) }
    var previewWebViewRef by remember { mutableStateOf<WebView?>(null) }
    var buildError by remember(workspace.updatedAt) { mutableStateOf(workspace.lastBuildError) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var showSandboxConsole by remember { mutableStateOf(false) }
    var consoleFilter by remember { mutableStateOf("all") } // all | error | warn
    val sandboxLogs = remember(workspace.projectId) { mutableStateListOf<WorkspaceConsoleEntry>() }
    val consoleListState = rememberLazyListState()
    var copiedPreviewUrl by remember { mutableStateOf(false) }
    val latestInspectorEnabled by rememberUpdatedState(inspectorEnabled)
    val latestOnAttachVisualTarget by rememberUpdatedState(onAttachVisualTarget)

    LaunchedEffect(isTabVisible) {
        if (!isTabVisible && inspectorEnabled) {
            inspectorEnabled = false
        }
    }
    LaunchedEffect(inspectorEnabled, previewWebViewRef) {
        val wv = previewWebViewRef ?: return@LaunchedEffect
        val flag = if (inspectorEnabled) "true" else "false"
        wv.evaluateJavascript(
            "$WORKSPACE_INSPECTOR_BOOTSTRAP_JS\nwindow.__setAdamInspector && window.__setAdamInspector($flag);",
            null,
        )
    }

    LaunchedEffect(copiedPreviewUrl) {
        if (copiedPreviewUrl) {
            delay(1800)
            copiedPreviewUrl = false
        }
    }

    val cloudUrlWithToken = remember(workspace.daytonaPreviewUrl, workspace.daytonaPreviewToken, workspace.deployNonce, reloadNonce) {
        val base = workspace.daytonaPreviewUrl ?: return@remember null
        val token = workspace.daytonaPreviewToken
        if (token.isNullOrBlank()) {
            base
        } else {
            val sep = if (base.contains('?')) '&' else '?'
            "${base}${sep}token=${URLEncoder.encode(token, "UTF-8")}"
        }
    }
    val localPreviewHtml = remember(workspace.files, reloadNonce) {
        buildLocalStaticPreviewHtml(workspace.files)
    }
    val isBundledSpaProject = remember(workspace.files) {
        workspace.files.keys.any { p ->
            p.endsWith(".tsx", ignoreCase = true) ||
                p.endsWith(".ts", ignoreCase = true) ||
                p.endsWith(".jsx", ignoreCase = true)
        }
    }
    val isRemotionProject = remember(workspace.files, workspace.vmFileTree) {
        hasRemotionProjectManifest(workspace.files, workspace.vmFileTree)
    }
    val remotionAudioCount = remember(workspace.files) {
        listRemotionAudioTracks(workspace.files).size
    }
    val canUseLocalPreview = cloudUrlWithToken == null && localPreviewHtml != null
    var useLocalPreview by remember(workspace.projectId) { mutableStateOf(false) }
    var desktopContainerWidthDp by remember { mutableFloatStateOf(400f) }

    LaunchedEffect(viewport, desktopContainerWidthDp, previewWebViewRef) {
        val wv = previewWebViewRef ?: return@LaunchedEffect
        wv.evaluateJavascript(buildViewportScaleJs(viewport, desktopContainerWidthDp), null)
    }

    val sandboxErrorCount = sandboxLogs.count { it.level == "error" }
    val filteredConsoleLogs = remember(sandboxLogs.size, consoleFilter) {
        when (consoleFilter) {
            "error" -> sandboxLogs.filter { it.level == "error" }
            "warn" -> sandboxLogs.filter { it.level == "warn" || it.level == "error" }
            else -> sandboxLogs.toList()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        WorkspacePreviewControlsBar(
            workspace = workspace,
            hasDaytonaKey = hasDaytonaKey,
            daytonaBusy = daytonaBusy,
            selectedPort = selectedPort,
            showPortMenu = showPortMenu,
            viewport = viewport,
            showSandboxConsole = showSandboxConsole,
            sandboxErrorCount = sandboxErrorCount,
            sandboxLogsCount = sandboxLogs.size,
            onShowPortMenuChange = { showPortMenu = it },
            onSelectPort = onSelectPort,
            preferBundlePreview = preferBundlePreview,
            onTogglePreferBundle = { preferBundlePreview = it },
            onDeployPreview = onDeployPreview,
            onDeployPreviewWithMode = onDeployPreviewMode,
            isRemotionProject = isRemotionProject,
            remotionAudioCount = remotionAudioCount,
            onRenderRemotionMp4 = onRenderRemotionMp4,
            onSelectViewport = { viewport = it },
            inspectorEnabled = inspectorEnabled,
            onToggleInspector = { inspectorEnabled = !inspectorEnabled },
            canUseLocalPreview = canUseLocalPreview,
            localPreviewActive = useLocalPreview && canUseLocalPreview,
            onToggleLocalPreview = {
                val next = !useLocalPreview
                useLocalPreview = next
                if (!next) inspectorEnabled = false
            },
            onToggleSandboxConsole = { showSandboxConsole = !showSandboxConsole },
            onReload = {
                buildError = null
                reloadNonce += 1
            },
        )

        if (inspectorEnabled && (cloudUrlWithToken != null || (canUseLocalPreview && useLocalPreview))) {
            Surface(
                color = colors.primary.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.AdsClick, null, tint = colors.primary, modifier = Modifier.size(15.dp))
                    Text(
                        text = "Mode Target Aktif — ketuk elemen mana saja pada preview untuk ditandai ke chat AI.",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.foreground,
                        modifier = Modifier.weight(1f),
                    )
                    StudioInteractiveSurface(
                        onClick = { inspectorEnabled = false },
                        shape = RoundedCornerShape(7.dp),
                        color = colors.secondary,
                        borderColor = colors.border,
                    ) {
                        Text(
                            text = "Batal",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.foreground,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        WorkspaceCloudUrlBar(
            visible = true,
            displayUrl = workspace.daytonaPreviewUrl.orEmpty(),
            cloudUrlWithToken = cloudUrlWithToken,
            copiedPreviewUrl = copiedPreviewUrl,
            context = context,
            uriHandler = uriHandler,
            onCopiedUrl = { copiedPreviewUrl = true },
            onOpenVmTab = onOpenVmTab,
            hostingMode = workspace.hostingMode,
            hostingAlwaysOn = workspace.hostingAlwaysOn,
            hostingTunnelUrl = workspace.hostingTunnelUrl,
        )

        val latestRenderArtifact = workspace.latestRemotionRender
        if (isRemotionProject && latestRenderArtifact != null) {
            Surface(
                color = colors.emerald.copy(alpha = 0.11f),
                border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.MovieCreation, null, tint = colors.emerald, modifier = Modifier.size(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Hasil Render: ${latestRenderArtifact.fileName}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${latestRenderArtifact.compositionId} • ${StudioFormatUtils.formatBytes(latestRenderArtifact.sizeBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = colors.emerald,
                        )
                    }
                    StudioInteractiveSurface(
                        onClick = { onOpenRenderedMedia(latestRenderArtifact) },
                        shape = RoundedCornerShape(8.dp),
                        color = colors.emerald.copy(alpha = 0.2f),
                        borderColor = colors.emerald.copy(alpha = 0.55f),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("workspace_preview_open_rendered_video"),
                    ) {
                        Text(
                            text = "Putar & Unduh",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.emerald,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        WorkspaceBuildErrorBanner(
            buildError = buildError,
            planTitle = workspace.plan?.title,
            onCloseSheet = onCloseSheet,
            onFixWithAi = onFixWithAi,
        )

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.background)
                .padding(if (viewport == IdeViewport.FULL) 0.dp else 12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            desktopContainerWidthDp = maxWidth.value
            val targetWidth = when (viewport) {
                IdeViewport.FULL -> maxWidth
                IdeViewport.DESKTOP -> maxWidth
                IdeViewport.TABLET -> minOf(maxWidth, 768.dp)
                IdeViewport.MOBILE -> minOf(maxWidth, 360.dp)
            }
            val animatedWidth by animateDpAsState(
                targetValue = targetWidth,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "workspace_vp_width",
            )
            val frameShape = if (viewport == IdeViewport.FULL) RoundedCornerShape(0.dp) else RoundedCornerShape(22.dp)
            val showLocalFallbackWebView = canUseLocalPreview && useLocalPreview

            if (cloudUrlWithToken == null && !showLocalFallbackWebView) {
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
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = colors.cardElevated,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = (if (hasDaytonaKey) colors.primary else colors.amber).copy(alpha = 0.14f),
                                    modifier = Modifier.size(52.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (hasDaytonaKey) Icons.Filled.Cloud else Icons.Filled.Key,
                                            contentDescription = null,
                                            tint = if (hasDaytonaKey) colors.primary else colors.amber,
                                            modifier = Modifier.size(26.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = if (hasDaytonaKey) {
                                        "Daytona VM Preview Belum Aktif"
                                    } else {
                                        "Preview Eksklusif Daytona VM"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = when {
                                        !hasDaytonaKey -> "Mode Emergent E1 berjalan penuh di Daytona Cloud Virtual Machine. Tambahkan DAYTONA_API_KEY di Settings > Koneksi untuk mengaktifkan Live Preview."
                                        workspace.files.isEmpty() -> "Buat atau scaffold proyek terlebih dahulu, lalu jalankan di Daytona Cloud VM untuk melihat Live Preview port :$selectedPort."
                                        else -> "Jalankan dev/production server di Daytona Cloud VM untuk membuka Live Preview pada port :$selectedPort."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.mutedForeground,
                                    textAlign = TextAlign.Center,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (!hasDaytonaKey) {
                                        StudioInteractiveSurface(
                                            onClick = onOpenDaytonaSettings,
                                            shape = RoundedCornerShape(10.dp),
                                            color = colors.primary,
                                            borderColor = colors.primary,
                                            pressedScale = 0.95f,
                                            modifier = Modifier.testTag("workspace_setup_daytona_button"),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Icon(Icons.Filled.Key, null, modifier = Modifier.size(15.dp), tint = colors.primaryForeground)
                                                Text(
                                                    text = "Atur DAYTONA_API_KEY",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primaryForeground,
                                                )
                                            }
                                        }
                                    } else {
                                        StudioInteractiveSurface(
                                            onClick = { onDeployPreviewMode(selectedPort, preferBundlePreview) },
                                            enabled = !daytonaBusy && workspace.files.isNotEmpty(),
                                            shape = RoundedCornerShape(10.dp),
                                            color = colors.primary,
                                            borderColor = colors.primary,
                                            pressedScale = 0.95f,
                                            modifier = Modifier.testTag("workspace_run_daytona_empty_cta"),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(15.dp), tint = colors.primaryForeground)
                                                Text(
                                                    text = "Run in Daytona",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primaryForeground,
                                                )
                                            }
                                        }
                                        StudioInteractiveSurface(
                                            onClick = onOpenVmTab,
                                            shape = RoundedCornerShape(10.dp),
                                            color = colors.secondary,
                                            borderColor = colors.border,
                                            pressedScale = 0.95f,
                                        ) {
                                            Text(
                                                text = "Kelola Cloud VM",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = colors.foreground,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                            )
                                        }
                                    }
                                }
                                if (hasDaytonaKey && isRemotionProject && workspace.files.isNotEmpty()) {
                                    StudioInteractiveSurface(
                                        onClick = onRenderRemotionMp4,
                                        enabled = !daytonaBusy,
                                        shape = RoundedCornerShape(10.dp),
                                        color = colors.violet.copy(alpha = 0.16f),
                                        borderColor = colors.violet.copy(alpha = 0.5f),
                                        pressedScale = 0.95f,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("workspace_render_mp4_empty_cta"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(Icons.Filled.MovieCreation, null, modifier = Modifier.size(15.dp), tint = colors.violet)
                                            Text(
                                                text = "Render MP4 (Remotion CLI)",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.violet,
                                            )
                                        }
                                    }
                                }
                                if (canUseLocalPreview) {
                                    StudioInteractiveSurface(
                                        onClick = { useLocalPreview = true },
                                        shape = RoundedCornerShape(10.dp),
                                        color = colors.emerald.copy(alpha = 0.14f),
                                        borderColor = colors.emerald.copy(alpha = 0.45f),
                                        pressedScale = 0.95f,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("workspace_local_preview_button"),
                                    ) {
                                        Text(
                                            text = if (isBundledSpaProject) "Preview Lokal (Shell HTML)" else "Preview Lokal (Offline)",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.emerald,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val isLocalMode = cloudUrlWithToken == null && showLocalFallbackWebView
                val targetTag = if (isLocalMode) {
                    "local:${workspace.projectId}:${workspace.updatedAt}:$reloadNonce"
                } else {
                    "url:$cloudUrlWithToken:${workspace.deployNonce}:$reloadNonce"
                }
                var previewLoadError by remember(targetTag) { mutableStateOf<String?>(null) }
                var isWebViewLoading by remember(targetTag) { mutableStateOf(true) }
                var webViewProgress by remember(targetTag) { mutableIntStateOf(0) }
                LaunchedEffect(targetTag, isWebViewLoading) {
                    if (isWebViewLoading && !isLocalMode) {
                        delay(18_000)
                        if (isWebViewLoading) {
                            isWebViewLoading = false
                            if (webViewProgress <= 20 && previewLoadError == null) {
                                previewLoadError = "Preview VM lambat merespons atau port :$selectedPort belum siap. Coba Muat Ulang, cek Logs, atau Redeploy."
                            }
                        }
                    }
                }
                val previewHeaders = remember(workspace.daytonaPreviewToken) {
                    buildMap {
                        put("x-daytona-skip-preview-warning", "true")
                        workspace.daytonaPreviewToken?.takeIf { it.isNotBlank() }?.let {
                            put("x-daytona-preview-token", it)
                        }
                    }
                }
                val latestPreviewHeaders by rememberUpdatedState(previewHeaders)
                val latestSelectedPort by rememberUpdatedState(selectedPort)
                val latestViewport by rememberUpdatedState(viewport)
                val latestDesktopContainerWidthDp by rememberUpdatedState(desktopContainerWidthDp)
                val latestIsLocalMode by rememberUpdatedState(isLocalMode)
                val allowedCloudHost = remember(cloudUrlWithToken) {
                    runCatching { Uri.parse(cloudUrlWithToken).host?.lowercase() }.getOrNull()
                }
                val latestAllowedCloudHost by rememberUpdatedState(allowedCloudHost)
                val allowedBridgeOrigin = remember(isLocalMode, cloudUrlWithToken) {
                    if (isLocalMode) {
                        "https://adam-local.invalid"
                    } else {
                        runCatching {
                            val parsed = Uri.parse(cloudUrlWithToken)
                            val scheme = parsed.scheme?.lowercase()
                            val host = parsed.host?.lowercase()
                            val port = parsed.port
                            if (!scheme.isNullOrBlank() && !host.isNullOrBlank()) {
                                if (port > 0) "$scheme://$host:$port" else "$scheme://$host"
                            } else {
                                null
                            }
                        }.getOrNull()
                    }
                }
                val latestAllowedBridgeOrigin by rememberUpdatedState(allowedBridgeOrigin)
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
                                    text = if (isLocalMode) "LOCAL OFFLINE" else "DAYTONA",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.sp,
                                    color = if (isLocalMode) colors.emerald else colors.primary,
                                )
                            }
                            HorizontalDivider(color = colors.border)
                        }
                        if (isLocalMode && isBundledSpaProject) {
                            Surface(
                                color = colors.amber.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text(
                                    text = "Mode Offline HTML Shell — proyek React/Vite/TypeScript membutuhkan Daytona VM untuk kompilasi modul penuh.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.foreground,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                )
                            }
                        }
                        if (previewLoadError != null) {
                            Surface(
                                color = colors.amber.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.38f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Filled.Error, null, tint = colors.amber, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = previewLoadError.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.foreground,
                                        modifier = Modifier.weight(1f),
                                    )
                                    StudioInteractiveSurface(
                                        onClick = onFetchDevLogsAndOpenTerminal,
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.secondary,
                                        borderColor = colors.border,
                                    ) {
                                        Text(
                                            text = "Logs",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.foreground,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                    StudioInteractiveSurface(
                                        onClick = {
                                            previewLoadError = null
                                            reloadNonce += 1
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.primary.copy(alpha = 0.14f),
                                        borderColor = colors.primary.copy(alpha = 0.4f),
                                    ) {
                                        Text(
                                            text = "Muat Ulang",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.primary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                        if (isWebViewLoading) {
                            LinearProgressIndicator(
                                progress = { (webViewProgress / 100f).coerceIn(0.05f, 1f) },
                                color = colors.primary,
                                trackColor = colors.border.copy(alpha = 0.35f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.5.dp),
                            )
                        }
                        key(allowedBridgeOrigin) {
                            AndroidView(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                onRelease = { wv ->
                                    if (previewWebViewRef === wv) previewWebViewRef = null
                                    runCatching { wv.destroy() }
                                },
                                factory = { ctx ->
                                WebView(ctx).apply {
                                    val wv = this
                                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                    CookieManager.getInstance().apply {
                                        setAcceptCookie(true)
                                        setAcceptThirdPartyCookies(wv, true)
                                    }
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.javaScriptCanOpenWindowsAutomatically = true
                                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    @Suppress("DEPRECATION")
                                    run {
                                        settings.databaseEnabled = true
                                        settings.allowFileAccessFromFileURLs = false
                                        settings.allowUniversalAccessFromFileURLs = false
                                    }
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    settings.useWideViewPort = true
                                    settings.loadWithOverviewMode = true
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            mainHandler.post {
                                                webViewProgress = newProgress
                                                if (newProgress >= 100) {
                                                    isWebViewLoading = false
                                                }
                                            }
                                        }

                                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                            val msg = consoleMessage?.message()?.trim().orEmpty()
                                            if (msg.isNotBlank()) {
                                                val level = when (consoleMessage?.messageLevel()) {
                                                    ConsoleMessage.MessageLevel.ERROR -> "error"
                                                    ConsoleMessage.MessageLevel.WARNING -> "warn"
                                                    else -> "log"
                                                }
                                                mainHandler.post {
                                                    if (sandboxLogs.size >= 200) sandboxLogs.removeAt(0)
                                                    sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), level, msg))
                                                }
                                            }
                                            return super.onConsoleMessage(consoleMessage)
                                        }
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun onPageStarted(
                                            view: WebView?,
                                            url: String?,
                                            favicon: android.graphics.Bitmap?,
                                        ) {
                                            mainHandler.post { isWebViewLoading = true }
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            mainHandler.post {
                                                isWebViewLoading = false
                                                webViewProgress = 100
                                                val flag = if (latestInspectorEnabled) "true" else "false"
                                                val vpJs = buildViewportScaleJs(latestViewport, latestDesktopContainerWidthDp)
                                                view?.evaluateJavascript(
                                                    "$WORKSPACE_INSPECTOR_BOOTSTRAP_JS\nwindow.__setAdamInspector && window.__setAdamInspector($flag);\n$vpJs",
                                                    null,
                                                )
                                            }
                                        }

                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                        ): Boolean {
                                            val reqUri = request?.url ?: return true
                                            val scheme = reqUri.scheme?.lowercase().orEmpty()
                                            if (scheme in setOf("file", "content", "javascript", "intent", "vbscript", "data")) {
                                                return true
                                            }
                                            if (reqUri.toString() == "about:blank") return false
                                            val host = reqUri.host?.lowercase().orEmpty()
                                            if (latestIsLocalMode) {
                                                return !(scheme == "https" && host == "adam-local.invalid")
                                            }
                                            val allowedHost = latestAllowedCloudHost
                                            val isLocalHttp = scheme == "http" && (host == "localhost" || host == "127.0.0.1" || (allowedHost != null && host == allowedHost))
                                            val isAllowedHttps = scheme == "https" && allowedHost != null && host == allowedHost
                                            return !(isLocalHttp || isAllowedHttps)
                                        }

                                        override fun onRenderProcessGone(
                                            view: WebView?,
                                            detail: RenderProcessGoneDetail?,
                                        ): Boolean {
                                            val crashed = detail?.didCrash() == true
                                            val msg = if (crashed) {
                                                "WebView render process crashed; preview dihentikan dengan aman."
                                            } else {
                                                "WebView render process dihentikan sistem (hemat memori); tekan Reload."
                                            }
                                            mainHandler.post {
                                                isWebViewLoading = false
                                                if (sandboxLogs.size >= 200) sandboxLogs.removeAt(0)
                                                sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), "error", msg))
                                            }
                                            runCatching { view?.destroy() }
                                            return true
                                        }

                                        override fun shouldInterceptRequest(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                        ): WebResourceResponse? {
                                            val req = request ?: return null
                                            if (!req.method.equals("GET", ignoreCase = true)) return null
                                            val reqUrl = req.url?.toString().orEmpty()
                                            val scheme = req.url?.scheme?.lowercase().orEmpty()
                                            if (scheme != "https" && scheme != "http") return null
                                            val host = req.url?.host?.lowercase().orEmpty()
                                            val allowedHost = latestAllowedCloudHost
                                            if (!shouldAttachPreviewTokenHeader(host, allowedHost, latestIsLocalMode)) return null
                                            val incomingHeaders = req.requestHeaders.orEmpty()
                                            if (incomingHeaders.keys.any { it.equals("Range", ignoreCase = true) }) return null

                                            return runCatching {
                                                var currentUrl = reqUrl
                                                var redirectsFollowed = 0
                                                var response: Response
                                                while (true) {
                                                    val reqBuilder = Request.Builder().url(currentUrl).get()
                                                    for ((k, v) in incomingHeaders) {
                                                        val lower = k.lowercase()
                                                        if (lower !in setOf("host", "connection", "content-length", "accept-encoding")) {
                                                            reqBuilder.header(k, v)
                                                        }
                                                    }
                                                    for ((k, v) in latestPreviewHeaders) {
                                                        reqBuilder.header(k, v)
                                                    }
                                                    val cookieHeader = runCatching { CookieManager.getInstance().getCookie(currentUrl) }.getOrNull()
                                                    if (!cookieHeader.isNullOrBlank() && incomingHeaders.keys.none { it.equals("Cookie", ignoreCase = true) }) {
                                                        reqBuilder.header("Cookie", cookieHeader)
                                                    }

                                                    response = previewHttpClient.newCall(reqBuilder.build()).execute()
                                                    val setCookies = response.headers("Set-Cookie")
                                                    if (setCookies.isNotEmpty()) {
                                                        runCatching {
                                                            val cm = CookieManager.getInstance()
                                                            setCookies.forEach { sc -> cm.setCookie(currentUrl, sc) }
                                                            cm.flush()
                                                        }
                                                    }

                                                    if (response.isRedirect && redirectsFollowed < 5) {
                                                        val location = response.header("Location")?.trim().orEmpty()
                                                        val currentHttpUrl = currentUrl.toHttpUrlOrNull()
                                                        val nextHttpUrl = if (location.isNotEmpty()) currentHttpUrl?.resolve(location) else null
                                                        val schemeSafe = nextHttpUrl != null && (
                                                            nextHttpUrl.scheme.equals("https", ignoreCase = true) ||
                                                                nextHttpUrl.scheme.equals(currentHttpUrl?.scheme, ignoreCase = true)
                                                            )
                                                        if (nextHttpUrl != null &&
                                                            schemeSafe &&
                                                            shouldAttachPreviewTokenHeader(nextHttpUrl.host, allowedHost, latestIsLocalMode)
                                                        ) {
                                                            response.close()
                                                            currentUrl = nextHttpUrl.toString()
                                                            redirectsFollowed += 1
                                                            continue
                                                        }
                                                    }
                                                    break
                                                }

                                                val rawCt = response.header("Content-Type").orEmpty()
                                                var mimeType = rawCt.substringBefore(';').trim()
                                                if (mimeType.isBlank()) {
                                                    val pathLower = req.url?.path?.lowercase().orEmpty()
                                                    mimeType = when {
                                                        pathLower.endsWith(".js") || pathLower.endsWith(".mjs") || pathLower.endsWith(".ts") || pathLower.endsWith(".tsx") || pathLower.endsWith(".jsx") -> "application/javascript"
                                                        pathLower.endsWith(".css") -> "text/css"
                                                        pathLower.endsWith(".svg") -> "image/svg+xml"
                                                        pathLower.endsWith(".json") -> "application/json"
                                                        pathLower.endsWith(".html") -> "text/html"
                                                        else -> "application/octet-stream"
                                                    }
                                                }
                                                val charset = Regex("""charset=([^\s;]+)""", RegexOption.IGNORE_CASE)
                                                    .find(rawCt)?.groupValues?.getOrNull(1)?.trim()?.trim('"') ?: "utf-8"

                                                val respHeaders = LinkedHashMap<String, String>()
                                                for (i in 0 until response.headers.size) {
                                                    val name = response.headers.name(i)
                                                    val lower = name.lowercase()
                                                    if (lower !in setOf("content-encoding", "content-length", "transfer-encoding")) {
                                                        respHeaders[name] = response.headers.value(i)
                                                    }
                                                }

                                                val code = response.code
                                                val reason = response.message.ifBlank { daytonaHttpReasonPhrase(code) }
                                                if (code == 204 || code == 304) {
                                                    response.close()
                                                    WebResourceResponse(mimeType, charset, code, reason, respHeaders, ByteArrayInputStream(ByteArray(0)))
                                                } else {
                                                    val bodyStream = response.body?.byteStream()
                                                    if (bodyStream == null) {
                                                        response.close()
                                                        WebResourceResponse(mimeType, charset, code, reason, respHeaders, ByteArrayInputStream(ByteArray(0)))
                                                    } else {
                                                        WebResourceResponse(mimeType, charset, code, reason, respHeaders, ResponseClosingInputStream(bodyStream, response))
                                                    }
                                                }
                                            }.getOrNull()
                                        }

                                        override fun onReceivedError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            error: WebResourceError?,
                                        ) {
                                            if (request?.isForMainFrame == true) {
                                                val desc = error?.description?.toString().orEmpty()
                                                mainHandler.post {
                                                    isWebViewLoading = false
                                                    previewLoadError = if (desc.isNotBlank()) {
                                                        "Preview VM belum merespons ($desc). Coba Muat Ulang atau cek Dev Logs."
                                                    } else {
                                                        "Preview VM gagal dimuat. Pastikan dev server berjalan di port $latestSelectedPort."
                                                    }
                                                }
                                            }
                                        }

                                        override fun onReceivedHttpError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            errorResponse: WebResourceResponse?,
                                        ) {
                                            val status = errorResponse?.statusCode ?: 200
                                            if (request?.isForMainFrame == true && status >= 400) {
                                                mainHandler.post {
                                                    isWebViewLoading = false
                                                    previewLoadError = "Server VM mengembalikan HTTP $status. Periksa Dev Logs atau klik Muat Ulang."
                                                }
                                            }
                                        }
                                    }
                                    if (allowedBridgeOrigin != null && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                                        WebViewCompat.addWebMessageListener(
                                            this,
                                            "AdamWorkspaceBridge",
                                            setOf(allowedBridgeOrigin),
                                        ) { _, message, sourceOrigin, isMainFrame, _ ->
                                            if (!isMainFrame) return@addWebMessageListener
                                            if (!sourceOrigin.toString().equals(latestAllowedBridgeOrigin, ignoreCase = true)) {
                                                return@addWebMessageListener
                                            }
                                            if (!latestInspectorEnabled) return@addWebMessageListener
                                            val rawMsg = message.data ?: return@addWebMessageListener
                                            dispatchArtifactBridgeMessage(
                                                raw = rawMsg,
                                                mainHandler = mainHandler,
                                                onConsole = { _, _ -> },
                                                onError = {},
                                                onElementSelected = { vt ->
                                                    if (!latestInspectorEnabled) return@dispatchArtifactBridgeMessage
                                                    inspectorEnabled = false
                                                    latestOnAttachVisualTarget(vt)
                                                },
                                            )
                                        }
                                    }
                                    tag = targetTag
                                    previewWebViewRef = this
                                    if (isLocalMode) {
                                        loadDataWithBaseURL(
                                            "https://adam-local.invalid/",
                                            localPreviewHtml.orEmpty(),
                                            "text/html",
                                            "utf-8",
                                            null,
                                        )
                                    } else {
                                        loadUrl(cloudUrlWithToken.orEmpty(), previewHeaders)
                                    }
                                }
                            },
                            update = { wv ->
                                previewWebViewRef = wv
                                val nextVisibility = if (isTabVisible) android.view.View.VISIBLE else android.view.View.INVISIBLE
                                if (wv.visibility != nextVisibility) {
                                    wv.visibility = nextVisibility
                                }
                                if (wv.tag != targetTag) {
                                    wv.tag = targetTag
                                    previewLoadError = null
                                    isWebViewLoading = true
                                    if (isLocalMode) {
                                        wv.loadDataWithBaseURL(
                                            "https://adam-local.invalid/",
                                            localPreviewHtml.orEmpty(),
                                            "text/html",
                                            "utf-8",
                                            null,
                                        )
                                    } else {
                                        wv.loadUrl(cloudUrlWithToken.orEmpty(), previewHeaders)
                                    }
                                }
                            },
                            )
                        }
                    }
                }
            }
        }

        WorkspaceSandboxConsoleDrawer(
            visible = showSandboxConsole,
            consoleFilter = consoleFilter,
            filteredConsoleLogs = filteredConsoleLogs,
            consoleListState = consoleListState,
            hasDaytonaKey = hasDaytonaKey,
            hasVmActive = !workspace.daytonaSandboxId.isNullOrBlank(),
            onFilterChange = { consoleFilter = it },
            onFetchDevLogsAndOpenTerminal = onFetchDevLogsAndOpenTerminal,
            onClearLogs = { sandboxLogs.clear() },
        )
    }
}

@Volatile
private var cachedDaytonaPreviewHttpClient: OkHttpClient? = null

private fun getDaytonaPreviewHttpClient(context: Context): OkHttpClient {
    cachedDaytonaPreviewHttpClient?.let { return it }
    return synchronized(WorkspacePreviewTabLock) {
        cachedDaytonaPreviewHttpClient ?: OkHttpClient.Builder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 32
                }
            )
            .cache(Cache(File(context.cacheDir, "daytona_preview_http_cache"), 32L * 1024L * 1024L))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
            .also { cachedDaytonaPreviewHttpClient = it }
    }
}

private object WorkspacePreviewTabLock

private val daytonaProxyHostRegex = Regex("""^([a-z0-9-]+\.)+daytonaproxy\d+\.net$""")

internal fun isDaytonaPreviewHost(host: String): Boolean {
    val clean = host.trim().lowercase()
    if (clean.isEmpty() || clean.startsWith(".") || clean.endsWith(".")) return false
    return clean.endsWith(".daytona.works") ||
        clean.endsWith(".daytona.app") ||
        clean.endsWith(".daytona.io") ||
        daytonaProxyHostRegex.matches(clean) ||
        clean == "daytona.works" ||
        clean == "daytona.app"
}

internal fun shouldAttachPreviewTokenHeader(
    requestHost: String,
    allowedHost: String?,
    isLocalMode: Boolean,
): Boolean {
    if (isLocalMode) return false
    val req = requestHost.trim().lowercase()
    val allowed = allowedHost?.trim()?.lowercase().orEmpty()
    return req.isNotEmpty() && allowed.isNotEmpty() && req == allowed
}

private fun daytonaHttpReasonPhrase(code: Int): String = when (code) {
    200 -> "OK"
    201 -> "Created"
    204 -> "No Content"
    301 -> "Moved Permanently"
    302 -> "Found"
    304 -> "Not Modified"
    400 -> "Bad Request"
    401 -> "Unauthorized"
    403 -> "Forbidden"
    404 -> "Not Found"
    500 -> "Internal Server Error"
    502 -> "Bad Gateway"
    503 -> "Service Unavailable"
    504 -> "Gateway Timeout"
    else -> "HTTP $code"
}


internal const val WORKSPACE_INSPECTOR_BOOTSTRAP_JS: String = """
(function() {
  if (window.__adamWorkspaceInspectorInstalled) return;
  window.__adamWorkspaceInspectorInstalled = true;
  window.__adamInspectEnabled = false;
  var boxEl = null;
  var labelEl = null;
  function ensureOverlay() {
    if (boxEl) return;
    boxEl = document.createElement('div');
    boxEl.setAttribute('data-adam-inspector', 'true');
    boxEl.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483646;border:2px solid #3b82f6;background:rgba(59,130,246,0.14);border-radius:6px;display:none;';
    labelEl = document.createElement('div');
    labelEl.setAttribute('data-adam-inspector', 'true');
    labelEl.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483647;background:#3b82f6;color:#fff;font:600 10px/1.2 monospace;padding:3px 6px;border-radius:4px;display:none;';
    document.documentElement.appendChild(boxEl);
    document.documentElement.appendChild(labelEl);
  }
  function hideOverlay() {
    if (boxEl) boxEl.style.display = 'none';
    if (labelEl) labelEl.style.display = 'none';
  }
  function showOverlay(target) {
    ensureOverlay();
    var rect = target.getBoundingClientRect();
    boxEl.style.display = 'block';
    boxEl.style.left = rect.left + 'px';
    boxEl.style.top = rect.top + 'px';
    boxEl.style.width = rect.width + 'px';
    boxEl.style.height = rect.height + 'px';
    labelEl.style.display = 'block';
    labelEl.textContent = buildSelector(target);
    labelEl.style.left = Math.max(4, rect.left) + 'px';
    labelEl.style.top = (rect.top > 24 ? rect.top - 22 : rect.bottom + 4) + 'px';
  }
  function escapeAttr(v) {
    return String(v || '').replace(/["\\]/g, '\\$&').trim().slice(0, 48);
  }
  function formatNode(el) {
    var tag = el.tagName.toLowerCase();
    var testId = el.getAttribute && el.getAttribute('data-testid');
    if (testId) return tag + '[data-testid="' + escapeAttr(testId) + '"]';
    var dataSrc = el.getAttribute && el.getAttribute('data-source');
    if (dataSrc) return tag + '[data-source="' + escapeAttr(dataSrc) + '"]';
    if (el.id) return tag + '#' + el.id;
    var aria = el.getAttribute && el.getAttribute('aria-label');
    if (aria) return tag + '[aria-label="' + escapeAttr(aria) + '"]';
    if (el.className && typeof el.className === 'string') {
      var cls = el.className.trim().split(/\s+/).filter(Boolean).slice(0, 2);
      if (cls.length) return tag + '.' + cls.join('.');
    }
    return tag;
  }
  function buildSelector(el) {
    if (!el || !el.tagName) return 'element';
    var own = formatNode(el);
    if (el.id || (el.getAttribute && (el.getAttribute('data-testid') || el.getAttribute('data-source')))) {
      return own;
    }
    var landmarks = { section: 1, header: 1, nav: 1, main: 1, footer: 1 };
    var p = el.parentElement;
    var depth = 0;
    while (p && p.tagName && depth < 5) {
      var pt = p.tagName.toLowerCase();
      if (p.id) return pt + '#' + p.id + ' ' + own;
      if (landmarks[pt]) return pt + ' ' + own;
      p = p.parentElement;
      depth++;
    }
    return own;
  }
  window.__setAdamInspector = function(enabled) {
    window.__adamInspectEnabled = Boolean(enabled);
    if (!enabled) hideOverlay();
  };
  document.addEventListener('pointermove', function(e) {
    if (!window.__adamInspectEnabled) return;
    var target = e.target;
    if (!target || !target.tagName || (target.getAttribute && target.getAttribute('data-adam-inspector'))) return;
    showOverlay(target);
  }, true);
  document.documentElement.addEventListener('pointerleave', function() {
    if (window.__adamInspectEnabled) hideOverlay();
  });
  document.addEventListener('click', function(e) {
    if (!window.__adamInspectEnabled) return;
    var target = e.target;
    if (!target || (target.getAttribute && target.getAttribute('data-adam-inspector'))) return;
    e.preventDefault();
    e.stopPropagation();
    showOverlay(target);
    setTimeout(function() {
      hideOverlay();
      window.__adamInspectEnabled = false;
    }, 320);
    var text = (target.innerText || target.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 60);
    var htmlSnippet = (target.outerHTML || '').slice(0, 800);
    var msg = JSON.stringify({
      type: 'element-selected',
      payload: {
        tagName: target.tagName ? target.tagName.toLowerCase() : 'element',
        selector: buildSelector(target),
        textSnippet: text,
        outerHtml: htmlSnippet
      }
    });
    try {
      if (window.AdamWorkspaceBridge && typeof window.AdamWorkspaceBridge.postMessage === 'function') {
        window.AdamWorkspaceBridge.postMessage(msg);
      }
    } catch (_) {}
  }, true);
})();
"""

private class ResponseClosingInputStream(
    delegate: InputStream,
    private val response: Response,
) : FilterInputStream(delegate) {
    override fun close() {
        try {
            super.close()
        } finally {
            runCatching { response.close() }
        }
    }
}

internal fun buildViewportScaleJs(viewport: IdeViewport, containerWidthDp: Float): String {
    val targetCssWidth = when (viewport) {
        IdeViewport.DESKTOP -> 1280
        IdeViewport.TABLET -> 768
        else -> null
    }
    if (targetCssWidth != null) {
        val scale = (containerWidthDp / targetCssWidth.toFloat()).coerceIn(0.20f, 1.0f)
        val scaleStr = String.format(java.util.Locale.US, "%.4f", scale)
        return """
            (function() {
              try {
                var meta = document.querySelector('meta[name="viewport"]');
                if (!meta) {
                  meta = document.createElement('meta');
                  meta.name = 'viewport';
                  document.head && document.head.appendChild(meta);
                }
                if (!window.__adamOrigViewport) {
                  window.__adamOrigViewport = meta.getAttribute('content') || 'width=device-width, initial-scale=1.0';
                }
                meta.setAttribute('content', 'width=$targetCssWidth, initial-scale=$scaleStr, maximum-scale=2.0');
              } catch (_) {}
            })();
        """.trimIndent()
    }
    return """
        (function() {
          try {
            if (!window.__adamOrigViewport) return;
            var meta = document.querySelector('meta[name="viewport"]');
            if (meta) {
              meta.setAttribute('content', window.__adamOrigViewport);
            }
          } catch (_) {}
        })();
    """.trimIndent()
}

internal fun buildLocalStaticPreviewHtml(files: Map<String, WorkspaceFile>): String? {
    val indexEntry = files.entries.firstOrNull { (p, _) -> p.equals("index.html", ignoreCase = true) }
        ?: return null
    var html = indexEntry.value.content
    if (html.isBlank()) return null

    fun resolveLocalAsset(rawHref: String): WorkspaceFile? {
        val clean = rawHref.trim()
            .substringBefore('?')
            .substringBefore('#')
            .removePrefix("./")
            .removePrefix("/")
        if (clean.isBlank() || clean.startsWith("http://", true) || clean.startsWith("https://", true) || clean.startsWith("data:", true)) {
            return null
        }
        return files[clean]
            ?: files["public/$clean"]
            ?: files.entries.firstOrNull { (k, _) -> k.equals(clean, ignoreCase = true) || k.equals("public/$clean", ignoreCase = true) }?.value
    }

    val linkCssRegex = Regex("""<link\b([^>]*\bhref\s*=\s*["']([^"']+\.css[^"']*)["'][^>]*)>""", RegexOption.IGNORE_CASE)
    html = linkCssRegex.replace(html) { match ->
        val attrs = match.groupValues[1]
        val href = match.groupValues[2]
        if (!attrs.contains("stylesheet", ignoreCase = true)) {
            match.value
        } else {
            val cssFile = resolveLocalAsset(href)
            if (cssFile != null) "<style>\n${cssFile.content}\n</style>" else match.value
        }
    }

    val scriptSrcRegex = Regex("""<script\b([^>]*\bsrc\s*=\s*["']([^"']+\.(?:js|mjs)[^"']*)["'][^>]*)>\s*</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    html = scriptSrcRegex.replace(html) { match ->
        val src = match.groupValues[2]
        val jsFile = resolveLocalAsset(src)
        if (jsFile != null) {
            val safeJs = jsFile.content.replace("</script", "<\\/script", ignoreCase = true)
            "<script>\n$safeJs\n</script>"
        } else {
            match.value
        }
    }

    val svgRefRegex = Regex("""\b(src|href)\s*=\s*["']([^"']+\.svg(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
    html = svgRefRegex.replace(html) { match ->
        val attr = match.groupValues[1]
        val ref = match.groupValues[2]
        val svgFile = resolveLocalAsset(ref)
        if (svgFile != null) {
            val encoded = URLEncoder.encode(svgFile.content, "UTF-8").replace("+", "%20")
            """$attr="data:image/svg+xml;utf8,$encoded""""
        } else {
            match.value
        }
    }

    val rasterRefRegex = Regex("""\b(src|href|poster)\s*=\s*["']([^"']+\.(?:png|jpe?g|webp|gif|avif)(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
    html = rasterRefRegex.replace(html) { match ->
        val attr = match.groupValues[1]
        val ref = match.groupValues[2]
        val imgFile = resolveLocalAsset(ref)
        val raw = imgFile?.content?.trim().orEmpty()
        if (raw.startsWith("data:image/", ignoreCase = true) && raw.contains(";base64,", ignoreCase = true) && !raw.contains('"')) {
            """$attr="$raw""""
        } else {
            match.value
        }
    }

    return html
}
