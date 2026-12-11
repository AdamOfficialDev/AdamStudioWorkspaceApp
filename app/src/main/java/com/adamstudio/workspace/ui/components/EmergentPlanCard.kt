package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import kotlinx.coroutines.delay

@Composable
fun EmergentPlanCard(
    plan: EmergentPlan,
    hasWorkspaceFiles: Boolean,
    onOpenIde: () -> Unit,
    isStreaming: Boolean = false,
    isInterrupted: Boolean = false,
    onContinuePlan: (() -> Unit)? = null,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val phases = listOf("planning" to "Plan", "building" to "Build", "verifying" to "Verify", "ready" to "Ready")

    val isPlanIncomplete = plan.status.lowercase() in setOf("planning", "building", "verifying")
    val isLivePhase = isStreaming && isPlanIncomplete
    val isPausedPhase = !isStreaming && isInterrupted && isPlanIncomplete

    val statusAccent by animateColorAsState(
        targetValue = when {
            isPausedPhase -> colors.amber
            plan.status.equals("ready", ignoreCase = true) -> colors.emerald
            plan.status.equals("verifying", ignoreCase = true) -> colors.amber
            plan.status.equals("building", ignoreCase = true) -> colors.primary
            plan.status.equals("error", ignoreCase = true) -> colors.destructive
            else -> colors.violet
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "plan_status_accent",
    )
    val statusBadgeText = when {
        isPausedPhase -> "TERJEDA"
        plan.status.equals("ready", ignoreCase = true) -> "READY"
        plan.status.equals("verifying", ignoreCase = true) -> "VERIFYING"
        plan.status.equals("building", ignoreCase = true) -> "BUILDING"
        plan.status.equals("error", ignoreCase = true) -> "ERROR"
        else -> "PLANNING"
    }

    val totalTasks = plan.tasks.size
    val doneTasks = remember(plan.tasks) { plan.tasks.count { it.status == "completed" } }
    val rawProgress = remember(plan.tasks, plan.status) {
        when {
            plan.status.equals("ready", ignoreCase = true) -> 1f
            totalTasks > 0 -> {
                val weighted = plan.tasks.sumOf {
                    when (it.status) {
                        "completed" -> 1.0
                        "in_progress" -> 0.45
                        else -> 0.0
                    }
                }
                (weighted / totalTasks.toDouble()).toFloat().coerceIn(0.06f, 1f)
            }
            plan.status.equals("verifying", ignoreCase = true) -> 0.78f
            plan.status.equals("building", ignoreCase = true) -> 0.46f
            else -> 0.16f
        }
    }
    val progressAnim by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "plan_progress",
    )
    val percentLabel = (progressAnim * 100f).toInt().coerceIn(0, 100)
    val activePhaseIdx = when (plan.status.lowercase()) {
        "ready" -> 3
        "verifying" -> 2
        "building" -> 1
        else -> 0
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.cardElevated,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    statusAccent.copy(alpha = 0.52f),
                    colors.border,
                    colors.border.copy(alpha = 0.75f),
                ),
            ),
        ),
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                statusAccent.copy(alpha = 0.13f),
                                statusAccent.copy(alpha = 0.03f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.25f, 0f),
                            radius = size.width * 0.7f,
                        ),
                        radius = size.width * 0.7f,
                        center = Offset(size.width * 0.25f, 0f),
                    )
                },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = statusAccent, alpha = 0.9f, height = 1.5.dp)
                Column(
                    modifier = Modifier.padding(density.cardPadding + 1.dp),
                    verticalArrangement = Arrangement.spacedBy(density.itemSpacing),
                ) {
                    // 1. Hero Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(11.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(modifier = Modifier.size(40.dp)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.linearGradient(
                                                listOf(
                                                    statusAccent.copy(alpha = 0.24f),
                                                    statusAccent.copy(alpha = 0.08f),
                                                ),
                                            ),
                                            RoundedCornerShape(13.dp),
                                        )
                                        .border(1.dp, statusAccent.copy(alpha = 0.42f), RoundedCornerShape(13.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (plan.status == "ready") Icons.Filled.CheckCircle else Icons.Filled.RocketLaunch,
                                        contentDescription = null,
                                        tint = statusAccent,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                                if (isLivePhase) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(3.dp),
                                    ) {
                                        PulsingStatusDot(color = statusAccent, active = true, size = 7.dp)
                                    }
                                }
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "EMERGENT PLAN",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        letterSpacing = 0.8.sp,
                                        color = statusAccent,
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = statusAccent.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, statusAccent.copy(alpha = 0.36f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (isLivePhase) {
                                                PulsingStatusDot(color = statusAccent, active = true, size = 5.dp)
                                            }
                                            Text(
                                                text = statusBadgeText,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = statusAccent,
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = plan.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.foreground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (isPausedPhase && onContinuePlan != null) {
                                Spacer(Modifier.width(4.dp))
                                StudioInteractiveSurface(
                                    onClick = onContinuePlan,
                                    shape = RoundedCornerShape(11.dp),
                                    color = colors.emerald.copy(alpha = 0.16f),
                                    borderColor = colors.emerald.copy(alpha = 0.55f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier.testTag("plan_card_continue_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Lanjutkan tahap build plan",
                                            tint = colors.emerald,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "Lanjutkan",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.emerald,
                                        )
                                    }
                                }
                            }

                            if (hasWorkspaceFiles) {
                                val ideGradientEnd = remember(colors.emerald, colors.primary) {
                                    lerp(colors.emerald, colors.primary, 0.28f)
                                }
                                StudioInteractiveSurface(
                                    onClick = onOpenIde,
                                    shape = RoundedCornerShape(11.dp),
                                    color = Color.Transparent,
                                    borderColor = colors.emerald.copy(alpha = 0.7f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier
                                        .background(
                                            Brush.horizontalGradient(listOf(colors.emerald, ideGradientEnd)),
                                            RoundedCornerShape(11.dp),
                                        )
                                        .testTag("plan_card_open_ide_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Code,
                                            contentDescription = null,
                                            tint = colors.primaryForeground,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "Buka IDE",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.primaryForeground,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 2. Summary Block
                    if (plan.summary.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(11.dp),
                            color = colors.background.copy(alpha = 0.52f),
                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.65f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            MarkdownInlineText(
                                text = plan.summary,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                color = colors.mutedForeground,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                            )
                        }
                    }

                    // 3. Tech Stack Chips
                    if (plan.stack.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            plan.stack.forEachIndexed { idx, tech ->
                                val dotColor = when (idx % 3) {
                                    0 -> statusAccent
                                    1 -> colors.primary
                                    else -> colors.violet
                                }
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colors.background.copy(alpha = 0.78f),
                                    border = BorderStroke(1.dp, colors.border),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(5.dp)
                                                .background(dotColor, CircleShape),
                                        )
                                        Text(
                                            text = tech,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            color = colors.foreground.copy(alpha = 0.9f),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 3b. Architecture Contract & Target Files
                    if (plan.filesContract.isNotEmpty() || !plan.architectureNotes.isNullOrBlank() || !plan.designContract.isNullOrBlank() || !plan.apiContract.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(11.dp),
                            color = colors.background.copy(alpha = 0.52f),
                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 11.dp, vertical = 9.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AccountTree,
                                        contentDescription = null,
                                        tint = colors.primary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = if (plan.filesContract.isNotEmpty()) {
                                            "Kontrak Arsitektur (${plan.filesContract.size} file)"
                                        } else {
                                            "Kontrak Arsitektur"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.foreground,
                                    )
                                }
                                plan.architectureNotes?.takeIf { it.isNotBlank() }?.let { notes ->
                                    MarkdownInlineText(
                                        text = notes,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                        ),
                                        color = colors.mutedForeground,
                                    )
                                }
                                plan.designContract?.takeIf { it.isNotBlank() }?.let { design ->
                                    MarkdownInlineText(
                                        text = "**Design:** $design",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.5.sp,
                                            lineHeight = 14.5.sp,
                                        ),
                                        color = colors.violet.copy(alpha = 0.92f),
                                    )
                                }
                                plan.apiContract?.takeIf { it.isNotBlank() }?.let { api ->
                                    MarkdownInlineText(
                                        text = "**API:** $api",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.5.sp,
                                            lineHeight = 14.5.sp,
                                        ),
                                        color = colors.emerald.copy(alpha = 0.92f),
                                    )
                                }
                                if (plan.filesContract.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        plan.filesContract.forEach { targetPath ->
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = colors.card.copy(alpha = 0.85f),
                                                border = BorderStroke(0.8.dp, colors.border),
                                            ) {
                                                Text(
                                                    text = targetPath,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.5.sp,
                                                    color = colors.primary,
                                                    maxLines = 1,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 4. Progress Track + Connected 4-Stage Pipeline Stepper
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Pipeline Build",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = colors.mutedForeground,
                            )
                            Text(
                                text = if (totalTasks > 0) "$doneTasks/$totalTasks tugas • $percentLabel%" else "$percentLabel%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.5.sp,
                                color = statusAccent,
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(colors.background.copy(alpha = 0.92f))
                                .border(0.5.dp, colors.border, CircleShape),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(progressAnim)
                                    .height(6.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.horizontalGradient(
                                            colors = listOf(
                                                statusAccent,
                                                lerp(statusAccent, colors.emerald, 0.35f),
                                            ),
                                        ),
                                    ),
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            phases.forEachIndexed { idx, (_, label) ->
                                val completedStage = idx < activePhaseIdx || (idx == activePhaseIdx && plan.status == "ready")
                                val currentStage = idx == activePhaseIdx && plan.status != "ready"
                                val reached = idx <= activePhaseIdx
                                val nodeColor by animateColorAsState(
                                    targetValue = when {
                                        completedStage -> colors.emerald
                                        currentStage -> statusAccent
                                        else -> colors.border
                                    },
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "stage_node_$idx",
                                )

                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .background(
                                                color = if (reached) nodeColor.copy(alpha = 0.16f) else colors.background,
                                                shape = CircleShape,
                                            )
                                            .border(
                                                width = if (currentStage) 1.5.dp else 1.dp,
                                                color = nodeColor,
                                                shape = CircleShape,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        when {
                                            completedStage -> Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = colors.emerald,
                                                modifier = Modifier.size(11.dp),
                                            )
                                            currentStage -> PulsingStatusDot(color = statusAccent, active = true, size = 6.dp)
                                            else -> Box(
                                                modifier = Modifier
                                                    .size(5.dp)
                                                    .background(colors.mutedForeground.copy(alpha = 0.4f), CircleShape),
                                            )
                                        }
                                    }
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        fontWeight = if (reached) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (reached) colors.foreground else colors.mutedForeground,
                                    )
                                }

                                if (idx < phases.lastIndex) {
                                    val connectorActive = idx < activePhaseIdx
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 4.dp)
                                            .padding(bottom = 16.dp)
                                            .height(2.dp)
                                            .background(
                                                color = if (connectorActive) colors.emerald.copy(alpha = 0.65f) else colors.border,
                                                shape = CircleShape,
                                            ),
                                    )
                                }
                            }
                        }
                    }

                    // 5. Scrollable Task Timeline Cards with visible scrollbar
                    if (plan.tasks.isNotEmpty()) {
                        val tasksScrollState = rememberScrollState()
                        val activeTaskIdx = remember(plan.tasks) {
                            plan.tasks.indexOfFirst { it.status == "in_progress" }
                                .takeIf { it >= 0 }
                                ?: plan.tasks.indexOfLast { it.status == "completed" }.coerceAtLeast(0)
                        }
                        val canTaskScrollUp by remember { derivedStateOf { tasksScrollState.value > 4 } }
                        val canTaskScrollDown by remember { derivedStateOf { tasksScrollState.value < tasksScrollState.maxValue - 4 } }

                        LaunchedEffect(activeTaskIdx, plan.status, plan.tasks.size) {
                            if (isLivePhase && tasksScrollState.maxValue > 0 && plan.tasks.size > 1) {
                                delay(80)
                                val ratio = activeTaskIdx.toFloat() / (plan.tasks.size - 1).coerceAtLeast(1).toFloat()
                                val targetPx = (tasksScrollState.maxValue * ratio).toInt().coerceIn(0, tasksScrollState.maxValue)
                                tasksScrollState.animateScrollTo(targetPx)
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 250.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .studioVerticalScrollbar(
                                            scrollState = tasksScrollState,
                                            thumbColor = statusAccent,
                                            endPadding = 2.dp,
                                        )
                                        .verticalScroll(tasksScrollState)
                                        .padding(end = if (tasksScrollState.maxValue > 0) 10.dp else 0.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    plan.tasks.forEachIndexed { idx, task ->
                                        val isDone = task.status == "completed"
                                        val isRunning = task.status == "in_progress"
                                        val isFailed = task.status == "failed"

                                        val taskAccent = when {
                                            isDone -> colors.emerald
                                            isRunning -> statusAccent
                                            isFailed -> colors.destructive
                                            else -> colors.mutedForeground
                                        }
                                        val taskBg = when {
                                            isRunning -> statusAccent.copy(alpha = 0.09f)
                                            isFailed -> colors.destructive.copy(alpha = 0.08f)
                                            else -> colors.background.copy(alpha = 0.68f)
                                        }
                                        val taskBorder = when {
                                            isRunning -> statusAccent.copy(alpha = 0.42f)
                                            isFailed -> colors.destructive.copy(alpha = 0.4f)
                                            isDone -> colors.emerald.copy(alpha = 0.22f)
                                            else -> colors.border.copy(alpha = 0.75f)
                                        }
                                        val taskStatusLabel = when {
                                            isDone -> "Selesai"
                                            isRunning && isPausedPhase -> "Terjeda"
                                            isRunning -> "Aktif"
                                            isFailed -> "Gagal"
                                            else -> "Antre"
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = taskBg,
                                            border = BorderStroke(1.dp, taskBorder),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = density.compactPadding, vertical = density.rowPaddingV - 1.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier.size(20.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    when {
                                                        isDone -> Icon(
                                                            imageVector = Icons.Filled.CheckCircle,
                                                            contentDescription = null,
                                                            tint = colors.emerald,
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                        isRunning && isPausedPhase -> Icon(
                                                            imageVector = Icons.Filled.Schedule,
                                                            contentDescription = "Tahap terjeda",
                                                            tint = colors.amber,
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                        isRunning -> CircularProgressIndicator(
                                                            modifier = Modifier.size(14.dp),
                                                            strokeWidth = 2.dp,
                                                            color = statusAccent,
                                                        )
                                                        isFailed -> Icon(
                                                            imageVector = Icons.Filled.Error,
                                                            contentDescription = null,
                                                            tint = colors.destructive,
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                        else -> Box(
                                                            modifier = Modifier
                                                                .size(16.dp)
                                                                .border(1.dp, colors.border, CircleShape),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            Text(
                                                                text = "${idx + 1}",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontFamily = JetBrainsMonoFontFamily,
                                                                fontSize = 8.5.sp,
                                                                color = colors.mutedForeground,
                                                            )
                                                        }
                                                    }
                                                }

                                                Column(
                                                    modifier = Modifier.weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    MarkdownInlineText(
                                                        text = task.title,
                                                        style = MaterialTheme.typography.bodySmall.copy(
                                                            fontWeight = if (isRunning) FontWeight.SemiBold else FontWeight.Medium,
                                                        ),
                                                        color = if (isDone) colors.mutedForeground else colors.foreground,
                                                    )
                                                    if (!task.detail.isNullOrBlank()) {
                                                        MarkdownInlineText(
                                                            text = task.detail,
                                                            style = MaterialTheme.typography.labelSmall.copy(
                                                                fontSize = 10.5.sp,
                                                                lineHeight = 14.sp,
                                                            ),
                                                            color = colors.mutedForeground.copy(alpha = 0.85f),
                                                        )
                                                    }
                                                }

                                                Surface(
                                                    shape = RoundedCornerShape(50),
                                                    color = taskAccent.copy(alpha = 0.12f),
                                                    border = BorderStroke(0.8.dp, taskAccent.copy(alpha = 0.3f)),
                                                ) {
                                                    Text(
                                                        text = taskStatusLabel,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = taskAccent,
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                if (canTaskScrollUp) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .fillMaxWidth()
                                            .height(12.dp)
                                            .background(
                                                Brush.verticalGradient(
                                                    colors = listOf(colors.cardElevated.copy(alpha = 0.85f), Color.Transparent),
                                                ),
                                            ),
                                    )
                                }
                                if (canTaskScrollDown) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .height(14.dp)
                                            .background(
                                                Brush.verticalGradient(
                                                    colors = listOf(Color.Transparent, colors.cardElevated.copy(alpha = 0.9f)),
                                                ),
                                            ),
                                    )
                                }
                            }

                            if (tasksScrollState.maxValue > 0) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Gulir timeline (${plan.tasks.size} tugas)",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = colors.mutedForeground.copy(alpha = 0.8f),
                                    )
                                    val pct by remember(tasksScrollState) {
                                        derivedStateOf {
                                            val max = tasksScrollState.maxValue
                                            if (max <= 0) 0 else ((tasksScrollState.value.toFloat() / max.toFloat()) * 100f).toInt().coerceIn(0, 100)
                                        }
                                    }
                                    Text(
                                        text = "$pct%",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = statusAccent.copy(alpha = 0.9f),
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
