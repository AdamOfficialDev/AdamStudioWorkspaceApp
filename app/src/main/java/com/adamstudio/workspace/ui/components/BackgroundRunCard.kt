package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.AgentAttemptLog
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import kotlinx.coroutines.delay
import java.util.Locale

internal enum class BackgroundRunStage(val index: Int, val shortLabel: String, val fullLabel: String) {
    PLAN(0, "Plan", "Perencanaan"),
    BUILD(1, "Build", "Eksekusi"),
    VERIFY(2, "Verify", "Verifikasi"),
    FINAL(3, "Final", "Final"),
}

internal fun resolveBackgroundRunStage(
    isStreaming: Boolean,
    hasFinalContent: Boolean,
    isStopped: Boolean,
    errorMessage: String?,
    statusText: String,
    attemptLogs: List<AgentAttemptLog>,
    toolEvents: List<ToolTraceItem>,
    currentRound: Int,
): BackgroundRunStage {
    val runningTool = toolEvents.lastOrNull { it.status == "running" }
    if (hasFinalContent && runningTool == null && errorMessage.isNullOrBlank() && !isStopped) {
        return BackgroundRunStage.FINAL
    }
    val runningName = runningTool?.name.orEmpty().lowercase()
    val statusLower = statusText.lowercase()
    val lastPhase = attemptLogs.lastOrNull()?.phase.orEmpty().lowercase()

    return when {
        lastPhase == "completed" && !isStreaming -> BackgroundRunStage.FINAL
        runningName.contains("verify") ||
            runningName.contains("check") ||
            runningName.contains("e2e") ||
            runningName.contains("screenshot") ||
            runningName.contains("read_logs") ||
            statusLower.contains("verif") ||
            statusLower.contains("e2e") ||
            statusLower.contains("qa") ||
            statusLower.contains("screenshot") ||
            lastPhase == "verifying" -> BackgroundRunStage.VERIFY

        runningName.contains("plan") ||
            runningName.contains("clarification") ||
            runningName.contains("locate") ||
            runningName.contains("trace") ||
            statusLower.contains("rencana") ||
            statusLower.contains("plan") ||
            statusLower.contains("menyiapkan vm") ||
            (currentRound <= 1 && attemptLogs.isEmpty() && toolEvents.isEmpty()) -> BackgroundRunStage.PLAN

        else -> BackgroundRunStage.BUILD
    }
}

