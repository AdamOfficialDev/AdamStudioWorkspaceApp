package com.adamstudio.workspace.ui.sheets.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.components.studioLazyVerticalScrollbar
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import kotlinx.coroutines.delay

@Composable
fun WorkspaceTerminalTab(
    workspace: VirtualWorkspace,
    terminalEntries: List<TerminalEntry>,
    terminalCwd: String,
    commandHistory: List<String>,
    vmTelemetry: DaytonaVmTelemetry?,
    daytonaBusy: Boolean,
    hasDaytonaKey: Boolean,
    selectedPort: Int,
    onDeployPreview: (Int) -> Unit,
    onSyncToDaytona: () -> Unit,
    onPullFromDaytona: () -> Unit,
    onFetchDevLogs: () -> Unit,
    onInspectVm: () -> Unit,
    onStopSandbox: () -> Unit,
    onClearTerminal: () -> Unit,
    onRunCommand: (String) -> Unit,
    onFixWithAi: (String, String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val hasVmActive = !workspace.daytonaSandboxId.isNullOrBlank()
    val terminalListState = rememberLazyListState()

    var terminalInput by remember { mutableStateOf("") }
    var historyCursor by remember { mutableIntStateOf(-1) }
    var showHistoryMenu by remember { mutableStateOf(false) }

    var filterKind by remember { mutableStateOf(TerminalFilterKind.ALL) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var commandCategory by remember { mutableStateOf(QuickCommandCategory.SCRIPTS) }

    var copiedSandboxId by remember { mutableStateOf(false) }
    var copiedAllLogs by remember { mutableStateOf(false) }
    var copiedEntryId by remember { mutableStateOf<String?>(null) }
    val expandedOutputIds = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(copiedSandboxId) {
        if (copiedSandboxId) {
            delay(1600)
            copiedSandboxId = false
        }
    }
    LaunchedEffect(copiedAllLogs) {
        if (copiedAllLogs) {
            delay(1600)
            copiedAllLogs = false
        }
    }
    LaunchedEffect(copiedEntryId) {
        if (copiedEntryId != null) {
            delay(1600)
            copiedEntryId = null
        }
    }

    val filteredEntries = remember(terminalEntries, filterKind, searchQuery) {
        val q = searchQuery.trim().lowercase()
        terminalEntries.filter { entry ->
            val kindOk = when (filterKind) {
                TerminalFilterKind.ALL -> true
                TerminalFilterKind.SUCCESS -> entry.kind == "success"
                TerminalFilterKind.ERROR -> entry.kind == "error"
                TerminalFilterKind.INFO -> entry.kind == "info" || entry.kind == "system" || entry.kind == "running"
            }
            val queryOk = q.isEmpty() ||
                entry.output.lowercase().contains(q) ||
                entry.command.orEmpty().lowercase().contains(q)
            kindOk && queryOk
        }
    }

    val lastEntryLen = filteredEntries.lastOrNull()?.output?.length ?: 0
    LaunchedEffect(filteredEntries.size, lastEntryLen) {
        if (filteredEntries.isNotEmpty()) {
            terminalListState.animateScrollToItem(filteredEntries.lastIndex)
        }
    }

    val packageScripts = remember(workspace.files["package.json"]?.content) {
        extractPackageJsonScripts(workspace.files["package.json"]?.content)
    }

    val quickCommands = remember(commandCategory, packageScripts, selectedPort) {
        when (commandCategory) {
            QuickCommandCategory.SCRIPTS -> buildList {
                add("npm install")
                packageScripts.forEach { script ->
                    add("npm run $script")
                }
                if (packageScripts.none { it == "build" }) add("npm run build")
                add("npx tsc --noEmit")
            }.distinct()

            QuickCommandCategory.VM_PORTS -> listOf(
                "ss -tlnp",
                "tail -n 60 /tmp/adam-dev.log",
                "ps aux | head -n 16",
                "curl -I http://127.0.0.1:$selectedPort",
                "fuser -k $selectedPort/tcp || true",
            )

            QuickCommandCategory.GIT -> listOf(
                "git status",
                "git log -n 8 --oneline",
                "git diff --stat",
                "git branch -a",
            )

            QuickCommandCategory.SYSTEM -> listOf(
                "df -h && free -m",
                "node -v && npm -v && python3 --version",
                "ls -la",
                "pwd",
                "cat package.json",
                "help",
            )
        }
    }

    fun submitCommand(raw: String = terminalInput) {
        val clean = raw.trim()
        if (clean.isEmpty() || daytonaBusy) return
        terminalInput = ""
        historyCursor = -1
        onRunCommand(clean)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        WorkspaceTerminalSessionStrip(
            workspace = workspace,
            terminalCwd = terminalCwd,
            vmTelemetry = vmTelemetry,
            daytonaBusy = daytonaBusy,
            hasVmActive = hasVmActive,
            selectedPort = selectedPort,
            copiedSandboxId = copiedSandboxId,
            context = context,
            onCopiedSandboxId = { copiedSandboxId = true },
            onRunCommand = onRunCommand,
        )

        WorkspaceTerminalActionBar(
            daytonaBusy = daytonaBusy,
            hasDaytonaKey = hasDaytonaKey,
            hasVmActive = hasVmActive,
            selectedPort = selectedPort,
            showSearch = showSearch,
            copiedAllLogs = copiedAllLogs,
            filteredEntries = filteredEntries,
            context = context,
            onDeployPreview = onDeployPreview,
            onSyncToDaytona = onSyncToDaytona,
            onPullFromDaytona = onPullFromDaytona,
            onFetchDevLogs = onFetchDevLogs,
            onInspectVm = onInspectVm,
            onStopSandbox = onStopSandbox,
            onToggleSearch = { showSearch = !showSearch },
            onCopiedAllLogs = { copiedAllLogs = true },
            onClearTerminal = onClearTerminal,
        )

        WorkspaceTerminalSearchPanel(
            visible = showSearch,
            searchQuery = searchQuery,
            filterKind = filterKind,
            onSearchQueryChange = { searchQuery = it },
            onFilterKindChange = { filterKind = it },
        )

        WorkspaceTerminalQuickCommandsDeck(
            commandCategory = commandCategory,
            quickCommands = quickCommands,
            daytonaBusy = daytonaBusy,
            onSelectCategory = { commandCategory = it },
            onRunQuickCommand = { submitCommand(it) },
        )

        HorizontalDivider(color = colors.border)

        if (filteredEntries.isEmpty()) {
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
                    modifier = Modifier.padding(24.dp),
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
                        text = if (terminalEntries.isEmpty()) {
                            "Terminal Daytona siap menerima perintah bash atau klik Deploy :$selectedPort."
                        } else {
                            "Tidak ada output terminal yang cocok dengan filter."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }
        } else {
            LazyColumn(
                state = terminalListState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(colors.codeBackground)
                    .studioLazyVerticalScrollbar(
                        listState = terminalListState,
                        thumbColor = colors.emerald,
                        trackColor = colors.border.copy(alpha = 0.35f),
                        width = 4.dp,
                        endPadding = 3.dp,
                    )
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filteredEntries, key = { it.id }) { entry ->
                    val isExpanded = expandedOutputIds[entry.id] ?: false
                    WorkspaceTerminalEntryCard(
                        entry = entry,
                        isExpanded = isExpanded,
                        isCopied = copiedEntryId == entry.id,
                        planTitle = workspace.plan?.title,
                        context = context,
                        modifier = Modifier.animateItem(),
                        onToggleExpand = { expandedOutputIds[entry.id] = !isExpanded },
                        onCopied = { copiedEntryId = entry.id },
                        onFixWithAi = onFixWithAi,
                    )
                }
            }
        }

        HorizontalDivider(color = colors.border)

        WorkspaceTerminalAccessoryAndDock(
            terminalCwd = terminalCwd,
            terminalInput = terminalInput,
            commandHistory = commandHistory,
            historyCursor = historyCursor,
            showHistoryMenu = showHistoryMenu,
            daytonaBusy = daytonaBusy,
            onTerminalInputChange = { terminalInput = it },
            onStepHistoryUp = {
                if (commandHistory.isNotEmpty()) {
                    val nextIdx = if (historyCursor < 0) {
                        commandHistory.lastIndex
                    } else {
                        (historyCursor - 1).coerceAtLeast(0)
                    }
                    historyCursor = nextIdx
                    terminalInput = commandHistory[nextIdx]
                }
            },
            onStepHistoryDown = {
                if (commandHistory.isNotEmpty() && historyCursor >= 0) {
                    if (historyCursor >= commandHistory.lastIndex) {
                        historyCursor = -1
                        terminalInput = ""
                    } else {
                        historyCursor += 1
                        terminalInput = commandHistory[historyCursor]
                    }
                }
            },
            onShowHistoryMenuChange = { showHistoryMenu = it },
            onSelectHistoryItem = { histCmd ->
                terminalInput = histCmd
                showHistoryMenu = false
            },
            onSubmitCommand = { submitCommand(it) },
        )
    }
}
