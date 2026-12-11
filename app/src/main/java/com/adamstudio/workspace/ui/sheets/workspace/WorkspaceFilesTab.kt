package com.adamstudio.workspace.ui.sheets.workspace

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.ui.components.IdeCodeEditor
import com.adamstudio.workspace.ui.components.SoraIdeCodeEditor
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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

    val contentSearchHits by produceState(
        initialValue = emptyList<WorkspaceSearchHit>(),
        key1 = workspace.files,
        key2 = fileSearchQuery,
        key3 = searchModeContent,
    ) {
        val q = fileSearchQuery.trim()
        value = if (!searchModeContent || q.length < 2) {
            emptyList()
        } else {
            withContext(Dispatchers.Default) {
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
    }

    val treeNodes = remember(filteredPaths, workspace.files, workspace.entryPath, expandedFolders.toMap(), fileSearchQuery) {
        buildExplorerNodes(
            paths = filteredPaths,
            workspace = workspace,
            expandedFolders = expandedFolders,
            forceExpandAll = fileSearchQuery.isNotBlank(),
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWideSplit = maxWidth >= 660.dp

        Column(modifier = Modifier.fillMaxSize()) {
            WorkspaceFileTabsBar(
                isWideSplit = isWideSplit,
                showExplorerDrawer = showExplorerDrawer,
                hasDaytonaKey = hasDaytonaKey,
                hasVmActive = hasVmActive,
                daytonaBusy = daytonaBusy,
                openTabs = openTabs,
                sortedPaths = sortedPaths,
                activePath = activePath,
                onToggleExplorerDrawer = { showExplorerDrawer = !showExplorerDrawer },
                onRequestCreateFile = onRequestCreateFile,
                onScaffoldConfigs = onScaffoldConfigs,
                onSyncToDaytona = onSyncToDaytona,
                onPullFromDaytona = onPullFromDaytona,
                onSelectActiveFile = onSelectActiveFile,
            )

            AnimatedVisibility(visible = !isWideSplit && showExplorerDrawer) {
                Surface(
                    color = colors.card,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 260.dp),
                ) {
                    WorkspaceExplorerPanel(
                        sortedPaths = sortedPaths,
                        activePath = activePath,
                        searchModeContent = searchModeContent,
                        fileSearchQuery = fileSearchQuery,
                        contentSearchHits = contentSearchHits,
                        treeNodes = treeNodes,
                        expandedFolders = expandedFolders,
                        modifier = Modifier.fillMaxSize(),
                        onToggleSearchMode = { searchModeContent = !searchModeContent },
                        onSearchQueryChange = { fileSearchQuery = it },
                        onRequestCreateFile = onRequestCreateFile,
                        onSelectActiveFile = onSelectActiveFile,
                        onCloseIfDrawer = { showExplorerDrawer = false },
                    )
                }
            }

            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (isWideSplit) {
                    WorkspaceExplorerPanel(
                        sortedPaths = sortedPaths,
                        activePath = activePath,
                        searchModeContent = searchModeContent,
                        fileSearchQuery = fileSearchQuery,
                        contentSearchHits = contentSearchHits,
                        treeNodes = treeNodes,
                        expandedFolders = expandedFolders,
                        modifier = Modifier.width(248.dp),
                        onToggleSearchMode = { searchModeContent = !searchModeContent },
                        onSearchQueryChange = { fileSearchQuery = it },
                        onRequestCreateFile = onRequestCreateFile,
                        onSelectActiveFile = onSelectActiveFile,
                    )
                    VerticalDivider(color = colors.border)
                }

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
                        WorkspaceFileBreadcrumbBar(
                            activeFile = activeFile,
                            useSoraEditor = useSoraEditor,
                            copiedActiveFile = copiedActiveFile,
                            context = context,
                            onToggleEditor = { useSoraEditor = !useSoraEditor },
                            onAskAiAboutFile = onAskAiAboutFile,
                            onStartRename = { path ->
                                renameTargetPath = path
                                renameDraft = path
                            },
                            onCopiedFile = { copiedActiveFile = true },
                            onRequestDelete = { confirmDeletePath = it },
                        )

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

    WorkspaceFileDialogs(
        confirmDeletePath = confirmDeletePath,
        renameTargetPath = renameTargetPath,
        renameDraft = renameDraft,
        onDismissDelete = { confirmDeletePath = null },
        onConfirmDelete = onDeleteFile,
        onDismissRename = { renameTargetPath = null },
        onRenameDraftChange = { renameDraft = it },
        onConfirmRename = onRenameFile,
    )
}
