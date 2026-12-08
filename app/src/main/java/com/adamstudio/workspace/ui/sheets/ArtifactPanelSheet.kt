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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdsClick
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.adamstudio.workspace.ui.components.IdeCodeEditor
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay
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
    val haptic = LocalHapticFeedback.current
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
    var copiedCode by remember(artifact.id) { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val consoleLogs = remember(artifact.id) { mutableStateListOf<ArtifactConsoleEntry>() }

    LaunchedEffect(copiedCode) {
        if (copiedCode) {
            delay(1800)
            copiedCode = false
        }
    }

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
    val hasUnsavedEdits = editedContent != artifact.content
    val versionIndex = remember(artifact.id, allArtifacts) {
        allArtifacts.indexOfFirst { it.id == artifact.id }.coerceAtLeast(0) + 1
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
            Surface(color = colors.card) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StudioGradientHairline(accent = colors.primary, alpha = 0.65f)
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
                                .testTag("artifact_close_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Tutup Artifact",
                                    tint = colors.foreground,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            val chevronRotation by animateFloatAsState(
                                targetValue = if (showVersionMenu) 180f else 0f,
                                animationSpec = spring(stiffness = Spring.StiffnessMedium),
                                label = "version_chevron",
                            )
                            StudioInteractiveSurface(
                                onClick = { showVersionMenu = true },
                                enabled = allArtifacts.size > 1,
                                shape = RoundedCornerShape(12.dp),
                                color = colors.secondary,
                                borderColor = if (showVersionMenu) colors.primary.copy(alpha = 0.55f) else colors.border,
                                pressedScale = 0.98f,
                                modifier = Modifier
                                    .fillMaxWidth()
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
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = colors.primary.copy(alpha = 0.16f),
                                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)),
                                    ) {
                                        Text(
                                            text = artifact.language.uppercase(),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            color = colors.primary,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                    if (allArtifacts.size > 1) {
                                        Text(
                                            text = "$versionIndex/${allArtifacts.size}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            color = colors.mutedForeground,
                                        )
                                        Icon(
                                            Icons.Filled.ArrowDropDown,
                                            contentDescription = null,
                                            tint = colors.mutedForeground,
                                            modifier = Modifier
                                                .size(18.dp)
                                                .rotate(chevronRotation),
                                        )
                                    }
                                }
                            }

                            DropdownMenu(
                                expanded = showVersionMenu,
                                onDismissRequest = { showVersionMenu = false },
                                containerColor = colors.popover,
                            ) {
                                allArtifacts.forEachIndexed { idx, item ->
                                    val isCurrent = item.id == artifact.id
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = "${idx + 1}.",
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 11.sp,
                                                    color = if (isCurrent) colors.primary else colors.mutedForeground,
                                                )
                                                Text(
                                                    text = "${item.title} (${item.language})",
                                                    color = if (isCurrent) colors.primary else colors.foreground,
                                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                                )
                                            }
                                        },
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            showVersionMenu = false
                                            onSelectArtifact(item)
                                        },
                                    )
                                }
                            }
                        }

                        val copyBg by animateColorAsState(
                            targetValue = if (copiedCode) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "artifact_copy_bg",
                        )
                        val copyBorder by animateColorAsState(
                            targetValue = if (copiedCode) colors.emerald.copy(alpha = 0.5f) else colors.border,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "artifact_copy_border",
                        )
                        StudioInteractiveSurface(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText(activeArtifact.title, editedContent))
                                copiedCode = true
                                onToast("Kode artifact disalin")
                            },
                            shape = CircleShape,
                            color = copyBg,
                            borderColor = copyBorder,
                            pressedScale = 0.9f,
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("artifact_copy_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                AnimatedContent(
                                    targetState = copiedCode,
                                    transitionSpec = {
                                        (fadeIn(tween(120)) + scaleIn(initialScale = 0.75f))
                                            .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.75f))
                                    },
                                    label = "artifact_copy_icon",
                                ) { copied ->
                                    Icon(
                                        imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                        contentDescription = "Salin Kode",
                                        tint = if (copied) colors.emerald else colors.foreground,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }

                        StudioInteractiveSurface(
                            onClick = {
                                val ext = ArtifactEngine.getExtensionForLanguage(activeArtifact.language)
                                onExportArtifact(activeArtifact, ext)
                            },
                            shape = CircleShape,
                            color = colors.secondary,
                            borderColor = colors.border,
                            pressedScale = 0.9f,
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("artifact_download_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.Download,
                                    contentDescription = "Simpan File",
                                    tint = colors.foreground,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Segmented Tabs
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.card)
                    .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
            ) {
                StudioSegmentedTabBar(
                    tabs = listOf(
                        StudioTabItem(0, "Preview", Icons.Filled.Visibility, testTag = "artifact_tab_0"),
                        StudioTabItem(
                            index = 1,
                            label = "Code",
                            icon = Icons.Filled.Code,
                            badge = if (hasUnsavedEdits) "•" else null,
                            testTag = "artifact_tab_1",
                        ),
                        StudioTabItem(2, "Diff", Icons.Filled.Difference, testTag = "artifact_tab_2"),
                        StudioTabItem(
                            index = 3,
                            label = "Console",
                            icon = Icons.Filled.Terminal,
                            badge = consoleLogs.size.takeIf { it > 0 }?.toString(),
                            testTag = "artifact_tab_3",
                        ),
                    ),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                    accent = colors.primary,
                )
            }

            HorizontalDivider(color = colors.border)

            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    fadeIn(tween(170)) togetherWith fadeOut(tween(120))
                },
                modifier = Modifier.weight(1f),
                label = "artifact_tab_body",
            ) { tabIndex ->
                when (tabIndex) {
                    0 -> {
                        if (!isPreviewable) {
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
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(14.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Filled.Code, null, tint = colors.primary, modifier = Modifier.size(24.dp))
                                        }
                                        Text(
                                            text = "Live Preview tersedia untuk HTML, SVG, Mermaid, dan Markdown.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.mutedForeground,
                                        )
                                        StudioInteractiveSurface(
                                            onClick = { selectedTab = 1 },
                                            shape = RoundedCornerShape(12.dp),
                                            color = colors.primary,
                                            borderColor = colors.primary,
                                            pressedScale = 0.96f,
                                        ) {
                                            Text(
                                                text = "Lihat di Code Editor",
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
                            Column(modifier = Modifier.fillMaxSize()) {
                                // Preview controls bar
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(colors.cardElevated)
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    PreviewViewport.entries.forEach { vp ->
                                        val active = viewport == vp
                                        val pillBg by animateColorAsState(
                                            targetValue = if (active) colors.primary.copy(alpha = 0.18f) else colors.secondary,
                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                            label = "vp_bg",
                                        )
                                        val pillBorder by animateColorAsState(
                                            targetValue = if (active) colors.primary.copy(alpha = 0.6f) else colors.border,
                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                            label = "vp_border",
                                        )
                                        StudioInteractiveSurface(
                                            onClick = { viewport = vp },
                                            shape = RoundedCornerShape(9.dp),
                                            color = pillBg,
                                            borderColor = pillBorder,
                                            pressedScale = 0.94f,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                val vpIcon = when (vp) {
                                                    PreviewViewport.FULL -> Icons.Filled.WebAsset
                                                    PreviewViewport.TABLET -> Icons.Filled.TabletAndroid
                                                    PreviewViewport.MOBILE -> Icons.Filled.PhoneAndroid
                                                }
                                                Icon(
                                                    vpIcon,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(14.dp),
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

                                    val inspectBg by animateColorAsState(
                                        targetValue = if (inspectorEnabled) colors.primary else colors.secondary,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "inspect_bg",
                                    )
                                    val inspectBorder by animateColorAsState(
                                        targetValue = if (inspectorEnabled) colors.primary else colors.border,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "inspect_border",
                                    )
                                    StudioInteractiveSurface(
                                        onClick = {
                                            inspectorEnabled = !inspectorEnabled
                                            if (inspectorEnabled) {
                                                onToast("Tap elemen pada preview untuk menandainya ke Composer")
                                            }
                                        },
                                        shape = RoundedCornerShape(9.dp),
                                        color = inspectBg,
                                        borderColor = inspectBorder,
                                        pressedScale = 0.94f,
                                        modifier = Modifier.testTag("artifact_inspector_toggle"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            if (inspectorEnabled) {
                                                PulsingStatusDot(color = colors.primaryForeground, size = 6.dp)
                                            }
                                            Icon(
                                                Icons.Filled.AdsClick,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = if (inspectorEnabled) colors.primaryForeground else colors.foreground,
                                            )
                                            Text(
                                                text = if (inspectorEnabled) "Inspect ON" else "Inspect",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (inspectorEnabled) colors.primaryForeground else colors.foreground,
                                            )
                                        }
                                    }

                                    StudioInteractiveSurface(
                                        onClick = { isDarkPreview = !isDarkPreview },
                                        shape = RoundedCornerShape(9.dp),
                                        color = colors.secondary,
                                        borderColor = colors.border,
                                        pressedScale = 0.94f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            AnimatedContent(
                                                targetState = isDarkPreview,
                                                transitionSpec = {
                                                    (fadeIn(tween(130)) + scaleIn(initialScale = 0.8f))
                                                        .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.8f))
                                                },
                                                label = "dark_toggle_icon",
                                            ) { dark ->
                                                Icon(
                                                    if (dark) Icons.Filled.DarkMode else Icons.Filled.LightMode,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(14.dp),
                                                    tint = if (dark) colors.primary else colors.amber,
                                                )
                                            }
                                            Text(
                                                text = if (isDarkPreview) "Dark" else "Light",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.foreground,
                                            )
                                        }
                                    }

                                    StudioInteractiveSurface(
                                        onClick = {
                                            runtimeError = null
                                            reloadNonce += 1
                                        },
                                        shape = RoundedCornerShape(9.dp),
                                        color = colors.secondary,
                                        borderColor = colors.border,
                                        pressedScale = 0.94f,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(14.dp), tint = colors.foreground)
                                            Text("Reload", style = MaterialTheme.typography.labelSmall, color = colors.foreground)
                                        }
                                    }
                                }

                                AnimatedVisibility(visible = runtimeError != null) {
                                    Surface(
                                        color = colors.destructive.copy(alpha = 0.12f),
                                        border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.45f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        shape = RoundedCornerShape(14.dp),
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
                                                    text = runtimeError.orEmpty(),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.foreground,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                StudioInteractiveSurface(
                                                    onClick = {
                                                        val err = runtimeError.orEmpty()
                                                        onFixWithAi(err, activeArtifact.title)
                                                    },
                                                    shape = RoundedCornerShape(10.dp),
                                                    color = colors.primary,
                                                    borderColor = colors.primary,
                                                    pressedScale = 0.95f,
                                                    modifier = Modifier.testTag("artifact_fix_with_ai_button"),
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                    ) {
                                                        Icon(Icons.Filled.AutoFixHigh, null, modifier = Modifier.size(14.dp), tint = colors.primaryForeground)
                                                        Text(
                                                            text = "Fix with AI",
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

                                val previewHtml = remember(activeArtifact.content, activeArtifact.kind, isDarkPreview, reloadNonce) {
                                    ArtifactEngine.buildPreviewHtml(activeArtifact, isDarkPreview)
                                }

                                BoxWithConstraints(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .background(colors.background)
                                        .padding(if (viewport == PreviewViewport.FULL) 0.dp else 12.dp),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    val targetWidth = when (viewport) {
                                        PreviewViewport.FULL -> maxWidth
                                        PreviewViewport.TABLET -> minOf(maxWidth, 560.dp)
                                        PreviewViewport.MOBILE -> minOf(maxWidth, 360.dp)
                                    }
                                    val animatedWidth by animateDpAsState(
                                        targetValue = targetWidth,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "artifact_vp_width",
                                    )
                                    val frameShape = if (viewport == PreviewViewport.FULL) RoundedCornerShape(0.dp) else RoundedCornerShape(18.dp)

                                    Surface(
                                        shape = frameShape,
                                        color = colors.card,
                                        border = if (viewport == PreviewViewport.FULL) null else BorderStroke(1.dp, colors.border),
                                        shadowElevation = if (viewport == PreviewViewport.FULL) 0.dp else 10.dp,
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
                    }

                    1 -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.cardElevated)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(7.dp),
                                        color = colors.secondary,
                                        border = BorderStroke(1.dp, colors.border),
                                    ) {
                                        Text(
                                            text = "${editedContent.lines().size} ln • ${editedContent.length} ch",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.5.sp,
                                            color = colors.mutedForeground,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                    AnimatedVisibility(visible = hasUnsavedEdits) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = colors.amber.copy(alpha = 0.14f),
                                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.35f)),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                PulsingStatusDot(color = colors.amber, size = 6.dp)
                                                Text(
                                                    text = "Edited",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.amber,
                                                )
                                            }
                                        }
                                    }
                                }
                                if (hasUnsavedEdits) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        StudioInteractiveSurface(
                                            onClick = { editedContent = artifact.content },
                                            shape = RoundedCornerShape(8.dp),
                                            color = colors.secondary,
                                            borderColor = colors.border,
                                            pressedScale = 0.94f,
                                        ) {
                                            Text(
                                                text = "Reset",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.foreground,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            )
                                        }
                                        if (isPreviewable) {
                                            StudioInteractiveSurface(
                                                onClick = { selectedTab = 0 },
                                                shape = RoundedCornerShape(8.dp),
                                                color = colors.primary,
                                                borderColor = colors.primary,
                                                pressedScale = 0.94f,
                                            ) {
                                                Text(
                                                    text = "Preview",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primaryForeground,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            IdeCodeEditor(
                                value = editedContent,
                                onValueChange = { editedContent = it },
                                language = artifact.language,
                                editorTestTag = "artifact_code_editor",
                                accentColor = colors.primary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    2 -> {
                        val addedCount = remember(diffLines) { diffLines.count { it.type == "add" } }
                        val removedCount = remember(diffLines) { diffLines.count { it.type == "remove" } }
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (baselineForDiff.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(colors.cardElevated)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Line Diff Summary",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.foreground,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = colors.emerald.copy(alpha = 0.14f),
                                            border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                                        ) {
                                            Text(
                                                text = "+$addedCount",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                color = colors.emerald,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = colors.destructive.copy(alpha = 0.14f),
                                            border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.35f)),
                                        ) {
                                            Text(
                                                text = "-$removedCount",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                color = colors.destructive,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                HorizontalDivider(color = colors.border)
                            }
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .background(colors.codeBackground)
                                    .padding(vertical = 8.dp),
                            ) {
                                if (baselineForDiff.isEmpty()) {
                                    item {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = colors.card,
                                            border = BorderStroke(1.dp, colors.border),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                        ) {
                                            Text(
                                                text = "Edit kode di tab Code atau pilih versi kedua untuk melihat diff baris-per-baris.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.mutedForeground,
                                                modifier = Modifier.padding(14.dp),
                                            )
                                        }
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
                                            .padding(horizontal = 10.dp, vertical = 2.5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(2.5.dp)
                                                .height(14.dp)
                                                .background(
                                                    when (line.type) {
                                                        "add" -> colors.emerald
                                                        "remove" -> colors.destructive
                                                        else -> colors.border.copy(alpha = 0.25f)
                                                    },
                                                    RoundedCornerShape(50),
                                                ),
                                        )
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
                    }

                    else -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.cardElevated)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "Sandbox Console Output",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.foreground,
                                    )
                                    if (consoleLogs.isNotEmpty()) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = colors.secondary,
                                            border = BorderStroke(1.dp, colors.border),
                                        ) {
                                            Text(
                                                text = "${consoleLogs.size}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                color = colors.mutedForeground,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                }
                                StudioInteractiveSurface(
                                    onClick = { consoleLogs.clear() },
                                    enabled = consoleLogs.isNotEmpty(),
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                    pressedScale = 0.94f,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.DeleteOutline,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = if (consoleLogs.isNotEmpty()) colors.foreground else colors.mutedForeground.copy(alpha = 0.5f),
                                        )
                                        Text(
                                            text = "Clear",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (consoleLogs.isNotEmpty()) colors.foreground else colors.mutedForeground.copy(alpha = 0.5f),
                                        )
                                    }
                                }
                            }
                            if (consoleLogs.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
                                            text = "Belum ada log console dari preview.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.mutedForeground,
                                        )
                                    }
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
                                            shape = RoundedCornerShape(10.dp),
                                            color = colors.card,
                                            border = BorderStroke(1.dp, tint.copy(alpha = 0.28f)),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .animateItem(),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(10.dp),
                                                verticalAlignment = Alignment.Top,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(5.dp),
                                                    color = tint.copy(alpha = 0.14f),
                                                ) {
                                                    Text(
                                                        text = entry.level.uppercase(),
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = tint,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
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
}
