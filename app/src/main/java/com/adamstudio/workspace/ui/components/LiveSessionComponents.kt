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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.SignalWifiStatusbarConnectedNoInternet4
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated orbital audio-resonance presence indicator for the Gemini Live Command Deck.
 * Shifts smoothly between idle, connecting, speaking, muted, screen-sharing, and violet device-action states.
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
) {
    val inf = rememberInfiniteTransition(label = "live_orb")
    val pulse by inf.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.16f,
        animationSpec = infiniteRepeatable(
            tween(
                durationMillis = when {
                    isExecutingAction -> 520
                    isSpeaking -> 480
                    else -> 1350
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
            tween(if (isExecutingAction) 1600 else 3200, easing = LinearEasing),
            RepeatMode.Restart,
        ),
        label = "live_orb_spin_outer",
    )
    val spinInner by inf.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            tween(if (isExecutingAction) 1200 else 4400, easing = LinearEasing),
            RepeatMode.Restart,
        ),
        label = "live_orb_spin_inner",
    )
    val wavePhase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            tween(if (isSpeaking) 900 else 2200, easing = LinearEasing),
            RepeatMode.Restart,
        ),
        label = "live_orb_wave",
    )

    Box(
        modifier = Modifier.size(124.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val coreR = size.minDimension * 0.28f

            // Ambient radial halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accent.copy(alpha = if (isActive || isExecutingAction) 0.28f else 0.14f),
                        secondaryAccent.copy(alpha = if (isActive || isExecutingAction) 0.10f else 0.03f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = size.minDimension * 0.50f * (if (isActive || isConnecting) pulse else 1f),
                ),
                radius = size.minDimension * 0.50f,
                center = center,
            )

            // Outer harmonic bars when live / speaking / executing
            if (isActive || isConnecting || isExecutingAction) {
                val barCount = 24
                val innerBarR = coreR * 1.24f
                for (i in 0 until barCount) {
                    val angle = (i * (2f * PI / barCount)).toFloat()
                    val energy = when {
                        isSpeaking -> (0.45f + 0.55f * sin(wavePhase * 2f + i * 0.9f) * sin(wavePhase * 2f + i * 0.9f))
                        isExecutingAction -> (0.35f + 0.65f * ((sin(wavePhase * 3f + i * 0.6f) + 1f) / 2f))
                        else -> (0.18f + 0.24f * ((sin(wavePhase + i * 0.7f) + 1f) / 2f))
                    }
                    val len = (size.minDimension * 0.085f) * energy
                    val start = Offset(
                        center.x + cos(angle) * innerBarR,
                        center.y + sin(angle) * innerBarR,
                    )
                    val end = Offset(
                        center.x + cos(angle) * (innerBarR + len),
                        center.y + sin(angle) * (innerBarR + len),
                    )
                    drawLine(
                        color = (if (i % 2 == 0) accent else secondaryAccent).copy(alpha = 0.72f),
                        start = start,
                        end = end,
                        strokeWidth = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                // Dual counter-rotating orbital arcs
                drawArc(
                    color = accent.copy(alpha = 0.8f),
                    startAngle = spinOuter,
                    sweepAngle = 95f,
                    useCenter = false,
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
                )
                drawArc(
                    color = secondaryAccent.copy(alpha = 0.45f),
                    startAngle = spinInner,
                    sweepAngle = 60f,
                    useCenter = false,
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round),
                )
            } else {
                drawCircle(
                    color = accent.copy(alpha = 0.2f),
                    radius = coreR * 1.25f,
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }
        }

        Surface(
            shape = CircleShape,
            color = accent.copy(alpha = if (isActive || isExecutingAction) 0.24f else 0.14f),
            border = BorderStroke(1.5.dp, accent.copy(alpha = 0.65f)),
            modifier = Modifier.size(66.dp),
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
                    modifier = Modifier.size(30.dp),
                )
            }
        }
    }
}

