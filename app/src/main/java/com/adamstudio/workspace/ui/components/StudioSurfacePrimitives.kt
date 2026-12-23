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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity

/**
 * Tactile spring-animated Surface that responds smoothly to press with scale + border highlight + optional haptic.
 */
@Composable
fun StudioInteractiveSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(14.dp),
    color: Color = LocalStudioColors.current.card,
    borderColor: Color = LocalStudioColors.current.border,
    pressedBorderColor: Color = LocalStudioColors.current.primary.copy(alpha = 0.5f),
    borderWidth: Dp = 1.dp,
    pressedScale: Float = 0.965f,
    shadowElevation: Dp = 0.dp,
    hapticEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "interactive_scale",
    )
    val animatedBorder by animateColorAsState(
        targetValue = if (pressed && enabled) pressedBorderColor else borderColor,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "interactive_border",
    )

    Surface(
        shape = shape,
        color = color,
        border = BorderStroke(borderWidth, animatedBorder),
        shadowElevation = shadowElevation,
        modifier = modifier
            .scale(scale)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
            ) {
                if (hapticEnabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
        content = content,
    )
}

/**
 * Subtle top horizontal gradient accent hairline for cards, popovers, and modal shells.
 */
@Composable
fun StudioGradientHairline(
    accent: Color = LocalStudioColors.current.primary,
    alpha: Float = 0.65f,
    height: Dp = 1.5.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        accent.copy(alpha = alpha),
                        Color.Transparent,
                    ),
                ),
            ),
    )
}

/**
 * Breathing live status indicator dot for streaming, Daytona VM, Inspector, and Key Pool ready states.
 */
@Composable
fun PulsingStatusDot(
    color: Color,
    active: Boolean = true,
    size: Dp = 7.dp,
    modifier: Modifier = Modifier,
) {
    if (!active) {
        Box(
            modifier = modifier
                .size(size)
                .background(color, CircleShape),
        )
        return
    }
    val inf = rememberInfiniteTransition(label = "pulse_dot")
    val alpha by inf.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse_alpha",
    )
    val scale by inf.animateFloat(
        initialValue = 0.86f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse_scale",
    )
    Box(
        modifier = modifier
            .size(size)
            .scale(scale)
            .alpha(alpha)
            .background(color, CircleShape),
    )
}

/**
 * Layered obsidian section container with top accent hairline and clean card padding.
 */
@Composable
fun StudioSectionSurface(
    modifier: Modifier = Modifier,
    accent: Color = LocalStudioColors.current.primary,
    borderColor: Color = LocalStudioColors.current.border,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.card,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(accent = accent, alpha = 0.35f, height = 1.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(density.cardPadding),
                verticalArrangement = Arrangement.spacedBy(density.compactPadding),
                content = content,
            )
        }
    }
}

/**
 * Symmetric multi-row grid where every item in every row (including a shorter final row)
 * shares the available width evenly with zero empty trailing gaps.
 */
@Composable
fun <T> StudioBalancedGrid(
    items: List<T>,
    columns: Int,
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    itemContent: @Composable (T) -> Unit,
) {
    if (items.isEmpty()) return
    val safeCols = columns.coerceAtLeast(1)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
    ) {
        items.chunked(safeCols).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
            ) {
                rowItems.forEach { item ->
                    Box(modifier = Modifier.weight(1f)) {
                        itemContent(item)
                    }
                }
            }
        }
    }
}

