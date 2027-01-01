package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.SignalWifiStatusbarConnectedNoInternet4
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Mark VII Arc-Reactor inspired presence orb for the J.A.R.V.I.S. Live Command Deck.
 * Features outer azimuth reticle ticks, counter-rotating segmented telemetry rings,
 * 32-bar harmonic waveform ring, and a glowing reactive inner core.
 */
@Composable
internal fun LivePresenceOrb(
    accent: Color,
    secondaryAccent: Color,
    isActive: Boolean,
    isConnecting: Boolean,
    isSpeaking: Boolean,
    isExecutingAction: Boolean,
    isMuted: Boolean,
    isScreenSharing: Boolean,
    orbSize: Dp = 152.dp,
    spectrumBands: FloatArray = FloatArray(0),
    audioLevel: Float = 0f,
) {
    val colors = LocalStudioColors.current
    val inf = rememberInfiniteTransition(label = "live_orb")
    val pulse by inf.animateFloat(
        initialValue = 0.90f,
        targetValue = 1.14f,
        animationSpec = infiniteRepeatable(
            tween(
                durationMillis = when {
                    isExecutingAction -> 460
                    isSpeaking -> 440
                    else -> 1500
                },
                easing = FastOutSlowInEasing,
            ),
            RepeatMode.Reverse,
        ),
        label = "live_orb_pulse",
    )
    val spinOuter by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            tween(
                durationMillis = when {
                    isExecutingAction -> 2200
                    isActive || isConnecting -> 5200
                    else -> 18000
                },
                easing = LinearEasing,
            ),
            RepeatMode.Restart,
        ),
        label = "live_orb_spin_outer",
    )
    val spinInner by inf.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            tween(
                durationMillis = when {
                    isExecutingAction -> 1400
                    isActive || isConnecting -> 3800
                    else -> 12000
                },
                easing = LinearEasing,
            ),
            RepeatMode.Restart,
        ),
        label = "live_orb_spin_inner",
    )
    val wavePhase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            tween(if (isSpeaking) 850 else 2100, easing = LinearEasing),
            RepeatMode.Restart,
        ),
        label = "live_orb_wave",
    )

    Box(
        modifier = Modifier.size(orbSize),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = size.minDimension * 0.49f
            val coreR = size.minDimension * 0.24f
            val energized = isActive || isConnecting || isExecutingAction || audioLevel > 0.04f

            // Layered Arc-Reactor ambient radial aura
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accent.copy(alpha = if (energized) 0.30f else if (colors.isDark) 0.16f else 0.10f),
                        secondaryAccent.copy(alpha = if (energized) 0.10f else 0.03f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = maxR * (if (energized) pulse else 1f),
                ),
                radius = maxR,
                center = center,
            )

            // Outer azimuth precision dial ring + 4 cardinal crosshair notches
            val dialR = maxR * 0.94f
            drawCircle(
                color = accent.copy(alpha = if (energized) 0.30f else 0.20f),
                radius = dialR,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
            for (i in 0 until 4) {
                val angle = (i * PI / 2.0).toFloat()
                val rIn = dialR - 6.dp.toPx()
                val rOut = dialR + 3.dp.toPx()
                drawLine(
                    color = accent.copy(alpha = if (energized) 0.85f else 0.45f),
                    start = Offset(center.x + cos(angle) * rIn, center.y + sin(angle) * rIn),
                    end = Offset(center.x + cos(angle) * rOut, center.y + sin(angle) * rOut),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Square,
                )
            }

            // Outer counter-rotating segmented reactor arcs
            val outerArcR = maxR * 0.85f
            val outerTopLeft = Offset(center.x - outerArcR, center.y - outerArcR)
            val outerSize = Size(outerArcR * 2f, outerArcR * 2f)
            val outerSweepList = listOf(58f, 34f, 58f, 34f)
            outerSweepList.forEachIndexed { idx, sweep ->
                drawArc(
                    color = (if (idx % 2 == 0) accent else secondaryAccent)
                        .copy(alpha = if (energized) 0.85f else 0.34f),
                    startAngle = spinOuter + idx * 90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = outerTopLeft,
                    size = outerSize,
                    style = Stroke(
                        width = if (idx % 2 == 0) 2.4.dp.toPx() else 1.3.dp.toPx(),
                        cap = StrokeCap.Butt,
                    ),
                )
            }

            // 32-bar real-spectrum harmonic waveform / precision tick ring
            val barCount = 32
            val innerBarR = coreR * 1.24f
            val hasRealSpectrum = spectrumBands.isNotEmpty() && audioLevel > 0.015f
            for (i in 0 until barCount) {
                val angle = (i * (2f * PI / barCount)).toFloat()
                val bandEnergy = if (hasRealSpectrum) {
                    val sym = kotlin.math.abs((i % 16) - 8) / 8f
                    val idx = (sym * (spectrumBands.size - 1)).toInt().coerceIn(0, spectrumBands.lastIndex)
                    spectrumBands[idx].coerceIn(0f, 1f)
                } else {
                    0f
                }
                val energy = when {
                    hasRealSpectrum -> (0.20f + 0.90f * bandEnergy).coerceIn(0.20f, 1.05f)
                    isExecutingAction -> 0.30f + 0.55f * ((sin(wavePhase * 3f + i * 0.55f) + 1f) / 2f)
                    isConnecting -> 0.20f + 0.26f * ((sin(wavePhase * 2f + i * 0.45f) + 1f) / 2f)
                    isActive && i % 4 == 0 -> 0.28f + 0.12f * ((sin(wavePhase + i * 0.65f) + 1f) / 2f)
                    isActive -> 0.14f
                    i % 4 == 0 -> 0.30f
                    else -> 0.13f
                }
                val len = (size.minDimension * 0.095f) * energy
                val start = Offset(center.x + cos(angle) * innerBarR, center.y + sin(angle) * innerBarR)
                val end = Offset(center.x + cos(angle) * (innerBarR + len), center.y + sin(angle) * (innerBarR + len))
                drawLine(
                    color = (if (i % 2 == 0) accent else secondaryAccent).copy(
                        alpha = when {
                            hasRealSpectrum -> (0.42f + 0.58f * bandEnergy).coerceIn(0.42f, 1f)
                            energized -> 0.72f
                            i % 4 == 0 -> 0.48f
                            else -> 0.22f
                        },
                    ),
                    start = start,
                    end = end,
                    strokeWidth = if (i % 4 == 0) 2.2.dp.toPx() else 1.4.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Inner counter-rotating precision bevel arcs
            val innerArcR = coreR * 1.13f
            val innerTopLeft = Offset(center.x - innerArcR, center.y - innerArcR)
            val innerSize = Size(innerArcR * 2f, innerArcR * 2f)
            for (seg in 0 until 3) {
                drawArc(
                    color = accent.copy(alpha = if (energized) 0.72f else 0.32f),
                    startAngle = spinInner + seg * 120f,
                    sweepAngle = 72f,
                    useCenter = false,
                    topLeft = innerTopLeft,
                    size = innerSize,
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // Crisp core halo bevel
            drawCircle(
                color = accent.copy(alpha = if (energized) 0.55f else 0.28f),
                radius = coreR * 1.02f,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
        }

        // Illuminated Arc Reactor core
        Surface(
            shape = CircleShape,
            color = accent.copy(alpha = if (isActive || isExecutingAction) 0.26f else if (colors.isDark) 0.16f else 0.12f),
            border = BorderStroke(1.6.dp, accent.copy(alpha = if (isActive || isExecutingAction) 0.90f else 0.58f)),
            shadowElevation = if (isActive || isExecutingAction) 8.dp else 0.dp,
            modifier = Modifier.size((orbSize * 0.44f).coerceIn(52.dp, 74.dp)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                accent.copy(alpha = if (isActive || isExecutingAction) 0.38f else 0.16f),
                                Color.Transparent,
                            ),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = when {
                        isExecutingAction -> Icons.Filled.TouchApp
                        isMuted && isActive -> Icons.Filled.MicOff
                        isScreenSharing -> Icons.Filled.ScreenShare
                        isActive -> Icons.Filled.GraphicEq
                        else -> Icons.Filled.Radar
                    },
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

/**
 * Compact 44.dp Mark VII Arc Reactor ring used inside the active-session compact header
 * so the real-time transcript stream receives maximum vertical space.
 */
@Composable
internal fun LiveCompactPresenceOrb(
    accent: Color,
    isActive: Boolean,
    isSpeaking: Boolean,
    isExecutingAction: Boolean,
    isMuted: Boolean,
    isScreenSharing: Boolean,
    modifier: Modifier = Modifier,
    audioLevel: Float = 0f,
) {
    val inf = rememberInfiniteTransition(label = "live_compact_orb")
    val spin by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            tween(if (isSpeaking || isExecutingAction) 1300 else 3400, easing = LinearEasing),
            RepeatMode.Restart,
        ),
        label = "live_compact_orb_spin",
    )

    Box(
        modifier = modifier.size(44.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension * 0.45f
            val levelBoost = audioLevel.coerceIn(0f, 1f)
            drawCircle(
                color = accent.copy(alpha = (if (isActive || isExecutingAction) 0.22f else 0.10f) + levelBoost * 0.22f),
                radius = r * (0.94f + levelBoost * 0.08f),
                center = center,
            )
            drawCircle(
                color = accent.copy(alpha = 0.30f + levelBoost * 0.42f),
                radius = r,
                center = center,
                style = Stroke(width = (0.9f + levelBoost * 1.1f).dp.toPx()),
            )
            if (isActive || isExecutingAction || isSpeaking) {
                val topLeft = Offset(center.x - r, center.y - r)
                val arcSize = Size(r * 2f, r * 2f)
                drawArc(
                    color = accent.copy(alpha = 0.92f),
                    startAngle = spin,
                    sweepAngle = 95f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Butt),
                )
                drawArc(
                    color = accent.copy(alpha = 0.52f),
                    startAngle = spin + 180f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Butt),
                )
            }
        }
        Surface(
            shape = CircleShape,
            color = accent.copy(alpha = 0.22f),
            border = BorderStroke(1.1.dp, accent.copy(alpha = 0.72f)),
            modifier = Modifier.size(30.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = when {
                        isExecutingAction -> Icons.Filled.TouchApp
                        isMuted && isActive -> Icons.Filled.MicOff
                        isScreenSharing -> Icons.Filled.ScreenShare
                        else -> Icons.Filled.GraphicEq
                    },
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * Tactical health banner shown when WebRTC/UDP exhibits packet loss or jitter,
 * offering a manual 1-tap switch to WebSocket (TCP) without losing transcripts.
 */
@Composable
internal fun LiveWebRtcQualityBanner(
    quality: LiveNetworkQuality,
    packetsLost: Int,
    jitterMs: Int,
    onSwitchToWebSocket: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val isPoor = quality == LiveNetworkQuality.POOR
    val accent = if (isPoor) colors.destructive else colors.amber
    val title = if (isPoor) "Sinyal WebRTC (UDP) tidak stabil" else "Jitter WebRTC meningkat"
    val statsText = buildList {
        if (packetsLost > 0) add("loss $packetsLost")
        if (jitterMs > 0) add("jitter ${jitterMs}ms")
    }.joinToString(" · ").ifBlank { "Kualitas UDP menurun" }

    JarvisAlertFrame(
        accent = accent,
        icon = Icons.Filled.SignalWifiStatusbarConnectedNoInternet4,
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("live_webrtc_quality_banner"),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        ) {
            val stackVertically = maxWidth < 330.dp
            val switchButton: @Composable (Modifier) -> Unit = { btnMod ->
                StudioInteractiveSurface(
                    onClick = onSwitchToWebSocket,
                    shape = RoundedCornerShape(10.dp),
                    color = accent.copy(alpha = 0.20f),
                    borderColor = accent.copy(alpha = 0.65f),
                    modifier = btnMod
                        .heightIn(min = 48.dp)
                        .testTag("live_switch_to_websocket_banner_button"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "Beralih ke WebSocket",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.foreground,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (stackVertically) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = statsText,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    switchButton(Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = statsText,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    switchButton(Modifier)
                }
            }
        }
    }
}

/**
 * 3-node tactical diagnostic Readiness Strip for Screen Share, Floating Overlay, and Accessibility Control.
 * Each node meets >= 48.dp touch target and opens the corresponding setup/action directly.
 */
@Composable
internal fun LiveReadinessStrip(
    isScreenSharing: Boolean,
    hasOverlayPermission: Boolean,
    isOverlayVisible: Boolean,
    deviceControlEnabled: Boolean,
    isAccessibilityActive: Boolean,
    isAccessibilitySettingOnButUnbound: Boolean = false,
    onScreenClick: () -> Unit,
    onOverlayClick: () -> Unit,
    onControlClick: () -> Unit,
) {
    val colors = LocalStudioColors.current
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .testTag("live_readiness_strip"),
    ) {
        val compact = maxWidth < 330.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        ) {
            ReadinessChip(
                label = if (isScreenSharing) "Layar ON" else "Layar",
                code = "VIS",
                icon = Icons.Filled.ScreenShare,
                ready = isScreenSharing,
                compact = compact,
                accent = if (isScreenSharing) colors.emerald else colors.mutedForeground,
                onClick = onScreenClick,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            ReadinessChip(
                label = when {
                    isOverlayVisible -> "Overlay ON"
                    hasOverlayPermission -> "Overlay Siap"
                    else -> "Izin Overlay"
                },
                code = "HUD",
                icon = Icons.Filled.PictureInPictureAlt,
                ready = hasOverlayPermission,
                compact = compact,
                accent = if (hasOverlayPermission) colors.emerald else colors.amber,
                onClick = onOverlayClick,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            ReadinessChip(
                label = when {
                    !deviceControlEnabled -> "Kontrol OFF"
                    isAccessibilityActive -> "Kontrol ON"
                    isAccessibilitySettingOnButUnbound -> "Re-bind"
                    else -> "Izin Akses"
                },
                code = "CTL",
                icon = Icons.Filled.AccessibilityNew,
                ready = deviceControlEnabled && isAccessibilityActive,
                compact = compact,
                accent = when {
                    !deviceControlEnabled -> colors.mutedForeground
                    isAccessibilityActive -> colors.emerald
                    else -> colors.amber
                },
                onClick = onControlClick,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun ReadinessChip(
    label: String,
    code: String,
    icon: ImageVector,
    ready: Boolean,
    compact: Boolean = false,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (ready) {
            accent.copy(alpha = if (colors.isDark) 0.13f else 0.08f)
        } else {
            colors.cardElevated.copy(alpha = if (colors.isDark) 0.85f else 0.96f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (ready) accent.copy(alpha = 0.50f) else colors.border.copy(alpha = 0.72f),
        ),
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .jarvisCornerBrackets(
                color = if (ready) accent.copy(alpha = 0.82f) else colors.border.copy(alpha = 0.9f),
                length = 6.dp,
                strokeWidth = 1.2.dp,
                inset = 1.dp,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = if (compact) 4.dp else 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Text(
                    text = code,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = accent.copy(alpha = 0.85f),
                )
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = if (compact) 9.5.sp else 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (ready) accent else colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Animated tactical ribbon displaying the active or most recent device action
 * alongside the detected foreground application package.
 */
@Composable
internal fun LiveActionTicker(
    isExecutingAction: Boolean,
    lastActionLabel: String,
    foregroundPackage: String,
) {
    val colors = LocalStudioColors.current
    val visible = isExecutingAction || lastActionLabel.isNotBlank()
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + expandVertically(),
        exit = fadeOut(tween(160)) + shrinkVertically(),
    ) {
        val accent = if (isExecutingAction) colors.violet else colors.primary
        val shortApp = foregroundPackage
            .substringAfterLast('.')
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = accent.copy(alpha = if (colors.isDark) 0.17f else 0.11f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
            modifier = Modifier
                .widthIn(max = 350.dp)
                .jarvisCornerBrackets(
                    color = accent.copy(alpha = 0.85f),
                    length = 6.dp,
                    strokeWidth = 1.2.dp,
                )
                .testTag("live_action_ticker"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                PulsingStatusDot(color = accent, active = isExecutingAction, size = 7.dp)
                Icon(
                    imageVector = Icons.Filled.Bolt,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = lastActionLabel.ifBlank { "Menjalankan aksi…" },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (shortApp.isNotBlank()) {
                    JarvisHudBadge(
                        text = shortApp,
                        accent = accent,
                    )
                }
            }
        }
    }
}

private data class LiveQuickCommand(
    val id: String,
    val label: String,
    val category: String,
    val prompt: String,
    val icon: ImageVector,
)

private fun iconForQuickCommandKey(iconKey: String): ImageVector = when (iconKey.lowercase()) {
    "visibility" -> Icons.Filled.Visibility
    "play" -> Icons.Filled.PlayArrow
    "battery" -> Icons.Filled.BatteryStd
    "flashlight" -> Icons.Filled.FlashlightOn
    "touch" -> Icons.Filled.TouchApp
    "radar" -> Icons.Filled.Radar
    else -> Icons.Filled.AutoAwesome
}

private val QUICK_COMMANDS: List<LiveQuickCommand>
    get() = LiveConfigRegistry.personasConfig.quickCommands.map { spec ->
        LiveQuickCommand(
            id = spec.id,
            label = spec.label,
            category = spec.category,
            prompt = LiveConfigRegistry.applyPersonaTokens(spec.prompt),
            icon = iconForQuickCommandKey(spec.iconKey),
        )
    }

@Composable
internal fun LiveQuickCommandEmptyState(
    modelId: String,
    isLive: Boolean,
    supportsTextInput: Boolean = true,
    onCommandSelected: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val accent = if (isLive) colors.emerald else colors.primary
    Column(
        modifier = Modifier
            .widthIn(max = 620.dp)
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        JarvisArcDivider(
            accent = accent,
            label = if (isLive) {
                stringResource(R.string.live_hud_badge_online)
            } else {
                stringResource(R.string.live_hud_badge_offline)
            },
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = stringResource(R.string.live_hud_title_default),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.foreground,
                textAlign = TextAlign.Center,
            )
            Text(
                text = if (isLive && !supportsTextInput) {
                    "Sesi $modelId aktif dalam mode suara & layar full-duplex. Bicara langsung untuk memberi perintah."
                } else {
                    "Gemini Live ($modelId) mengindeks seluruh jendela aktif sebelum mengetuk, mengetik, menggulir, atau mengatur sistem — lalu langsung memeriksa ulang hasilnya."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
                textAlign = TextAlign.Center,
                lineHeight = 18.sp,
            )
        }

        if (!isLive || supportsTextInput) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val columns = when {
                    maxWidth >= 560.dp -> 4
                    maxWidth >= 290.dp -> 2
                    else -> 1
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QUICK_COMMANDS.chunked(columns).forEach { rowItems ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowItems.forEach { cmd ->
                                QuickCommandHudTile(
                                    command = cmd,
                                    accent = accent,
                                    onClick = { onCommandSelected(cmd.prompt) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                )
                            }
                            repeat(columns - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickCommandHudTile(
    command: LiveQuickCommand,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.cardElevated.copy(alpha = if (colors.isDark) 0.88f else 0.96f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f)),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 60.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .jarvisCornerBrackets(
                color = accent.copy(alpha = 0.65f),
                length = 7.dp,
                strokeWidth = 1.2.dp,
                inset = 1.dp,
            )
            .testTag("live_quick_command_${command.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(accent.copy(alpha = if (colors.isDark) 0.16f else 0.11f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = command.icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(17.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = command.category,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.7.sp,
                    color = accent.copy(alpha = 0.82f),
                    maxLines = 1,
                )
                Text(
                    text = command.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Deduplicated single-line horizontal telemetry & diagnostics ribbon shared between
 * the Hero Command Deck and the active transcript HUD.
 */
@Composable
internal fun LiveTelemetryAndStatusStrip(
    state: LiveSessionUiState,
    isLive: Boolean,
    onRequestAccessibilityPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val showPills = isLive ||
        state.isScreenSharing ||
        state.framesSent > 0 ||
        state.audioChunksReceived > 0 ||
        state.audioChunksSent > 0 ||
        state.deviceActionsExecuted > 0 ||
        state.activeWatchRulesCount > 0 ||
        state.protocolDiagnostics.isNotBlank()

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (showPills) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.protocolDiagnostics.isNotBlank()) {
                    val diagAccent = if (state.protocolHasIssue) colors.amber else colors.mutedForeground
                    val diagBorder = if (state.protocolHasIssue) colors.amber.copy(alpha = 0.58f) else colors.border.copy(alpha = 0.72f)
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (state.protocolHasIssue) colors.amber.copy(alpha = 0.14f) else colors.card.copy(alpha = 0.86f),
                        border = BorderStroke(1.dp, diagBorder),
                    ) {
                        Text(
                            text = state.protocolDiagnostics,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = diagAccent,
                            maxLines = 1,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("live_protocol_diagnostics_pill"),
                        )
                    }
                }
                if (state.isScreenSharing) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.emerald.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.48f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.Filled.ScreenShare, null, tint = colors.emerald, modifier = Modifier.size(12.dp))
                            Text(
                                text = if (state.screenResolutionLabel.isNotBlank()) {
                                    "Layar ${state.screenResolutionLabel}"
                                } else {
                                    "Layar Aktif"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.emerald,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (state.framesSent > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.card.copy(alpha = 0.86f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
                    ) {
                        Text(
                            text = "${state.framesSent} frame",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.mutedForeground,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                if (isLive || state.audioChunksSent > 0 || state.audioChunksReceived > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.card.copy(alpha = 0.86f),
                        border = BorderStroke(
                            1.dp,
                            if (state.audioChunksReceived > 0) colors.emerald.copy(alpha = 0.45f) else colors.border.copy(alpha = 0.72f),
                        ),
                    ) {
                        val routePrefix = state.audioOutputLabel.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
                        val micSegment = if (state.isMicActive) "mic ${state.audioChunksSent}" else "mic off"
                        Text(
                            text = "${routePrefix}$micSegment · suara ${state.audioChunksReceived}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = if (state.audioChunksReceived > 0) colors.emerald else colors.mutedForeground,
                            maxLines = 1,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("live_audio_telemetry_pill"),
                        )
                    }
                }
                if (state.deviceActionsExecuted > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.violet.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, colors.violet.copy(alpha = 0.48f)),
                    ) {
                        Text(
                            text = "${state.deviceActionsExecuted} aksi",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.violet,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                if (state.activeWatchRulesCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.amber.copy(alpha = 0.15f),
                        border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.52f)),
                        modifier = Modifier.testTag("live_active_watcher_pill"),
                    ) {
                        Text(
                            text = state.activeWatchSummary.ifBlank { "${state.activeWatchRulesCount} pantau" },
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.amber,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        if (state.deviceControlEnabled && !state.isAccessibilityActive) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.amber.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.48f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onRequestAccessibilityPermission() }
                    .testTag("live_accessibility_status_pill"),
            ) {
                Text(
                    text = if (state.isAccessibilitySettingOnButUnbound) {
                        "Koneksi Aksesibilitas putus — ketuk untuk matikan & nyalakan ulang"
                    } else {
                        "Ketuk untuk aktifkan baca & kontrol layar (Aksesibilitas)"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.amber,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
internal fun LiveTranscriptBubble(entry: LiveTranscriptEntry) {
    val colors = LocalStudioColors.current
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val userMaxBubble = (maxWidth * 0.84f).coerceIn(190.dp, 540.dp)
        val assistantMaxBubble = (maxWidth * 0.90f).coerceIn(200.dp, 600.dp)
        val systemMaxPill = (maxWidth * 0.84f).coerceIn(180.dp, 520.dp)

        when (entry.role) {
            "system" -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(1.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color.Transparent, colors.border.copy(alpha = 0.8f)),
                                ),
                            ),
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.secondary.copy(alpha = if (colors.isDark) 0.62f else 0.82f),
                        border = BorderStroke(0.8.dp, colors.border.copy(alpha = 0.62f)),
                        modifier = Modifier.widthIn(max = systemMaxPill),
                    ) {
                        Text(
                            text = entry.text,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.mutedForeground,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(1.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(colors.border.copy(alpha = 0.8f), Color.Transparent),
                                ),
                            ),
                    )
                }
            }
            "action" -> {
                val isFailure = entry.isError || entry.text.startsWith("Gagal", ignoreCase = true)
                val accent = if (isFailure) colors.destructive else colors.violet
                val latencyMs = extractActionLatencyMs(entry.text)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = accent.copy(alpha = if (colors.isDark) 0.14f else 0.09f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.48f)),
                        modifier = Modifier
                            .widthIn(max = assistantMaxBubble)
                            .jarvisCornerBrackets(
                                color = accent.copy(alpha = 0.72f),
                                length = 6.dp,
                                strokeWidth = 1.2.dp,
                            ),
                    ) {
                        Row(
                            modifier = Modifier.height(IntrinsicSize.Min),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .background(accent),
                            )
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(accent.copy(alpha = 0.22f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (isFailure) Icons.Filled.Warning else Icons.Filled.Bolt,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.live_role_action),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.8.sp,
                                            color = accent,
                                        )
                                        if (latencyMs != null) {
                                            val speedColor = if (latencyMs <= 100) colors.emerald else colors.amber
                                            JarvisHudBadge(
                                                text = "$latencyMs ms",
                                                accent = speedColor,
                                                filled = true,
                                            )
                                        }
                                    }
                                    Text(
                                        text = entry.text,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.foreground,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            "user" -> {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.live_role_user_cmd),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.7.sp,
                            color = colors.primary.copy(alpha = 0.88f),
                        )
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(colors.primary),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp, 4.dp, 14.dp, 14.dp),
                        color = colors.primary.copy(alpha = if (colors.isDark) 0.19f else 0.12f),
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.48f)),
                        modifier = Modifier.widthIn(max = userMaxBubble),
                    ) {
                        Text(
                            text = entry.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.foreground,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                        )
                    }
                }
            }
            else -> {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.padding(start = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = colors.emerald,
                            modifier = Modifier.size(11.dp),
                        )
                        Text(
                            text = LiveConfigRegistry.assistantName,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp,
                            color = colors.emerald,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(4.dp, 14.dp, 14.dp, 14.dp),
                        color = colors.cardElevated.copy(alpha = if (colors.isDark) 0.90f else 0.98f),
                        border = BorderStroke(1.dp, colors.emerald.copy(alpha = if (colors.isDark) 0.34f else 0.30f)),
                        modifier = Modifier
                            .widthIn(max = assistantMaxBubble)
                            .jarvisCornerBrackets(
                                color = colors.emerald.copy(alpha = 0.55f),
                                length = 6.dp,
                                strokeWidth = 1.1.dp,
                            ),
                    ) {
                        Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                            Box(
                                modifier = Modifier
                                    .width(2.5.dp)
                                    .fillMaxHeight()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(colors.emerald, colors.primary.copy(alpha = 0.55f)),
                                        ),
                                    ),
                            )
                            Text(
                                text = entry.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.foreground,
                                lineHeight = 20.sp,
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
