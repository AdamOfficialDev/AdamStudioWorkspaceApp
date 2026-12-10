package com.adamstudio.workspace.ui.sheets.workspace

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay
import java.net.URLEncoder

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WorkspacePreviewTab(
    workspace: VirtualWorkspace,
    daytonaBusy: Boolean,
    hasDaytonaKey: Boolean,
    selectedPort: Int,
    onSelectPort: (Int) -> Unit,
    onDeployPreview: (Int) -> Unit,
    onFetchDevLogsAndOpenTerminal: () -> Unit,
    onOpenVmTab: () -> Unit,
    onCloseSheet: () -> Unit,
    onFixWithAi: (String, String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var useCloudVmPreview by remember(workspace.daytonaPreviewUrl) {
        mutableStateOf(!workspace.daytonaPreviewUrl.isNullOrBlank())
    }
    var showPortMenu by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IdeViewport.FULL) }
    var buildError by remember(workspace.updatedAt) { mutableStateOf(workspace.lastBuildError) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var showSandboxConsole by remember { mutableStateOf(false) }
    var consoleFilter by remember { mutableStateOf("all") } // all | error | warn
    val sandboxLogs = remember(workspace.projectId) { mutableStateListOf<WorkspaceConsoleEntry>() }
    val consoleListState = rememberLazyListState()
    var copiedPreviewUrl by remember { mutableStateOf(false) }

    LaunchedEffect(copiedPreviewUrl) {
        if (copiedPreviewUrl) {
            delay(1800)
            copiedPreviewUrl = false
        }
    }

    val compiledHtml = remember(workspace.files, workspace.updatedAt, reloadNonce) {
        WorkspaceEngine.compileWorkspaceToHtml(workspace).first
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
            useCloudVmPreview = useCloudVmPreview,
            hasDaytonaKey = hasDaytonaKey,
            daytonaBusy = daytonaBusy,
            selectedPort = selectedPort,
            showPortMenu = showPortMenu,
            viewport = viewport,
            showSandboxConsole = showSandboxConsole,
            sandboxErrorCount = sandboxErrorCount,
            sandboxLogsCount = sandboxLogs.size,
            onUseCloudVmPreviewChange = { useCloudVmPreview = it },
            onShowPortMenuChange = { showPortMenu = it },
            onSelectPort = onSelectPort,
            onDeployPreview = onDeployPreview,
            onSelectViewport = { viewport = it },
            onToggleSandboxConsole = { showSandboxConsole = !showSandboxConsole },
            onReload = {
                buildError = null
                reloadNonce += 1
            },
        )

        WorkspaceCloudUrlBar(
            visible = useCloudVmPreview,
            displayUrl = workspace.daytonaPreviewUrl.orEmpty(),
            cloudUrlWithToken = cloudUrlWithToken,
            copiedPreviewUrl = copiedPreviewUrl,
            context = context,
            uriHandler = uriHandler,
            onCopiedUrl = { copiedPreviewUrl = true },
            onOpenVmTab = onOpenVmTab,
        )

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
                "url:$cloudUrlWithToken:${workspace.deployNonce}:$reloadNonce"
            } else {
                "html:$compiledHtml"
            }
            var previewLoadError by remember(targetTag) { mutableStateOf<String?>(null) }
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
                    if (previewLoadError != null && useCloudVmPreview) {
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
                    AndroidView(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                @Suppress("DEPRECATION")
                                run {
                                    settings.allowFileAccessFromFileURLs = false
                                    settings.allowUniversalAccessFromFileURLs = false
                                }
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                webChromeClient = WebChromeClient()
                                val allowedCloudHost = cloudUrlWithToken?.let { runCatching { Uri.parse(it).host?.lowercase() }.getOrNull() }
                                webViewClient = object : WebViewClient() {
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
                                        if (host == "adamstudio.local") return false
                                        if (allowedCloudHost != null && host == allowedCloudHost && (scheme == "https" || (scheme == "http" && (host == "localhost" || host == "127.0.0.1")))) {
                                            return false
                                        }
                                        return true
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            val desc = error?.description?.toString().orEmpty()
                                            previewLoadError = if (desc.isNotBlank()) {
                                                "Preview VM belum merespons ($desc). Coba Muat Ulang atau cek Dev Logs."
                                            } else {
                                                "Preview VM gagal dimuat. Pastikan dev server berjalan di port $selectedPort."
                                            }
                                        }
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        errorResponse: WebResourceResponse?,
                                    ) {
                                        if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 200) >= 500) {
                                            previewLoadError = "Server VM mengembalikan HTTP ${errorResponse?.statusCode}. Periksa Dev Logs."
                                        }
                                    }
                                }
                                if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                                    WebViewCompat.addWebMessageListener(
                                        this,
                                        "AdamBridge",
                                        setOf("https://adamstudio.local"),
                                    ) { _, message, sourceOrigin, isMainFrame, _ ->
                                        if (isMainFrame && sourceOrigin.toString() == "https://adamstudio.local") {
                                            val raw = message.data ?: return@addWebMessageListener
                                            dispatchWorkspaceBridgeMessage(
                                                raw = raw,
                                                mainHandler = mainHandler,
                                                onBuildError = { err ->
                                                    buildError = err
                                                    sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), "error", err))
                                                },
                                                onBuildOk = { buildError = null },
                                                onConsole = { lvl, msg ->
                                                    sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), lvl, msg))
                                                },
                                            )
                                        }
                                    }
                                }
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
                                previewLoadError = null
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
