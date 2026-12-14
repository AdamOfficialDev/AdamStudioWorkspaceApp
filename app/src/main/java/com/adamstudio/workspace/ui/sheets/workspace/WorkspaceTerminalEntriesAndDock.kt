package com.adamstudio.workspace.ui.sheets.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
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
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.StudioColors
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun WorkspaceTerminalEntryCard(
    entry: TerminalEntry,
    isExpanded: Boolean,
    isCopied: Boolean,
    planTitle: String?,
    context: Context,
    modifier: Modifier = Modifier,
    onToggleExpand: () -> Unit,
    onCopied: () -> Unit,
    onFixWithAi: (String, String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val isRunningEntry = entry.kind == "running"
    val tint = when (entry.kind) {
        "error" -> colors.destructive
        "success" -> colors.emerald
        "info", "running" -> colors.primary
        else -> colors.mutedForeground
    }
    val outputLines = remember(entry.output) { entry.output.lines() }
    val isLong = outputLines.size > 26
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
        modifier = modifier.fillMaxWidth(),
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
                            onCopied()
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
                                tint = if (isCopied) colors.emerald else colors.mutedForeground,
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
                            onClick = onToggleExpand,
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
                                onFixWithAi(errPrompt, planTitle ?: "Daytona Workspace")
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

@Composable
internal fun WorkspaceTerminalAccessoryAndDock(
    terminalCwd: String,
    terminalInput: String,
    commandHistory: List<String>,
    historyCursor: Int,
    showHistoryMenu: Boolean,
    daytonaBusy: Boolean,
    onTerminalInputChange: (String) -> Unit,
    onStepHistoryUp: () -> Unit,
    onStepHistoryDown: () -> Unit,
    onShowHistoryMenuChange: (Boolean) -> Unit,
    onSelectHistoryItem: (String) -> Unit,
    onSubmitCommand: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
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
        StudioInteractiveSurface(
            onClick = onStepHistoryUp,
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

        StudioInteractiveSurface(
            onClick = onStepHistoryDown,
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

        Box {
            StudioInteractiveSurface(
                onClick = { onShowHistoryMenuChange(true) },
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
                onDismissRequest = { onShowHistoryMenuChange(false) },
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
                        onClick = { onSelectHistoryItem(histCmd) },
                    )
                }
            }
        }

        listOf("&&", "|", "~/adam-app", "cd ..", "clear", "help").forEach { token ->
            StudioInteractiveSurface(
                onClick = {
                    when (token) {
                        "clear", "help" -> onSubmitCommand(token)
                        else -> onTerminalInputChange(
                            if (terminalInput.isBlank()) "$token " else "$terminalInput $token "
                        )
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
                        onValueChange = onTerminalInputChange,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onSubmitCommand(terminalInput) }),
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
            onClick = { onSubmitCommand(terminalInput) },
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

private val ANSI_ESCAPE_REGEX = Regex("\u001B\\[[0-9;]*[a-zA-Z]")

internal fun formatTerminalOutput(raw: String, colors: StudioColors): AnnotatedString {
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

internal fun extractPackageJsonScripts(packageJson: String?): List<String> {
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

internal fun buildTerminalQuickCommands(
    category: QuickCommandCategory,
    workspace: VirtualWorkspace,
    terminalCwd: String,
    selectedPort: Int,
): List<String> {
    val primaryNodeDir = WorkspaceEngine.detectPrimaryNodeRootDir(workspace.files)
    val primaryPythonDir = WorkspaceEngine.detectPrimaryPythonRootDir(workspace.files)
    val pkgPath = when (primaryNodeDir) {
        null -> null
        "." -> "package.json"
        else -> "$primaryNodeDir/package.json"
    }
    val packageScripts = extractPackageJsonScripts(pkgPath?.let { workspace.files[it]?.content })

    return when (category) {
        QuickCommandCategory.SCRIPTS -> when {
            primaryNodeDir != null -> {
                val cleanCwd = terminalCwd.trim().trimEnd('/')
                val inTargetDir = primaryNodeDir == "." ||
                    cleanCwd == "~/adam-app/$primaryNodeDir" ||
                    cleanCwd.endsWith("/$primaryNodeDir")
                val prefix = if (!inTargetDir) "cd $primaryNodeDir && " else ""
                buildList {
                    add("${prefix}npm install")
                    packageScripts.forEach { script ->
                        add("${prefix}npm run $script")
                    }
                    if (packageScripts.none { it == "build" }) add("${prefix}npm run build")
                    add("${prefix}npx tsc --noEmit")
                }.distinct()
            }
            primaryPythonDir != null -> {
                val cleanCwd = terminalCwd.trim().trimEnd('/')
                val inPyDir = primaryPythonDir == "." ||
                    cleanCwd == "~/adam-app/$primaryPythonDir" ||
                    cleanCwd.endsWith("/$primaryPythonDir")
                val prefix = if (!inPyDir) "cd $primaryPythonDir && " else ""
                listOf(
                    "${prefix}pip install -r requirements.txt",
                    "${prefix}uvicorn app.main:app --host 0.0.0.0 --port $selectedPort --reload",
                    "${prefix}pytest",
                )
            }
            else -> listOf(
                "python3 -m http.server $selectedPort",
                "ls -la",
            )
        }

        QuickCommandCategory.VM_PORTS -> listOf(
            "ss -tlnp",
            "tail -n 60 /tmp/adam-dev.log",
            "tail -n 30 /tmp/adam-tunnel.log",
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

        QuickCommandCategory.SYSTEM -> {
            val inspectManifestCmd = when {
                primaryNodeDir == "." -> "cat package.json"
                primaryNodeDir != null -> "cat $primaryNodeDir/package.json"
                primaryPythonDir == "." -> "cat requirements.txt || cat pyproject.toml"
                primaryPythonDir != null -> "cat $primaryPythonDir/requirements.txt || cat $primaryPythonDir/pyproject.toml"
                else -> "ls -la"
            }
            listOf(
                "df -h && free -m",
                "node -v && npm -v && python3 --version",
                "ls -la",
                "pwd",
                inspectManifestCmd,
                "help",
            ).distinct()
        }
    }
}