@Composable
fun BackgroundRunCard(
    messageId: String,
    isStreaming: Boolean,
    hasFinalContent: Boolean,
    isStopped: Boolean,
    errorMessage: String?,
    statusText: String,
    currentAttempt: Int,
    currentRound: Int,
    liveRoundDraft: String,
    attemptLogs: List<AgentAttemptLog>,
    toolEvents: List<ToolTraceItem>,
    thought: String,
    startedAtMs: Long,
    durationMs: Long?,
    onOpenInspector: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current

    var liveElapsedMs by remember(isStreaming, startedAtMs) {
        mutableLongStateOf(
            if (isStreaming && startedAtMs > 0L) (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L) else (durationMs ?: 0L),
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

    val errorCount = remember(toolEvents, attemptLogs) {
        val toolErrs = toolEvents.count { it.status == "error" }
        val logErrs = attemptLogs.count { !it.errorSummary.isNullOrBlank() || it.phase == "error" }
        maxOf(toolErrs, logErrs)
    }
    val runningTools = remember(toolEvents) { toolEvents.filter { it.status == "running" } }
    val runningTool = runningTools.lastOrNull()
    val doneToolCount = remember(toolEvents) { toolEvents.count { it.status != "running" } }
    val runningCount = runningTools.size

    val metaByEventId = toolEvents.associate { it.id to rememberToolVisualMeta(it.name) }
    val editCount = remember(toolEvents, metaByEventId) {
        toolEvents.count { metaByEventId[it.id]?.category == ToolTraceCategory.EDIT }
    }
    val verifyCount = remember(toolEvents, metaByEventId) {
        toolEvents.count { metaByEventId[it.id]?.category == ToolTraceCategory.VERIFY }
    }

    val isLiveWorking = isStreaming && !hasFinalContent
    val isCompletedClean = !isStreaming && errorMessage.isNullOrBlank() && !isStopped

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

    val accentColor by animateColorAsState(
        targetValue = when {
            isLiveWorking && currentAttempt > 1 -> colors.amber
            isLiveWorking && activeStage == BackgroundRunStage.VERIFY -> colors.violet
            isLiveWorking -> colors.primary
            !errorMessage.isNullOrBlank() -> colors.destructive
            isStopped -> colors.amber
            isCompletedClean -> colors.emerald
            else -> colors.primary
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "bg_run_accent",
    )

    val attemptDisplayCount = maxOf(
        currentAttempt,
        attemptLogs.maxOfOrNull { it.attempt } ?: 1,
    )
    val roundDisplayCount = maxOf(
        attemptLogs.size + if (isLiveWorking) 1 else 0,
        if (toolEvents.isNotEmpty() || thought.isNotBlank()) 1 else 0,
    )

    val formattedElapsed = remember(liveElapsedMs, durationMs, isStreaming) {
        val ms = if (isStreaming) liveElapsedMs else (durationMs ?: liveElapsedMs)
        formatBackgroundDuration(ms)
    }

    // Completed / Paused / Failed Mission Summary Card
    if (!isLiveWorking) {
        val summaryTitle = when {
            !errorMessage.isNullOrBlank() -> "Proses latar belakang gagal"
            isStopped -> "Proses latar belakang terjeda"
            else -> "Proses latar belakang selesai"
        }
        val latestNarrativeHint = remember(attemptLogs, errorMessage, toolEvents, isStopped, statusText) {
            when {
                !errorMessage.isNullOrBlank() -> errorMessage.lineSequence().firstOrNull()?.trim().orEmpty()
                isStopped && statusText.isNotBlank() -> statusText.lineSequence().firstOrNull()?.trim().orEmpty()
                else -> {
                    val lastLog = attemptLogs.lastOrNull { it.narrative.isNotBlank() || it.statusText.isNotBlank() }
                    val lastTool = toolEvents.lastOrNull()
                    when {
                        lastLog != null && lastLog.statusText.isNotBlank() -> lastLog.statusText
                        lastTool != null -> "${lastTool.name}(${lastTool.argsSummary.ifBlank { "selesai" }})"
                        else -> ""
                    }
                }
            }
        }

        StudioInteractiveSurface(
            onClick = onOpenInspector,
            shape = RoundedCornerShape(16.dp),
            color = if (colors.isDark) colors.cardElevated.copy(alpha = 0.92f) else colors.cardElevated,
            borderColor = accentColor.copy(alpha = 0.36f),
            pressedBorderColor = accentColor.copy(alpha = 0.78f),
            pressedScale = 0.985f,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("background_run_card_$messageId"),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = accentColor, alpha = 0.55f, height = 1.2.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .background(accentColor.copy(alpha = 0.14f), RoundedCornerShape(9.dp))
                                .border(0.9.dp, accentColor.copy(alpha = 0.36f), RoundedCornerShape(9.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = when {
                                    !errorMessage.isNullOrBlank() -> Icons.Filled.Error
                                    isStopped -> Icons.Filled.Schedule
                                    else -> Icons.Filled.CheckCircle
                                },
                                contentDescription = summaryTitle,
                                tint = accentColor,
                                modifier = Modifier.size(16.dp),
                            )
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
                                    text = summaryTitle,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (formattedElapsed.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = colors.secondary,
                                        border = BorderStroke(0.8.dp, colors.border),
                                    ) {
                                        Text(
                                            text = formattedElapsed,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.foreground,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                                        )
                                    }
                                }
                            }

                            if (latestNarrativeHint.isNotBlank()) {
                                Text(
                                    text = latestNarrativeHint,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.5.sp,
                                    color = colors.mutedForeground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(50),
                            color = accentColor.copy(alpha = 0.13f),
                            border = BorderStroke(0.9.dp, accentColor.copy(alpha = 0.36f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = "Lihat Proses",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 10.5.sp,
                                    color = accentColor,
                                )
                                Icon(
                                    imageVector = Icons.Filled.ChevronRight,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }

                    // Compact stage trail + outcome breakdown badges
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BackgroundStageMiniTrail(
                            activeStage = activeStage,
                            isLive = false,
                            isCompletedClean = isCompletedClean,
                            hasError = !errorMessage.isNullOrBlank(),
                            accent = accentColor,
                        )
                        if (roundDisplayCount > 0) {
                            BackgroundMetricBadge(
                                text = "$roundDisplayCount putaran",
                                accent = colors.mutedForeground,
                            )
                        }
                        if (editCount > 0) {
                            BackgroundMetricBadge(
                                text = "$editCount edit",
                                accent = colors.primary,
                            )
                        }
                        if (verifyCount > 0) {
                            BackgroundMetricBadge(
                                text = "$verifyCount verif",
                                accent = colors.emerald,
                            )
                        } else if (toolEvents.isNotEmpty()) {
                            BackgroundMetricBadge(
                                text = "${toolEvents.size} tool",
                                accent = colors.primary,
                            )
                        }
                        if (attemptDisplayCount > 1 || errorCount > 0) {
                            val retryNote = if (attemptDisplayCount > 1) {
                                "${attemptDisplayCount}x percobaan"
                            } else {
                                "$errorCount koreksi"
                            }
                            BackgroundMetricBadge(
                                text = retryNote,
                                accent = colors.amber,
                            )
                        }
                    }
                }
            }
        }
        return
    }

    // Active Live Background Run Card
    val activeToolMeta = runningTool?.let { rememberToolVisualMeta(it.name) }
    val liveHeadline = buildString {
        append("Bekerja di latar belakang")
        if (attemptDisplayCount > 1) {
            append(" • Percobaan $attemptDisplayCount")
        } else if (currentRound > 1) {
            append(" • Putaran $currentRound")
        }
    }
    val draftTailSnippet = remember(liveRoundDraft, thought) {
        val draftLines = liveRoundDraft.trim().lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()
        if (draftLines.isNotEmpty()) {
            draftLines.takeLast(2).joinToString("\n").take(140)
        } else {
            val thoughtTail = thought.trim().lineSequence()
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .lastOrNull()
                .orEmpty()
                .take(100)
            if (thoughtTail.isNotBlank()) "Reasoning: $thoughtTail" else ""
        }
    }

    val liveSweepTransition = rememberInfiniteTransition(label = "bg_run_sweep")
    val sweepFraction by liveSweepTransition.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(1700, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep_x",
    )

    StudioInteractiveSurface(
        onClick = onOpenInspector,
        shape = RoundedCornerShape(18.dp),
        color = colors.cardElevated,
        borderColor = accentColor.copy(alpha = 0.56f),
        pressedBorderColor = accentColor.copy(alpha = 0.88f),
        pressedScale = 0.985f,
        shadowElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("background_run_card_$messageId"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.16f),
                                accentColor.copy(alpha = 0.04f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.18f, 0f),
                            radius = size.width * 0.78f,
                        ),
                        radius = size.width * 0.78f,
                        center = Offset(size.width * 0.18f, 0f),
                    )
                },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Animated Live Shimmer Sweep Hairline
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(accentColor.copy(alpha = 0.18f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .drawBehind {
                                val bandW = size.width * 0.36f
                                val startX = (sweepFraction * size.width) - bandW / 2f
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            accentColor,
                                            Color.Transparent,
                                        ),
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
                        .padding(horizontal = density.cardPadding, vertical = density.compactPadding + 2.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Header: Orbital Tool/Phase Icon + Live Headline + CTA
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .background(accentColor.copy(alpha = 0.12f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(38.dp),
                                strokeWidth = 2.dp,
                                strokeCap = StrokeCap.Round,
                                color = accentColor,
                                trackColor = accentColor.copy(alpha = 0.16f),
                            )
                            Icon(
                                imageVector = when {
                                    activeToolMeta != null -> activeToolMeta.icon
                                    currentAttempt > 1 -> Icons.Filled.Refresh
                                    activeStage == BackgroundRunStage.PLAN -> Icons.Filled.Psychology
                                    activeStage == BackgroundRunStage.VERIFY -> Icons.Filled.Verified
                                    else -> Icons.Filled.AutoFixHigh
                                },
                                contentDescription = null,
                                tint = activeToolMeta?.accent ?: accentColor,
                                modifier = Modifier.size(17.dp),
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                PulsingStatusDot(color = accentColor, active = true, size = 6.dp)
                                Text(
                                    text = liveHeadline,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(5.dp),
                                    color = accentColor.copy(alpha = 0.14f),
                                    border = BorderStroke(0.7.dp, accentColor.copy(alpha = 0.35f)),
                                ) {
                                    Text(
                                        text = activeStage.fullLabel.uppercase(Locale.ROOT),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = accentColor,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                    )
                                }
                                if (formattedElapsed.isNotBlank()) {
                                    Text(
                                        text = formattedElapsed,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = colors.mutedForeground,
                                    )
                                }
                                if (runningCount >= 2) {
                                    Text(
                                        text = "• PARALEL ${runningCount}x",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.violet,
                                    )
                                }
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(50),
                            color = accentColor.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.44f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Lihat Proses",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accentColor,
                                )
                                Icon(
                                    imageVector = Icons.Filled.ChevronRight,
                                    contentDescription = "Buka aktivitas latar belakang",
                                    tint = accentColor,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }

                    // 4-Stage Pipeline Progress Track
                    BackgroundRunPipelineTrack(
                        activeStage = activeStage,
                        accent = accentColor,
                        isRetrying = currentAttempt > 1,
                    )

                    // Recessed Live Telemetry Viewport (Active Tools + Live Draft / Status)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.68f),
                        border = BorderStroke(0.9.dp, colors.border.copy(alpha = 0.8f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (runningTools.isNotEmpty()) {
                                runningTools.takeLast(2).forEach { tool ->
                                    val meta = rememberToolVisualMeta(tool.name)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(5.dp),
                                            color = meta.accent.copy(alpha = 0.15f),
                                            border = BorderStroke(0.7.dp, meta.accent.copy(alpha = 0.36f)),
                                        ) {
                                            Text(
                                                text = meta.badge,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 8.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = meta.accent,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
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
                            } else {
                                Text(
                                    text = statusText.ifBlank { "Menganalisis & mengeksekusi langkah di latar belakang…" },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.foreground.copy(alpha = 0.9f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (draftTailSnippet.isNotBlank()) {
                                Text(
                                    text = draftTailSnippet,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                    ),
                                    color = colors.mutedForeground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    // Bottom Telemetry Pills Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BackgroundMetricBadge(
                            text = "Putaran $currentRound",
                            accent = colors.primary,
                        )
                        if (toolEvents.isNotEmpty()) {
                            BackgroundMetricBadge(
                                text = "$doneToolCount/${toolEvents.size} tool",
                                accent = if (runningCount >= 2) colors.violet else colors.emerald,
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
                        if (attemptLogs.isNotEmpty()) {
                            BackgroundMetricBadge(
                                text = "${attemptLogs.size} log",
                                accent = colors.mutedForeground,
                            )
                        }
                        if (errorCount > 0) {
                            BackgroundMetricBadge(
                                text = "$errorCount koreksi",
                                accent = colors.amber,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BackgroundRunPipelineTrack(
    activeStage: BackgroundRunStage,
    accent: Color,
    isRetrying: Boolean = false,
) {
    val colors = LocalStudioColors.current
    val pulseInf = rememberInfiniteTransition(label = "stage_pulse")
    val pulseAlpha by pulseInf.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "stage_dot_alpha",
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackgroundRunStage.entries.forEachIndexed { idx, stage ->
            val isDone = stage.index < activeStage.index
            val isActive = stage == activeStage
            val stepColor = when {
                isDone -> colors.emerald
                isActive -> accent
                else -> colors.mutedForeground.copy(alpha = 0.4f)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isDone -> colors.emerald.copy(alpha = 0.16f)
                                isActive -> accent.copy(alpha = 0.18f)
                                else -> colors.secondary.copy(alpha = 0.6f)
                            },
                        )
                        .border(
                            width = if (isActive) 1.2.dp else 0.8.dp,
                            color = stepColor.copy(alpha = if (isActive) 0.85f else 0.45f),
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isDone) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = colors.emerald,
                            modifier = Modifier.size(10.dp),
                        )
                    } else if (isActive) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .alpha(pulseAlpha)
                                .background(accent, CircleShape),
                        )
                    }
                }
                Text(
                    text = if (isActive && isRetrying && stage == BackgroundRunStage.BUILD) "Retry" else stage.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.5.sp,
                    fontWeight = if (isActive || isDone) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        isActive -> colors.foreground
                        isDone -> colors.emerald
                        else -> colors.mutedForeground.copy(alpha = 0.65f)
                    },
                )
            }

            if (idx < BackgroundRunStage.entries.lastIndex) {
                val connectorColor = if (stage.index < activeStage.index) {
                    colors.emerald.copy(alpha = 0.55f)
                } else {
                    colors.border.copy(alpha = 0.7f)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 5.dp)
                        .height(1.5.dp)
                        .background(connectorColor, CircleShape),
                )
            }
        }
    }
}

@Composable
private fun BackgroundStageMiniTrail(
    activeStage: BackgroundRunStage,
    isLive: Boolean,
    isCompletedClean: Boolean,
    hasError: Boolean,
    accent: Color,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(50),
        color = colors.background.copy(alpha = 0.55f),
        border = BorderStroke(0.8.dp, colors.border.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            BackgroundRunStage.entries.forEachIndexed { idx, stage ->
                val done = isCompletedClean || stage.index < activeStage.index
                val current = !isCompletedClean && stage == activeStage
                val dotColor = when {
                    hasError && current -> colors.destructive
                    done -> colors.emerald
                    current && isLive -> accent
                    current -> colors.amber
                    else -> colors.mutedForeground.copy(alpha = 0.3f)
                }
                Box(
                    modifier = Modifier
                        .size(if (current) 7.dp else 5.5.dp)
                        .background(dotColor, CircleShape),
                )
                if (idx < BackgroundRunStage.entries.lastIndex) {
                    Box(
                        modifier = Modifier
                            .width(6.dp)
                            .height(1.dp)
                            .background(
                                if (done) colors.emerald.copy(alpha = 0.5f) else colors.border,
                            ),
                    )
                }
            }
        }
    }
}

@Composable
internal fun BackgroundMetricBadge(
    text: String,
    accent: Color,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.11f),
        border = BorderStroke(0.8.dp, accent.copy(alpha = 0.3f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            color = accent,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp),
        )
    }
}

internal fun formatBackgroundDuration(ms: Long): String {
    if (ms <= 0L) return ""
    val totalSec = (ms / 1000L).toInt()
    val mins = totalSec / 60
    val secs = totalSec % 60
    return if (mins > 0) {
        String.format(Locale.US, "%d:%02d", mins, secs)
    } else {
        "${secs}s"
    }
}
