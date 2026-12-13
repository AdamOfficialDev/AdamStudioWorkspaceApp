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
import androidx.compose.material.icons.filled.Error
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.content.Context
import okhttp3.Cache
import okhttp3.Dispatcher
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
    onFetchDevLogsAndOpenTerminal: () -> Unit,
    onOpenVmTab: () -> Unit,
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

    var useCloudVmPreview by remember(workspace.daytonaPreviewUrl) {
        mutableStateOf(!workspace.daytonaPreviewUrl.isNullOrBlank())
    }
    var preferBundlePreview by remember(workspace.projectId) { mutableStateOf(true) }
    var showPortMenu by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IdeViewport.FULL) }
    var inspectorEnabled by remember(workspace.projectId) { mutableStateOf(false) }
    var previewWebView by remember { mutableStateOf<WebView?>(null) }
    var buildError by remember(workspace.updatedAt) { mutableStateOf(workspace.lastBuildError) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var showSandboxConsole by remember { mutableStateOf(false) }
    var consoleFilter by remember { mutableStateOf("all") } // all | error | warn
    val sandboxLogs = remember(workspace.projectId) { mutableStateListOf<WorkspaceConsoleEntry>() }
    val consoleListState = rememberLazyListState()
    var copiedPreviewUrl by remember { mutableStateOf(false) }

    LaunchedEffect(useCloudVmPreview) {
        if (useCloudVmPreview && inspectorEnabled) {
            inspectorEnabled = false
        }
    }

    LaunchedEffect(inspectorEnabled, previewWebView, useCloudVmPreview) {
        if (!useCloudVmPreview) {
            previewWebView?.evaluateJavascript(
                "window.__setAdamInspector && window.__setAdamInspector($inspectorEnabled);",
                null,
            )
        }
    }

    LaunchedEffect(copiedPreviewUrl) {
        if (copiedPreviewUrl) {
            delay(1800)
            copiedPreviewUrl = false
        }
    }

    val compiledHtml by produceState(
        initialValue = "<html><body style=\"background:#09090b;color:#a1a1aa;font-family:sans-serif;padding:24px;\">Menyusun preview sandbox…</body></html>",
        key1 = workspace.files,
        key2 = workspace.updatedAt,
        key3 = reloadNonce,
    ) {
        value = withContext(Dispatchers.Default) {
            WorkspaceEngine.compileWorkspaceToHtml(workspace).first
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
            preferBundlePreview = preferBundlePreview,
            onTogglePreferBundle = { preferBundlePreview = it },
            onDeployPreview = onDeployPreview,
            onDeployPreviewWithMode = onDeployPreviewMode,
            onSelectViewport = { viewport = it },
            inspectorEnabled = inspectorEnabled,
            onToggleInspector = {
                val next = !inspectorEnabled
                inspectorEnabled = next
                previewWebView?.evaluateJavascript(
                    "window.__setAdamInspector && window.__setAdamInspector($next);",
                    null,
                )
            },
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
            hostingMode = workspace.hostingMode,
            hostingAlwaysOn = workspace.hostingAlwaysOn,
            hostingTunnelUrl = workspace.hostingTunnelUrl,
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
            var isWebViewLoading by remember(targetTag) { mutableStateOf(useCloudVmPreview && cloudUrlWithToken != null) }
            var webViewProgress by remember(targetTag) { mutableIntStateOf(0) }
            LaunchedEffect(targetTag, useCloudVmPreview, isWebViewLoading) {
                if (useCloudVmPreview && cloudUrlWithToken != null && isWebViewLoading) {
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
            val latestUseCloudVm by rememberUpdatedState(useCloudVmPreview)
            val latestPreviewHeaders by rememberUpdatedState(previewHeaders)
            val latestSelectedPort by rememberUpdatedState(selectedPort)
            val latestAllowedCloudHost by rememberUpdatedState(
                cloudUrlWithToken?.let { runCatching { Uri.parse(it).host?.lowercase() }.getOrNull() }
            )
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
                    if (useCloudVmPreview && isWebViewLoading) {
                        LinearProgressIndicator(
                            progress = { (webViewProgress / 100f).coerceIn(0.05f, 1f) },
                            color = colors.primary,
                            trackColor = colors.border.copy(alpha = 0.35f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.5.dp),
                        )
                    }
                    AndroidView(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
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
                                        if (msg.isNotBlank() && latestUseCloudVm) {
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
                                            if (!latestUseCloudVm && inspectorEnabled) {
                                                view?.evaluateJavascript(
                                                    "window.__setAdamInspector && window.__setAdamInspector(true);",
                                                    null,
                                                )
                                            }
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
                                        if (host == "adamstudio.local") return false
                                        val allowedHost = latestAllowedCloudHost
                                        val isLocalHttp = scheme == "http" && (host == "localhost" || host == "127.0.0.1" || (allowedHost != null && host == allowedHost))
                                        val isAllowedDaytona = scheme == "https" && ((allowedHost != null && host == allowedHost) || isDaytonaPreviewHost(host))
                                        return !(isLocalHttp || isAllowedDaytona)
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
                                        if (!latestUseCloudVm) return null
                                        val req = request ?: return null
                                        if (!req.method.equals("GET", ignoreCase = true)) return null
                                        val reqUrl = req.url?.toString().orEmpty()
                                        val scheme = req.url?.scheme?.lowercase().orEmpty()
                                        if (scheme != "https" && scheme != "http") return null
                                        val host = req.url?.host?.lowercase().orEmpty()
                                        val allowedHost = latestAllowedCloudHost
                                        if (host != allowedHost && !isDaytonaPreviewHost(host)) return null
                                        val incomingHeaders = req.requestHeaders.orEmpty()
                                        if (incomingHeaders.keys.any { it.equals("Range", ignoreCase = true) }) return null

                                        return runCatching {
                                            val reqBuilder = Request.Builder().url(reqUrl).get()
                                            for ((k, v) in incomingHeaders) {
                                                val lower = k.lowercase()
                                                if (lower !in setOf("host", "connection", "content-length", "accept-encoding")) {
                                                    reqBuilder.header(k, v)
                                                }
                                            }
                                            for ((k, v) in latestPreviewHeaders) {
                                                reqBuilder.header(k, v)
                                            }
                                            val cookieHeader = runCatching { CookieManager.getInstance().getCookie(reqUrl) }.getOrNull()
                                            if (!cookieHeader.isNullOrBlank() && incomingHeaders.keys.none { it.equals("Cookie", ignoreCase = true) }) {
                                                reqBuilder.header("Cookie", cookieHeader)
                                            }

                                            val response = previewHttpClient.newCall(reqBuilder.build()).execute()
                                            val setCookies = response.headers("Set-Cookie")
                                            if (setCookies.isNotEmpty()) {
                                                runCatching {
                                                    val cm = CookieManager.getInstance()
                                                    setCookies.forEach { sc -> cm.setCookie(reqUrl, sc) }
                                                    cm.flush()
                                                }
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
                                                    if (sandboxLogs.size >= 200) sandboxLogs.removeAt(0)
                                                    sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), "error", err))
                                                },
                                                onBuildOk = { buildError = null },
                                                onConsole = { lvl, msg ->
                                                    if (sandboxLogs.size >= 200) sandboxLogs.removeAt(0)
                                                    sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), lvl, msg))
                                                },
                                                onElementSelected = { vt ->
                                                    inspectorEnabled = false
                                                    onAttachVisualTarget(vt)
                                                },
                                            )
                                        }
                                    }
                                }
                                previewWebView = this
                                tag = targetTag
                                if (useCloudVmPreview && cloudUrlWithToken != null) {
                                    loadUrl(cloudUrlWithToken, previewHeaders)
                                } else {
                                    loadDataWithBaseURL("https://adamstudio.local/", compiledHtml, "text/html", "UTF-8", null)
                                }
                            }
                        },
                        update = { wv ->
                            previewWebView = wv
                            val nextVisibility = if (isTabVisible) android.view.View.VISIBLE else android.view.View.INVISIBLE
                            if (wv.visibility != nextVisibility) {
                                wv.visibility = nextVisibility
                            }
                            if (wv.tag != targetTag) {
                                wv.tag = targetTag
                                previewLoadError = null
                                if (useCloudVmPreview && cloudUrlWithToken != null) {
                                    isWebViewLoading = true
                                    wv.loadUrl(cloudUrlWithToken, previewHeaders)
                                } else {
                                    isWebViewLoading = false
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
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
            .also { cachedDaytonaPreviewHttpClient = it }
    }
}

private object WorkspacePreviewTabLock

private fun isDaytonaPreviewHost(host: String): Boolean {
    val clean = host.lowercase()
    return clean.endsWith(".daytona.works") ||
        clean.endsWith(".daytona.app") ||
        clean.endsWith(".daytona.io") ||
        clean.endsWith(".daytonaproxy01.net") ||
        clean.contains(".daytonaproxy") ||
        clean == "daytona.works" ||
        clean == "daytona.app"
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
