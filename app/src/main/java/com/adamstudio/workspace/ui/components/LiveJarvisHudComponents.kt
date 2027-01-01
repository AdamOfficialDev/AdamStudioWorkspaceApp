package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.audio.LiveAudioSource
import com.adamstudio.workspace.data.model.LiveVoiceEffect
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
        Box(modifier = Modifier.fillMaxWidth()) {
            // Vertical glowing telemetry rail spanning full dynamic banner height without intrinsic measurement
            Box(
                modifier = Modifier
                    .matchParentSize(),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .fillMaxHeight()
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
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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

/**
 * Real-time audio-reactive J.A.R.V.I.S. speech spectrum waveform visualizer.
 * Mirrors the 12 real Goertzel frequency bands symmetrically around center for a cinematic
 * Arc-Reactor frequency readout. Drops cleanly to a razor-thin idle baseline when silent.
 */
@Composable
internal fun LiveSpectrumWaveform(
    bands: FloatArray,
    source: LiveAudioSource,
    aiAccent: Color,
    userAccent: Color,
    idleAccent: Color,
    modifier: Modifier = Modifier,
    barCount: Int = 24,
    height: Dp = 38.dp,
    showBaselineRail: Boolean = true,
) {
    val activeColor = when (source) {
        LiveAudioSource.AI -> aiAccent
        LiveAudioSource.USER -> userAccent
        LiveAudioSource.IDLE -> idleAccent
    }
    val energized = source != LiveAudioSource.IDLE

    Canvas(
        modifier = modifier
            .height(height)
            .testTag("live_spectrum_waveform"),
    ) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f || barCount <= 0) return@Canvas

        val centerY = h * 0.5f
        val gap = (w / barCount) * 0.34f
        val barW = ((w - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
        val corner = CornerRadius(barW * 0.5f, barW * 0.5f)
        val half = barCount / 2

        if (showBaselineRail) {
            drawLine(
                color = activeColor.copy(alpha = if (energized) 0.28f else 0.16f),
                start = Offset(0f, centerY),
                end = Offset(w, centerY),
                strokeWidth = 1.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }

        for (i in 0 until barCount) {
            // Symmetrical mapping: speech low/mid formants sit rich at center, crisp treble fans outward
            val distFromCenter = if (half > 0) {
                kotlin.math.abs((i + 0.5f) - half) / half
            } else {
                0f
            }
            val rawBand = if (bands.isNotEmpty()) {
                val bandPos = (distFromCenter * (bands.size - 1)).coerceIn(0f, (bands.size - 1).toFloat())
                val lo = bandPos.toInt()
                val hi = (lo + 1).coerceAtMost(bands.lastIndex)
                val frac = bandPos - lo
                bands[lo] + (bands[hi] - bands[lo]) * frac
            } else {
                0f
            }
            val taper = (1f - distFromCenter * 0.32f).coerceIn(0.45f, 1f)
            val energy = (rawBand.coerceIn(0f, 1f) * taper).coerceIn(0f, 1f)
            val minBarH = barW.coerceAtMost(h * 0.18f)
            val barH = if (energized) {
                (minBarH + (h * 0.88f - minBarH) * energy).coerceIn(minBarH, h * 0.94f)
            } else {
                minBarH * (0.72f + 0.28f * taper)
            }

            val x = i * (barW + gap)
            val top = centerY - barH * 0.5f
            val barAlpha = if (energized) {
                (0.36f + 0.64f * energy).coerceIn(0.36f, 1f)
            } else {
                0.24f
            }

            // Subtle halo under high-energy speech peaks
            if (energized && energy > 0.35f) {
                drawRoundRect(
                    color = activeColor.copy(alpha = (energy - 0.30f) * 0.26f),
                    topLeft = Offset(x - 1.5f, (top - 2f).coerceAtLeast(0f)),
                    size = Size(barW + 3f, (barH + 4f).coerceAtMost(h)),
                    cornerRadius = CornerRadius(corner.x + 1.5f, corner.y + 1.5f),
                )
            }

            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        activeColor.copy(alpha = barAlpha),
                        activeColor.copy(alpha = (barAlpha * 0.62f).coerceAtLeast(0.18f)),
                        activeColor.copy(alpha = barAlpha),
                    ),
                    startY = top,
                    endY = top + barH,
                ),
                topLeft = Offset(x, top),
                size = Size(barW, barH),
                cornerRadius = corner,
            )
        }
    }
}

/**
 * Compact responsive quick-switch bar for J.A.R.V.I.S. / Robotic DSP voice effects.
 * Honors >= 48.dp touch targets and clearly tags PCM requirement when WebRTC is active.
 */
@Composable
internal fun JarvisVoiceEffectStrip(
    selectedEffect: LiveVoiceEffect,
    isWebRtcActive: Boolean,
    accent: Color,
    onSelectEffect: (LiveVoiceEffect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val veryCompact = maxWidth < 330.dp
        val compact = maxWidth < 380.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .testTag("live_voice_effect_strip"),
            horizontalArrangement = Arrangement.spacedBy(if (veryCompact) 4.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiveVoiceEffect.entries.forEach { effect ->
                val selected = selectedEffect == effect
                val icon = when (effect) {
                    LiveVoiceEffect.NATURAL -> Icons.Filled.RecordVoiceOver
                    LiveVoiceEffect.JARVIS_TACTICAL -> Icons.Filled.Memory
                    LiveVoiceEffect.ROBOTIC_SYNTH -> Icons.Filled.SmartToy
                }
                val itemAccent = when (effect) {
                    LiveVoiceEffect.NATURAL -> colors.primary
                    LiveVoiceEffect.JARVIS_TACTICAL -> accent
                    LiveVoiceEffect.ROBOTIC_SYNTH -> colors.violet
                }
                val showWsDot = compact && effect.usesPcmDsp && isWebRtcActive && selected
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) {
                        itemAccent.copy(alpha = if (colors.isDark) 0.19f else 0.13f)
                    } else {
                        colors.secondary.copy(alpha = if (colors.isDark) 0.45f else 0.68f)
                    },
                    border = BorderStroke(
                        width = if (selected) 1.1.dp else 0.8.dp,
                        color = if (selected) itemAccent.copy(alpha = 0.72f) else colors.border.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectEffect(effect) }
                        .then(
                            if (selected) {
                                Modifier.jarvisCornerBrackets(
                                    color = itemAccent.copy(alpha = 0.88f),
                                    length = 5.dp,
                                    strokeWidth = 1.1.dp,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .testTag("live_voice_effect_chip_${effect.name.lowercase()}"),
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = if (veryCompact) 4.dp else if (compact) 6.dp else 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            if (!veryCompact) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (selected) itemAccent else colors.mutedForeground,
                                    modifier = Modifier.size(if (compact) 14.dp else 15.dp),
                                )
                                Spacer(modifier = Modifier.width(if (compact) 4.dp else 5.dp))
                            }
                            Text(
                                text = effect.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) itemAccent else colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = if (compact) 10.sp else 11.sp,
                            )
                            if (!compact && effect.usesPcmDsp && isWebRtcActive && selected) {
                                Spacer(modifier = Modifier.width(4.dp))
                                JarvisHudBadge(
                                    text = "WS",
                                    accent = colors.amber,
                                    filled = true,
                                )
                            }
                        }
                        if (showWsDot) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(5.dp)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(colors.amber),
                            )
                        }
                    }
                }
            }
        }
    }
}

