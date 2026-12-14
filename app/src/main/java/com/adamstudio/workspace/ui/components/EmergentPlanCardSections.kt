package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Error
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import kotlinx.coroutines.delay

@Composable
internal fun EmergentPlanContractAccordion(
    plan: EmergentPlan,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val hasContract = plan.filesContract.isNotEmpty() ||
        !plan.architectureNotes.isNullOrBlank() ||
        !plan.designContract.isNullOrBlank() ||
        !plan.apiContract.isNullOrBlank()
    if (!hasContract) return

    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "contract_chevron",
    )

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.background.copy(alpha = 0.54f),
        border = BorderStroke(
            1.dp,
            if (expanded) colors.primary.copy(alpha = 0.35f) else colors.border.copy(alpha = 0.72f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onToggle)
                    .padding(horizontal = 11.dp, vertical = 8.dp)
                    .testTag("plan_card_contract_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Filled.AccountTree,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Kontrak Arsitektur",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (plan.filesContract.isNotEmpty()) {
                            PlanMicroPill(
                                text = "${plan.filesContract.size} file",
                                accent = colors.primary,
                            )
                        }
                        if (!plan.designContract.isNullOrBlank()) {
                            PlanMicroPill(text = "Design", accent = colors.violet)
                        }
                        if (!plan.apiContract.isNullOrBlank()) {
                            PlanMicroPill(text = "API", accent = colors.emerald)
                        }
                    }
                }
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = if (expanded) "Tutup kontrak arsitektur" else "Buka kontrak arsitektur",
                    tint = colors.mutedForeground,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(chevronRot),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(150)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = fadeOut(tween(110)) + shrinkVertically(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 11.dp, end = 11.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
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
    }
}

@Composable
internal fun EmergentPlanPipelineSection(
    plan: EmergentPlan,
    statusAccent: Color,
    isLivePhase: Boolean,
    progressAnim: Float,
    percentLabel: Int,
    doneTasks: Int,
    totalTasks: Int,
    activePhaseIdx: Int,
) {
    val colors = LocalStudioColors.current
    val phases = listOf("planning" to "Plan", "building" to "Build", "verifying" to "Verify", "ready" to "Ready")

    val shimmerAlpha = if (isLivePhase) {
        val inf = rememberInfiniteTransition(label = "plan_progress_shimmer")
        val anim by inf.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.78f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "plan_shimmer_alpha",
        )
        anim
    } else {
        0f
    }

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
                                if (isLivePhase) Color.White.copy(alpha = shimmerAlpha * 0.45f) else lerp(statusAccent, colors.emerald, 0.35f),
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
}

@Composable
internal fun EmergentPlanTaskTimeline(
    plan: EmergentPlan,
    statusAccent: Color,
    isLivePhase: Boolean,
    isPausedPhase: Boolean,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    if (plan.tasks.isEmpty()) return

    val doneCount = remember(plan.tasks) { plan.tasks.count { it.status == "completed" } }
    val activeCount = remember(plan.tasks) { plan.tasks.count { it.status == "in_progress" } }
    val failedCount = remember(plan.tasks) { plan.tasks.count { it.status == "failed" } }
    val pendingCount = remember(plan.tasks) { (plan.tasks.size - doneCount - activeCount - failedCount).coerceAtLeast(0) }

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

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        // Task telemetry breakdown strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (doneCount > 0) PlanMicroPill("$doneCount selesai", colors.emerald)
            if (activeCount > 0) PlanMicroPill(if (isPausedPhase) "$activeCount terjeda" else "$activeCount aktif", statusAccent)
            if (pendingCount > 0) PlanMicroPill("$pendingCount antre", colors.mutedForeground)
            if (failedCount > 0) PlanMicroPill("$failedCount gagal", colors.destructive)
        }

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
                    val taskBg by animateColorAsState(
                        targetValue = when {
                            isRunning -> statusAccent.copy(alpha = 0.10f)
                            isFailed -> colors.destructive.copy(alpha = 0.08f)
                            else -> colors.background.copy(alpha = 0.68f)
                        },
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "task_bg_$idx",
                    )
                    val taskBorder by animateColorAsState(
                        targetValue = when {
                            isRunning -> statusAccent.copy(alpha = 0.45f)
                            isFailed -> colors.destructive.copy(alpha = 0.42f)
                            isDone -> colors.emerald.copy(alpha = 0.24f)
                            else -> colors.border.copy(alpha = 0.75f)
                        },
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "task_border_$idx",
                    )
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Crisp left status rail
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .background(
                                        when {
                                            isRunning -> statusAccent
                                            isFailed -> colors.destructive
                                            isDone -> colors.emerald.copy(alpha = 0.55f)
                                            else -> colors.border.copy(alpha = 0.4f)
                                        },
                                    ),
                            )

                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = density.compactPadding, vertical = density.rowPaddingV - 1.dp),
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

@Composable
internal fun PlanMicroPill(
    text: String,
    accent: Color,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.11f),
        border = BorderStroke(0.8.dp, accent.copy(alpha = 0.28f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            color = accent,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
