package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun ComposerIconPill(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    tint: Color,
    enabled: Boolean = true,
    activeColor: Color? = null,
    badgeDotColor: Color? = null,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = LocalStudioColors.current
    val highlight = activeColor ?: colors.primary
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "pill_scale",
    )
    val bg by animateColorAsState(
        targetValue = when {
            active -> highlight.copy(alpha = 0.14f)
            pressed -> colors.secondary.copy(alpha = 0.72f)
            else -> Color.Transparent
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pill_bg",
    )
    val border by animateColorAsState(
        targetValue = if (active) highlight.copy(alpha = 0.46f) else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pill_border",
    )

    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(11.dp),
            color = bg,
            border = if (active) {
                BorderStroke(
                    0.9.dp,
                    Brush.verticalGradient(listOf(highlight.copy(alpha = 0.65f), border)),
                )
            } else {
                null
            },
            modifier = Modifier
                .scale(scale)
                .size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = if (enabled) tint else tint.copy(alpha = 0.42f),
                    modifier = Modifier.size(19.dp),
                )
                if (badgeDotColor != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 6.dp, end = 6.dp)
                            .size(6.5.dp)
                            .background(badgeDotColor, CircleShape)
                            .border(1.dp, colors.card, CircleShape),
                    )
                }
            }
        }
    }
}

@Composable
internal fun RecordingWaveformBars(tint: Color) {
    val inf = rememberInfiniteTransition(label = "rec_wave")
    val b1 by inf.animateFloat(0.3f, 1f, infiniteRepeatable(tween(340, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "w1")
    val b2 by inf.animateFloat(0.95f, 0.25f, infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "w2")
    val b3 by inf.animateFloat(0.4f, 0.9f, infiniteRepeatable(tween(290, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "w3")
    val b4 by inf.animateFloat(0.85f, 0.35f, infiniteRepeatable(tween(380, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "w4")

    Row(
        modifier = Modifier.height(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
    ) {
        listOf(b1, b2, b3, b4).forEach { frac ->
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height((14 * frac).dp)
                    .background(tint, CircleShape),
            )
        }
    }
}

@Composable
internal fun ComposerSendStopButton(
    isStreaming: Boolean,
    canSend: Boolean,
    accent: Color,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val buttonWidth by animateDpAsState(
        targetValue = if (isStreaming) 84.dp else 40.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "send_stop_width",
    )
    val scale by animateFloatAsState(
        targetValue = when {
            pressed && (isStreaming || canSend) -> 0.92f
            canSend || isStreaming -> 1f
            else -> 0.97f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "send_stop_scale",
    )
    val arrowLift by animateFloatAsState(
        targetValue = if (pressed && canSend && !isStreaming) -2.5f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "send_arrow_lift",
    )

    val inf = rememberInfiniteTransition(label = "stop_halo")
    val spinDeg by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "stop_ring_spin",
    )
    val pulseBorder by inf.animateFloat(
        initialValue = 0.40f,
        targetValue = 0.78f,
        animationSpec = infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "stop_border_pulse",
    )

    val shape = RoundedCornerShape(50)
    val gradientEnd = remember(accent, colors.violet) { lerp(accent, colors.violet, 0.24f) }

    val backgroundBrush = when {
        isStreaming -> Brush.horizontalGradient(
            listOf(
                lerp(colors.card, colors.destructive, 0.26f),
                lerp(colors.card, colors.destructive, 0.14f),
            ),
        )
        canSend -> Brush.linearGradient(listOf(accent, gradientEnd))
        else -> Brush.horizontalGradient(
            listOf(
                colors.secondary.copy(alpha = 0.65f),
                colors.secondary.copy(alpha = 0.50f),
            ),
        )
    }

    val borderStroke = when {
        isStreaming -> BorderStroke(1.dp, colors.destructive.copy(alpha = pulseBorder))
        canSend -> BorderStroke(
            0.9.dp,
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (colors.isDark) 0.34f else 0.60f),
                    accent.copy(alpha = 0.45f),
                ),
            ),
        )
        else -> BorderStroke(0.85.dp, colors.border.copy(alpha = 0.55f))
    }

    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = isStreaming || canSend,
            ) {
                if (isStreaming) onStop() else onSend()
            }
            .testTag(if (isStreaming) "stop_stream_button" else "send_message_button"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .scale(scale)
                .width(buttonWidth)
                .height(38.dp)
                .clip(shape)
                .background(backgroundBrush, shape)
                .border(borderStroke, shape),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = isStreaming,
                transitionSpec = {
                    (fadeIn(tween(150)) + scaleIn(initialScale = 0.84f))
                        .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.84f))
                },
                label = "send_stop_content",
            ) { streaming ->
                if (streaming) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier.size(18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawArc(
                                    color = colors.destructive.copy(alpha = 0.28f),
                                    startAngle = 0f,
                                    sweepAngle = 360f,
                                    useCenter = false,
                                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
                                )
                                drawArc(
                                    color = colors.destructive,
                                    startAngle = spinDeg,
                                    sweepAngle = 110f,
                                    useCenter = false,
                                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(Color.White, RoundedCornerShape(2.dp)),
                            )
                        }
                        Text(
                            text = "Henti",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Filled.ArrowUpward,
                        contentDescription = stringResource(R.string.action_send),
                        tint = if (canSend) colors.primaryForeground else colors.mutedForeground.copy(alpha = 0.6f),
                        modifier = Modifier
                            .size(19.dp)
                            .graphicsLayer { translationY = arrowLift },
                    )
                }
            }
        }
    }
}

@Composable
internal fun ComposerSteerButton(
    accent: Color,
    onSteer: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "steer_scale",
    )
    val shape = RoundedCornerShape(50)
    val gradientEnd = remember(accent, colors.violet) { lerp(accent, colors.violet, 0.24f) }

    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onSteer,
            )
            .testTag("steer_agent_button"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .scale(scale)
                .height(38.dp)
                .clip(shape)
                .background(Brush.linearGradient(listOf(accent, gradientEnd)), shape)
                .border(
                    BorderStroke(
                        0.9.dp,
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = if (colors.isDark) 0.34f else 0.60f),
                                accent.copy(alpha = 0.45f),
                            ),
                        ),
                    ),
                    shape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Bolt,
                    contentDescription = "Kirim arahan langsung ke agen",
                    tint = colors.primaryForeground,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "Arahkan",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primaryForeground,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun CompactCapsuleSwitch(
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalStudioColors.current
    val trackColor by animateColorAsState(
        targetValue = if (checked) accent else colors.secondary,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "compact_switch_track",
    )
    val trackBorder by animateColorAsState(
        targetValue = if (checked) accent.copy(alpha = 0.72f) else colors.border.copy(alpha = 0.75f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "compact_switch_border",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 19.dp else 3.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "compact_switch_thumb",
    )
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(40.dp)
                .height(23.dp)
                .clip(CircleShape)
                .background(trackColor)
                .border(1.dp, trackBorder, CircleShape),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .padding(start = thumbOffset)
                    .size(17.dp)
                    .background(Color.White, CircleShape),
            )
        }
    }
}
