package com.adamstudio.workspace.ui.components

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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun HeaderIconButton(
    icon: ImageVector,
    contentDescription: String,
    size: Dp,
    shape: Shape,
    active: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = LocalStudioColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "hdr_btn_scale",
    )
    val border by animateColorAsState(
        targetValue = if (active) colors.primary.copy(alpha = 0.65f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "hdr_btn_border",
    )
    val bg by animateColorAsState(
        targetValue = if (active) colors.primary.copy(alpha = 0.12f) else colors.card,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "hdr_btn_bg",
    )

    Surface(
        shape = shape,
        color = bg,
        border = BorderStroke(1.dp, border),
        modifier = Modifier
            .scale(scale)
            .size(size)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .testTag(testTag),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (active) colors.primary else colors.foreground,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun HeaderStreamingShimmerBar(
    accent: Color,
    trackColor: Color,
) {
    val inf = rememberInfiniteTransition(label = "header_stream_bar")
    val offset by inf.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(1150, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "stream_shimmer_x",
    )
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp),
    ) {
        drawRect(color = trackColor)
        val bandWidth = size.width * 0.42f
        val startX = (size.width * offset) - bandWidth / 2f
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color.Transparent,
                    accent.copy(alpha = 0.85f),
                    accent,
                    accent.copy(alpha = 0.85f),
                    Color.Transparent,
                ),
                startX = startX,
                endX = startX + bandWidth,
            ),
            topLeft = Offset(startX.coerceAtLeast(0f), 0f),
            size = size.copy(
                width = (bandWidth).coerceAtMost(size.width),
            ),
        )
    }
}

@Composable
internal fun ContextGaugeRing(pct: Int, warning: Boolean, compacted: Boolean) {
    val colors = LocalStudioColors.current
    val strokeColor = when {
        warning -> colors.amber
        compacted -> colors.emerald
        else -> colors.primary
    }
    val animatedSweep by animateFloatAsState(
        targetValue = ((pct.coerceIn(5, 100)) / 100f) * 360f,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "gauge_sweep",
    )
    Canvas(modifier = Modifier.size(15.dp)) {
        drawArc(
            color = strokeColor.copy(alpha = 0.22f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            style = Stroke(width = 2.3.dp.toPx(), cap = StrokeCap.Round),
        )
        drawArc(
            color = strokeColor,
            startAngle = -90f,
            sweepAngle = animatedSweep,
            useCenter = false,
            style = Stroke(width = 2.3.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

@Composable
internal fun StreamEqualizerStopPill(
    tps: Double?,
    showTps: Boolean,
    statusText: String,
    height: Dp,
    onStop: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.93f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "hdr_stop_scale",
    )
    val inf = rememberInfiniteTransition(label = "eq")
    val h1 by inf.animateFloat(0.35f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "b1")
    val h2 by inf.animateFloat(0.95f, 0.3f, infiniteRepeatable(tween(510), RepeatMode.Reverse), label = "b2")
    val h3 by inf.animateFloat(0.45f, 0.9f, infiniteRepeatable(tween(370), RepeatMode.Reverse), label = "b3")
    val pulseGlow by inf.animateFloat(0.32f, 0.72f, infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "stop_glow")

    Surface(
        shape = RoundedCornerShape(50),
        color = colors.destructive.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, colors.destructive.copy(alpha = pulseGlow)),
        modifier = Modifier
            .scale(scale)
            .height(height)
            .clip(RoundedCornerShape(50))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) { onStop() }
            .testTag("header_stop_stream_button"),
    ) {
        Row(
            modifier = Modifier.padding(start = 9.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.height(12.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                listOf(h1, h2, h3).forEach { frac ->
                    Box(
                        modifier = Modifier
                            .width(2.5.dp)
                            .height((12 * frac).dp)
                            .background(colors.primary, CircleShape),
                    )
                }
            }
            if (showTps && tps != null && tps > 0.0 && statusText.isBlank()) {
                Text(
                    text = "${tps.toInt()}/s",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = colors.foreground,
                )
            }
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .background(colors.destructive, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Stop,
                    contentDescription = stringResource(R.string.action_stop),
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}
