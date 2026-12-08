package com.adamstudio.workspace.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.ui.theme.LocalStudioColors

/**
 * Custom A✦ monogram emblem matching the Adam Studio Workspace PWA/Web brand mark.
 */
@Composable
fun AdamStudioBrandMark(
    size: Dp = 40.dp,
    cornerRadius: Dp = 12.dp,
    showGlow: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val baseModifier = modifier
        .size(size)
        .let {
            if (showGlow) {
                it.shadow(
                    elevation = 14.dp,
                    shape = shape,
                    ambientColor = colors.primary.copy(alpha = 0.45f),
                    spotColor = colors.primary.copy(alpha = 0.55f),
                )
            } else {
                it
            }
        }
        .clip(shape)
        .background(
            brush = Brush.linearGradient(
                colors = listOf(
                    colors.primary,
                    colors.primary.copy(alpha = 0.86f),
                ),
                start = Offset.Zero,
                end = Offset.Infinite,
            ),
        )

    Box(
        modifier = baseModifier,
        contentAlignment = Alignment.Center,
    ) {
        val glyphColor = if (colors.isDark) Color(0xFF0A0E17) else Color.White
        Canvas(modifier = Modifier.size(size * 0.56f)) {
            val w = this.size.width
            val h = this.size.height

            // Crisp geometric 'A'
            val aPath = Path().apply {
                moveTo(w * 0.44f, h * 0.14f)
                lineTo(w * 0.14f, h * 0.88f)
                moveTo(w * 0.44f, h * 0.14f)
                lineTo(w * 0.72f, h * 0.88f)
                moveTo(w * 0.24f, h * 0.65f)
                lineTo(w * 0.62f, h * 0.65f)
            }
            drawPath(
                path = aPath,
                color = glyphColor,
                style = Stroke(
                    width = (this.size.minDimension * 0.135f),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )

            // 4-point star sparkle at top-right of 'A'
            val cx = w * 0.82f
            val cy = h * 0.24f
            val rOuter = w * 0.17f
            val rInner = w * 0.055f
            val starPath = Path().apply {
                moveTo(cx, cy - rOuter)
                lineTo(cx + rInner, cy - rInner)
                lineTo(cx + rOuter, cy)
                lineTo(cx + rInner, cy + rInner)
                lineTo(cx, cy + rOuter)
                lineTo(cx - rInner, cy + rInner)
                lineTo(cx - rOuter, cy)
                lineTo(cx - rInner, cy - rInner)
                close()
            }
            drawPath(path = starPath, color = glyphColor)
        }
    }
}
