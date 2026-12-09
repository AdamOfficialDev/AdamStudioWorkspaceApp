package com.adamstudio.workspace.ui.sheets.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.components.IdeCodeEditor
import com.adamstudio.workspace.ui.components.SoraIdeCodeEditor
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.studioVerticalScrollbar
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.StudioColors
import kotlinx.coroutines.delay

private sealed interface ExplorerNode {
    val fullPath: String
    val name: String
    val depth: Int

    data class FolderNode(
        override val fullPath: String,
        override val name: String,
        override val depth: Int,
        val fileCount: Int,
    ) : ExplorerNode

    data class FileNode(
        override val fullPath: String,
        override val name: String,
        override val depth: Int,
        val isEntry: Boolean,
        val lineCount: Int,
    ) : ExplorerNode
}

private data class WorkspaceSearchHit(
    val path: String,
    val lineNum: Int,
    val preview: String,
)

@Composable
fun WorkspaceFilesTab(
    workspace: VirtualWorkspace,
    daytonaBusy: Boolean,
    hasDaytonaKey: Boolean,
    onSelectActiveFile: (String) -> Unit,
    onEditFile: (String, String) -> Unit,
    onRequestCreateFile: (String) -> Unit,
    onRenameFile: (String, String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onScaffoldConfigs: () -> Unit,
    onSyncToDaytona: () -> Unit,
    onPullFromDaytona: () -> Unit,
    onAskAiAboutFile: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val hasVmActive = !workspace.daytonaSandboxId.isNullOrBlank()

    val sortedPaths = remember(workspace.files) { workspace.files.keys.sorted() }
    val activePath = remember(workspace.activePath, sortedPaths) {
        if (workspace.activePath.isNotBlank() && workspace.files.containsKey(workspace.activePath)) {
            workspace.activePath
        } else {
            sortedPaths.firstOrNull().orEmpty()
        }
    }
    val activeFile = workspace.files[activePath]

    val openTabs = remember(workspace.projectId) { mutableStateListOf<String>() }
    LaunchedEffect(activePath, sortedPaths) {
        if (activePath.isNotBlank() && !openTabs.contains(activePath)) {
            openTabs.add(activePath)
        }
        openTabs.removeAll { !workspace.files.containsKey(it) }
    }

    var showExplorerDrawer by remember { mutableStateOf(false) }
    var useSoraEditor by remember { mutableStateOf(true) }
    var searchModeContent by remember { mutableStateOf(false) }
    var fileSearchQuery by remember { mutableStateOf("") }
    var copiedActiveFile by remember(activePath) { mutableStateOf(false) }
    var confirmDeletePath by remember { mutableStateOf<String?>(null) }
    var renameTargetPath by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    val expandedFolders = remember(workspace.projectId) {
        mutableStateMapOf<String, Boolean>().apply {
            put("src", true)
            put("src/components", true)
        }
    }

    LaunchedEffect(copiedActiveFile) {
        if (copiedActiveFile) {
            delay(1800)
            copiedActiveFile = false
        }
    }

    val filteredPaths = remember(sortedPaths, fileSearchQuery) {
        val q = fileSearchQuery.trim()
        if (q.isEmpty()) sortedPaths else sortedPaths.filter { it.contains(q, ignoreCase = true) }
    }

    val contentSearchHits = remember(workspace.files, fileSearchQuery, searchModeContent) {
        val q = fileSearchQuery.trim()
        if (!searchModeContent || q.length < 2) {
            emptyList()
        } else {
            buildList {
                for (path in sortedPaths) {
                    val file = workspace.files[path] ?: continue
                    val lines = file.content.lines()
                    for (idx in lines.indices) {
                        if (lines[idx].contains(q, ignoreCase = true)) {
                            add(WorkspaceSearchHit(path = path, lineNum = idx + 1, preview = lines[idx].trim()))
                            if (size >= 60) return@buildList
                        }
                    }
                }
            }
        }
    }

    val treeNodes = remember(filteredPaths, workspace.files, workspace.entryPath, expandedFolders.toMap(), fileSearchQuery) {
        buildExplorerNodes(
            paths = filteredPaths,
            workspace = workspace,
            expandedFolders = expandedFolders,
            forceExpandAll = fileSearchQuery.isNotBlank(),
        )
    }

    @Composable
    fun ExplorerPanelContent(modifier: Modifier = Modifier, onCloseIfDrawer: () -> Unit = {}) {
        val treeScrollState = rememberScrollState()
        Column(
            modifier = modifier
                .fillMaxHeight()
                .background(colors.card),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardElevated)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Filled.AccountTree, null, tint = colors.emerald, modifier = Modifier.size(14.dp))
                    Text(
                        text = "Explorer (${sortedPaths.size})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    StudioInteractiveSurface(
                        onClick = { searchModeContent = !searchModeContent },
                        shape = RoundedCornerShape(7.dp),
                        color = if (searchModeContent) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                        borderColor = if (searchModeContent) colors.primary.copy(alpha = 0.45f) else colors.border,
                        pressedScale = 0.93f,
                    ) {
                        Text(
                            text = if (searchModeContent) "Grep" else "Path",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (searchModeContent) colors.primary else colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                    StudioInteractiveSurface(
                        onClick = { onRequestCreateFile("src/components/NewComponent.tsx") },
                        shape = RoundedCornerShape(7.dp),
                        color = colors.emerald.copy(alpha = 0.15f),
                        borderColor = colors.emerald.copy(alpha = 0.4f),
                        pressedScale = 0.93f,
                    ) {
                        Box(modifier = Modifier.padding(4.dp)) {
                            Icon(Icons.Filled.Add, "Tambah file", tint = colors.emerald, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                StudioInputField(
                    value = fileSearchQuery,
                    onValueChange = { fileSearchQuery = it },
                    placeholder = if (searchModeContent) "Cari teks di kode…" else "Filter path file…",
                    leadingIcon = Icons.Filled.Search,
                    monospace = true,
                    singleLine = true,
                    accent = colors.emerald,
                )
            }

            HorizontalDivider(color = colors.border)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(treeScrollState)
                    .studioVerticalScrollbar(
                        scrollState = treeScrollState,
                        thumbColor = colors.emerald,
                        trackColor = colors.border.copy(alpha = 0.35f),
                    )
                    .padding(vertical = 4.dp),
            ) {
                if (searchModeContent) {
                    if (fileSearchQuery.trim().length < 2) {
                        Text(
                            text = "Ketik minimal 2 karakter untuk mencari di semua isi file.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(12.dp),
                        )
                    } else if (contentSearchHits.isEmpty()) {
                        Text(
                            text = "Tidak ada kecocokan untuk \"$fileSearchQuery\".",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(12.dp),
                        )
                    } else {
                        contentSearchHits.forEach { hit ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelectActiveFile(hit.path)
                                        onCloseIfDrawer()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "${hit.path}:${hit.lineNum}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = hit.preview,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    color = colors.mutedForeground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            HorizontalDivider(color = colors.border.copy(alpha = 0.45f))
                        }
                    }
                } else {
                    treeNodes.forEach { node ->
                        when (node) {
                            is ExplorerNode.FolderNode -> {
                                val expanded = fileSearchQuery.isNotBlank() || (expandedFolders[node.fullPath] ?: true)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { expandedFolders[node.fullPath] = !expanded }
                                        .padding(
                                            start = (8 + node.depth * 14).dp,
                                            end = 8.dp,
                                            top = 6.dp,
                                            bottom = 6.dp,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = colors.mutedForeground,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Icon(
                                        if (expanded) Icons.Filled.FolderOpen else Icons.Filled.Folder,
                                        contentDescription = null,
                                        tint = colors.amber,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = node.name,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${node.fileCount}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = colors.mutedForeground,
                                    )
                                    Icon(
                                        Icons.Filled.Add,
                                        contentDescription = "Buat file di ${node.fullPath}",
                                        tint = colors.mutedForeground,
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clickable {
                                                onRequestCreateFile("${node.fullPath}/NewFile.tsx")
                                            },
                                    )
                                }
                            }

                            is ExplorerNode.FileNode -> {
                                val selected = node.fullPath == activePath
                                val dotColor = fileExtensionDotColor(node.fullPath, colors)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            if (selected) colors.emerald.copy(alpha = 0.14f) else Color.Transparent,
                                        )
                                        .clickable {
                                            onSelectActiveFile(node.fullPath)
                                            onCloseIfDrawer()
                                        }
                                        .padding(
                                            start = (14 + node.depth * 14).dp,
                                            end = 10.dp,
                                            top = 6.dp,
                                            bottom = 6.dp,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.5.dp)
                                            .background(dotColor, CircleShape),
                                    )
                                    Text(
                                        text = node.name,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) colors.emerald else colors.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (node.isEntry) {
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = colors.primary.copy(alpha = 0.16f),
                                        ) {
                                            Text(
                                                text = "ENTRY",
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 8.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = colors.primary,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                            )
                                        }
                                    } else {
                                        Text(
                                            text = "${node.lineCount}",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            color = colors.mutedForeground.copy(alpha = 0.7f),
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

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWideSplit = maxWidth >= 660.dp

        Column(modifier = Modifier.fillMaxSize()) {
            // Top IDE Action Bar + Open File Tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardElevated)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!isWideSplit) {
                    StudioInteractiveSurface(
                        onClick = { showExplorerDrawer = !showExplorerDrawer },
                        shape = RoundedCornerShape(9.dp),
                        color = if (showExplorerDrawer) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                        borderColor = if (showExplorerDrawer) colors.emerald.copy(alpha = 0.5f) else colors.border,
                        pressedScale = 0.94f,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                Icons.Filled.AccountTree,
                                contentDescription = "Toggle File Explorer",
                                tint = if (showExplorerDrawer) colors.emerald else colors.foreground,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Tree",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (showExplorerDrawer) colors.emerald else colors.foreground,
                            )
                        }
                    }
                }

                StudioInteractiveSurface(
                    onClick = { onRequestCreateFile("src/components/Widget.tsx") },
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

                    if (hasVmActive) {
                        StudioInteractiveSurface(
                            onClick = onPullFromDaytona,
                            enabled = !daytonaBusy,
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
                                Icon(Icons.Filled.CloudDownload, null, modifier = Modifier.size(13.dp), tint = colors.foreground)
                                Text(
                                    text = "Pull",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.foreground,
                                )
                            }
                        }
                    }
                }

                // Open tabs
                val tabsToShow = if (openTabs.isNotEmpty()) openTabs.toList() else sortedPaths.take(6)
                tabsToShow.forEach { path ->
                    val selected = path == activePath
                    val fileName = path.substringAfterLast('/')
                    val dotColor = fileExtensionDotColor(path, colors)
                    val tabBg by animateColorAsState(
                        targetValue = if (selected) colors.secondary else colors.background,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "open_tab_bg",
                    )
                    val tabBorder by animateColorAsState(
                        targetValue = if (selected) colors.emerald.copy(alpha = 0.65f) else colors.border,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "open_tab_border",
                    )
                    StudioInteractiveSurface(
                        onClick = { onSelectActiveFile(path) },
                        shape = RoundedCornerShape(9.dp),
                        color = tabBg,
                        borderColor = tabBorder,
                        pressedScale = 0.95f,
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 9.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(dotColor, CircleShape),
                            )
                            Text(
                                text = fileName,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) colors.emerald else colors.foreground,
                            )
                            if (openTabs.size > 1) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Tutup tab $fileName",
                                    tint = colors.mutedForeground,
                                    modifier = Modifier
                                        .size(13.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            openTabs.remove(path)
                                            if (path == activePath) {
                                                openTabs.lastOrNull()?.let { onSelectActiveFile(it) }
                                            }
                                        },
                                )
                            }
                        }
                    }
                }
            }

            // Collapsible File Explorer panel on compact screens
            AnimatedVisibility(visible = !isWideSplit && showExplorerDrawer) {
                Surface(
                    color = colors.card,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 260.dp),
                ) {
                    ExplorerPanelContent(
                        modifier = Modifier.fillMaxSize(),
                        onCloseIfDrawer = { showExplorerDrawer = false },
                    )
                }
            }

            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (isWideSplit) {
                    ExplorerPanelContent(modifier = Modifier.width(248.dp))
                    VerticalDivider(color = colors.border)
                }

                // Code Editor Area
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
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
                                        onClick = { onRequestCreateFile("src/App.tsx") },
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
                        // Breadcrumb & File Operations Bar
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
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                StudioInteractiveSurface(
                                    onClick = { useSoraEditor = !useSoraEditor },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (useSoraEditor) colors.emerald.copy(alpha = 0.14f) else colors.secondary,
                                    borderColor = if (useSoraEditor) colors.emerald.copy(alpha = 0.4f) else colors.border,
                                    pressedScale = 0.92f,
                                ) {
                                    Text(
                                        text = if (useSoraEditor) "Sora" else "Lite",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (useSoraEditor) colors.emerald else colors.mutedForeground,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                                    )
                                }

                                StudioInteractiveSurface(
                                    onClick = { onAskAiAboutFile(activeFile.path) },
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.primary.copy(alpha = 0.14f),
                                    borderColor = colors.primary.copy(alpha = 0.36f),
                                    pressedScale = 0.92f,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.AutoAwesome, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                                        Text(
                                            text = "AI",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primary,
                                        )
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = {
                                        renameTargetPath = activeFile.path
                                        renameDraft = activeFile.path
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                    pressedScale = 0.92f,
                                    modifier = Modifier.size(31.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Filled.DriveFileRenameOutline,
                                            contentDescription = "Ubah nama / pindah path",
                                            tint = colors.foreground,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }

                                StudioAnimatedCopyPill(
                                    copied = copiedActiveFile,
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText(activeFile.path, activeFile.content))
                                        copiedActiveFile = true
                                    },
                                )

                                StudioInteractiveSurface(
                                    onClick = { confirmDeletePath = activeFile.path },
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.destructive.copy(alpha = 0.12f),
                                    borderColor = colors.destructive.copy(alpha = 0.35f),
                                    pressedScale = 0.92f,
                                    modifier = Modifier.size(31.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Filled.Delete,
                                            contentDescription = "Hapus file",
                                            tint = colors.destructive,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }

                        if (useSoraEditor) {
                            SoraIdeCodeEditor(
                                value = activeFile.content,
                                onValueChange = { onEditFile(activeFile.path, it) },
                                language = activeFile.language,
                                editorTestTag = "workspace_file_editor",
                                accentColor = colors.emerald,
                                modifier = Modifier.weight(1f),
                            )
                        } else {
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
            }
        }
    }

    confirmDeletePath?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDeletePath = null },
            containerColor = colors.popover,
            title = { Text("Hapus File?", color = colors.foreground) },
            text = {
                Text(
                    text = "File '$target' akan dihapus dari workspace lokal dan ditandai untuk dihapus saat sync ke Daytona VM.",
                    color = colors.mutedForeground,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteFile(target)
                        confirmDeletePath = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.destructive),
                ) {
                    Text("Hapus", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeletePath = null }) {
                    Text("Batal", color = colors.mutedForeground)
                }
            },
        )
    }

    renameTargetPath?.let { oldPath ->
        StudioAnimatedDialogShell(
            onDismiss = { renameTargetPath = null },
            maxWidth = 440.dp,
            maxHeight = 320.dp,
            accentColor = colors.primary,
        ) {
            StudioDialogHeader(
                icon = Icons.Filled.DriveFileRenameOutline,
                title = "Pindah / Ubah Nama File",
                subtitle = "Tentukan path relatif baru di virtual workspace.",
                accent = colors.primary,
                onDismiss = { renameTargetPath = null },
            )
            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                StudioInputField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = "Path Baru",
                    placeholder = oldPath,
                    leadingIcon = Icons.Filled.DriveFileRenameOutline,
                    monospace = true,
                    singleLine = true,
                    accent = colors.primary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StudioSecondaryButton(
                        text = "Batal",
                        onClick = { renameTargetPath = null },
                        modifier = Modifier.weight(1f),
                    )
                    StudioPrimaryButton(
                        text = "Simpan",
                        accent = colors.primary,
                        enabled = WorkspaceEngine.normalizeWorkspacePath(renameDraft).let { it.isNotEmpty() && it != oldPath },
                        onClick = {
                            onRenameFile(oldPath, renameDraft)
                            renameTargetPath = null
                        },
                        modifier = Modifier.weight(1.25f),
                    )
                }
            }
        }
    }
}

