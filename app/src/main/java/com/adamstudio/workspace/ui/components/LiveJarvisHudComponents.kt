package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

private val ACTION_LATENCY_REGEX = Regex("\\((\\d{1,5})\\s*ms\\)", RegexOption.IGNORE_CASE)

/**
 * Extracts real measured action latency in milliseconds from an action transcript line
 * (e.g. `"Tap elemen #4 (28 ms)"` -> `28`). Returns `null` when no measurement is present.
 */
internal fun extractActionLatencyMs(text: String): Int? =
    ACTION_LATENCY_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()

/**
 * Draws razor-sharp L-shaped J.A.R.V.I.S. reticle brackets on all four corners of a container
 * without introducing extra layout nodes or overhead.
 */
internal fun Modifier.jarvisCornerBrackets(
    color: Color,
    length: Dp = 10.dp,
    strokeWidth: Dp = 1.5.dp,
    inset: Dp = 0.dp,
): Modifier = drawWithContent {
    drawContent()
    val len = length.toPx().coerceAtMost(size.minDimension * 0.42f)
    val stroke = strokeWidth.toPx()
    val pad = inset.toPx()
    val right = size.width - pad
    val bottom = size.height - pad

    // Top-left
    drawLine(color, Offset(pad, pad), Offset(pad + len, pad), stroke, StrokeCap.Square)
    drawLine(color, Offset(pad, pad), Offset(pad, pad + len), stroke, StrokeCap.Square)
    // Top-right
    drawLine(color, Offset(right - len, pad), Offset(right, pad), stroke, StrokeCap.Square)
    drawLine(color, Offset(right, pad), Offset(right, pad + len), stroke, StrokeCap.Square)
    // Bottom-left
    drawLine(color, Offset(pad, bottom - len), Offset(pad, bottom), stroke, StrokeCap.Square)
    drawLine(color, Offset(pad, bottom), Offset(pad + len, bottom), stroke, StrokeCap.Square)
    // Bottom-right
    drawLine(color, Offset(right - len, bottom), Offset(right, bottom), stroke, StrokeCap.Square)
    drawLine(color, Offset(right, bottom - len), Offset(right, bottom), stroke, StrokeCap.Square)
}

/**
 * Lightweight holographic grid + dual radial glow backdrop for the J.A.R.V.I.S. Live deck.
 * Callers skip invoking this while the settings drawer is open so scrolling stays at 60fps.
 */
internal fun Modifier.jarvisHudBackdrop(
    statusAccent: Color,
    secondaryAccent: Color,
    isDark: Boolean,
    enabled: Boolean,
    gridSpacing: Dp = 36.dp,
): Modifier = drawBehind {
    if (!enabled) return@drawBehind

    // Primary overhead Arc Reactor glow
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                statusAccent.copy(alpha = if (isDark) 0.22f else 0.11f),
                secondaryAccent.copy(alpha = if (isDark) 0.08f else 0.04f),
                Color.Transparent,
            ),
            center = Offset(size.width * 0.5f, size.height * 0.21f),
            radius = size.width * 0.98f,
        ),
        center = Offset(size.width * 0.5f, size.height * 0.21f),
        radius = size.width * 0.98f,
    )

    // Secondary lower corner counter-glow
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                secondaryAccent.copy(alpha = if (isDark) 0.10f else 0.05f),
                Color.Transparent,
            ),
            center = Offset(size.width * 0.88f, size.height * 0.78f),
            radius = size.width * 0.68f,
        ),
        center = Offset(size.width * 0.88f, size.height * 0.78f),
        radius = size.width * 0.68f,
    )

    // Subtle tactical blueprint dot-crosshair grid fading toward bottom
    val step = gridSpacing.toPx().coerceAtLeast(24f)
    val lineColor = statusAccent.copy(alpha = if (isDark) 0.042f else 0.045f)
    val dotColor = statusAccent.copy(alpha = if (isDark) 0.095f else 0.075f)
    val maxGridY = size.height * 0.72f
    var x = step * 0.5f
    while (x < size.width) {
        drawLine(lineColor, Offset(x, 0f), Offset(x, maxGridY), strokeWidth = 0.6f)
        x += step
    }
    var y = step * 0.5f
    while (y < maxGridY) {
        val fade = (1f - (y / maxGridY)).coerceIn(0f, 1f)
        drawLine(
            lineColor.copy(alpha = lineColor.alpha * fade),
            Offset(0f, y),
            Offset(size.width, y),
            strokeWidth = 0.6f,
        )
        var dx = step * 0.5f
        while (dx < size.width) {
            drawCircle(
                color = dotColor.copy(alpha = dotColor.alpha * fade),
                radius = 1.25f,
                center = Offset(dx, y),
            )
            dx += step
        }
        y += step
    }
}

/**
 * Compact monospace telemetry pill used across Live headers, banners, and settings summaries.
 */
@Composable
internal fun JarvisHudBadge(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (filled) {
            accent.copy(alpha = if (colors.isDark) 0.22f else 0.14f)
        } else {
            colors.background.copy(alpha = if (colors.isDark) 0.72f else 0.88f)
        },
        border = BorderStroke(0.9.dp, accent.copy(alpha = if (filled) 0.58f else 0.34f)),
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * Unified J.A.R.V.I.S. tactical alert card with glowing left telemetry rail,
 * corner reticle brackets, and icon badge container.
 */
@Composable
internal fun JarvisAlertFrame(
    accent: Color,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = LocalStudioColors.current
    val animatedAccent by animateColorAsState(
        targetValue = accent,
        animationSpec = tween(180),
        label = "jarvis_alert_accent",
    )
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = animatedAccent.copy(alpha = if (colors.isDark) 0.13f else 0.08f),
        border = BorderStroke(1.dp, animatedAccent.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .jarvisCornerBrackets(
                color = animatedAccent.copy(alpha = 0.78f),
                length = 8.dp,
                strokeWidth = 1.4.dp,
                inset = 1.dp,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Vertical glowing telemetry rail
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(44.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                animatedAccent.copy(alpha = 0.25f),
                                animatedAccent,
                                animatedAccent.copy(alpha = 0.25f),
                            ),
                        ),
                    ),
            )
            Box(
                modifier = Modifier
                    .padding(start = 10.dp)
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(animatedAccent.copy(alpha = if (colors.isDark) 0.20f else 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = animatedAccent,
                    modifier = Modifier.size(16.dp),
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                content()
            }
        }
    }
}

/**
 * Precision divider line with flanking gradient hairlines and an optional monospace label.
 */
@Composable
internal fun JarvisArcDivider(
    accent: Color,
    label: String? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, accent.copy(alpha = 0.45f)),
                    ),
                ),
        )
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp,
                color = accent.copy(alpha = 0.78f),
                maxLines = 1,
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(accent.copy(alpha = 0.45f), Color.Transparent),
                        ),
                    ),
            )
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(accent.copy(alpha = 0.45f), Color.Transparent),
                        ),
                    ),
            )
        }
    }
}
