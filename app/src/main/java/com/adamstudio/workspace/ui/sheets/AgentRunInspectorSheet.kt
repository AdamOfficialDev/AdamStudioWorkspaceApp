package com.adamstudio.workspace.ui.sheets

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.AgentAttemptLog
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.ui.components.BackgroundMetricBadge
import com.adamstudio.workspace.ui.components.BackgroundRunPipelineTrack
import com.adamstudio.workspace.ui.components.MarkdownRenderer
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioSegmentedTabBar
import com.adamstudio.workspace.ui.components.StudioTabItem
import com.adamstudio.workspace.ui.components.ToolTraceCard
import com.adamstudio.workspace.ui.components.ToolTraceCategory
import com.adamstudio.workspace.ui.components.formatBackgroundDuration
import com.adamstudio.workspace.ui.components.formatToolDuration
import com.adamstudio.workspace.ui.components.rememberToolVisualMeta
import com.adamstudio.workspace.ui.components.resolveBackgroundRunStage
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay

private val QUICK_STEERING_PRESETS = listOf(
    "Fokus error terakhir",
    "Cek tampilan mobile",
    "Verifikasi build sekarang",
    "Ringkas & finalisasi",
)

@Composable
fun AgentRunInspectorSheet(
    messageId: String,
    modelLabel: String,
    isStreaming: Boolean,
    isStopped: Boolean,
    errorMessage: String?,
    statusText: String,
    currentAttempt: Int,
    currentRound: Int,
    liveRoundDraft: String,
    attemptLogs: List<AgentAttemptLog>,
    toolEvents: List<ToolTraceItem>,
    thought: String,
    hasFinalContent: Boolean,
    hasWorkspaceFiles: Boolean,
    startedAtMs: Long,
    durationMs: Long?,
    onClose: () -> Unit,
    onStop: () -> Unit,
    onContinue: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenArtifact: (ArtifactItem) -> Unit,
    onSendSteering: (String) -> Boolean,
) {
    BackHandler { onClose() }

    val colors = LocalStudioColors.current
    val context = LocalContext.current
    var selectedTab by remember(messageId) { mutableIntStateOf(0) }
    var steeringDraft by remember(messageId) { mutableStateOf("") }
    var copiedThought by remember(messageId) { mutableStateOf(false) }

    LaunchedEffect(copiedThought) {
        if (copiedThought) {
            delay(1800)
            copiedThought = false
        }
    }

    var liveElapsedMs by remember(isStreaming, startedAtMs, durationMs) {
        mutableLongStateOf(
            if (isStreaming && startedAtMs > 0L) {
                (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
            } else {
                durationMs ?: 0L
            },
        )
    }
    LaunchedEffect(isStreaming, startedAtMs) {
        if (isStreaming && startedAtMs > 0L) {
            while (true) {
                liveElapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                delay(1000L)
            }
        } else if (durationMs != null && durationMs > 0L) {
            liveElapsedMs = durationMs
        }
    }

    val accentColor = when {
        isStreaming -> colors.primary
        !errorMessage.isNullOrBlank() -> colors.destructive
        isStopped -> colors.amber
        else -> colors.emerald
    }

    val headerStatusLabel = when {
        isStreaming -> "Berjalan"
        !errorMessage.isNullOrBlank() -> "Gagal"
        isStopped -> "Terjeda"
        else -> "Selesai"
    }

    val elapsedLabel = remember(liveElapsedMs, durationMs, isStreaming) {
        val ms = if (isStreaming) liveElapsedMs else (durationMs ?: liveElapsedMs)
        formatBackgroundDuration(ms)
    }

    val totalRoundsBadge = remember(attemptLogs.size, isStreaming) {
        val count = attemptLogs.size + if (isStreaming) 1 else 0
        count.takeIf { it > 0 }?.toString()
    }

    val activeStage = remember(
        isStreaming,
        hasFinalContent,
        isStopped,
        errorMessage,
        statusText,
        attemptLogs,
        toolEvents,
        currentRound,
    ) {
        resolveBackgroundRunStage(
            isStreaming = isStreaming,
            hasFinalContent = hasFinalContent,
            isStopped = isStopped,
            errorMessage = errorMessage,
            statusText = statusText,
            attemptLogs = attemptLogs,
            toolEvents = toolEvents,
            currentRound = currentRound,
        )
    }

    val runningTools = remember(toolEvents) { toolEvents.filter { it.status == "running" } }
    val doneToolsCount = remember(toolEvents) { toolEvents.count { it.status != "running" } }
    val errorCount = remember(toolEvents, attemptLogs) {
        maxOf(
            toolEvents.count { it.status == "error" },
            attemptLogs.count { !it.errorSummary.isNullOrBlank() || it.phase == "error" },
        )
    }
    val metaByEventId = toolEvents.associate { it.id to rememberToolVisualMeta(it.name) }
    val editCount = remember(toolEvents, metaByEventId) {
        toolEvents.count { metaByEventId[it.id]?.category == ToolTraceCategory.EDIT }
    }
    val verifyCount = remember(toolEvents, metaByEventId) {
        toolEvents.count { metaByEventId[it.id]?.category == ToolTraceCategory.VERIFY }
    }

    Surface(
        color = colors.background,
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .testTag("agent_run_inspector_sheet"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Inspector Header + Mission Telemetry Strip
            Surface(color = colors.card) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StudioGradientHairline(accent = accentColor, alpha = 0.85f)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onClose)
                                .testTag("run_inspector_close_button"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = colors.secondary,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.size(36.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Tutup aktivitas latar belakang",
                                        tint = colors.foreground,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Aktivitas Latar Belakang",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = accentColor.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.36f)),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        PulsingStatusDot(color = accentColor, active = isStreaming, size = 5.dp)
                                        Text(
                                            text = headerStatusLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accentColor,
                                        )
                                    }
                                }
                            }
                            val subtitleText = buildList {
                                add(modelLabel)
                                add("Percobaan $currentAttempt")
                                if (elapsedLabel.isNotBlank()) add(elapsedLabel)
                            }.joinToString(" • ")
                            Text(
                                text = subtitleText,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (hasWorkspaceFiles) {
                                StudioInteractiveSurface(
                                    onClick = onOpenWorkspace,
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.emerald.copy(alpha = 0.14f),
                                    borderColor = colors.emerald.copy(alpha = 0.42f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("run_inspector_open_ide_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Code,
                                            contentDescription = "Buka Emergent IDE",
                                            tint = colors.emerald,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = "IDE",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.emerald,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }

                            if (isStreaming) {
                                StudioInteractiveSurface(
                                    onClick = onStop,
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.destructive.copy(alpha = 0.14f),
                                    borderColor = colors.destructive.copy(alpha = 0.45f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("run_inspector_stop_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Stop,
                                            contentDescription = "Hentikan proses latar belakang",
                                            tint = colors.destructive,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = "Stop",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.destructive,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            } else if (isStopped || !errorMessage.isNullOrBlank()) {
                                StudioInteractiveSurface(
                                    onClick = onContinue,
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.primary.copy(alpha = 0.14f),
                                    borderColor = colors.primary.copy(alpha = 0.42f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("run_inspector_continue_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Lanjutkan proses",
                                            tint = colors.primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = "Lanjutkan",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Pipeline Track + Live Telemetry Strip
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.6f),
                        border = BorderStroke(0.9.dp, colors.border.copy(alpha = 0.85f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BackgroundRunPipelineTrack(
                                activeStage = activeStage,
                                accent = accentColor,
                                isRetrying = currentAttempt > 1,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                BackgroundMetricBadge(
                                    text = "Putaran ${maxOf(currentRound, attemptLogs.size, 1)}",
                                    accent = colors.primary,
                                )
                                if (toolEvents.isNotEmpty()) {
                                    BackgroundMetricBadge(
                                        text = "$doneToolsCount/${toolEvents.size} tool",
                                        accent = if (runningTools.size >= 2) colors.violet else colors.emerald,
                                    )
                                }
                                if (editCount > 0) {
                                    BackgroundMetricBadge(
                                        text = "$editCount edit",
                                        accent = colors.amber,
                                    )
                                }
                                if (verifyCount > 0) {
                                    BackgroundMetricBadge(
                                        text = "$verifyCount verif",
                                        accent = colors.emerald,
                                    )
                                }
                                if (runningTools.size >= 2) {
                                    BackgroundMetricBadge(
                                        text = "PARALEL ${runningTools.size}x",
                                        accent = colors.violet,
                                    )
                                }
                                if (errorCount > 0) {
                                    BackgroundMetricBadge(
                                        text = "$errorCount koreksi",
                                        accent = colors.destructive,
                                    )
                                } else if (!isStreaming && errorMessage.isNullOrBlank() && !isStopped) {
                                    BackgroundMetricBadge(
                                        text = "Terverifikasi",
                                        accent = colors.emerald,
                                    )
                                }
                            }
                        }
                    }

                    // Segmented Tabs
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                    ) {
                        StudioSegmentedTabBar(
                            tabs = listOf(
                                StudioTabItem(
                                    index = 0,
                                    label = "Putaran",
                                    icon = Icons.Filled.History,
                                    badge = totalRoundsBadge,
                                    testTag = "run_inspector_tab_attempts",
                                ),
                                StudioTabItem(
                                    index = 1,
                                    label = "Tool",
                                    icon = Icons.Filled.Build,
                                    badge = toolEvents.size.takeIf { it > 0 }?.toString(),
                                    testTag = "run_inspector_tab_tools",
                                ),
                                StudioTabItem(
                                    index = 2,
                                    label = "Reasoning",
                                    icon = Icons.Filled.Psychology,
                                    badge = thought.takeIf { it.isNotBlank() }?.let { "Live".takeIf { isStreaming } ?: "1" },
                                    testTag = "run_inspector_tab_thinking",
                                ),
                            ),
                            selectedIndex = selectedTab,
                            onSelect = { selectedTab = it },
                            accent = accentColor,
                            fillEvenly = true,
                        )
                    }
                }
            }

            HorizontalDivider(color = colors.border)

            // Main Tab Content
            Box(modifier = Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = { fadeIn(tween(150)).togetherWith(fadeOut(tween(120))) },
                    label = "run_inspector_tab_content",
                ) { tabIndex ->
                    when (tabIndex) {
                        0 -> InspectorAttemptsTab(
                            messageId = messageId,
                            isStreaming = isStreaming,
                            errorMessage = errorMessage,
                            statusText = statusText,
                            currentAttempt = currentAttempt,
                            currentRound = currentRound,
                            liveRoundDraft = liveRoundDraft,
                            attemptLogs = attemptLogs,
                            runningTools = runningTools,
                            onOpenArtifact = onOpenArtifact,
                        )

                        1 -> InspectorToolsTab(
                            toolEvents = toolEvents,
                        )

                        else -> InspectorThinkingTab(
                            messageId = messageId,
                            thought = thought,
                            isStreaming = isStreaming,
                            copiedThought = copiedThought,
                            onCopyThought = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("reasoning", thought.trim()))
                                copiedThought = true
                            },
                            onOpenArtifact = onOpenArtifact,
                        )
                    }
                }
            }

            // Bottom Live Steering Dock (visible only while actively streaming)
            AnimatedVisibility(
                visible = isStreaming,
                enter = fadeIn(tween(150)) + expandVertically(),
                exit = fadeOut(tween(120)) + shrinkVertically(),
            ) {
                Surface(
                    color = colors.card,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Quick steering preset chips
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Arahan:",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.5.sp,
                                color = colors.mutedForeground,
                            )
                            QUICK_STEERING_PRESETS.forEach { preset ->
                                StudioInteractiveSurface(
                                    onClick = { steeringDraft = preset },
                                    shape = RoundedCornerShape(50),
                                    color = colors.secondary.copy(alpha = 0.8f),
                                    borderColor = colors.border,
                                    pressedScale = 0.95f,
                                ) {
                                    Text(
                                        text = preset,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.5.sp,
                                        color = colors.foreground,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StudioInputField(
                                value = steeringDraft,
                                onValueChange = { steeringDraft = it },
                                placeholder = "Kirim arahan ke proses latar belakang…",
                                inputTestTag = "run_inspector_steering_input",
                                singleLine = true,
                                accent = colors.primary,
                                modifier = Modifier.weight(1f),
                            )
                            val canSend = steeringDraft.isNotBlank()
                            StudioInteractiveSurface(
                                onClick = {
                                    if (canSend && onSendSteering(steeringDraft)) {
                                        steeringDraft = ""
                                    }
                                },
                                enabled = canSend,
                                shape = RoundedCornerShape(14.dp),
                                color = if (canSend) colors.primary else colors.secondary,
                                borderColor = if (canSend) colors.primary else colors.border,
                                pressedScale = 0.93f,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("run_inspector_steering_send_button"),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Send,
                                        contentDescription = "Kirim arahan live steering",
                                        tint = if (canSend) colors.primaryForeground else colors.mutedForeground,
                                        modifier = Modifier.size(18.dp),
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

@Composable
private fun InspectorAttemptsTab(
    messageId: String,
    isStreaming: Boolean,
    errorMessage: String?,
    statusText: String,
    currentAttempt: Int,
    currentRound: Int,
    liveRoundDraft: String,
    attemptLogs: List<AgentAttemptLog>,
    runningTools: List<ToolTraceItem>,
    onOpenArtifact: (ArtifactItem) -> Unit,
) {
    val colors = LocalStudioColors.current
    val listState = rememberLazyListState()
    val expandedOverrides = remember(messageId) { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(attemptLogs.size, liveRoundDraft.length, isStreaming, errorMessage) {
        if (isStreaming) {
            val expectedLastIndex = (if (!errorMessage.isNullOrBlank()) 1 else 0) + attemptLogs.size
            val isNearBottom = !listState.canScrollForward ||
                (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= (expectedLastIndex - 1).coerceAtLeast(0)
            if (expectedLastIndex >= 0 && !listState.isScrollInProgress && isNearBottom) {
                listState.scrollToItem(expectedLastIndex)
            }
        }
    }

    if (attemptLogs.isEmpty() && !isStreaming && liveRoundDraft.isBlank() && errorMessage.isNullOrBlank()) {
        InspectorEmptyState(
            title = "Belum ada log putaran perantara",
            subtitle = "Agen menyelesaikan respons secara langsung atau Anda bisa mengecek tab Tool & Reasoning.",
        )
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("run_inspector_attempts_list"),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        if (!errorMessage.isNullOrBlank()) {
            item(key = "inspector-top-error") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.destructive.copy(alpha = 0.1f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.42f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Error,
                            contentDescription = "Error",
                            tint = colors.destructive,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(16.dp),
                        )
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.foreground,
                        )
                    }
                }
            }
        }

        itemsIndexed(attemptLogs, key = { _, item -> item.id }) { index, log ->
            val defaultExpanded = index >= (attemptLogs.size - 2).coerceAtLeast(0) ||
                !log.errorSummary.isNullOrBlank() ||
                log.phase == "error" ||
                log.phase == "retrying"
            val expanded = expandedOverrides[log.id] ?: defaultExpanded
            val hasNextNode = isStreaming || index < attemptLogs.lastIndex

            AttemptLogTimelineCard(
                messageId = messageId,
                log = log,
                expanded = expanded,
                hasNextNode = hasNextNode,
                onToggleExpand = { expandedOverrides[log.id] = !expanded },
                onOpenArtifact = onOpenArtifact,
            )
        }

        if (isStreaming) {
            item(key = "live-streaming-round") {
                LiveRoundTimelineCard(
                    messageId = messageId,
                    currentAttempt = currentAttempt,
                    currentRound = currentRound,
                    statusText = statusText,
                    liveRoundDraft = liveRoundDraft,
                    runningTools = runningTools,
                    hasPrevNode = attemptLogs.isNotEmpty(),
                    onOpenArtifact = onOpenArtifact,
                )
            }
        }
    }
}

@Composable
private fun AttemptLogTimelineCard(
    messageId: String,
    log: AgentAttemptLog,
    expanded: Boolean,
    hasNextNode: Boolean,
    onToggleExpand: () -> Unit,
    onOpenArtifact: (ArtifactItem) -> Unit,
) {
    val colors = LocalStudioColors.current
    val phaseAccent = when (log.phase) {
        "completed" -> colors.emerald
        "error" -> colors.destructive
        "retrying", "stopped" -> colors.amber
        "verifying" -> colors.violet
        else -> colors.primary
    }
    val phaseLabel = when (log.phase) {
        "planning" -> "Perencanaan"
        "building" -> "Eksekusi"
        "verifying" -> "Verifikasi"
        "retrying" -> "Perbaikan Ulang"
        "error" -> "Error"
        "stopped" -> "Terjeda"
        "completed" -> "Final"
        else -> log.phase
    }
    val phaseIcon = when (log.phase) {
        "completed" -> Icons.Filled.CheckCircle
        "error" -> Icons.Filled.Error
        "retrying" -> Icons.Filled.Refresh
        "verifying" -> Icons.Filled.Verified
        "planning" -> Icons.Filled.Psychology
        "building" -> Icons.Filled.AutoFixHigh
        else -> Icons.Filled.Schedule
    }
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "attempt_card_chevron",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Left Timeline Spine & Phase Node
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .width(26.dp)
                .fillMaxHeight(),
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp)
                    .size(26.dp)
                    .background(phaseAccent.copy(alpha = 0.14f), CircleShape)
                    .border(1.dp, phaseAccent.copy(alpha = 0.42f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = phaseIcon,
                    contentDescription = phaseLabel,
                    tint = phaseAccent,
                    modifier = Modifier.size(14.dp),
                )
            }
            if (hasNextNode) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .weight(1f)
                        .padding(top = 4.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    phaseAccent.copy(alpha = 0.42f),
                                    colors.border.copy(alpha = 0.7f),
                                ),
                            ),
                            CircleShape,
                        ),
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(15.dp),
            color = colors.card,
            border = BorderStroke(
                1.dp,
                if (!log.errorSummary.isNullOrBlank() || log.phase == "error") {
                    colors.destructive.copy(alpha = 0.44f)
                } else {
                    colors.border
                },
            ),
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (hasNextNode) 10.dp else 0.dp)
                .clip(RoundedCornerShape(15.dp))
                .testTag("attempt_log_card_${log.id}"),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onToggleExpand)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Percobaan ${log.attempt} • Putaran ${log.round}",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = phaseAccent.copy(alpha = 0.12f),
                                border = BorderStroke(0.8.dp, phaseAccent.copy(alpha = 0.34f)),
                            ) {
                                Text(
                                    text = phaseLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = phaseAccent,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                                )
                            }
                        }

                        val meta = buildList {
                            if (log.statusText.isNotBlank()) add(log.statusText)
                            if (log.toolCount > 0) add("${log.toolCount} tool")
                            log.durationMs?.let { formatBackgroundDuration(it) }?.takeIf { it.isNotBlank() }?.let(::add)
                        }.joinToString(" • ")
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Icon(
                        imageVector = Icons.Filled.ExpandMore,
                        contentDescription = if (expanded) "Ciutkan" else "Luaskan",
                        tint = colors.mutedForeground,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(chevronRot),
                    )
                }

                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn(tween(140)) + expandVertically(),
                    exit = fadeOut(tween(110)) + shrinkVertically(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
                        if (!log.errorSummary.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.destructive.copy(alpha = 0.09f),
                                border = BorderStroke(0.9.dp, colors.destructive.copy(alpha = 0.36f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = log.errorSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    color = colors.destructive,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                )
                            }
                        }
                        if (log.narrative.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.background.copy(alpha = 0.52f),
                                border = BorderStroke(0.8.dp, colors.border.copy(alpha = 0.65f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(modifier = Modifier.padding(10.dp)) {
                                    MarkdownRenderer(
                                        markdown = log.narrative.trim(),
                                        messageId = "$messageId-${log.id}",
                                        onOpenArtifact = onOpenArtifact,
                                        compact = true,
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = log.statusText.ifBlank { "Putaran selesai tanpa catatan teks." },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveRoundTimelineCard(
    messageId: String,
    currentAttempt: Int,
    currentRound: Int,
    statusText: String,
    liveRoundDraft: String,
    runningTools: List<ToolTraceItem>,
    hasPrevNode: Boolean,
    onOpenArtifact: (ArtifactItem) -> Unit,
) {
    val colors = LocalStudioColors.current
    val sweepInf = rememberInfiniteTransition(label = "live_round_sweep")
    val sweepX by sweepInf.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "live_round_sweep_x",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Left Live Pulsing Node
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .width(26.dp)
                .fillMaxHeight(),
        ) {
            if (hasPrevNode) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(10.dp)
                        .background(colors.primary.copy(alpha = 0.4f)),
                )
            } else {
                Spacer(Modifier.height(10.dp))
            }
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .background(colors.primary.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.dp,
                    strokeCap = StrokeCap.Round,
                    color = colors.primary,
                    trackColor = colors.primary.copy(alpha = 0.18f),
                )
                PulsingStatusDot(color = colors.primary, active = true, size = 7.dp)
            }
        }

        Surface(
            shape = RoundedCornerShape(15.dp),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.56f)),
            modifier = Modifier
                .weight(1f)
                .testTag("live_round_timeline_card"),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Animated Sweep Bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(colors.primary.copy(alpha = 0.18f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .drawBehind {
                                val bandW = size.width * 0.36f
                                val startX = (sweepX * size.width) - bandW / 2f
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(Color.Transparent, colors.primary, Color.Transparent),
                                        startX = startX,
                                        endX = startX + bandW,
                                    ),
                                )
                            },
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Sedang berjalan • Percobaan $currentAttempt • Putaran $currentRound",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                            )
                            if (statusText.isNotBlank()) {
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.primary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (runningTools.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            runningTools.forEach { tool ->
                                val meta = rememberToolVisualMeta(tool.name)
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = meta.accent.copy(alpha = 0.09f),
                                    border = BorderStroke(0.9.dp, meta.accent.copy(alpha = 0.36f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(12.dp),
                                            strokeWidth = 1.6.dp,
                                            color = meta.accent,
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(5.dp),
                                            color = meta.accent.copy(alpha = 0.16f),
                                        ) {
                                            Text(
                                                text = meta.badge,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 8.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = meta.accent,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                            )
                                        }
                                        Text(
                                            text = "${tool.name}(${tool.argsSummary.ifBlank { "…" }})",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.5.sp,
                                            color = colors.foreground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (liveRoundDraft.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.background.copy(alpha = 0.72f),
                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(modifier = Modifier.padding(10.dp)) {
                                MarkdownRenderer(
                                    markdown = liveRoundDraft.trim(),
                                    messageId = "$messageId-live-round",
                                    onOpenArtifact = onOpenArtifact,
                                    compact = true,
                                    isStreaming = true,
                                )
                            }
                        }
                    } else if (runningTools.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.background.copy(alpha = 0.55f),
                            border = BorderStroke(0.8.dp, colors.border.copy(alpha = 0.7f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Menunggu output putaran atau pemanggilan tool berikutnya…",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InspectorToolsTab(
    toolEvents: List<ToolTraceItem>,
) {
    val colors = LocalStudioColors.current
    if (toolEvents.isEmpty()) {
        InspectorEmptyState(
            title = "Belum ada eksekusi tool",
            subtitle = "Panggilan tool workspace, VM Daytona, atau verifikasi akan tercatat di sini secara real-time.",
        )
        return
    }

    val metaByEventId = toolEvents.associate { it.id to rememberToolVisualMeta(it.name) }
    val readCount = remember(toolEvents, metaByEventId) {
        toolEvents.count { metaByEventId[it.id]?.category == ToolTraceCategory.READ }
    }
    val editCount = remember(toolEvents, metaByEventId) {
        toolEvents.count { metaByEventId[it.id]?.category == ToolTraceCategory.EDIT }
    }
    val verifyCount = remember(toolEvents, metaByEventId) {
        toolEvents.count { metaByEventId[it.id]?.category == ToolTraceCategory.VERIFY }
    }
    val errorCount = remember(toolEvents) { toolEvents.count { it.status == "error" } }
    val cacheCount = remember(toolEvents) { toolEvents.count { it.cached } }
    val totalToolMs = remember(toolEvents) { toolEvents.mapNotNull { it.durationMs }.sum() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
            .testTag("run_inspector_tools_content"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.card,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BackgroundMetricBadge(text = "${toolEvents.size} total", accent = colors.foreground)
                if (readCount > 0) BackgroundMetricBadge(text = "$readCount baca", accent = colors.primary)
                if (editCount > 0) BackgroundMetricBadge(text = "$editCount edit", accent = colors.amber)
                if (verifyCount > 0) BackgroundMetricBadge(text = "$verifyCount verif", accent = colors.emerald)
                if (cacheCount > 0) BackgroundMetricBadge(text = "$cacheCount cache", accent = colors.violet)
                if (errorCount > 0) BackgroundMetricBadge(text = "$errorCount error", accent = colors.destructive)
                if (totalToolMs > 0L) BackgroundMetricBadge(text = formatToolDuration(totalToolMs), accent = colors.mutedForeground)
            }
        }

        ToolTraceCard(
            events = toolEvents,
            isInspectorExpanded = true,
        )
    }
}

@Composable
private fun InspectorThinkingTab(
    messageId: String,
    thought: String,
    isStreaming: Boolean,
    copiedThought: Boolean,
    onCopyThought: () -> Unit,
    onOpenArtifact: (ArtifactItem) -> Unit,
) {
    val colors = LocalStudioColors.current
    if (thought.isBlank()) {
        InspectorEmptyState(
            title = if (isStreaming) "Menunggu jejak reasoning…" else "Tidak ada catatan reasoning",
            subtitle = "Model tidak menyertakan blok pemikiran internal pada proses ini.",
        )
        return
    }

    val wordCount = remember(thought) { countWordsFast(thought) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
            .testTag("run_inspector_thinking_content"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(15.dp),
            color = colors.card,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        if (isStreaming) {
                            PulsingStatusDot(color = colors.primary, active = true, size = 7.dp)
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Psychology,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text = if (isStreaming) "Reasoning Berlangsung…" else "Reasoning Lengkap",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        BackgroundMetricBadge(
                            text = "$wordCount kata",
                            accent = colors.mutedForeground,
                        )
                    }
                    StudioAnimatedCopyPill(
                        copied = copiedThought,
                        idleLabel = "Salin",
                        copiedLabel = "Tersalin",
                        onClick = onCopyThought,
                    )
                }

                HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.background.copy(alpha = 0.55f),
                    border = BorderStroke(0.8.dp, colors.border.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(modifier = Modifier.padding(10.dp)) {
                        MarkdownRenderer(
                            markdown = thought.trim(),
                            messageId = "$messageId-inspector-thought",
                            onOpenArtifact = onOpenArtifact,
                            compact = true,
                            baseColor = colors.mutedForeground,
                            isStreaming = isStreaming,
                        )
                    }
                }
            }
        }
    }
}

private fun countWordsFast(text: String): Int {
    var count = 0
    var inWord = false
    for (i in text.indices) {
        if (text[i].isWhitespace()) {
            inWord = false
        } else if (!inWord) {
            inWord = true
            count += 1
        }
    }
    return count
}

@Composable
private fun InspectorEmptyState(
    title: String,
    subtitle: String,
) {
    val colors = LocalStudioColors.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.card,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.mutedForeground,
                )
            }
        }
    }
}