private fun buildExplorerNodes(
    paths: List<String>,
    workspace: VirtualWorkspace,
    expandedFolders: Map<String, Boolean>,
    forceExpandAll: Boolean,
): List<ExplorerNode> {
    if (paths.isEmpty()) return emptyList()

    val folderFileCounts = mutableMapOf<String, Int>()
    val allFolders = sortedSetOf<String>()
    for (path in paths) {
        val parts = path.split('/')
        var prefix = ""
        for (i in 0 until parts.size - 1) {
            prefix = if (prefix.isEmpty()) parts[i] else "$prefix/${parts[i]}"
            allFolders.add(prefix)
            folderFileCounts[prefix] = (folderFileCounts[prefix] ?: 0) + 1
        }
    }

    val out = mutableListOf<ExplorerNode>()

    fun walk(parentFolder: String, depth: Int) {
        val childFolders = allFolders.filter { folder ->
            if (parentFolder.isEmpty()) {
                !folder.contains('/')
            } else {
                folder.startsWith("$parentFolder/") && !folder.removePrefix("$parentFolder/").contains('/')
            }
        }.sorted()

        for (folder in childFolders) {
            out.add(
                ExplorerNode.FolderNode(
                    fullPath = folder,
                    name = folder.substringAfterLast('/'),
                    depth = depth,
                    fileCount = folderFileCounts[folder] ?: 0,
                )
            )
            val expanded = forceExpandAll || (expandedFolders[folder] ?: true)
            if (expanded) {
                walk(folder, depth + 1)
            }
        }

        val childFiles = paths.filter { path ->
            if (parentFolder.isEmpty()) {
                !path.contains('/')
            } else {
                path.startsWith("$parentFolder/") && !path.removePrefix("$parentFolder/").contains('/')
            }
        }.sorted()

        for (filePath in childFiles) {
            val file = workspace.files[filePath]
            out.add(
                ExplorerNode.FileNode(
                    fullPath = filePath,
                    name = filePath.substringAfterLast('/'),
                    depth = depth,
                    isEntry = filePath == workspace.entryPath,
                    lineCount = file?.content?.lines()?.size ?: 0,
                )
            )
        }
    }

    walk("", 0)
    return out
}

internal fun fileExtensionDotColor(
    path: String,
    colors: StudioColors,
): Color {
    val lower = path.lowercase()
    return when {
        lower.endsWith(".tsx") || lower.endsWith(".ts") || lower.endsWith(".jsx") || lower.endsWith(".js") -> colors.primary
        lower.endsWith(".html") || lower.endsWith(".css") || lower.endsWith(".scss") -> colors.emerald
        lower.endsWith(".json") || lower.endsWith(".md") || lower.endsWith(".yml") -> colors.amber
        else -> colors.mutedForeground
    }
}
