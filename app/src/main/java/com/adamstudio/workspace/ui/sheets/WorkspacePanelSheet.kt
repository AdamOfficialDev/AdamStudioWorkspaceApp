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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("workspace_close_button"),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup Emergent IDE", tint = colors.foreground)
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = workspace.plan?.title ?: "Emergent Multi-File IDE",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${workspace.files.size} file" + if (!workspace.daytonaSandboxId.isNullOrBlank()) " • VM aktif" else " • Android Sandbox",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                        )
                    }

                    IconButton(
                        onClick = onExportZip,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("workspace_export_zip_button"),
                    ) {
                        Icon(Icons.Filled.FolderZip, contentDescription = "Ekspor ZIP", tint = colors.foreground)
                    }

                    IconButton(
                        onClick = onOpenGitHubPush,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("workspace_github_push_button"),
                    ) {
                        Icon(Icons.Filled.Source, contentDescription = "Push ke GitHub", tint = colors.primary)
                    }
                }
            }

            // IDE Tabs
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = colors.card,
                contentColor = colors.emerald,
            ) {
                listOf(
                    Triple(0, "Preview", Icons.Filled.Visibility),
                    Triple(1, "Files (${workspace.files.size})", Icons.Filled.Code),
                    Triple(2, "Terminal", Icons.Filled.Terminal),
                    Triple(3, "Plan", Icons.Filled.RocketLaunch),
                ).forEach { (idx, label, icon) ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        modifier = Modifier.testTag("workspace_tab_$idx"),
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(icon, null, modifier = Modifier.size(15.dp))
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        },
                    )
                }
            }

            HorizontalDivider(color = colors.border)

            when (selectedTab) {
                0 -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.cardElevated)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            // Runtime switch: Sandbox vs Cloud VM
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (!useCloudVmPreview) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                                border = BorderStroke(1.dp, if (!useCloudVmPreview) colors.emerald else colors.border),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { useCloudVmPreview = false },
                            ) {
                                Text(
                                    text = "Sandbox",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (!useCloudVmPreview) colors.emerald else colors.foreground,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }

                            if (!workspace.daytonaPreviewUrl.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (useCloudVmPreview) colors.primary.copy(alpha = 0.18f) else colors.secondary,
                                    border = BorderStroke(1.dp, if (useCloudVmPreview) colors.primary else colors.border),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { useCloudVmPreview = true },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.Cloud, null, modifier = Modifier.size(13.dp), tint = colors.primary)
                                        Text("Daytona VM", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                                    }
                                }
                            } else if (hasDaytonaKey) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.secondary,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onDeployPreview() },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(13.dp), tint = colors.primary)
                                        Text("Run in Daytona", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                                    }
                                }
                            }

                            IdeViewport.entries.forEach { vp ->
                                val active = viewport == vp
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (active) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                                    border = BorderStroke(1.dp, if (active) colors.primary else colors.border),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { viewport = vp },
                                ) {
                                    val icon = when (vp) {
                                        IdeViewport.FULL -> Icons.Filled.WebAsset
                                        IdeViewport.TABLET -> Icons.Filled.TabletAndroid
                                        IdeViewport.MOBILE -> Icons.Filled.PhoneAndroid
                                    }
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(icon, null, modifier = Modifier.size(13.dp), tint = if (active) colors.primary else colors.mutedForeground)
                                        Text(vp.label, style = MaterialTheme.typography.labelSmall, color = if (active) colors.primary else colors.foreground)
                                    }
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.secondary,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        buildError = null
                                        reloadNonce += 1
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(13.dp), tint = colors.foreground)
                                    Text("Reload", style = MaterialTheme.typography.labelSmall, color = colors.foreground)
                                }
                            }
                        }

                        if (buildError != null) {
                            Surface(
                                color = colors.destructive.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.45f)),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                            ) {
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
                                    Button(
                                        onClick = {
                                            val err = buildError.orEmpty()
                                            onClose()
                                            onFixWithAi(err, workspace.plan?.title ?: "Emergent Workspace")
                                        },
                                        modifier = Modifier.testTag("workspace_fix_error_button"),
                                    ) {
                                        Icon(Icons.Filled.AutoFixHigh, null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Auto-Fix")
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

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .background(colors.background),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            val vpModifier = when (viewport) {
                                IdeViewport.FULL -> Modifier.fillMaxSize()
                                IdeViewport.TABLET -> Modifier
                                    .fillMaxHeight()
                                    .widthIn(max = 560.dp)
                                    .fillMaxWidth()
                                IdeViewport.MOBILE -> Modifier
                                    .fillMaxHeight()
                                    .width(360.dp)
                            }
                            val targetTag = if (useCloudVmPreview && cloudUrlWithToken != null) {
                                "url:$cloudUrlWithToken:$reloadNonce"
                            } else {
                                "html:$compiledHtml"
                            }
                            AndroidView(
                                modifier = vpModifier,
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

                1 -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Horizontal file selector bar + Create / Delete actions
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.cardElevated)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.primary.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { showCreateFileDialog = true }
                                    .testTag("workspace_add_file_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Filled.Add, null, modifier = Modifier.size(14.dp), tint = colors.primary)
                                    Text("File", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                                }
                            }

                            sortedPaths.forEach { path ->
                                val selected = path == activePath
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (selected) colors.secondary else colors.background,
                                    border = BorderStroke(1.dp, if (selected) colors.emerald else colors.border),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onSelectActiveFile(path) },
                                ) {
                                    Text(
                                        text = path,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = if (selected) colors.emerald else colors.foreground,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }

                        if (activeFile == null) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("Belum ada file di workspace.", style = MaterialTheme.typography.bodyMedium, color = colors.mutedForeground)
                                    Button(onClick = { showCreateFileDialog = true }) {
                                        Text("Buat File Baru")
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.card)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${activeFile.path} (${activeFile.language})",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.mutedForeground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { onDeleteFile(activeFile.path) },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Hapus file", tint = colors.destructive, modifier = Modifier.size(16.dp))
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .background(colors.codeBackground)
                                    .verticalScroll(rememberScrollState())
                                    .padding(14.dp),
                            ) {
                                BasicTextField(
                                    value = activeFile.content,
                                    onValueChange = { onEditFile(activeFile.path, it) },
                                    textStyle = TextStyle(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 12.5.sp,
                                        lineHeight = 19.sp,
                                        color = colors.foreground,
                                    ),
                                    cursorBrush = SolidColor(colors.emerald),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("workspace_file_editor"),
                                )
                            }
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
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Button(
                                onClick = onDeployPreview,
                                enabled = !daytonaBusy,
                                modifier = Modifier.testTag("workspace_deploy_daytona_button"),
                            ) {
                                Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Deploy :5173")
                            }
                            if (!workspace.daytonaSandboxId.isNullOrBlank()) {
                                OutlinedButton(onClick = onStopSandbox) {
                                    Icon(Icons.Filled.Stop, null, tint = colors.destructive, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Stop VM")
                                }
                            }
                            listOf("npm install", "npm run build", "npx tsc --noEmit", "ls -la").forEach { cmd ->
                                OutlinedButton(
                                    onClick = { onRunCommand(cmd) },
                                    enabled = !daytonaBusy,
                                ) {
                                    Text(cmd, fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp)
                                }
                            }
                            IconButton(onClick = onClearTerminal, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Bersihkan Terminal", tint = colors.mutedForeground)
                            }
                        }

                        if (daytonaBusy) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = colors.primary)
                            if (daytonaCommandLabel.isNotBlank()) {
                                Text(
                                    text = "Menjalankan: $daytonaCommandLabel",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.primary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                )
                            }
                        }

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
                                    shape = RoundedCornerShape(10.dp),
                                    color = colors.card,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (!entry.command.isNullOrBlank()) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = "$ ${entry.command}",
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 12.sp,
                                                    color = tint,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                val meta = listOfNotNull(
                                                    entry.exitCode?.let { "exit $it" },
                                                    entry.durationMs?.let { "${it}ms" },
                                                ).joinToString(" • ")
                                                if (meta.isNotEmpty()) {
                                                    Text(meta, fontFamily = JetBrainsMonoFontFamily, fontSize = 10.sp, color = colors.mutedForeground)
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

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.card)
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = terminalInput,
                                onValueChange = { terminalInput = it },
                                placeholder = { Text("Perintah bash di Daytona VM…") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("workspace_terminal_input"),
                            )
                            Button(
                                onClick = {
                                    val cmd = terminalInput.trim()
                                    if (cmd.isNotEmpty()) {
                                        terminalInput = ""
                                        onRunCommand(cmd)
                                    }
                                },
                                enabled = !daytonaBusy && terminalInput.isNotBlank(),
                                modifier = Modifier.testTag("workspace_terminal_run_button"),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(16.dp))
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
                            shape = RoundedCornerShape(14.dp),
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
                            shape = RoundedCornerShape(14.dp),
                            color = colors.card,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Detail Lingkungan Workspace", style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                                Text("Project ID: ${workspace.projectId ?: "-"}", style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily, color = colors.mutedForeground)
                                Text("Entry File: ${workspace.entryPath.ifBlank { "-" }}", style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily, color = colors.mutedForeground)
                                Text("Daytona Sandbox: ${workspace.daytonaSandboxId ?: "Belum terhubung"}", style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily, color = colors.mutedForeground)
                                workspace.daytonaPreviewUrl?.let { url ->
                                    Text("Preview URL: $url", style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily, color = colors.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateFileDialog) {
        AlertDialog(
            onDismissRequest = { showCreateFileDialog = false },
            title = { Text("Buat File Workspace") },
            text = {
                OutlinedTextField(
                    value = newFilePath,
                    onValueChange = { newFilePath = it },
                    label = { Text("Path relatif (misal: src/App.tsx)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clean = WorkspaceEngine.normalizeWorkspacePath(newFilePath)
                        if (clean.isNotEmpty()) {
                            onCreateFile(clean)
                            showCreateFileDialog = false
                        }
                    },
                ) { Text("Buat") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFileDialog = false }) { Text("Batal") }
            },
        )
    }
}
