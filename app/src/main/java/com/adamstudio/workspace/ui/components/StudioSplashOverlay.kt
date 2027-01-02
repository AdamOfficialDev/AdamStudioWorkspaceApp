package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.PlusJakartaFontFamily
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@Composable
fun StudioPremiumLaunchSplash(
    visible: Boolean,
    modifier: Modifier = Modifier,
    onSkip: (() -> Unit)? = null,
) {
    val colors = LocalStudioColors.current

    // Start close to system splash icon scale/alpha so handoff feels seamless (no black blink)
    val crestScale = remember { Animatable(0.92f) }
    val crestAlpha = remember { Animatable(0.88f) }
    val vectorDraw = remember { Animatable(0f) }
    val starReveal = remember { Animatable(0f) }
    val titleReveal = remember { Animatable(0f) }
    val bootProgress = remember { Animatable(0f) }

    LaunchedEffect(visible) {
        if (visible) {
            launch {
                crestAlpha.animateTo(1f, animationSpec = tween(220, easing = FastOutSlowInEasing))
            }
            launch {
                crestScale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.72f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
            launch {
                vectorDraw.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 680, easing = FastOutSlowInEasing),
                )
            }
            launch {
                starReveal.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.62f,
                        stiffness = Spring.StiffnessLow,
                    ),
                )
            }
            launch {
                titleReveal.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 480, delayMillis = 160, easing = FastOutSlowInEasing),
                )
            }
            launch {
                bootProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 1260, delayMillis = 80, easing = FastOutSlowInEasing),
                )
            }
        }
    }

    val phaseIndex by remember {
        derivedStateOf {
            when {
                bootProgress.value < 0.36f -> 0
                bootProgress.value < 0.76f -> 1
                else -> 2
            }
        }
    }
    val phaseLabel = when (phaseIndex) {
        0 -> "01  CORE ENGINE"
        1 -> "02  AST & WORKSPACE"
        else -> "03  STUDIO READY"
    }

    AnimatedVisibility(
        visible = visible,
        exit = fadeOut(animationSpec = tween(360, easing = FastOutSlowInEasing)) +
            scaleOut(targetScale = 1.035f, animationSpec = tween(360, easing = FastOutSlowInEasing)),
        modifier = modifier
            .testTag("studio_launch_splash")
            .semantics { contentDescription = "Adam Studio launch screen" },
    ) {
        val infinite = rememberInfiniteTransition(label = "splash_ambient_motion")
        val orbitAngle by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 10_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "splash_orbit_angle",
        )
        val counterOrbitAngle by infinite.animateFloat(
            initialValue = 360f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 15_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "splash_counter_orbit",
        )
        val sheenPulse by infinite.animateFloat(
            initialValue = 0.76f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "splash_sheen_pulse",
        )

        val obsidianCanvas = Color(0xFF06080E)
        val crestSurface = Color(0xFF0B101B)
        val primaryAccent = colors.primary
        val emeraldAccent = colors.emerald

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(obsidianCanvas)
                .then(
                    if (onSkip != null) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onSkip,
                        )
                    } else {
                        Modifier
                    },
                )
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Architectural blueprint dot-matrix & top spotlight atmosphere
            Canvas(modifier = Modifier.fillMaxSize()) {
                val centerX = size.width * 0.5f
                val focalY = size.height * 0.44f
                val maxDist = size.minDimension * 0.68f

                // Top-down vertical studio light cone
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            primaryAccent.copy(alpha = 0.09f * sheenPulse),
                            primaryAccent.copy(alpha = 0.025f),
                            Color.Transparent,
                        ),
                        startY = 0f,
                        endY = size.height * 0.65f,
                    ),
                )

                // Soft central radial aura aligned with focal emblem
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            primaryAccent.copy(alpha = 0.16f * sheenPulse),
                            emeraldAccent.copy(alpha = 0.05f * sheenPulse),
                            Color.Transparent,
                        ),
                        center = Offset(centerX, focalY),
                        radius = size.minDimension * 0.56f,
                    ),
                    radius = size.minDimension * 0.56f,
                    center = Offset(centerX, focalY),
                )

                // Precision architectural micro-dot grid with radial falloff
                val stepPx = 22.dp.toPx()
                val cols = (size.width / stepPx).toInt()
                val rows = (size.height / stepPx).toInt()
                val offsetX = (size.width - cols * stepPx) * 0.5f
                val offsetY = (size.height - rows * stepPx) * 0.5f
                val dotRadius = 0.9.dp.toPx()

                for (r in 0..rows) {
                    val y = offsetY + r * stepPx
                    for (c in 0..cols) {
                        val x = offsetX + c * stepPx
                        val dist = hypot(x - centerX, y - focalY)
                        if (dist < maxDist) {
                            val falloff = 1f - (dist / maxDist)
                            val dotAlpha = (falloff * falloff) * 0.19f
                            if (dotAlpha > 0.012f) {
                                drawCircle(
                                    color = Color(0xFF94A3B8).copy(alpha = dotAlpha),
                                    radius = dotRadius,
                                    center = Offset(x, y),
                                )
                            }
                        }
                    }
                }

                // Minimal architectural corner registration brackets
                val inset = 22.dp.toPx()
                val bracketLen = 12.dp.toPx()
                val strokePx = 1.dp.toPx()
                val bracketColor = Color.White.copy(alpha = 0.14f)

                // Top-left
                drawLine(bracketColor, Offset(inset, inset), Offset(inset + bracketLen, inset), strokePx)
                drawLine(bracketColor, Offset(inset, inset), Offset(inset, inset + bracketLen), strokePx)
                // Top-right
                drawLine(bracketColor, Offset(size.width - inset, inset), Offset(size.width - inset - bracketLen, inset), strokePx)
                drawLine(bracketColor, Offset(size.width - inset, inset), Offset(size.width - inset, inset + bracketLen), strokePx)
                // Bottom-left
                drawLine(bracketColor, Offset(inset, size.height - inset), Offset(inset + bracketLen, size.height - inset), strokePx)
                drawLine(bracketColor, Offset(inset, size.height - inset), Offset(inset, size.height - inset - bracketLen), strokePx)
                // Bottom-right
                drawLine(bracketColor, Offset(size.width - inset, size.height - inset), Offset(size.width - inset - bracketLen, size.height - inset), strokePx)
                drawLine(bracketColor, Offset(size.width - inset, size.height - inset), Offset(size.width - inset, size.height - inset - bracketLen), strokePx)
            }

            // Minimal top studio header strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 34.dp, vertical = 28.dp)
                    .alpha(titleReveal.value * 0.85f),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "ADAM // IDE",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.8.sp,
                    color = Color(0xFF64748B),
                )
                Text(
                    text = "EMERGENT E1",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.8.sp,
                    color = primaryAccent.copy(alpha = 0.78f),
                )
            }

            // Centerpiece: Concentric Precision Dial + Sculpted Vector Crest + Editorial Typography
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Dedicated concentric stage so dial rings & crest always share exact center
                Box(
                    modifier = Modifier
                        .size(196.dp)
                        .scale(crestScale.value)
                        .alpha(crestAlpha.value),
                    contentAlignment = Alignment.Center,
                ) {
                    // Concentric precision rings, degree ticks & orbital micro-node
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val outerR = 90.dp.toPx()
                        val midR = 70.dp.toPx()

                        // Outer architectural dial ring
                        drawCircle(
                            color = Color.White.copy(alpha = 0.06f),
                            radius = outerR,
                            center = Offset(cx, cy),
                            style = Stroke(width = 1.dp.toPx()),
                        )

                        // Progress trace arc along outer dial
                        val traceSweep = 360f * bootProgress.value
                        if (traceSweep > 1f) {
                            drawArc(
                                brush = Brush.sweepGradient(
                                    colors = listOf(
                                        primaryAccent.copy(alpha = 0.15f),
                                        primaryAccent.copy(alpha = 0.65f),
                                        emeraldAccent.copy(alpha = 0.85f),
                                        primaryAccent.copy(alpha = 0.15f),
                                    ),
                                    center = Offset(cx, cy),
                                ),
                                startAngle = -90f,
                                sweepAngle = traceSweep,
                                useCenter = false,
                                topLeft = Offset(cx - outerR, cy - outerR),
                                size = Size(outerR * 2f, outerR * 2f),
                                style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }

                        // Compass crosshairs & 12 precision dial ticks
                        for (i in 0 until 12) {
                            val angleRad = (i * 30.0) * PI / 180.0
                            val isCardinal = i % 3 == 0
                            val innerTick = outerR - if (isCardinal) 7.dp.toPx() else 3.5.dp.toPx()
                            val outerTick = outerR + if (isCardinal) 3.dp.toPx() else 0f
                            drawLine(
                                color = if (isCardinal) primaryAccent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.12f),
                                start = Offset(
                                    x = cx + (cos(angleRad) * innerTick).toFloat(),
                                    y = cy + (sin(angleRad) * innerTick).toFloat(),
                                ),
                                end = Offset(
                                    x = cx + (cos(angleRad) * outerTick).toFloat(),
                                    y = cy + (sin(angleRad) * outerTick).toFloat(),
                                ),
                                strokeWidth = if (isCardinal) 1.3.dp.toPx() else 0.8.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }

                        // Counter-rotating inner subtle dashed guide
                        rotate(degrees = counterOrbitAngle, pivot = Offset(cx, cy)) {
                            drawArc(
                                color = Color.White.copy(alpha = 0.09f),
                                startAngle = 20f,
                                sweepAngle = 110f,
                                useCenter = false,
                                topLeft = Offset(cx - midR, cy - midR),
                                size = Size(midR * 2f, midR * 2f),
                                style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round),
                            )
                            drawArc(
                                color = Color.White.copy(alpha = 0.09f),
                                startAngle = 200f,
                                sweepAngle = 110f,
                                useCenter = false,
                                topLeft = Offset(cx - midR, cy - midR),
                                size = Size(midR * 2f, midR * 2f),
                                style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }

                        // Smooth orbital beacon node
                        val nodeRad = (orbitAngle - 90f) * PI / 180.0
                        val nodePos = Offset(
                            x = cx + (cos(nodeRad) * midR).toFloat(),
                            y = cy + (sin(nodeRad) * midR).toFloat(),
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(emeraldAccent.copy(alpha = 0.65f), Color.Transparent),
                                center = nodePos,
                                radius = 9.dp.toPx(),
                            ),
                            radius = 9.dp.toPx(),
                            center = nodePos,
                        )
                        drawCircle(
                            color = Color.White,
                            radius = 2.2.dp.toPx(),
                            center = nodePos,
                        )
                    }

                    // Single unified glassmorphic squircle crest + animated vector A✦ monogram
                    Canvas(modifier = Modifier.size(92.dp)) {
                        val w = size.width
                        val h = size.height
                        val corner = CornerRadius(26.dp.toPx(), 26.dp.toPx())

                        // Soft outer drop aura behind crest
                        drawRoundRect(
                            brush = Brush.radialGradient(
                                colors = listOf(primaryAccent.copy(alpha = 0.24f), Color.Transparent),
                                center = Offset(w * 0.5f, h * 0.5f),
                                radius = w * 0.72f,
                            ),
                            cornerRadius = corner,
                        )

                        // Deep obsidian glass body
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                colors = listOf(Color(0xFF121A2C), crestSurface, Color(0xFF070A12)),
                                start = Offset(0f, 0f),
                                end = Offset(w, h),
                            ),
                            cornerRadius = corner,
                        )

                        // Specular top-edge hairline bevel
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.34f),
                                    primaryAccent.copy(alpha = 0.50f),
                                    emeraldAccent.copy(alpha = 0.22f),
                                    Color.White.copy(alpha = 0.06f),
                                ),
                                start = Offset(0f, 0f),
                                end = Offset(w, h),
                            ),
                            cornerRadius = corner,
                            style = Stroke(width = 1.25.dp.toPx()),
                        )

                        // Subtle inner specular sheen crescent at top
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.White.copy(alpha = 0.07f), Color.Transparent),
                                startY = 0f,
                                endY = h * 0.45f,
                            ),
                            topLeft = Offset(1.5.dp.toPx(), 1.5.dp.toPx()),
                            size = Size(w - 3.dp.toPx(), h * 0.5f),
                            cornerRadius = CornerRadius(24.dp.toPx(), 24.dp.toPx()),
                        )

                        // Progressive stroke-drawn architectural 'A' monogram
                        val glyphBrush = Brush.linearGradient(
                            colors = listOf(Color(0xFFF8FAFC), primaryAccent, emeraldAccent),
                            start = Offset(w * 0.2f, h * 0.2f),
                            end = Offset(w * 0.8f, h * 0.8f),
                        )
                        val strokeWidth = w * 0.078f

                        val leftLeg = Path().apply {
                            moveTo(w * 0.44f, h * 0.27f)
                            lineTo(w * 0.26f, h * 0.73f)
                        }
                        val rightLeg = Path().apply {
                            moveTo(w * 0.44f, h * 0.27f)
                            lineTo(w * 0.62f, h * 0.73f)
                        }
                        val crossBar = Path().apply {
                            moveTo(w * 0.32f, h * 0.58f)
                            lineTo(w * 0.56f, h * 0.58f)
                        }

                        val pm = PathMeasure()
                        val partial = Path()
                        val legProg = (vectorDraw.value / 0.72f).coerceIn(0f, 1f)
                        val barProg = ((vectorDraw.value - 0.35f) / 0.65f).coerceIn(0f, 1f)

                        listOf(leftLeg, rightLeg).forEach { seg ->
                            pm.setPath(seg, false)
                            partial.reset()
                            pm.getSegment(0f, pm.length * legProg, partial, true)
                            drawPath(
                                path = partial,
                                brush = glyphBrush,
                                style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }

                        if (barProg > 0f) {
                            pm.setPath(crossBar, false)
                            partial.reset()
                            pm.getSegment(0f, pm.length * barProg, partial, true)
                            drawPath(
                                path = partial,
                                brush = glyphBrush,
                                style = Stroke(width = strokeWidth * 0.9f, cap = StrokeCap.Round),
                            )
                        }

                        // Animated 4-point neural star at top-right apex
                        val starScale = starReveal.value.coerceIn(0f, 1.15f)
                        if (starScale > 0.02f) {
                            val sx = w * 0.72f
                            val sy = h * 0.30f
                            val rOuter = w * 0.115f * starScale
                            val rInner = w * 0.036f * starScale
                            val starPath = Path().apply {
                                moveTo(sx, sy - rOuter)
                                lineTo(sx + rInner, sy - rInner)
                                lineTo(sx + rOuter, sy)
                                lineTo(sx + rInner, sy + rInner)
                                lineTo(sx, sy + rOuter)
                                lineTo(sx - rInner, sy + rInner)
                                lineTo(sx - rOuter, sy)
                                lineTo(sx - rInner, sy - rInner)
                                close()
                            }
                            rotate(degrees = (1f - starScale) * -45f, pivot = Offset(sx, sy)) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(emeraldAccent.copy(alpha = 0.45f * starScale), Color.Transparent),
                                        center = Offset(sx, sy),
                                        radius = rOuter * 1.9f,
                                    ),
                                    radius = rOuter * 1.9f,
                                    center = Offset(sx, sy),
                                )
                                drawPath(
                                    path = starPath,
                                    brush = Brush.linearGradient(
                                        colors = listOf(Color.White, emeraldAccent),
                                        start = Offset(sx - rOuter, sy - rOuter),
                                        end = Offset(sx + rOuter, sy + rOuter),
                                    ),
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Editorial wordmark + precision pill badge
                val slideUpOffset = (1f - titleReveal.value) * 14f
                Column(
                    modifier = Modifier
                        .offset(y = slideUpOffset.dp)
                        .alpha(titleReveal.value),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Adam Studio",
                        fontFamily = PlusJakartaFontFamily,
                        style = TextStyle(
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.5).sp,
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color(0xFFFFFFFF),
                                    Color(0xFFCBD5E1),
                                ),
                            ),
                        ),
                    )

                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFF0E1422))
                            .border(
                                width = 1.dp,
                                brush = Brush.horizontalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.14f),
                                        primaryAccent.copy(alpha = 0.32f),
                                        Color.White.copy(alpha = 0.08f),
                                    ),
                                ),
                                shape = CircleShape,
                            )
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(emeraldAccent.copy(alpha = sheenPulse)),
                        )
                        Text(
                            text = "AGENTIC WORKSPACE  ·  SANDBOX",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.4.sp,
                            color = Color(0xFF94A3B8),
                        )
                    }
                }
            }

            // Bottom synchronized boot phase readout & precision progress hairline
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 34.dp, start = 32.dp, end = 32.dp)
                    .alpha(titleReveal.value),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AnimatedContent(
                    targetState = phaseLabel,
                    transitionSpec = {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                    },
                    label = "splash_boot_phase",
                ) { label ->
                    Text(
                        text = label,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.8.sp,
                        color = if (label.contains("READY")) emeraldAccent else Color(0xFF7D8AA1),
                    )
                }

                Box(
                    modifier = Modifier
                        .width(184.dp)
                        .height(2.5.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.07f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(bootProgress.value.coerceIn(0.04f, 1f))
                            .height(2.5.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        primaryAccent.copy(alpha = 0.55f),
                                        primaryAccent,
                                        emeraldAccent,
                                    ),
                                ),
                            ),
                    )
                }
            }
        }
    }
}
