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
import androidx.compose.ui.draw.drawWithCache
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
import androidx.compose.ui.graphics.drawscope.clipPath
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
import kotlin.math.roundToInt
import kotlin.math.sin

private val APERTURE_SEGMENT_ANGLES = floatArrayOf(14f, 134f, 254f)

/**
 * Architectural precision launch overlay matching the `#06080E` system splash backdrop
 * for a seamless cold-start handoff with GPU-cached vector/dot geometry.
 */
@Composable
fun StudioPremiumLaunchSplash(
    visible: Boolean,
    modifier: Modifier = Modifier,
    onSkip: (() -> Unit)? = null,
) {
    val colors = LocalStudioColors.current

    val crestScale = remember { Animatable(0.90f) }
    val crestAlpha = remember { Animatable(0.88f) }
    val haloExpand = remember { Animatable(0f) }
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
                        dampingRatio = 0.70f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
            launch {
                haloExpand.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 920, easing = FastOutSlowInEasing),
                )
            }
            launch {
                vectorDraw.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 660, easing = FastOutSlowInEasing),
                )
            }
            launch {
                starReveal.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.58f,
                        stiffness = Spring.StiffnessLow,
                    ),
                )
            }
            launch {
                titleReveal.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 480, delayMillis = 150, easing = FastOutSlowInEasing),
                )
            }
            launch {
                bootProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 1240, delayMillis = 70, easing = FastOutSlowInEasing),
                )
            }
        }
    }

    val phaseIndex by remember {
        derivedStateOf {
            when {
                bootProgress.value < 0.36f -> 0
                bootProgress.value < 0.78f -> 1
                else -> 2
            }
        }
    }
    val progressPercent by remember {
        derivedStateOf { (bootProgress.value * 100f).roundToInt().coerceIn(0, 100) }
    }
    val phaseLabel = when (phaseIndex) {
        0 -> "INISIALISASI ENGINE"
        1 -> "MEMUAT WORKSPACE & AST"
        else -> "STUDIO SIAP"
    }

    AnimatedVisibility(
        visible = visible,
        exit = fadeOut(animationSpec = tween(340, easing = FastOutSlowInEasing)) +
            scaleOut(targetScale = 1.04f, animationSpec = tween(340, easing = FastOutSlowInEasing)),
        modifier = modifier
            .testTag("studio_launch_splash")
            .semantics { contentDescription = "Adam Studio launch screen" },
    ) {
        val infinite = rememberInfiniteTransition(label = "splash_ambient_motion")
        val orbitAngle by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 9_500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "splash_orbit_angle",
        )
        val counterOrbitAngle by infinite.animateFloat(
            initialValue = 360f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 14_500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "splash_counter_orbit",
        )
        val sheenSweep by infinite.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "splash_crest_sheen",
        )
        val ambientPulse by infinite.animateFloat(
            initialValue = 0.72f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_100, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "splash_ambient_pulse",
        )

        // Intentionally matches Theme.AdamStudio.Splash windowBackground (#06080E) for zero-flash handoff
        val obsidianBackdrop = Color(0xFF06080E)
        val crestDarkTop = Color(0xFF151E33)
        val crestDarkMid = Color(0xFF0B101C)
        val crestDarkBot = Color(0xFF060911)
        val primaryAccent = colors.primary
        val emeraldAccent = colors.emerald
        val violetAccent = colors.violet

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(obsidianBackdrop)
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
                .drawWithCache {
                    val cx = size.width * 0.5f
                    val focalY = size.height * 0.43f
                    val maxDist = size.minDimension * 0.72f
                    val stepPx = 22.dp.toPx()
                    val cols = (size.width / stepPx).toInt()
                    val rows = (size.height / stepPx).toInt()
                    val offsetX = (size.width - cols * stepPx) * 0.5f
                    val offsetY = (size.height - rows * stepPx) * 0.5f

                    val dotPositions = ArrayList<Offset>()
                    val dotAlphas = ArrayList<Float>()
                    for (r in 0..rows) {
                        val y = offsetY + r * stepPx
                        for (c in 0..cols) {
                            val x = offsetX + c * stepPx
                            val dist = hypot(x - cx, y - focalY)
                            if (dist < maxDist) {
                                val falloff = 1f - (dist / maxDist)
                                val alpha = (falloff * falloff) * 0.22f
                                if (alpha > 0.015f) {
                                    dotPositions.add(Offset(x, y))
                                    dotAlphas.add(alpha)
                                }
                            }
                        }
                    }

                    val dotRadius = 0.9.dp.toPx()
                    val inset = 20.dp.toPx()
                    val bracketLen = 14.dp.toPx()
                    val strokePx = 1.dp.toPx()
                    val horizonColor = primaryAccent.copy(alpha = 0.06f)

                    onDrawBehind {
                        // Top volumetric studio light cone
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    primaryAccent.copy(alpha = 0.11f * ambientPulse),
                                    violetAccent.copy(alpha = 0.04f * ambientPulse),
                                    Color.Transparent,
                                ),
                                startY = 0f,
                                endY = size.height * 0.62f,
                            ),
                        )

                        // Central focal bloom behind emblem
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    primaryAccent.copy(alpha = 0.20f * ambientPulse),
                                    emeraldAccent.copy(alpha = 0.06f * ambientPulse),
                                    Color.Transparent,
                                ),
                                center = Offset(cx, focalY),
                                radius = size.minDimension * 0.58f,
                            ),
                            radius = size.minDimension * 0.58f,
                            center = Offset(cx, focalY),
                        )

                        // Subtle counter-bloom lower-right for cinematic depth
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    emeraldAccent.copy(alpha = 0.08f * ambientPulse),
                                    Color.Transparent,
                                ),
                                center = Offset(size.width * 0.85f, size.height * 0.82f),
                                radius = size.minDimension * 0.48f,
                            ),
                            radius = size.minDimension * 0.48f,
                            center = Offset(size.width * 0.85f, size.height * 0.82f),
                        )

                        // Architectural crosshair guides extending subtly from center
                        drawLine(
                            brush = Brush.horizontalGradient(
                                listOf(Color.Transparent, horizonColor, Color.Transparent),
                            ),
                            start = Offset(0f, focalY),
                            end = Offset(size.width, focalY),
                            strokeWidth = strokePx,
                        )
                        drawLine(
                            brush = Brush.verticalGradient(
                                listOf(Color.Transparent, horizonColor, Color.Transparent),
                            ),
                            start = Offset(cx, 0f),
                            end = Offset(cx, size.height * 0.86f),
                            strokeWidth = strokePx,
                        )

                        // Cached radial dot matrix
                        val dotColorBase = Color(0xFF9FB2CC)
                        for (i in dotPositions.indices) {
                            drawCircle(
                                color = dotColorBase.copy(alpha = dotAlphas[i]),
                                radius = dotRadius,
                                center = dotPositions[i],
                            )
                        }

                        // Corner registration brackets
                        val bracketColor = Color.White.copy(alpha = 0.16f)
                        val w = size.width
                        val h = size.height
                        drawLine(bracketColor, Offset(inset, inset), Offset(inset + bracketLen, inset), strokePx)
                        drawLine(bracketColor, Offset(inset, inset), Offset(inset, inset + bracketLen), strokePx)
                        drawLine(bracketColor, Offset(w - inset, inset), Offset(w - inset - bracketLen, inset), strokePx)
                        drawLine(bracketColor, Offset(w - inset, inset), Offset(w - inset, inset + bracketLen), strokePx)
                        drawLine(bracketColor, Offset(inset, h - inset), Offset(inset + bracketLen, h - inset), strokePx)
                        drawLine(bracketColor, Offset(inset, h - inset), Offset(inset, h - inset - bracketLen), strokePx)
                        drawLine(bracketColor, Offset(w - inset, h - inset), Offset(w - inset - bracketLen, h - inset), strokePx)
                        drawLine(bracketColor, Offset(w - inset, h - inset), Offset(w - inset, h - inset - bracketLen), strokePx)
                    }
                }
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Minimal top studio metadata rail
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 32.dp, vertical = 28.dp)
                    .alpha(titleReveal.value * 0.88f),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(primaryAccent.copy(alpha = ambientPulse)),
                    )
                    Text(
                        text = "ADAM // IDE",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.9.sp,
                        color = Color(0xFF7D8EA6),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(primaryAccent.copy(alpha = 0.10f))
                        .border(0.75.dp, primaryAccent.copy(alpha = 0.28f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 7.dp, vertical = 2.5.dp),
                ) {
                    Text(
                        text = "AGENTIC E1",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.4.sp,
                        color = primaryAccent.copy(alpha = 0.92f),
                    )
                }
            }

            // Centerpiece: Precision Aperture Dial + Glassmorphic Crest + Editorial Wordmark
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(216.dp)
                        .scale(crestScale.value)
                        .alpha(crestAlpha.value),
                    contentAlignment = Alignment.Center,
                ) {
                    // Expanding aperture rings & calibrated ticks
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val outerR = 96.dp.toPx()
                        val midR = 76.dp.toPx()
                        val innerR = 60.dp.toPx()

                        // One-shot outward shockwave ripple on cold start
                        if (haloExpand.value in 0.01f..0.99f) {
                            val rippleR = innerR + (outerR + 22.dp.toPx() - innerR) * haloExpand.value
                            val rippleAlpha = (1f - haloExpand.value) * 0.34f
                            drawCircle(
                                color = primaryAccent.copy(alpha = rippleAlpha),
                                radius = rippleR,
                                center = Offset(cx, cy),
                                style = Stroke(width = 1.25.dp.toPx()),
                            )
                        }

                        // Subtle recessed outer track
                        drawCircle(
                            color = Color.White.copy(alpha = 0.06f),
                            radius = outerR,
                            center = Offset(cx, cy),
                            style = Stroke(width = 1.dp.toPx()),
                        )

                        // Progress arc along outer precision dial
                        val traceSweep = 360f * bootProgress.value
                        if (traceSweep > 1f) {
                            drawArc(
                                brush = Brush.sweepGradient(
                                    colors = listOf(
                                        primaryAccent.copy(alpha = 0.16f),
                                        primaryAccent.copy(alpha = 0.72f),
                                        emeraldAccent.copy(alpha = 0.94f),
                                        primaryAccent.copy(alpha = 0.16f),
                                    ),
                                    center = Offset(cx, cy),
                                ),
                                startAngle = -90f,
                                sweepAngle = traceSweep,
                                useCenter = false,
                                topLeft = Offset(cx - outerR, cy - outerR),
                                size = Size(outerR * 2f, outerR * 2f),
                                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
                            )

                            // Luminous leading spark at arc tip
                            val tipRad = (traceSweep - 90f) * PI / 180.0
                            val tipPos = Offset(
                                x = cx + (cos(tipRad) * outerR).toFloat(),
                                y = cy + (sin(tipRad) * outerR).toFloat(),
                            )
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(emeraldAccent.copy(alpha = 0.85f), Color.Transparent),
                                    center = tipPos,
                                    radius = 8.dp.toPx(),
                                ),
                                radius = 8.dp.toPx(),
                                center = tipPos,
                            )
                            drawCircle(
                                color = Color.White,
                                radius = 2.dp.toPx(),
                                center = tipPos,
                            )
                        }

                        // 24 precision degree ticks (4 bold cardinal)
                        for (i in 0 until 24) {
                            val angleRad = (i * 15.0) * PI / 180.0
                            val isCardinal = i % 6 == 0
                            val isMajor = i % 2 == 0
                            val innerTick = outerR - when {
                                isCardinal -> 8.dp.toPx()
                                isMajor -> 4.5.dp.toPx()
                                else -> 2.5.dp.toPx()
                            }
                            val outerTick = outerR + if (isCardinal) 3.5.dp.toPx() else 0f
                            drawLine(
                                color = when {
                                    isCardinal -> primaryAccent.copy(alpha = 0.58f)
                                    isMajor -> Color.White.copy(alpha = 0.16f)
                                    else -> Color.White.copy(alpha = 0.07f)
                                },
                                start = Offset(
                                    x = cx + (cos(angleRad) * innerTick).toFloat(),
                                    y = cy + (sin(angleRad) * innerTick).toFloat(),
                                ),
                                end = Offset(
                                    x = cx + (cos(angleRad) * outerTick).toFloat(),
                                    y = cy + (sin(angleRad) * outerTick).toFloat(),
                                ),
                                strokeWidth = if (isCardinal) 1.4.dp.toPx() else 0.8.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }

                        // Counter-rotating segmented aperture arcs
                        rotate(degrees = counterOrbitAngle, pivot = Offset(cx, cy)) {
                            APERTURE_SEGMENT_ANGLES.forEach { start ->
                                drawArc(
                                    color = Color.White.copy(alpha = 0.12f),
                                    startAngle = start,
                                    sweepAngle = 72f,
                                    useCenter = false,
                                    topLeft = Offset(cx - midR, cy - midR),
                                    size = Size(midR * 2f, midR * 2f),
                                    style = Stroke(width = 1.1.dp.toPx(), cap = StrokeCap.Round),
                                )
                            }
                        }

                        // Dual opposing orbital nodes on middle ring
                        val nodeRad1 = (orbitAngle - 90f) * PI / 180.0
                        val nodePos1 = Offset(
                            x = cx + (cos(nodeRad1) * midR).toFloat(),
                            y = cy + (sin(nodeRad1) * midR).toFloat(),
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(emeraldAccent.copy(alpha = 0.72f), Color.Transparent),
                                center = nodePos1,
                                radius = 9.dp.toPx(),
                            ),
                            radius = 9.dp.toPx(),
                            center = nodePos1,
                        )
                        drawCircle(color = Color.White, radius = 2.1.dp.toPx(), center = nodePos1)

                        val nodeRad2 = (orbitAngle + 90f) * PI / 180.0
                        val nodePos2 = Offset(
                            x = cx + (cos(nodeRad2) * midR).toFloat(),
                            y = cy + (sin(nodeRad2) * midR).toFloat(),
                        )
                        drawCircle(
                            color = primaryAccent.copy(alpha = 0.75f),
                            radius = 2.2.dp.toPx(),
                            center = nodePos2,
                        )
                    }

                    // Sculpted Obsidian Glass Squircle Crest with cached monogram geometry & gliding specular sheen
                    Box(
                        modifier = Modifier
                            .size(98.dp)
                            .drawWithCache {
                                val w = size.width
                                val h = size.height
                                val cornerR = 28.dp.toPx()
                                val corner = CornerRadius(cornerR, cornerR)
                                val crestClip = Path().apply {
                                    addRoundRect(
                                        androidx.compose.ui.geometry.RoundRect(
                                            left = 0f,
                                            top = 0f,
                                            right = w,
                                            bottom = h,
                                            cornerRadius = corner,
                                        ),
                                    )
                                }
                                val leftLeg = Path().apply {
                                    moveTo(w * 0.44f, h * 0.26f)
                                    lineTo(w * 0.25f, h * 0.74f)
                                }
                                val rightLeg = Path().apply {
                                    moveTo(w * 0.44f, h * 0.26f)
                                    lineTo(w * 0.63f, h * 0.74f)
                                }
                                val crossBar = Path().apply {
                                    moveTo(w * 0.31f, h * 0.58f)
                                    lineTo(w * 0.57f, h * 0.58f)
                                }
                                val pm = PathMeasure()
                                val partial = Path()
                                val starPath = Path()
                                val strokeWidth = w * 0.080f
                                val glyphBrush = Brush.linearGradient(
                                    colors = listOf(Color(0xFFFFFFFF), primaryAccent, emeraldAccent),
                                    start = Offset(w * 0.18f, h * 0.18f),
                                    end = Offset(w * 0.82f, h * 0.82f),
                                )
                                val borderBrush = Brush.linearGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.42f),
                                        primaryAccent.copy(alpha = 0.60f),
                                        emeraldAccent.copy(alpha = 0.28f),
                                        Color.White.copy(alpha = 0.08f),
                                    ),
                                    start = Offset(0f, 0f),
                                    end = Offset(w, h),
                                )
                                val bodyBrush = Brush.linearGradient(
                                    colors = listOf(crestDarkTop, crestDarkMid, crestDarkBot),
                                    start = Offset(0f, 0f),
                                    end = Offset(w, h),
                                )

                                onDrawBehind {
                                    // Ambient aura directly behind crest
                                    drawRoundRect(
                                        brush = Brush.radialGradient(
                                            colors = listOf(primaryAccent.copy(alpha = 0.30f * ambientPulse), Color.Transparent),
                                            center = Offset(w * 0.5f, h * 0.5f),
                                            radius = w * 0.82f,
                                        ),
                                        topLeft = Offset(-w * 0.18f, -h * 0.18f),
                                        size = Size(w * 1.36f, h * 1.36f),
                                        cornerRadius = corner,
                                    )

                                    // Glass body
                                    drawRoundRect(brush = bodyBrush, cornerRadius = corner)

                                    // Clipped interior gloss sheen & inner top highlight
                                    clipPath(crestClip) {
                                        drawRoundRect(
                                            brush = Brush.verticalGradient(
                                                colors = listOf(Color.White.copy(alpha = 0.09f), Color.Transparent),
                                                startY = 0f,
                                                endY = h * 0.44f,
                                            ),
                                            size = Size(w, h * 0.44f),
                                        )
                                        val sheenX = w * sheenSweep
                                        drawLine(
                                            brush = Brush.linearGradient(
                                                colors = listOf(
                                                    Color.Transparent,
                                                    Color.White.copy(alpha = 0.16f),
                                                    Color.Transparent,
                                                ),
                                                start = Offset(sheenX - w * 0.22f, 0f),
                                                end = Offset(sheenX + w * 0.22f, h),
                                            ),
                                            start = Offset(sheenX - w * 0.12f, -h * 0.2f),
                                            end = Offset(sheenX + w * 0.12f, h * 1.2f),
                                            strokeWidth = w * 0.26f,
                                        )
                                    }

                                    // Specular hairline rim
                                    drawRoundRect(
                                        brush = borderBrush,
                                        cornerRadius = corner,
                                        style = Stroke(width = 1.35.dp.toPx()),
                                    )

                                    // Progressive stroke-drawn architectural 'A'
                                    val legProg = (vectorDraw.value / 0.72f).coerceIn(0f, 1f)
                                    val barProg = ((vectorDraw.value - 0.34f) / 0.66f).coerceIn(0f, 1f)

                                    pm.setPath(leftLeg, false)
                                    partial.reset()
                                    pm.getSegment(0f, pm.length * legProg, partial, true)
                                    drawPath(partial, brush = glyphBrush, style = Stroke(strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))

                                    pm.setPath(rightLeg, false)
                                    partial.reset()
                                    pm.getSegment(0f, pm.length * legProg, partial, true)
                                    drawPath(partial, brush = glyphBrush, style = Stroke(strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))

                                    if (barProg > 0f) {
                                        pm.setPath(crossBar, false)
                                        partial.reset()
                                        pm.getSegment(0f, pm.length * barProg, partial, true)
                                        drawPath(partial, brush = glyphBrush, style = Stroke(strokeWidth * 0.88f, cap = StrokeCap.Round))
                                    }

                                    // Animated 4-point neural star at top-right apex
                                    val sScale = starReveal.value.coerceIn(0f, 1.15f)
                                    if (sScale > 0.02f) {
                                        val sx = w * 0.73f
                                        val sy = h * 0.29f
                                        val rOuter = w * 0.12f * sScale
                                        val rInner = w * 0.036f * sScale
                                        starPath.reset()
                                        starPath.moveTo(sx, sy - rOuter)
                                        starPath.lineTo(sx + rInner, sy - rInner)
                                        starPath.lineTo(sx + rOuter, sy)
                                        starPath.lineTo(sx + rInner, sy + rInner)
                                        starPath.lineTo(sx, sy + rOuter)
                                        starPath.lineTo(sx - rInner, sy + rInner)
                                        starPath.lineTo(sx - rOuter, sy)
                                        starPath.lineTo(sx - rInner, sy - rInner)
                                        starPath.close()

                                        rotate(degrees = (1f - sScale) * -45f, pivot = Offset(sx, sy)) {
                                            drawCircle(
                                                brush = Brush.radialGradient(
                                                    colors = listOf(emeraldAccent.copy(alpha = 0.55f * sScale), Color.Transparent),
                                                    center = Offset(sx, sy),
                                                    radius = rOuter * 2.1f,
                                                ),
                                                radius = rOuter * 2.1f,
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
                            },
                    )
                }

                Spacer(Modifier.height(14.dp))

                // Editorial Wordmark & Refined Identity Pill
                val slideUpOffset = (1f - titleReveal.value) * 14f
                val tracking = (-0.6f) + (1f - titleReveal.value) * 2.2f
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
                            fontSize = 31.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = tracking.sp,
                            brush = Brush.verticalGradient(
                                colors = listOf(Color(0xFFFFFFFF), Color(0xFFCBD5E1)),
                            ),
                        ),
                    )

                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFF0E1423))
                            .border(
                                width = 0.9.dp,
                                brush = Brush.horizontalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.14f),
                                        primaryAccent.copy(alpha = 0.38f),
                                        emeraldAccent.copy(alpha = 0.24f),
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
                                .background(emeraldAccent.copy(alpha = ambientPulse)),
                        )
                        Text(
                            text = "AGENTIC IDE  ·  WORKSPACE",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.5.sp,
                            color = Color(0xFFA0B1C7),
                        )
                    }
                }
            }

            // Bottom synchronized boot phase stepper, readout & luminous progress rail
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 30.dp, start = 36.dp, end = 36.dp)
                    .alpha(titleReveal.value),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val steps = listOf("CORE", "AST", "READY")
                    steps.forEachIndexed { idx, label ->
                        val active = idx <= phaseIndex
                        val isCurrent = idx == phaseIndex
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    when {
                                        isCurrent && label == "READY" -> emeraldAccent.copy(alpha = 0.14f)
                                        isCurrent -> primaryAccent.copy(alpha = 0.14f)
                                        else -> Color.White.copy(alpha = 0.04f)
                                    },
                                )
                                .border(
                                    width = 0.6.dp,
                                    color = when {
                                        isCurrent && label == "READY" -> emeraldAccent.copy(alpha = 0.42f)
                                        isCurrent -> primaryAccent.copy(alpha = 0.42f)
                                        active -> Color.White.copy(alpha = 0.16f)
                                        else -> Color.White.copy(alpha = 0.06f)
                                    },
                                    shape = RoundedCornerShape(4.dp),
                                )
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            label == "READY" && active -> emeraldAccent
                                            active -> primaryAccent
                                            else -> Color.White.copy(alpha = 0.22f)
                                        },
                                    ),
                            )
                            Text(
                                text = label,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 8.5.sp,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                letterSpacing = 0.9.sp,
                                color = when {
                                    label == "READY" && active -> emeraldAccent
                                    isCurrent -> Color(0xFFE2E8F0)
                                    active -> Color(0xFF94A3B8)
                                    else -> Color(0xFF475569)
                                },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.width(204.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AnimatedContent(
                        targetState = phaseLabel,
                        transitionSpec = { fadeIn(tween(170)) togetherWith fadeOut(tween(130)) },
                        label = "splash_boot_phase",
                    ) { label ->
                        Text(
                            text = label,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.4.sp,
                            color = if (label == "STUDIO SIAP") emeraldAccent else Color(0xFF8192A8),
                        )
                    }
                    Text(
                        text = "${progressPercent.toString().padStart(2, '0')}%",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (phaseIndex == 2) emeraldAccent else primaryAccent.copy(alpha = 0.9f),
                    )
                }

                Box(
                    modifier = Modifier
                        .width(204.dp)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(bootProgress.value.coerceIn(0.04f, 1f))
                            .height(3.dp)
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

                if (onSkip != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Ketuk untuk lewati",
                        fontFamily = PlusJakartaFontFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF64748B).copy(alpha = 0.78f),
                    )
                }
            }
        }
    }
}
