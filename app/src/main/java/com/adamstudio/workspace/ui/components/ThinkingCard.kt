package com.adamstudio.workspace.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import java.util.Locale
import kotlinx.coroutines.delay

private data class ReasoningStepNode(
    val title: String?,
    val body: String,
)

private val THOUGHT_PARAGRAPH_SPLIT_REGEX = Regex("\\n\\s*\\n+")
private val THOUGHT_LINE_PREFIX_REGEX = Regex("""^(?:#{1,6}\s+|>\s*|[-*•]\s+|\d+\.\s+)""")
private val THOUGHT_BOLD_REGEX = Regex("\\*\\*([^*]+)\\*\\*")
private val THOUGHT_CODE_REGEX = Regex("`([^`]+)`")

private fun parseReasoningSteps(rawThought: String): List<ReasoningStepNode> {
    val trimmed = rawThought.trim()
    if (trimmed.isBlank()) return emptyList()
    val rawBlocks = trimmed
        .split(THOUGHT_PARAGRAPH_SPLIT_REGEX)
        .map { it.trim() }
        .filter { it.isNotBlank() }

    if (rawBlocks.isEmpty()) return listOf(ReasoningStepNode(null, trimmed))

    val merged = mutableListOf<String>()
    for (block in rawBlocks) {
        val last = merged.lastOrNull()
        val isSingleHeading = block.lines().size == 1 && (block.startsWith("#") || (block.startsWith("**") && block.endsWith("**")))
        if (last != null && last.lines().size == 1 && (last.startsWith("#") || (last.startsWith("**") && last.endsWith("**"))) && !isSingleHeading) {
            merged[merged.lastIndex] = "$last\n$block"
        } else {
            merged.add(block)
        }
    }

    return merged.map { chunk ->
        val lines = chunk.lines()
        val firstLine = lines.firstOrNull()?.trim().orEmpty()
        val headingTitle = when {
            firstLine.startsWith("#") -> firstLine.trimStart('#').trim()
            firstLine.startsWith("**") && firstLine.endsWith("**") && firstLine.length in 5..80 ->
                firstLine.removePrefix("**").removeSuffix("**").trim()
            else -> null
        }
        if (headingTitle != null && lines.size > 1) {
            ReasoningStepNode(
                title = headingTitle,
                body = lines.drop(1).joinToString("\n").trim(),
            )
        } else {
            ReasoningStepNode(title = null, body = chunk)
        }
    }
}

internal fun extractThoughtPreviewSnippet(rawThought: String): String {
    return rawThought
        .lineSequence()
        .map { line ->
            line.trim()
                .replace(THOUGHT_LINE_PREFIX_REGEX, "")
                .replace(THOUGHT_BOLD_REGEX, "$1")
                .replace(THOUGHT_CODE_REGEX, "$1")
                .trimStart('#', '-', '*', '>', ' ')
                .trimEnd('*')
                .trim()
        }
        .firstOrNull { it.length >= 4 }
        .orEmpty()
}

