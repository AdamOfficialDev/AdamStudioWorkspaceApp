package com.adamstudio.workspace.ui.sheets

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay
import java.util.Locale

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
    onSendToWorkspace: (ArtifactItem) -> Unit = {},
    onIterateWithAi: (ArtifactItem, String) -> Unit = { _, _ -> },
    onSaveCode: (ArtifactItem, String) -> Unit = { _, _ -> },
) {
    BackHandler { onClose() }

    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val isPreviewable = remember(artifact.kind) {
        artifact.kind in setOf("reanimate", "html", "svg", "markdown", "mermaid")
    }

    var selectedTab by remember(artifact.id) { mutableIntStateOf(if (isPreviewable) 0 else 1) }
    var editedContent by remember(artifact.id) { mutableStateOf(artifact.content) }
    var isDarkPreview by remember { mutableStateOf(colors.isDark) }
    var viewport by remember { mutableStateOf(PreviewViewport.FULL) }
    var inspectorEnabled by remember(artifact.id) { mutableStateOf(false) }
    var runtimeError by remember(artifact.id) { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var showVersionMenu by remember { mutableStateOf(false) }
    var showIterateDialog by remember { mutableStateOf(false) }
    var iteratePrompt by remember { mutableStateOf("") }
    var diffChangesOnly by remember { mutableStateOf(false) }
    var consoleFilter by remember { mutableStateOf(ConsoleFilter.ALL) }
    var copiedCode by remember(artifact.id) { mutableStateOf(false) }
    var copiedEditorCode by remember(artifact.id) { mutableStateOf(false) }
    var copiedLogs by remember(artifact.id) { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val consoleLogs = remember(artifact.id) { mutableStateListOf<ArtifactConsoleEntry>() }

    LaunchedEffect(copiedCode) {
        if (copiedCode) {
            delay(1800)
            copiedCode = false
        }
    }
    LaunchedEffect(copiedEditorCode) {
        if (copiedEditorCode) {
            delay(1800)
            copiedEditorCode = false
        }
    }
    LaunchedEffect(copiedLogs) {
        if (copiedLogs) {
            delay(1800)
            copiedLogs = false
        }
    }

    val activeArtifact = remember(artifact, editedContent) {
        artifact.copy(content = editedContent)
    }
    val lineCount = remember(editedContent) { editedContent.lines().size }
    val sizeKbText = remember(editedContent) {
        val kb = editedContent.toByteArray().size / 1024.0
        if (kb < 1.0) "${editedContent.length} B" else String.format(Locale.US, "%.1f KB", kb)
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
    val errorLogCount = consoleLogs.count { it.level == "error" }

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
                    StudioGradientHairline(accent = colors.primary, alpha = 0.7f)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StudioInteractiveSurface(
                            onClick = onClose,
                            shape = CircleShape,
                            color = colors.secondary,
                            borderColor = colors.border,
                            pressedScale = 0.9f,
                            modifier = Modifier
                                .size(38.dp)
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
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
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
                                            fontSize = 9.5.sp,
                                            color = colors.primary,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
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
                                                .size(16.dp)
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

                        // Quick AI Refine button
                        StudioInteractiveSurface(
                            onClick = { showIterateDialog = true },
                            shape = CircleShape,
                            color = colors.primary.copy(alpha = 0.14f),
                            borderColor = colors.primary.copy(alpha = 0.4f),
                            pressedScale = 0.9f,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.AutoFixHigh,
                                    contentDescription = "Ubah dengan AI",
                                    tint = colors.primary,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }

                        // Promote / Send Artifact to Emergent IDE Workspace
                        StudioInteractiveSurface(
                            onClick = { onSendToWorkspace(activeArtifact) },
                            shape = CircleShape,
                            color = colors.emerald.copy(alpha = 0.14f),
                            borderColor = colors.emerald.copy(alpha = 0.4f),
                            pressedScale = 0.9f,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.RocketLaunch,
                                    contentDescription = "Buka di Emergent IDE",
                                    tint = colors.emerald,
                                    modifier = Modifier.size(17.dp),
                                )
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
                                .size(38.dp)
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
                                        modifier = Modifier.size(16.dp),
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
                                .size(38.dp)
                                .testTag("artifact_download_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.Download,
                                    contentDescription = "Simpan File",
                                    tint = colors.foreground,
                                    modifier = Modifier.size(17.dp),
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
                        StudioTabItem(
                            index = 2,
                            label = "Diff",
                            icon = Icons.Filled.Difference,
                            badge = diffLines.count { it.type != "context" }.takeIf { it > 0 && baselineForDiff.isNotEmpty() }?.toString(),
                            testTag = "artifact_tab_2",
                        ),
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
                    compactStacked = true,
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
                    0 -> ArtifactPreviewPane(
                        isPreviewable = isPreviewable,
                        activeArtifact = activeArtifact,
                        viewport = viewport,
                        onViewportChange = { viewport = it },
                        inspectorEnabled = inspectorEnabled,
                        onToggleInspector = {
                            inspectorEnabled = !inspectorEnabled
                            if (inspectorEnabled) {
                                onToast("Tap elemen pada preview untuk menandainya ke Composer")
                            }
                        },
                        onDisableInspector = { inspectorEnabled = false },
                        isDarkPreview = isDarkPreview,
                        onToggleDarkPreview = { isDarkPreview = !isDarkPreview },
                        runtimeError = runtimeError,
                        onRuntimeErrorChange = { runtimeError = it },
                        reloadNonce = reloadNonce,
                        onReload = {
                            runtimeError = null
                            reloadNonce += 1
                        },
                        consoleLogs = consoleLogs,
                        errorLogCount = errorLogCount,
                        onSelectTab = { selectedTab = it },
                        onSendToWorkspace = onSendToWorkspace,
                        onFixWithAi = onFixWithAi,
                        onAttachVisualTarget = onAttachVisualTarget,
                        mainHandler = mainHandler,
                        onWebViewReady = { webViewRef = it },
                    )

                    1 -> ArtifactCodePane(
                        artifact = artifact,
                        editedContent = editedContent,
                        onEditedContentChange = { editedContent = it },
                        lineCount = lineCount,
                        sizeKbText = sizeKbText,
                        hasUnsavedEdits = hasUnsavedEdits,
                        isPreviewable = isPreviewable,
                        copiedEditorCode = copiedEditorCode,
                        onCopyCode = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText(activeArtifact.title, editedContent))
                            copiedEditorCode = true
                        },
                        onSaveCode = { onSaveCode(artifact, editedContent) },
                        onResetCode = { editedContent = artifact.content },
                        onOpenPreview = { selectedTab = 0 },
                    )

                    2 -> ArtifactDiffPane(
                        baselineForDiff = baselineForDiff,
                        diffLines = diffLines,
                        diffChangesOnly = diffChangesOnly,
                        onToggleDiffChangesOnly = { diffChangesOnly = !diffChangesOnly },
                    )

                    else -> ArtifactConsolePane(
                        activeArtifact = activeArtifact,
                        consoleLogs = consoleLogs,
                        consoleFilter = consoleFilter,
                        onConsoleFilterChange = { consoleFilter = it },
                        copiedLogs = copiedLogs,
                        onCopyLogs = {
                            val allTxt = consoleLogs.joinToString("\n") { "[${it.level.uppercase()}] ${it.message}" }
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("console-logs", allTxt))
                            copiedLogs = true
                        },
                        onClearLogs = { consoleLogs.clear() },
                        onFixWithAi = onFixWithAi,
                    )
                }
            }
        }
    }

    if (showIterateDialog) {
        ArtifactIterateDialog(
            activeArtifact = activeArtifact,
            iteratePrompt = iteratePrompt,
            onIteratePromptChange = { iteratePrompt = it },
            onDismiss = { showIterateDialog = false },
            onApply = { instruction ->
                showIterateDialog = false
                iteratePrompt = ""
                onIterateWithAi(activeArtifact, instruction)
            },
        )
    }
}
