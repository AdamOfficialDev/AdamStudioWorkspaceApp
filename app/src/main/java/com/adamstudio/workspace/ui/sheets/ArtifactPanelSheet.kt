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
import androidx.compose.material.icons.filled.AdsClick
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WebAsset
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import org.json.JSONObject

private data class ArtifactConsoleEntry(
    val id: String,
    val level: String,
    val message: String,
)

private enum class PreviewViewport(val label: String) {
    FULL("Full"),
    TABLET("Tablet"),
    MOBILE("375px"),
}

private class AdamArtifactJsBridge(
    private val mainHandler: Handler,
    private val onConsole: (String, String) -> Unit,
    private val onError: (String) -> Unit,
    private val onElementSelected: (VisualTarget) -> Unit,
) {
    @JavascriptInterface
    fun onMessage(raw: String) {
        runCatching {
            val obj = JSONObject(raw)
            val type = obj.optString("type")
            val payload = obj.optJSONObject("payload") ?: JSONObject()
            mainHandler.post {
                when (type) {
                    "console" -> {
                        val level = payload.optString("level", "log")
                        val msg = payload.optString("message", "")
                        onConsole(level, msg)
                    }
                    "error" -> {
                        val msg = payload.optString("message", "Runtime error")
                        onError(msg)
                    }
                    "element-selected" -> {
                        onElementSelected(
                            VisualTarget(
                                id = StudioFormatUtils.generateId(),
                                tagName = payload.optString("tagName", "element"),
                                selector = payload.optString("selector", "element"),
                                textSnippet = payload.optString("textSnippet", ""),
                                outerHtml = payload.optString("outerHtml", ""),
                            )
                        )
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ArtifactPanelSheet(
    artifact: ArtifactItem,
    allArtifacts: List<ArtifactItem>,
    onSelectArtifact: (ArtifactItem) -> Unit,
    onClose: () -> Unit,
    onAttachVisualTarget: (VisualTarget) -> Unit,
    onFixWithAi: (String, String) -> Unit,
    onExportArtifact: (ArtifactItem, String) -> Unit,
    onToast: (String) -> Unit,
) {
    BackHandler { onClose() }

    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val isPreviewable = remember(artifact.kind) {
        artifact.kind in setOf("html", "svg", "markdown", "mermaid")
    }

    var selectedTab by remember(artifact.id) { mutableIntStateOf(if (isPreviewable) 0 else 1) }
    var editedContent by remember(artifact.id) { mutableStateOf(artifact.content) }
    var isDarkPreview by remember { mutableStateOf(colors.isDark) }
    var viewport by remember { mutableStateOf(PreviewViewport.FULL) }
    var inspectorEnabled by remember(artifact.id) { mutableStateOf(false) }
    var runtimeError by remember(artifact.id) { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var showVersionMenu by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val consoleLogs = remember(artifact.id) { mutableStateListOf<ArtifactConsoleEntry>() }

    val activeArtifact = remember(artifact, editedContent) {
        artifact.copy(content = editedContent)
    }

    val baselineForDiff = remember(artifact, allArtifacts) {
        val idx = allArtifacts.indexOfFirst { it.id == artifact.id }
        when {
            editedContent != artifact.content -> artifact.content
            idx > 0 -> allArtifacts[idx - 1].content
            else -> ""
        }
    }
    val diffLines = remember(baselineForDiff, editedContent) {
        StudioFormatUtils.computeLineDiff(baselineForDiff, editedContent)
    }

    LaunchedEffect(inspectorEnabled, webViewRef) {
        webViewRef?.evaluateJavascript("window.__setAdamInspector && window.__setAdamInspector($inspectorEnabled);", null)
    }

    Surface(
        color = colors.background,
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Toolbar
            Surface(color = colors.card, tonalElevation = 2.dp) {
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
                            .testTag("artifact_close_button"),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Tutup Artifact", tint = colors.foreground)
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.secondary,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = allArtifacts.size > 1) { showVersionMenu = true }
                                .testTag("artifact_version_selector"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = artifact.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.primary.copy(alpha = 0.16f),
                                ) {
                                    Text(
                                        text = artifact.language.uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.primary,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                                if (allArtifacts.size > 1) {
                                    Icon(Icons.Filled.ArrowDropDown, null, tint = colors.mutedForeground, modifier = Modifier.size(18.dp))
                                }
                            }
                        }

                        DropdownMenu(
                            expanded = showVersionMenu,
                            onDismissRequest = { showVersionMenu = false },
                        ) {
                            allArtifacts.forEachIndexed { idx, item ->
                                DropdownMenuItem(
                                    text = { Text("${idx + 1}. ${item.title} (${item.language})") },
                                    onClick = {
                                        showVersionMenu = false
                                        onSelectArtifact(item)
                                    },
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText(activeArtifact.title, editedContent))
                            onToast("Kode artifact disalin")
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("artifact_copy_button"),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = "Salin Kode", tint = colors.foreground)
                    }

                    IconButton(
                        onClick = {
                            val ext = ArtifactEngine.getExtensionForLanguage(activeArtifact.language)
                            onExportArtifact(activeArtifact, ext)
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("artifact_download_button"),
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = "Simpan File", tint = colors.foreground)
                    }
                }
            }

            // Tabs
            val tabs = listOf(
                Triple(0, "Preview", Icons.Filled.Visibility),
                Triple(1, "Code", Icons.Filled.Code),
                Triple(2, "Diff", Icons.Filled.Difference),
                Triple(3, "Console (${consoleLogs.size})", Icons.Filled.Terminal),
            )
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = colors.card,
                contentColor = colors.primary,
            ) {
                tabs.forEach { (idx, title, icon) ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        modifier = Modifier.testTag("artifact_tab_$idx"),
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
                                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        },
                    )
                }
            }

            HorizontalDivider(color = colors.border)

            when (selectedTab) {
                0 -> {
                    if (!isPreviewable) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(Icons.Filled.Code, null, tint = colors.mutedForeground, modifier = Modifier.size(36.dp))
                                Text(
                                    text = "Live Preview tersedia untuk HTML, SVG, Mermaid, dan Markdown.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.mutedForeground,
                                )
                                Button(onClick = { selectedTab = 1 }) {
                                    Text("Lihat di Code Editor")
                                }
                            }
                        }
                    } else {
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Preview controls bar
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.cardElevated)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                PreviewViewport.entries.forEach { vp ->
                                    val active = viewport == vp
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (active) colors.primary.copy(alpha = 0.18f) else colors.secondary,
                                        border = BorderStroke(1.dp, if (active) colors.primary else colors.border),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { viewport = vp },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            val vpIcon = when (vp) {
                                                PreviewViewport.FULL -> Icons.Filled.WebAsset
                                                PreviewViewport.TABLET -> Icons.Filled.TabletAndroid
                                                PreviewViewport.MOBILE -> Icons.Filled.PhoneAndroid
                                            }
                                            Icon(vpIcon, null, modifier = Modifier.size(14.dp), tint = if (active) colors.primary else colors.mutedForeground)
                                            Text(vp.label, style = MaterialTheme.typography.labelSmall, color = if (active) colors.primary else colors.foreground)
                                        }
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (inspectorEnabled) colors.primary else colors.secondary,
                                    border = BorderStroke(1.dp, if (inspectorEnabled) colors.primary else colors.border),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            inspectorEnabled = !inspectorEnabled
                                            if (inspectorEnabled) {
                                                onToast("Tap elemen pada preview untuk menandainya ke Composer")
                                            }
                                        }
                                        .testTag("artifact_inspector_toggle"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.AdsClick,
                                            null,
                                            modifier = Modifier.size(14.dp),
                                            tint = if (inspectorEnabled) colors.primaryForeground else colors.foreground,
                                        )
                                        Text(
                                            if (inspectorEnabled) "Inspect ON" else "Inspect",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (inspectorEnabled) colors.primaryForeground else colors.foreground,
                                        )
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.secondary,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { isDarkPreview = !isDarkPreview },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            if (isDarkPreview) Icons.Filled.DarkMode else Icons.Filled.LightMode,
                                            null,
                                            modifier = Modifier.size(14.dp),
                                            tint = colors.foreground,
                                        )
                                        Text(if (isDarkPreview) "Dark" else "Light", style = MaterialTheme.typography.labelSmall, color = colors.foreground)
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.secondary,
                                    border = BorderStroke(1.dp, colors.border),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            runtimeError = null
                                            reloadNonce += 1
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(14.dp), tint = colors.foreground)
                                        Text("Reload", style = MaterialTheme.typography.labelSmall, color = colors.foreground)
                                    }
                                }
                            }

                            if (runtimeError != null) {
                                Surface(
                                    color = colors.destructive.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.45f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(Icons.Filled.Error, null, tint = colors.destructive, modifier = Modifier.size(18.dp))
                                        Text(
                                            text = runtimeError.orEmpty(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.foreground,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Button(
                                            onClick = {
                                                val err = runtimeError.orEmpty()
                                                onFixWithAi(err, activeArtifact.title)
                                            },
                                            modifier = Modifier.testTag("artifact_fix_with_ai_button"),
                                        ) {
                                            Icon(Icons.Filled.AutoFixHigh, null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Fix with AI")
                                        }
                                    }
                                }
                            }

                            val previewHtml = remember(activeArtifact.content, activeArtifact.kind, isDarkPreview, reloadNonce) {
                                ArtifactEngine.buildPreviewHtml(activeArtifact, isDarkPreview)
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .background(colors.background),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                val vpModifier = when (viewport) {
                                    PreviewViewport.FULL -> Modifier.fillMaxSize()
                                    PreviewViewport.TABLET -> Modifier
                                        .fillMaxHeight()
                                        .widthIn(max = 560.dp)
                                        .fillMaxWidth()
                                    PreviewViewport.MOBILE -> Modifier
                                        .fillMaxHeight()
                                        .width(360.dp)
                                }
                                AndroidView(
                                    modifier = vpModifier,
                                    factory = { ctx ->
                                        WebView(ctx).apply {
                                            settings.javaScriptEnabled = true
                                            settings.domStorageEnabled = true
                                            settings.allowFileAccess = false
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
                                                AdamArtifactJsBridge(
                                                    mainHandler = mainHandler,
                                                    onConsole = { lvl, msg ->
                                                        consoleLogs.add(ArtifactConsoleEntry(StudioFormatUtils.generateId(), lvl, msg))
                                                    },
                                                    onError = { err ->
                                                        runtimeError = err
                                                        consoleLogs.add(ArtifactConsoleEntry(StudioFormatUtils.generateId(), "error", err))
                                                    },
                                                    onElementSelected = { vt ->
                                                        inspectorEnabled = false
                                                        onAttachVisualTarget(vt)
                                                    },
                                                ),
                                                "AdamBridge",
                                            )
                                            tag = previewHtml
                                            loadDataWithBaseURL("https://adamstudio.local/", previewHtml, "text/html", "UTF-8", null)
                                            webViewRef = this
                                        }
                                    },
                                    update = { wv ->
                                        webViewRef = wv
                                        if (wv.tag != previewHtml) {
                                            wv.tag = previewHtml
                                            wv.loadDataWithBaseURL("https://adamstudio.local/", previewHtml, "text/html", "UTF-8", null)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                1 -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.cardElevated)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${editedContent.lines().size} baris • ${editedContent.length} karakter",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.mutedForeground,
                            )
                            if (editedContent != artifact.content) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { editedContent = artifact.content }) {
                                        Text("Reset")
                                    }
                                    if (isPreviewable) {
                                        Button(onClick = { selectedTab = 0 }) {
                                            Text("Preview Perubahan")
                                        }
                                    }
                                }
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
                                value = editedContent,
                                onValueChange = { editedContent = it },
                                textStyle = TextStyle(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.5.sp,
                                    lineHeight = 19.sp,
                                    color = colors.foreground,
                                ),
                                cursorBrush = SolidColor(colors.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("artifact_code_editor"),
                            )
                        }
                    }
                }

                2 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.codeBackground)
                            .padding(vertical = 8.dp),
                    ) {
                        if (baselineForDiff.isEmpty()) {
                            item {
                                Text(
                                    text = "Edit kode di tab Code atau pilih versi kedua untuk melihat diff baris-per-baris.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                        items(diffLines) { line ->
                            val bg = when (line.type) {
                                "add" -> colors.emerald.copy(alpha = 0.14f)
                                "remove" -> colors.destructive.copy(alpha = 0.16f)
                                else -> colors.codeBackground
                            }
                            val prefix = when (line.type) {
                                "add" -> "+"
                                "remove" -> "-"
                                else -> " "
                            }
                            val fg = when (line.type) {
                                "add" -> colors.emerald
                                "remove" -> colors.destructive
                                else -> colors.foreground
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(bg)
                                    .padding(horizontal = 10.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = (line.newLineNum ?: line.oldLineNum ?: "").toString().padStart(3),
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    color = colors.mutedForeground,
                                )
                                Text(
                                    text = "$prefix ${line.line}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp,
                                    color = fg,
                                )
                            }
                        }
                    }
                }

                else -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.cardElevated)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Sandbox Console Output", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                            TextButton(onClick = { consoleLogs.clear() }) {
                                Icon(Icons.Filled.DeleteOutline, null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear")
                            }
                        }
                        if (consoleLogs.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Belum ada log console dari preview.", style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(colors.codeBackground)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(consoleLogs, key = { it.id }) { entry ->
                                    val tint = when (entry.level) {
                                        "error" -> colors.destructive
                                        "warn" -> colors.amber
                                        else -> colors.emerald
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.card,
                                        border = BorderStroke(1.dp, tint.copy(alpha = 0.25f)),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = entry.level.uppercase(),
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = tint,
                                            )
                                            Text(
                                                text = entry.message,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 12.sp,
                                                color = colors.foreground,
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
