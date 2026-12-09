package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.launch

@Composable
fun StudioPremiumLaunchSplash(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val logoScale = remember { Animatable(0.76f) }
    val logoAlpha = remember { Animatable(0f) }
    val textAlpha = remember { Animatable(0f) }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(visible) {
        if (visible) {
            launch {
                logoAlpha.animateTo(1f, animationSpec = tween(260, easing = FastOutSlowInEasing))
            }
            launch {
                logoScale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.68f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
            launch {
                textAlpha.animateTo(1f, animationSpec = tween(360, delayMillis = 120, easing = FastOutSlowInEasing))
            }
            launch {
                progress.animateTo(1f, animationSpec = tween(840, delayMillis = 80, easing = FastOutSlowInEasing))
            }
        }
    }

    val infinite = rememberInfiniteTransition(label = "splash_ambient")
    val orbitAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "splash_orbit",
    )
    val auraPulse by infinite.animateFloat(
        initialValue = 0.78f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "splash_aura",
    )

    AnimatedVisibility(
        visible = visible,
        exit = fadeOut(animationSpec = tween(380, easing = FastOutSlowInEasing)) +
            scaleOut(targetScale = 1.04f, animationSpec = tween(380, easing = FastOutSlowInEasing)),
        modifier = modifier.testTag("studio_launch_splash"),
    ) {
        val obsidianBg = Color(0xFF07080B)
        val cyanGlow = colors.primary
        val emeraldGlow = colors.emerald
        val violetGlow = colors.violet

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(obsidianBg)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Layered ambient radial aura + orbital telemetry rings
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width * 0.5f
                val cy = size.height * 0.44f

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            cyanGlow.copy(alpha = 0.22f * auraPulse),
                            cyanGlow.copy(alpha = 0.06f),
                            Color.Transparent,
                        ),
                        center = Offset(cx, cy),
                        radius = size.minDimension * 0.62f,
                    ),
                    radius = size.minDimension * 0.62f,
                    center = Offset(cx, cy),
                )

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            violetGlow.copy(alpha = 0.14f * auraPulse),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.82f, size.height * 0.22f),
                        radius = size.minDimension * 0.48f,
                    ),
                    radius = size.minDimension * 0.48f,
                    center = Offset(size.width * 0.82f, size.height * 0.22f),
                )

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            emeraldGlow.copy(alpha = 0.11f * auraPulse),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.22f, size.height * 0.78f),
                        radius = size.minDimension * 0.45f,
                    ),
                    radius = size.minDimension * 0.45f,
                    center = Offset(size.width * 0.22f, size.height * 0.78f),
                )

                // Subtle static outer horizon circle
                val outerRadius = 112.dp.toPx()
                drawCircle(
                    color = Color.White.copy(alpha = 0.05f),
                    radius = outerRadius,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.dp.toPx()),
                )

                // Slowly rotating gradient sweep arc
                val innerRadius = 64.dp.toPx()
                rotate(degrees = orbitAngle, pivot = Offset(cx, cy)) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(
                                Color.Transparent,
                                cyanGlow.copy(alpha = 0.55f),
                                emeraldGlow.copy(alpha = 0.75f),
                                Color.Transparent,
                            ),
                            center = Offset(cx, cy),
                        ),
                        startAngle = 0f,
                        sweepAngle = 210f,
                        useCenter = false,
                        topLeft = Offset(cx - innerRadius, cy - innerRadius),
                        size = androidx.compose.ui.geometry.Size(innerRadius * 2f, innerRadius * 2f),
                        style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }

            // Center emblem + editorial typography lockup
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(bottom = 42.dp, start = 24.dp, end = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(104.dp)
                        .scale(logoScale.value)
                        .alpha(logoAlpha.value),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = Color(0xFF0E131F),
                        border = BorderStroke(
                            1.2.dp,
                            Brush.linearGradient(
                                listOf(
                                    cyanGlow.copy(alpha = 0.55f),
                                    emeraldGlow.copy(alpha = 0.35f),
                                    violetGlow.copy(alpha = 0.45f),
                                ),
                            ),
                        ),
                        shadowElevation = 18.dp,
                        modifier = Modifier.size(84.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            AdamStudioBrandMark(
                                size = 60.dp,
                                cornerRadius = 18.dp,
                                showGlow = true,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(26.dp))

                Column(
                    modifier = Modifier.alpha(textAlpha.value),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "ADAM STUDIO",
                        style = TextStyle(
                            fontSize = 23.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 4.5.sp,
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    Color(0xFFF8FAFC),
                                    cyanGlow,
                                    emeraldGlow,
                                ),
                            ),
                        ),
                    )

                    Text(
                        text = "AI WORKSPACE  •  EMERGENT IDE",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 2.sp,
                        color = Color(0xFF94A3B8),
                    )

                    Spacer(Modifier.height(14.dp))

                    // Sleek progress indicator bar
                    Box(
                        modifier = Modifier
                            .width(164.dp)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress.value.coerceIn(0.05f, 1f))
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(violetGlow, cyanGlow, emeraldGlow),
                                    ),
                                ),
                        )
                    }
                }
            }

            // Bottom status pill
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 28.dp)
                    .alpha(textAlpha.value),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = emeraldGlow,
                    modifier = Modifier.size(6.dp),
                ) {}
                Text(
                    text = "NEURAL ENGINE INITIALIZED",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.5.sp,
                    letterSpacing = 1.4.sp,
                    color = Color(0xFF7D899E),
                )
            }
        }
    }
}
