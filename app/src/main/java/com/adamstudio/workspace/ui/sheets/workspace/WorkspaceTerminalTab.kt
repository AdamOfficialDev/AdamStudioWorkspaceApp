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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.studioLazyVerticalScrollbar
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.StudioColors
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class TerminalFilterKind(val label: String) {
    ALL("Semua"),
    SUCCESS("Sukses"),
    ERROR("Error"),
    INFO("Info"),
}

private enum class QuickCommandCategory(val label: String) {
    SCRIPTS("Scripts"),
    VM_PORTS("VM & Ports"),
    GIT("Git"),
    SYSTEM("System"),
}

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
        // 1. Live VM Session Strip (Sandbox ID, CWD, Runtime & Port Badges)
        Surface(
            color = colors.card,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    onClick = {
                        workspace.daytonaSandboxId?.let { sb ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("daytona-sandbox-id", sb))
                            copiedSandboxId = true
                        }
                    },
                    enabled = hasVmActive,
                    shape = RoundedCornerShape(8.dp),
                    color = if (hasVmActive) colors.emerald.copy(alpha = 0.12f) else colors.secondary,
                    border = BorderStroke(
                        1.dp,
                        if (hasVmActive) colors.emerald.copy(alpha = 0.36f) else colors.border,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        PulsingStatusDot(
                            color = if (hasVmActive) colors.emerald else colors.amber,
                            active = hasVmActive,
                            size = 6.dp,
                        )
                        Text(
                            text = when {
                                copiedSandboxId -> "ID Disalin"
                                hasVmActive -> "VM ${workspace.daytonaSandboxId.orEmpty().take(10)}"
                                else -> "VM Idle"
                            },
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (hasVmActive) colors.emerald else colors.mutedForeground,
                        )
                    }
                }

                // Active CWD breadcrumb pill (tap to cd ~/adam-app)
                Surface(
                    onClick = {
                        if (!daytonaBusy && terminalCwd != "~/adam-app") {
                            onRunCommand("cd ~/adam-app")
                        }
                    },
                    shape = RoundedCornerShape(8.dp),
                    color = colors.secondary,
                    border = BorderStroke(1.dp, colors.border),
                ) {
                    Text(
                        text = terminalCwd,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = colors.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }

                if (vmTelemetry != null) {
                    val serverUp = vmTelemetry.devServerRunning
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (serverUp) colors.primary.copy(alpha = 0.14f) else colors.secondary,
                        border = BorderStroke(
                            1.dp,
                            if (serverUp) colors.primary.copy(alpha = 0.36f) else colors.border,
                        ),
                    ) {
                        Text(
                            text = if (serverUp) {
                                val portsStr = vmTelemetry.listeningPorts.firstOrNull()?.let { ":$it" } ?: ":$selectedPort"
                                "Server $portsStr UP"
                            } else {
                                "Server OFF"
                            },
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (serverUp) colors.primary else colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }

                    if (vmTelemetry.nodeVersion != "-") {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colors.secondary,
                            border = BorderStroke(1.dp, colors.border),
                        ) {
                            Text(
                                text = "Node ${vmTelemetry.nodeVersion}",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.mutedForeground,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        // 2. Daytona VM Action Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StudioInteractiveSurface(
                onClick = { onDeployPreview(selectedPort) },
                enabled = !daytonaBusy,
                shape = RoundedCornerShape(10.dp),
                color = if (!daytonaBusy) colors.emerald else colors.secondary,
                borderColor = if (!daytonaBusy) colors.emerald else colors.border,
                pressedScale = 0.95f,
                modifier = Modifier.testTag("workspace_deploy_daytona_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = if (!daytonaBusy) colors.primaryForeground else colors.mutedForeground,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "Deploy :$selectedPort",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (!daytonaBusy) colors.primaryForeground else colors.mutedForeground,
                    )
                }
            }

            StudioInteractiveSurface(
                onClick = onSyncToDaytona,
                enabled = !daytonaBusy && hasDaytonaKey,
                shape = RoundedCornerShape(10.dp),
                color = colors.primary.copy(alpha = 0.14f),
                borderColor = colors.primary.copy(alpha = 0.4f),
                pressedScale = 0.95f,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Filled.CloudUpload, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                    Text(
                        text = "Sync",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                    )
                }
            }

            if (hasVmActive) {
                StudioInteractiveSurface(
                    onClick = onPullFromDaytona,
                    enabled = !daytonaBusy,
                    shape = RoundedCornerShape(10.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    pressedScale = 0.95f,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.CloudDownload, null, tint = colors.foreground, modifier = Modifier.size(14.dp))
                        Text(
                            text = "Pull",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.foreground,
                        )
                    }
                }

                StudioInteractiveSurface(
                    onClick = onFetchDevLogs,
                    enabled = !daytonaBusy,
                    shape = RoundedCornerShape(10.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    pressedScale = 0.95f,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.Description, null, tint = colors.amber, modifier = Modifier.size(14.dp))
                        Text(
                            text = "Logs",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.foreground,
                        )
                    }
                }

                StudioInteractiveSurface(
                    onClick = onInspectVm,
                    enabled = !daytonaBusy,
                    shape = RoundedCornerShape(10.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    pressedScale = 0.95f,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.MonitorHeart, null, tint = colors.emerald, modifier = Modifier.size(14.dp))
                        Text(
                            text = "Inspect",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.foreground,
                        )
                    }
                }

                StudioInteractiveSurface(
                    onClick = onStopSandbox,
                    shape = RoundedCornerShape(10.dp),
                    color = colors.destructive.copy(alpha = 0.14f),
                    borderColor = colors.destructive.copy(alpha = 0.4f),
                    pressedScale = 0.95f,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.Stop, null, tint = colors.destructive, modifier = Modifier.size(14.dp))
                        Text(
                            text = "Stop",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.destructive,
                        )
                    }
                }
            }

            StudioInteractiveSurface(
                onClick = { showSearch = !showSearch },
                shape = RoundedCornerShape(9.dp),
                color = if (showSearch) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                borderColor = if (showSearch) colors.primary.copy(alpha = 0.5f) else colors.border,
                pressedScale = 0.92f,
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = "Cari log terminal",
                        tint = if (showSearch) colors.primary else colors.mutedForeground,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }

            StudioInteractiveSurface(
                onClick = {
                    val fullTranscript = filteredEntries.joinToString("\n\n") { entry ->
                        val header = if (!entry.command.isNullOrBlank()) "$ ${entry.command}" else "[${entry.kind.uppercase()}]"
                        "$header\n${entry.output}"
                    }
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("daytona-terminal-log", fullTranscript))
                    copiedAllLogs = true
                },
                shape = RoundedCornerShape(9.dp),
                color = if (copiedAllLogs) colors.emerald.copy(alpha = 0.14f) else colors.secondary,
                borderColor = if (copiedAllLogs) colors.emerald.copy(alpha = 0.4f) else colors.border,
                pressedScale = 0.92f,
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.ContentCopy,
                        contentDescription = "Salin semua log",
                        tint = if (copiedAllLogs) colors.emerald else colors.mutedForeground,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }

            StudioInteractiveSurface(
                onClick = onClearTerminal,
                shape = RoundedCornerShape(9.dp),
                color = colors.secondary,
                borderColor = colors.border,
                pressedScale = 0.92f,
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.DeleteOutline,
                        contentDescription = "Bersihkan Terminal",
                        tint = colors.mutedForeground,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // 3. Filter Pills + Search Input (Collapsible)
        AnimatedVisibility(visible = showSearch) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.card)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StudioInputField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = "Cari perintah atau output di terminal…",
                    leadingIcon = Icons.Filled.Search,
                    monospace = true,
                    singleLine = true,
                    accent = colors.emerald,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TerminalFilterKind.entries.forEach { fk ->
                        val active = filterKind == fk
                        StudioInteractiveSurface(
                            onClick = { filterKind = fk },
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                            borderColor = if (active) colors.emerald.copy(alpha = 0.5f) else colors.border,
                            pressedScale = 0.94f,
                        ) {
                            Text(
                                text = fk.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) colors.emerald else colors.mutedForeground,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        // 4. Categorized Quick Command Deck
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.card),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 10.dp, end = 10.dp, top = 5.dp, bottom = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QuickCommandCategory.entries.forEach { cat ->
                    val active = commandCategory == cat
                    Surface(
                        onClick = { commandCategory = cat },
                        shape = RoundedCornerShape(6.dp),
                        color = if (active) colors.primary.copy(alpha = 0.16f) else Color.Transparent,
                    ) {
                        Text(
                            text = cat.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) colors.primary else colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 10.dp, end = 10.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                quickCommands.forEach { cmd ->
                    StudioInteractiveSurface(
                        onClick = { submitCommand(cmd) },
                        enabled = !daytonaBusy,
                        shape = RoundedCornerShape(8.dp),
                        color = colors.secondary.copy(alpha = 0.72f),
                        borderColor = colors.border,
                        pressedScale = 0.94f,
                    ) {
                        Text(
                            text = cmd,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = if (!daytonaBusy) colors.foreground else colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = colors.border)

        // 5. Terminal Output Log Stream with Visible Scrollbar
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
                    val isRunningEntry = entry.kind == "running"
                    val tint = when (entry.kind) {
                        "error" -> colors.destructive
                        "success" -> colors.emerald
                        "info", "running" -> colors.primary
                        else -> colors.mutedForeground
                    }
                    val outputLines = remember(entry.output) { entry.output.lines() }
                    val isLong = outputLines.size > 26
                    val isExpanded = expandedOutputIds[entry.id] ?: false
                    val displayText = remember(entry.output, isLong, isExpanded) {
                        if (isLong && !isExpanded) {
                            outputLines.take(20).joinToString("\n") + "\n… (+${outputLines.size - 20} baris tersembunyi)"
                        } else {
                            entry.output
                        }
                    }
                    val styledOutput = remember(displayText, colors) {
                        formatTerminalOutput(displayText, colors)
                    }
                    val timeLabel = remember(entry.timestamp) {
                        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(entry.timestamp))
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.card,
                        border = BorderStroke(1.dp, tint.copy(alpha = if (isRunningEntry) 0.55f else 0.3f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateItem(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (isRunningEntry) {
                                        PulsingStatusDot(color = colors.primary, active = true, size = 7.dp)
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(6.5.dp)
                                                .background(tint, CircleShape),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        if (!entry.cwd.isNullOrBlank() && !entry.command.isNullOrBlank()) {
                                            Text(
                                                text = entry.cwd,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.5.sp,
                                                color = colors.mutedForeground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = if (!entry.command.isNullOrBlank()) "$ ${entry.command}" else entry.kind.uppercase(),
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 12.sp,
                                            color = tint,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        text = timeLabel,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        color = colors.mutedForeground,
                                    )
                                    if (isRunningEntry) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = colors.primary.copy(alpha = 0.14f),
                                        ) {
                                            Text(
                                                text = "RUNNING",
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = colors.primary,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                            )
                                        }
                                    } else if (entry.exitCode != null) {
                                        val ok = entry.exitCode == 0
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = (if (ok) colors.emerald else colors.destructive).copy(alpha = 0.14f),
                                        ) {
                                            Text(
                                                text = "EXIT ${entry.exitCode}",
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (ok) colors.emerald else colors.destructive,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    if (entry.durationMs != null) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = colors.secondary,
                                        ) {
                                            Text(
                                                text = if (entry.durationMs >= 1000) {
                                                    String.format(Locale.US, "%.1fs", entry.durationMs / 1000.0)
                                                } else {
                                                    "${entry.durationMs}ms"
                                                },
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.5.sp,
                                                color = colors.mutedForeground,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    StudioInteractiveSurface(
                                        onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("terminal-output", entry.output))
                                            copiedEntryId = entry.id
                                        },
                                        shape = RoundedCornerShape(6.dp),
                                        color = colors.secondary,
                                        borderColor = colors.border,
                                        pressedScale = 0.9f,
                                        modifier = Modifier.size(25.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Filled.ContentCopy,
                                                contentDescription = "Salin output",
                                                tint = if (copiedEntryId == entry.id) colors.emerald else colors.mutedForeground,
                                                modifier = Modifier.size(12.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            SelectionContainer {
                                Text(
                                    text = styledOutput,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp,
                                    lineHeight = 17.sp,
                                    color = colors.foreground,
                                )
                            }

                            if (isLong || (entry.exitCode != null && entry.exitCode != 0)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (isLong) {
                                        StudioInteractiveSurface(
                                            onClick = { expandedOutputIds[entry.id] = !isExpanded },
                                            shape = RoundedCornerShape(7.dp),
                                            color = colors.secondary,
                                            borderColor = colors.border,
                                            pressedScale = 0.95f,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(
                                                    if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                                    contentDescription = null,
                                                    tint = colors.mutedForeground,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                Text(
                                                    text = if (isExpanded) "Ringkas (${outputLines.size} baris)" else "Lihat semua (${outputLines.size} baris)",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontSize = 10.sp,
                                                    color = colors.mutedForeground,
                                                )
                                            }
                                        }
                                    }
                                    if (entry.exitCode != null && entry.exitCode != 0) {
                                        StudioInteractiveSurface(
                                            onClick = {
                                                val errPrompt = buildString {
                                                    appendLine("Perintah Daytona gagal (exit ${entry.exitCode}):")
                                                    entry.command?.let { appendLine("$ $it") }
                                                    append(entry.output.take(1500))
                                                }
                                                onFixWithAi(errPrompt, workspace.plan?.title ?: "Daytona Workspace")
                                            },
                                            shape = RoundedCornerShape(7.dp),
                                            color = colors.primary.copy(alpha = 0.14f),
                                            borderColor = colors.primary.copy(alpha = 0.42f),
                                            pressedScale = 0.95f,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(
                                                    Icons.Filled.AutoFixHigh,
                                                    contentDescription = null,
                                                    tint = colors.primary,
                                                    modifier = Modifier.size(13.dp),
                                                )
                                                Text(
                                                    text = "Fix dengan AI",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primary,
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

        HorizontalDivider(color = colors.border)

        // 6. Pro Shell Accessory Bar (History Stepper + Snippets + Quick Tokens)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            // Up History
            StudioInteractiveSurface(
                onClick = {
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
                enabled = commandHistory.isNotEmpty(),
                shape = RoundedCornerShape(7.dp),
                color = colors.secondary,
                borderColor = colors.border,
                pressedScale = 0.92f,
            ) {
                Box(modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)) {
                    Icon(Icons.Filled.KeyboardArrowUp, "Riwayat Sebelumnya", tint = colors.foreground, modifier = Modifier.size(15.dp))
                }
            }

            // Down History
            StudioInteractiveSurface(
                onClick = {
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
                enabled = commandHistory.isNotEmpty() && historyCursor >= 0,
                shape = RoundedCornerShape(7.dp),
                color = colors.secondary,
                borderColor = colors.border,
                pressedScale = 0.92f,
            ) {
                Box(modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)) {
                    Icon(Icons.Filled.KeyboardArrowDown, "Riwayat Berikutnya", tint = colors.foreground, modifier = Modifier.size(15.dp))
                }
            }

            // Recent Command History Dropdown
            Box {
                StudioInteractiveSurface(
                    onClick = { showHistoryMenu = true },
                    enabled = commandHistory.isNotEmpty(),
                    shape = RoundedCornerShape(7.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    pressedScale = 0.94f,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.History, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                        Text(
                            text = "Riwayat (${commandHistory.size})",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.foreground,
                        )
                    }
                }
                DropdownMenu(
                    expanded = showHistoryMenu,
                    onDismissRequest = { showHistoryMenu = false },
                    containerColor = colors.popover,
                ) {
                    commandHistory.asReversed().take(12).forEach { histCmd ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "$ $histCmd",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.5.sp,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            onClick = {
                                terminalInput = histCmd
                                showHistoryMenu = false
                            },
                        )
                    }
                }
            }

            listOf("&&", "|", "~/adam-app", "cd ..", "clear", "help").forEach { token ->
                StudioInteractiveSurface(
                    onClick = {
                        when (token) {
                            "clear", "help" -> submitCommand(token)
                            else -> terminalInput = if (terminalInput.isBlank()) "$token " else "$terminalInput $token "
                        }
                    },
                    shape = RoundedCornerShape(7.dp),
                    color = colors.background,
                    borderColor = colors.border,
                    pressedScale = 0.93f,
                ) {
                    Text(
                        text = token,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // 7. Interactive Prompt Dock
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.card)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.codeBackground,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 11.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "${terminalCwd.substringAfterLast('/').ifBlank { "~" }} $",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.emerald,
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (terminalInput.isEmpty()) {
                            Text(
                                text = "Ketik perintah bash…",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 12.sp,
                                color = colors.mutedForeground.copy(alpha = 0.68f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = terminalInput,
                            onValueChange = { terminalInput = it },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { submitCommand() }),
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 12.sp,
                                color = colors.foreground,
                            ),
                            cursorBrush = SolidColor(colors.emerald),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("workspace_terminal_input"),
                        )
                    }
                }
            }

            val canRun = !daytonaBusy && terminalInput.isNotBlank()
            val sendBg by animateColorAsState(
                targetValue = if (canRun) colors.emerald else colors.secondary,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "term_send_bg",
            )
            StudioInteractiveSurface(
                onClick = { submitCommand() },
                enabled = canRun,
                shape = RoundedCornerShape(14.dp),
                color = sendBg,
                borderColor = if (canRun) colors.emerald else colors.border,
                pressedScale = 0.92f,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("workspace_terminal_run_button"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Jalankan Perintah",
                        tint = if (canRun) colors.primaryForeground else colors.mutedForeground,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private val ANSI_ESCAPE_REGEX = Regex("\u001B\\[[0-9;]*[a-zA-Z]")

private fun formatTerminalOutput(raw: String, colors: StudioColors): AnnotatedString {
    val clean = raw.replace(ANSI_ESCAPE_REGEX, "")
    return buildAnnotatedString {
        val lines = clean.split('\n')
        lines.forEachIndexed { idx, line ->
            val lower = line.lowercase()
            val start = length
            append(line)
            val end = length
            when {
                lower.contains("error") || lower.contains("err!") || lower.contains("fatal") ||
                    lower.contains("failed") || lower.contains("exception") || line.startsWith("✗") -> {
                    addStyle(SpanStyle(color = colors.destructive, fontWeight = FontWeight.Medium), start, end)
                }
                lower.contains("warn") || lower.contains("deprecated") -> {
                    addStyle(SpanStyle(color = colors.amber), start, end)
                }
                line.startsWith("READY ") || line.startsWith("✓") || lower.contains("http://") ||
                    lower.contains("https://") || lower.contains("listening on") -> {
                    addStyle(SpanStyle(color = colors.emerald, fontWeight = FontWeight.Medium), start, end)
                }
                line.startsWith("+") && !line.startsWith("+++") -> {
                    addStyle(SpanStyle(color = colors.emerald), start, end)
                }
                line.startsWith("-") && !line.startsWith("---") -> {
                    addStyle(SpanStyle(color = colors.destructive), start, end)
                }
                line.startsWith("$ ") || line.startsWith("# ") -> {
                    addStyle(SpanStyle(color = colors.primary, fontWeight = FontWeight.SemiBold), start, end)
                }
            }
            if (idx < lines.lastIndex) append('\n')
        }
    }
}

private fun extractPackageJsonScripts(packageJson: String?): List<String> {
    if (packageJson.isNullOrBlank()) return emptyList()
    return runCatching {
        val obj = JSONObject(packageJson)
        val scripts = obj.optJSONObject("scripts") ?: return@runCatching emptyList()
        buildList {
            val keys = scripts.keys()
            while (keys.hasNext()) {
                add(keys.next())
            }
        }
    }.getOrDefault(emptyList())
}