/**
 * Compact 42.dp presence orb used inside the slim active-session header once transcripts exist
 * so the conversation stream receives maximum vertical space.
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
) {
    val inf = rememberInfiniteTransition(label = "live_compact_orb")
    val spin by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            tween(if (isSpeaking || isExecutingAction) 1400 else 2800, easing = LinearEasing),
            RepeatMode.Restart,
        ),
        label = "live_compact_orb_spin",
    )

    Box(
        modifier = modifier.size(42.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                color = accent.copy(alpha = if (isActive || isExecutingAction) 0.22f else 0.12f),
                radius = size.minDimension * 0.48f,
            )
            if (isActive || isExecutingAction || isSpeaking) {
                drawArc(
                    color = accent.copy(alpha = 0.85f),
                    startAngle = spin,
                    sweepAngle = 110f,
                    useCenter = false,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        Surface(
            shape = CircleShape,
            color = accent.copy(alpha = 0.2f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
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
 * Non-intrusive health banner shown when WebRTC/UDP exhibits packet loss or jitter,
 * offering a 1-tap seamless switch to WebSocket (TCP) without losing transcripts.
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

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = if (colors.isDark) 0.16f else 0.10f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.52f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .testTag("live_webrtc_quality_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.SignalWifiStatusbarConnectedNoInternet4,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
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
                )
            }
            StudioInteractiveSurface(
                onClick = onSwitchToWebSocket,
                shape = RoundedCornerShape(10.dp),
                color = accent.copy(alpha = 0.2f),
                borderColor = accent.copy(alpha = 0.6f),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("live_switch_to_websocket_banner_button"),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 12.dp),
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
    }
}

/**
 * Compact 3-chip Readiness Strip displaying status for Screen Share, Floating Overlay, and Accessibility Control.
 * Each chip meets >= 48.dp touch target and opens the corresponding setup/action directly.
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .testTag("live_readiness_strip"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ReadinessChip(
            label = if (isScreenSharing) "Layar ON" else "Layar",
            icon = Icons.Filled.ScreenShare,
            ready = isScreenSharing,
            accent = if (isScreenSharing) colors.emerald else colors.mutedForeground,
            onClick = onScreenClick,
            modifier = Modifier.weight(1f),
        )
        ReadinessChip(
            label = when {
                isOverlayVisible -> "Overlay ON"
                hasOverlayPermission -> "Overlay Siap"
                else -> "Izin Overlay"
            },
            icon = Icons.Filled.PictureInPictureAlt,
            ready = hasOverlayPermission,
            accent = if (hasOverlayPermission) colors.emerald else colors.amber,
            onClick = onOverlayClick,
            modifier = Modifier.weight(1f),
        )
        ReadinessChip(
            label = when {
                !deviceControlEnabled -> "Kontrol OFF"
                isAccessibilityActive -> "Kontrol ON"
                isAccessibilitySettingOnButUnbound -> "Re-bind"
                else -> "Izin Akses"
            },
            icon = Icons.Filled.AccessibilityNew,
            ready = deviceControlEnabled && isAccessibilityActive,
            accent = when {
                !deviceControlEnabled -> colors.mutedForeground
                isAccessibilityActive -> colors.emerald
                else -> colors.amber
            },
            onClick = onControlClick,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ReadinessChip(
    label: String,
    icon: ImageVector,
    ready: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (ready) accent.copy(alpha = 0.12f) else colors.cardElevated.copy(alpha = 0.85f),
        border = BorderStroke(
            width = 1.dp,
            color = if (ready) accent.copy(alpha = 0.45f) else colors.border.copy(alpha = 0.7f),
        ),
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(14.dp),
            )
            Box(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold,
                color = if (ready) accent else colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Animated pill that displays the live device action being performed (or last completed)
 * together with the detected foreground app package name.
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
            shape = RoundedCornerShape(50),
            color = accent.copy(alpha = if (colors.isDark) 0.18f else 0.12f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.52f)),
            modifier = Modifier
                .widthIn(max = 340.dp)
                .testTag("live_action_ticker"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.background.copy(alpha = 0.55f),
                    ) {
                        Text(
                            text = shortApp,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            color = accent,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

private data class LiveQuickCommand(
    val id: String,
    val label: String,
    val prompt: String,
    val icon: ImageVector,
)

private val QUICK_COMMANDS = listOf(
    LiveQuickCommand("observe", "Baca layar ini", "Coba baca layar sekarang dan jelaskan elemen pentingnya.", Icons.Filled.Visibility),
    LiveQuickCommand("youtube", "Buka YouTube", "Tolong buka aplikasi YouTube.", Icons.Filled.PlayArrow),
    LiveQuickCommand("battery", "Status HP", "Cek sisa baterai, jaringan, dan volume HP sekarang.", Icons.Filled.BatteryStd),
    LiveQuickCommand("flash", "Nyalakan senter", "Tolong nyalakan lampu senter HP.", Icons.Filled.FlashlightOn),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiveQuickCommandEmptyState(
    modelId: String,
    isLive: Boolean,
    supportsTextInput: Boolean = true,
    onCommandSelected: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    Column(
        modifier = Modifier
            .widthIn(max = 380.dp)
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = colors.primary.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
            modifier = Modifier.size(48.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Text(
            text = "Baca layar dulu, lalu eksekusi",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = colors.foreground,
            textAlign = TextAlign.Center,
        )
        Text(
            text = if (isLive && !supportsTextInput) {
                "Sesi $modelId aktif dalam mode suara & layar full-duplex. Bicara langsung untuk memberi perintah."
            } else {
                "Gemini Live ($modelId) kini mengindeks seluruh jendela aktif dengan nomor elemen sebelum mengetuk, mengetik, menggulir, atau mengatur sistem — lalu langsung memeriksa ulang hasilnya."
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.mutedForeground,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp,
        )

        if (!isLive || supportsTextInput) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                QUICK_COMMANDS.forEach { cmd ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.cardElevated,
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.75f)),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onCommandSelected(cmd.prompt) }
                            .testTag("live_quick_command_${cmd.id}"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = cmd.icon,
                                contentDescription = null,
                                tint = if (isLive) colors.emerald else colors.primary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = cmd.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.foreground,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LiveTranscriptBubble(entry: LiveTranscriptEntry) {
    val colors = LocalStudioColors.current
    when (entry.role) {
        "system" -> {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.secondary.copy(alpha = 0.55f),
                    border = BorderStroke(0.75.dp, colors.border.copy(alpha = 0.55f)),
                ) {
                    Text(
                        text = entry.text,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.mutedForeground,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
        }
        "action" -> {
            val isFailure = entry.text.startsWith("Gagal", ignoreCase = true)
            val accent = if (isFailure) colors.destructive else colors.violet
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = accent.copy(alpha = if (colors.isDark) 0.14f else 0.09f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
                    modifier = Modifier.widthIn(max = 310.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(accent.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Bolt,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = "AKSI",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.7.sp,
                                color = accent,
                            )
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
        "user" -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "KAMU",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.sp,
                    letterSpacing = 0.6.sp,
                    color = colors.primary.copy(alpha = 0.8f),
                    modifier = Modifier.padding(end = 6.dp),
                )
                Surface(
                    shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                    color = colors.primary.copy(alpha = if (colors.isDark) 0.20f else 0.13f),
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.4f)),
                    modifier = Modifier.widthIn(max = 300.dp),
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
                Text(
                    text = "GEMINI",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.sp,
                    letterSpacing = 0.6.sp,
                    color = colors.emerald.copy(alpha = 0.88f),
                    modifier = Modifier.padding(start = 6.dp),
                )
                Surface(
                    shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
                    modifier = Modifier.widthIn(max = 320.dp),
                ) {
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
