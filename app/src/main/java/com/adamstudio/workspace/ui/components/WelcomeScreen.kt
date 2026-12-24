package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelInfo
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import kotlin.math.hypot

@Composable
fun WelcomeScreen(
    currentModelInfo: ModelInfo,
    thinkingEnabled: Boolean,
    thinkingLevel: ThinkingLevel,
    activeKeyCount: Int,
    keyPoolSummary: KeyPoolStatusSummary?,
    builderMode: BuilderMode,
    onSelectBuilderMode: (BuilderMode) -> Unit,
    onOpenWorkspace: () -> Unit,
    onSendPrompt: (String) -> Unit,
    onPrefillPrompt: (String) -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val studioDensity = LocalStudioDensity.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    var selectedCategory by remember { mutableStateOf("all") }

    val heroAccent by animateColorAsState(
        targetValue = when (builderMode) {
            BuilderMode.EMERGENT -> colors.emerald
            BuilderMode.REANIMATE -> colors.violet
            BuilderMode.HARNESS_BUILDER -> colors.amber
            BuilderMode.CHAT -> colors.primary
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "welcome_hero_accent",
    )

    val enterAnim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enterAnim.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = 0.88f,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val enterProgress = enterAnim.value
    val enterOffsetPx = with(density) { (12.dp * (1f - enterProgress)).toPx() }

    val categories = remember {
        listOf(
            "all" to "Semua",
            "reanimate" to "Reanimate",
            "build" to "Build",
            "coding" to "Kode",
            "design" to "Desain",
            "agentic" to "Agen",
        )
    }

    val visiblePrompts = remember(selectedCategory, builderMode) {
        val base = if (selectedCategory == "all") {
            PersonaCatalog.STARTER_PROMPTS
        } else {
            PersonaCatalog.STARTER_PROMPTS.filter { it.category == selectedCategory }
        }
        when (builderMode) {
            BuilderMode.EMERGENT -> base.sortedByDescending { it.builderMode == BuilderMode.EMERGENT }
            BuilderMode.REANIMATE -> base.sortedByDescending { it.builderMode == BuilderMode.REANIMATE }
            BuilderMode.HARNESS_BUILDER -> base.sortedByDescending { it.builderMode == BuilderMode.HARNESS_BUILDER }
            BuilderMode.CHAT -> base
        }
    }

    val readyCount = keyPoolSummary?.ready ?: activeKeyCount
    val totalCount = keyPoolSummary?.total ?: activeKeyCount
    val keysHealthy = activeKeyCount > 0 && readyCount > 0

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                // Architectural radial dot-matrix studio canvas + dual-layer ambient glow
                val center = Offset(size.width * 0.5f, size.height * 0.17f)
                val maxDist = size.width * 0.62f
                val step = 22.dp.toPx()
                val dotRadius = 1.dp.toPx()
                val dotMaxAlpha = if (colors.isDark) 0.11f else 0.08f
                var x = step * 0.5f
                while (x < size.width) {
                    var y = step * 0.5f
                    while (y < size.height * 0.54f) {
                        val d = hypot(x - center.x, y - center.y)
                        if (d < maxDist) {
                            val fade = (1f - (d / maxDist)).let { it * it }
                            drawCircle(
                                color = colors.mutedForeground.copy(alpha = dotMaxAlpha * fade),
                                radius = dotRadius,
                                center = Offset(x, y),
                            )
                        }
                        y += step
                    }
                    x += step
                }

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            heroAccent.copy(alpha = if (colors.isDark) 0.18f else 0.10f),
                            colors.violet.copy(alpha = if (colors.isDark) 0.05f else 0.03f),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = size.width * 0.85f,
                    ),
                    radius = size.width * 0.85f,
                    center = center,
                )
            }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = studioDensity.listPaddingH, vertical = studioDensity.compactPadding),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = enterProgress.coerceIn(0f, 1f)
                    translationY = enterOffsetPx
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Sleek Top Status Bar (Model + Context + Thinking + Key Pool)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (colors.isDark) colors.card.copy(alpha = 0.88f) else colors.card,
                    border = BorderStroke(
                        width = 0.9.dp,
                        brush = Brush.verticalGradient(
                            listOf(
                                if (colors.isDark) Color.White.copy(alpha = 0.14f) else colors.border,
                                colors.border.copy(alpha = if (colors.isDark) 0.6f else 1f),
                            ),
                        ),
                    ),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(50))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenDialog(StudioDialog.ModelSelector)
                        }
                        .testTag("welcome_model_pill"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Memory,
                            contentDescription = null,
                            tint = heroAccent,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = currentModelInfo.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.5.sp,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (thinkingEnabled && thinkingLevel != ThinkingLevel.OFF) {
                            val thinkLabel = ModelCatalog.THINKING_LEVEL_META[thinkingLevel]?.label ?: thinkingLevel.id
                            Row(
                                modifier = Modifier
                                    .background(heroAccent.copy(alpha = 0.15f), RoundedCornerShape(50))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(Icons.Filled.Psychology, null, tint = heroAccent, modifier = Modifier.size(11.dp))
                                Text(
                                    text = thinkLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = heroAccent,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                val keyAccent = if (keysHealthy) colors.emerald else colors.amber
                val keyStatusText = when {
                    activeKeyCount <= 0 -> "Atur Kunci"
                    totalCount > 0 -> "$readyCount/$totalCount Siap"
                    else -> "$activeKeyCount Kunci"
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = keyAccent.copy(alpha = 0.11f),
                    border = BorderStroke(0.85.dp, keyAccent.copy(alpha = 0.36f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(50))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenDialog(StudioDialog.Settings(initialTab = 0))
                        }
                        .testTag("welcome_key_status_pill"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PulsingStatusDot(
                            color = keyAccent,
                            active = keysHealthy,
                            size = 6.dp,
                        )
                        Text(
                            text = keyStatusText,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            color = keyAccent,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // 2. Signature Orbital Brand Centerpiece + Editorial Title
            Box(contentAlignment = Alignment.Center) {
                val inf = rememberInfiniteTransition(label = "hero_orbit")
                val haloScale by inf.animateFloat(
                    initialValue = 0.94f,
                    targetValue = 1.07f,
                    animationSpec = infiniteRepeatable(
                        tween(2600, easing = FastOutSlowInEasing),
                        RepeatMode.Reverse,
                    ),
                    label = "hero_halo_scale",
                )
                val orbitAngle by inf.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(
                        tween(14000, easing = LinearEasing),
                        RepeatMode.Restart,
                    ),
                    label = "hero_orbit_deg",
                )
                Box(
                    modifier = Modifier
                        .size(86.dp)
                        .scale(haloScale)
                        .background(
                            Brush.radialGradient(
                                listOf(
                                    heroAccent.copy(alpha = if (colors.isDark) 0.28f else 0.16f),
                                    Color.Transparent,
                                ),
                            ),
                            CircleShape,
                        ),
                )
                Canvas(modifier = Modifier.size(72.dp)) {
                    val strokePx = 1.25.dp.toPx()
                    drawCircle(
                        color = colors.border.copy(alpha = 0.45f),
                        style = Stroke(width = 0.8.dp.toPx()),
                    )
                    drawArc(
                        brush = Brush.sweepGradient(
                            listOf(
                                Color.Transparent,
                                heroAccent.copy(alpha = 0.85f),
                                colors.violet.copy(alpha = 0.55f),
                                Color.Transparent,
                            ),
                        ),
                        startAngle = orbitAngle,
                        sweepAngle = 150f,
                        useCenter = false,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                }
                AdamStudioBrandMark(
                    size = 52.dp,
                    cornerRadius = 15.dp,
                    showGlow = true,
                )
            }

            Spacer(Modifier.height(10.dp))

            val modeEyebrow = when (builderMode) {
                BuilderMode.CHAT -> "AI CHAT & LIVE CANVAS"
                BuilderMode.EMERGENT -> "EMERGENT E1 · ARSITEKTUR IDE"
                BuilderMode.REANIMATE -> "REANIMATE · MOTION VIDEO"
                BuilderMode.HARNESS_BUILDER -> "HARNESS BUILDER · AGENT SYSTEMS"
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = heroAccent.copy(alpha = 0.12f),
                border = BorderStroke(0.75.dp, heroAccent.copy(alpha = 0.28f)),
            ) {
                Text(
                    text = modeEyebrow,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.5.sp,
                    letterSpacing = 0.85.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = heroAccent,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = colors.foreground,
                            fontWeight = FontWeight.Bold,
                        ),
                    ) {
                        append("Adam Studio")
                    }
                    append(" ")
                    withStyle(
                        SpanStyle(
                            color = heroAccent,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    ) {
                        append("Workspace")
                    }
                },
                style = MaterialTheme.typography.headlineSmall,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                letterSpacing = (-0.5).sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.testTag("welcome_brand_title"),
            )

            Spacer(Modifier.height(4.dp))

            Text(
                text = "Diskusi cerdas, proyek multi-file, hingga video animasi dalam satu studio.",
                style = MaterialTheme.typography.bodySmall,
                fontSize = 12.5.sp,
                color = colors.mutedForeground,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 390.dp),
            )

            // Missing API Key Setup Callout
            if (activeKeyCount == 0) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.amber.copy(alpha = 0.10f),
                    border = BorderStroke(0.85.dp, colors.amber.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Filled.Key, null, tint = colors.amber, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = stringResource(R.string.missing_keys_banner_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.amber,
                            )
                            Text(
                                text = stringResource(R.string.missing_keys_banner_desc),
                                style = MaterialTheme.typography.bodySmall,
                                fontSize = 11.sp,
                                color = colors.mutedForeground,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onOpenDialog(StudioDialog.Settings(initialTab = 0))
                                }
                                .testTag("welcome_setup_key_button"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .background(colors.amber.copy(alpha = 0.2f), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = "Atur",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.amber,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // 3. Unified Glass Segmented Mode Dock + Mode Spotlight
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (colors.isDark) colors.card.copy(alpha = 0.88f) else colors.card,
                border = BorderStroke(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        listOf(
                            heroAccent.copy(alpha = if (colors.isDark) 0.34f else 0.30f),
                            colors.border,
                        ),
                    ),
                ),
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            WorkspaceModeCard(
                                title = stringResource(R.string.mode_chat),
                                subtitle = "Diskusi & Canvas",
                                badge = "SSE",
                                selected = builderMode == BuilderMode.CHAT,
                                accent = colors.primary,
                                icon = Icons.Filled.ChatBubble,
                                onClick = { onSelectBuilderMode(BuilderMode.CHAT) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome_mode_chat"),
                            )
                            WorkspaceModeCard(
                                title = "E1",
                                subtitle = "Multi-file IDE",
                                badge = "AGEN",
                                selected = builderMode == BuilderMode.EMERGENT,
                                accent = colors.emerald,
                                icon = Icons.Filled.RocketLaunch,
                                onClick = { onSelectBuilderMode(BuilderMode.EMERGENT) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome_mode_emergent"),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            WorkspaceModeCard(
                                title = stringResource(R.string.mode_reanimate),
                                subtitle = "Video Remotion",
                                badge = "VIDEO",
                                selected = builderMode == BuilderMode.REANIMATE,
                                accent = colors.violet,
                                icon = Icons.Filled.MovieCreation,
                                onClick = { onSelectBuilderMode(BuilderMode.REANIMATE) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome_mode_reanimate"),
                            )
                            WorkspaceModeCard(
                                title = stringResource(R.string.mode_harness_builder),
                                subtitle = "Agent Systems",
                                badge = "HRN",
                                selected = builderMode == BuilderMode.HARNESS_BUILDER,
                                accent = colors.amber,
                                icon = Icons.Filled.AccountTree,
                                onClick = { onSelectBuilderMode(BuilderMode.HARNESS_BUILDER) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome_mode_harness_builder"),
                            )
                        }
                    }

                    AnimatedContent(
                        targetState = builderMode,
                        transitionSpec = {
                            fadeIn(tween(170)) togetherWith fadeOut(tween(110))
                        },
                        label = "welcome_mode_spotlight",
                    ) { mode ->
                        val (caption, tags) = when (mode) {
                            BuilderMode.CHAT ->
                                "Diskusi langsung, riset web & pratinjau HTML Canvas interaktif." to listOf("SSE Live", "Canvas", "Riset Web")
                            BuilderMode.EMERGENT ->
                                "Agen multi-file React/TS, GitHub sync & pratinjau Cloud VM." to listOf("Multi-File", "GitHub Sync", "Cloud VM")
                            BuilderMode.REANIMATE ->
                                "Buat video animasi 9:16 TikTok, Reels & Remotion TSX." to listOf("Remotion TSX", "9:16 Reels", "Spring")
                            BuilderMode.HARNESS_BUILDER ->
                                "Rancang & uji agent harness runnable + spek portabel AGENT_HARNESS.md." to listOf("Audit Statis", "Dry-Run VM", "Spek Portabel")
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (colors.isDark) colors.background.copy(alpha = 0.56f) else colors.secondary,
                                    RoundedCornerShape(12.dp),
                                )
                                .padding(horizontal = 11.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = caption,
                                style = MaterialTheme.typography.bodySmall,
                                fontSize = 11.5.sp,
                                color = colors.foreground.copy(alpha = 0.88f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                tags.forEach { tag ->
                                    Box(
                                        modifier = Modifier
                                            .background(heroAccent.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.5.dp),
                                    ) {
                                        Text(
                                            text = tag,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = heroAccent,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 4. Responsive 2x2 Architectural Quick Launch Grid (4 columns on wide screens)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isWide = maxWidth >= 540.dp
                if (isWide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WorkspaceUtilityTile(
                            title = "IDE",
                            subtitle = "Editor & Preview",
                            icon = Icons.Filled.Devices,
                            accent = colors.violet,
                            onClick = onOpenWorkspace,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("welcome_mode_ide"),
                        )
                        WorkspaceUtilityTile(
                            title = "GitHub",
                            subtitle = "Clone & Sync Repo",
                            icon = Icons.Filled.Source,
                            accent = colors.primary,
                            onClick = { onOpenDialog(StudioDialog.GitHubConnector) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("welcome_github_button"),
                        )
                        WorkspaceUtilityTile(
                            title = "Impor",
                            subtitle = "JSON & Riwayat",
                            icon = Icons.Filled.UploadFile,
                            accent = colors.primary,
                            onClick = { onOpenDialog(StudioDialog.ImportChat) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("welcome_import_button"),
                        )
                        WorkspaceUtilityTile(
                            title = "Perintah",
                            subtitle = "Pintasan Cepat",
                            icon = Icons.Filled.KeyboardCommandKey,
                            accent = colors.emerald,
                            onClick = { onOpenDialog(StudioDialog.CommandPalette) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("welcome_command_button"),
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WorkspaceUtilityTile(
                                title = "IDE",
                                subtitle = "Editor & Preview",
                                icon = Icons.Filled.Devices,
                                accent = colors.violet,
                                onClick = onOpenWorkspace,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome_mode_ide"),
                            )
                            WorkspaceUtilityTile(
                                title = "GitHub",
                                subtitle = "Clone & Sync Repo",
                                icon = Icons.Filled.Source,
                                accent = colors.primary,
                                onClick = { onOpenDialog(StudioDialog.GitHubConnector) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome_github_button"),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WorkspaceUtilityTile(
                                title = "Impor",
                                subtitle = "JSON & Riwayat",
                                icon = Icons.Filled.UploadFile,
                                accent = colors.primary,
                                onClick = { onOpenDialog(StudioDialog.ImportChat) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome_import_button"),
                            )
                            WorkspaceUtilityTile(
                                title = "Perintah",
                                subtitle = "Pintasan Cepat",
                                icon = Icons.Filled.KeyboardCommandKey,
                                accent = colors.emerald,
                                onClick = { onOpenDialog(StudioDialog.CommandPalette) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("welcome_command_button"),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            // 5. Starter Blueprints & Prompts Section
            WelcomeSectionLabel(
                title = "PROMPT CEPAT",
                trailing = "${visiblePrompts.size} templat",
                trailingAccent = colors.mutedForeground,
            )
            Spacer(Modifier.height(2.dp))

            // Lightweight tonal category strip with subtle right-edge fade
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .studioHorizontalEndFade(edgeColor = colors.background, fadeWidth = 28.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    categories.forEach { (catId, label) ->
                        val selected = selectedCategory == catId
                        val interaction = remember { MutableInteractionSource() }
                        val pressed by interaction.collectIsPressedAsState()
                        val catScale by animateFloatAsState(
                            targetValue = if (pressed) 0.94f else 1f,
                            animationSpec = spring(stiffness = Spring.StiffnessMedium),
                            label = "cat_scale",
                        )
                        val bg by animateColorAsState(
                            targetValue = if (selected) heroAccent.copy(alpha = 0.16f) else Color.Transparent,
                            animationSpec = spring(stiffness = Spring.StiffnessMedium),
                            label = "cat_bg",
                        )
                        val fg by animateColorAsState(
                            targetValue = if (selected) heroAccent else colors.mutedForeground,
                            animationSpec = spring(stiffness = Spring.StiffnessMedium),
                            label = "cat_fg",
                        )
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .scale(catScale)
                                .clip(RoundedCornerShape(50))
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    selectedCategory = catId
                                }
                                .testTag("welcome_cat_$catId"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                modifier = Modifier
                                    .background(bg, RoundedCornerShape(50))
                                    .then(
                                        if (selected) {
                                            Modifier.border(0.75.dp, heroAccent.copy(alpha = 0.35f), RoundedCornerShape(50))
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = fg,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.size(16.dp))
                }
            }

            Spacer(Modifier.height(2.dp))

            AnimatedContent(
                targetState = visiblePrompts,
                transitionSpec = {
                    fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                },
                label = "welcome_prompt_list",
            ) { prompts ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    prompts.forEach { item ->
                        StarterPromptCard(
                            item = item,
                            onSend = {
                                if (item.builderMode != builderMode) onSelectBuilderMode(item.builderMode)
                                onSendPrompt(item.prompt)
                            },
                            onPrefill = {
                                if (item.builderMode != builderMode) onSelectBuilderMode(item.builderMode)
                                onPrefillPrompt(item.prompt)
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}