@Composable
fun ThinkingCard(
    thought: String,
    isStreaming: Boolean,
    durationMs: Long? = null,
    messageId: String = "thought",
    onOpenArtifact: (ArtifactItem) -> Unit = {},
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var expanded by remember(isStreaming) { mutableStateOf(isStreaming) }
    var copiedThought by remember { mutableStateOf(false) }

    LaunchedEffect(copiedThought) {
        if (copiedThought) {
            delay(1800)
            copiedThought = false
        }
    }

    val steps = remember(thought) { parseReasoningSteps(thought) }
    val stepCount = steps.size.coerceAtLeast(1)
    val thoughtTokens = remember(thought) { StudioFormatUtils.estimateTokens(thought) }
    val previewSnippet = remember(thought) { extractThoughtPreviewSnippet(thought) }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "thinking_card_scale",
    )
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "thinking_chevron",
    )
    val topRimTint by animateColorAsState(
        targetValue = when {
            isStreaming -> colors.primary.copy(alpha = 0.65f)
            expanded -> colors.primary.copy(alpha = 0.40f)
            else -> colors.primary.copy(alpha = 0.22f)
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "thinking_top_rim",
    )

    val cardBg = remember(colors.cardElevated, colors.card, colors.primary, isStreaming, colors.isDark) {
        if (colors.isDark) {
            lerp(
                colors.cardElevated,
                colors.primary,
                if (isStreaming) 0.055f else 0.025f,
            )
        } else {
            if (isStreaming) lerp(colors.card, colors.primary, 0.03f) else colors.card
        }
    }

    val badgeLabel = remember(durationMs, thoughtTokens, isStreaming) {
        when {
            isStreaming -> "LIVE"
            durationMs != null && durationMs > 0L -> String.format(Locale.US, "%.1fs", durationMs / 1000.0)
            else -> "${StudioFormatUtils.formatCompactTokens(thoughtTokens)} tok"
        }
    }

    val inf = rememberInfiniteTransition(label = "thinking_pulse")
    val haloScale by inf.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "thinking_halo_scale",
    )

    val thoughtScrollState = rememberScrollState()
    val canScrollUp by remember { derivedStateOf { thoughtScrollState.value > 4 } }
    val canScrollDown by remember { derivedStateOf { thoughtScrollState.value < thoughtScrollState.maxValue - 4 } }

    LaunchedEffect(thought.length, isStreaming, expanded) {
        if (expanded && isStreaming && thoughtScrollState.maxValue > 0) {
            delay(65)
            thoughtScrollState.scrollTo(thoughtScrollState.maxValue)
        }
    }

    val timelineWellBg = if (colors.isDark) colors.background.copy(alpha = 0.72f) else colors.codeBackground
    val fadeEdgeColor = if (colors.isDark) colors.background else colors.codeBackground

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cardBg,
        border = BorderStroke(
            width = if (isStreaming) 1.1.dp else 1.dp,
            brush = Brush.verticalGradient(
                colors = listOf(topRimTint, colors.border),
            ),
        ),
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .scale(cardScale)
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                colors.primary.copy(alpha = if (isStreaming) (if (colors.isDark) 0.14f else 0.08f) else (if (colors.isDark) 0.06f else 0.035f)),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.18f, 0f),
                            radius = size.width * 0.65f,
                        ),
                        radius = size.width * 0.65f,
                        center = Offset(size.width * 0.18f, 0f),
                    )
                },
        ) {
            if (isStreaming || expanded) {
                StudioGradientHairline(accent = colors.primary, alpha = if (isStreaming) 0.85f else 0.45f, height = 1.5.dp)
            }

            // Interactive Responsive Reasoning Header (2 clean lines, chevron-only trailing action)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        expanded = !expanded
                    }
                    .padding(horizontal = density.cardPadding, vertical = density.compactPadding + 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .scale(if (isStreaming) haloScale else 1f)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    colors.primary.copy(alpha = if (isStreaming) 0.24f else if (colors.isDark) 0.16f else 0.12f),
                                    colors.violet.copy(alpha = if (isStreaming) 0.14f else if (colors.isDark) 0.08f else 0.07f),
                                ),
                            ),
                            RoundedCornerShape(10.dp),
                        )
                        .border(
                            0.9.dp,
                            colors.primary.copy(alpha = if (isStreaming) 0.48f else 0.28f),
                            RoundedCornerShape(10.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Psychology,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = if (isStreaming) "Reasoning Process…" else "Reasoning Process",
                        style = MaterialTheme.typography.titleSmall,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    // Single clean metadata line: never duplicates tokens or wraps characters vertically
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (isStreaming) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.primary.copy(alpha = 0.14f),
                                border = BorderStroke(0.75.dp, colors.primary.copy(alpha = 0.38f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    PulsingStatusDot(color = colors.primary, active = true, size = 5.dp)
                                    Text(
                                        text = "LIVE",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.primary,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            Text(
                                text = "$stepCount tahap · ${StudioFormatUtils.formatCompactTokens(thoughtTokens)} tok",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else if (!expanded && previewSnippet.isNotBlank()) {
                            Icon(
                                imageVector = Icons.Filled.Schedule,
                                contentDescription = null,
                                tint = colors.mutedForeground,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Text(
                                text = "·",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Text(
                                text = previewSnippet,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = MaterialTheme.typography.bodySmall.fontFamily,
                                fontSize = 11.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        } else {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.secondary,
                                border = BorderStroke(0.75.dp, colors.border),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Schedule,
                                        contentDescription = null,
                                        tint = colors.mutedForeground,
                                        modifier = Modifier.size(10.dp),
                                    )
                                    Text(
                                        text = badgeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.foreground.copy(alpha = 0.85f),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            val stepMeta = if (durationMs != null && durationMs > 0L) {
                                "$stepCount tahap · ${StudioFormatUtils.formatCompactTokens(thoughtTokens)} tok"
                            } else {
                                "$stepCount tahap"
                            }
                            Text(
                                text = stepMeta,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp,
                                color = colors.mutedForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = if (expanded) colors.primary.copy(alpha = 0.12f) else colors.secondary,
                    border = BorderStroke(0.75.dp, if (expanded) colors.primary.copy(alpha = 0.35f) else colors.border),
                    modifier = Modifier.size(28.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.ChevronRight,
                            contentDescription = "Toggle reasoning",
                            tint = if (expanded) colors.primary else colors.mutedForeground,
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(chevronRot),
                        )
                    }
                }
            }

            // Structured Reasoning Timeline Body
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(160)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = fadeOut(tween(120)) + shrinkVertically(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = density.compactPadding + 2.dp,
                            end = density.compactPadding + 2.dp,
                            bottom = density.compactPadding + 2.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = timelineWellBg,
                        border = BorderStroke(0.85.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // Dedicated spacious action bar inside expanded panel so Copy/Tersalin never crushes header
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.secondary.copy(alpha = if (colors.isDark) 0.45f else 0.7f))
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    PulsingStatusDot(color = colors.primary, active = isStreaming, size = 6.dp)
                                    Text(
                                        text = if (isStreaming) "Menyusun langkah penalaran…" else "Ringkasan penalaran",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.mutedForeground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                StudioAnimatedCopyPill(
                                    copied = copiedThought,
                                    idleLabel = "Salin",
                                    copiedLabel = "Tersalin",
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("reasoning", thought.trim()))
                                        copiedThought = true
                                    },
                                )
                            }
                            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp, max = 280.dp),
                            ) {
                                val railColor = colors.primary.copy(alpha = if (isStreaming) 0.55f else 0.38f)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .studioVerticalScrollbar(
                                        scrollState = thoughtScrollState,
                                        thumbColor = colors.primary,
                                        endPadding = 3.dp,
                                    )
                                    .verticalScroll(thoughtScrollState)
                                    .drawBehind {
                                        val x = 16.dp.toPx()
                                        if (size.height > 20.dp.toPx()) {
                                            drawLine(
                                                brush = Brush.verticalGradient(
                                                    colors = listOf(
                                                        railColor,
                                                        railColor.copy(alpha = 0.14f),
                                                    ),
                                                ),
                                                start = Offset(x, 15.dp.toPx()),
                                                end = Offset(x, size.height - 14.dp.toPx()),
                                                strokeWidth = 1.5.dp.toPx(),
                                                cap = StrokeCap.Round,
                                            )
                                        }
                                    }
                                    .padding(start = 11.dp, end = 14.dp, top = 11.dp, bottom = 11.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                steps.forEachIndexed { idx, step ->
                                    val isLatestActive = isStreaming && idx == steps.lastIndex
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        // Timeline node indicator centered at x=16dp (start pad 11dp + 5dp half-box)
                                        Box(
                                            modifier = Modifier
                                                .padding(top = 5.dp)
                                                .size(10.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (isLatestActive) {
                                                PulsingStatusDot(color = colors.primary, active = true, size = 7.dp)
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .size(6.dp)
                                                        .background(
                                                            if (idx == 0) colors.primary else colors.primary.copy(alpha = 0.55f),
                                                            CircleShape,
                                                        ),
                                                )
                                            }
                                        }

                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            if (!step.title.isNullOrBlank()) {
                                                Text(
                                                    text = step.title,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.foreground.copy(alpha = 0.92f),
                                                )
                                            }
                                            if (step.body.isNotBlank()) {
                                                MarkdownRenderer(
                                                    markdown = step.body,
                                                    messageId = "$messageId-thought-$idx",
                                                    onOpenArtifact = onOpenArtifact,
                                                    compact = true,
                                                    baseColor = colors.mutedForeground,
                                                    isStreaming = isStreaming,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (canScrollUp) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(16.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(fadeEdgeColor.copy(alpha = 0.94f), Color.Transparent),
                                            ),
                                        ),
                                )
                            }
                            if (canScrollDown) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(18.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(Color.Transparent, fadeEdgeColor.copy(alpha = 0.96f)),
                                            ),
                                        ),
                                )
                            }
                        }
                        }
                    }

                    if (thoughtScrollState.maxValue > 0) {
                        HorizontalDivider(color = colors.border.copy(alpha = 0.22f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Gulir untuk baca seluruh langkah ($stepCount tahap)",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = colors.mutedForeground.copy(alpha = 0.80f),
                            )
                            val pct by remember(thoughtScrollState) {
                                derivedStateOf {
                                    val max = thoughtScrollState.maxValue
                                    if (max <= 0) 0 else ((thoughtScrollState.value.toFloat() / max.toFloat()) * 100f).toInt().coerceIn(0, 100)
                                }
                            }
                            Text(
                                text = "$pct%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary.copy(alpha = 0.90f),
                            )
                        }
                    }
                }
            }
        }
    }
}
