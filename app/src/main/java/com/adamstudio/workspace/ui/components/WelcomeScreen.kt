package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelInfo
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.StarterPromptItem
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import com.adamstudio.workspace.ui.viewmodel.StudioDialog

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
    var selectedCategory by remember { mutableStateOf("all") }

    val heroAccent by animateColorAsState(
        targetValue = when (builderMode) {
            BuilderMode.EMERGENT -> colors.emerald
            BuilderMode.REANIMATE -> colors.violet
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
    val enterOffsetPx = with(density) { (14.dp * (1f - enterProgress)).toPx() }

    val categories = remember {
        listOf(
            "all" to "All",
            "reanimate" to "Reanimate",
            "build" to "Build",
            "coding" to "Coding",
            "design" to "UI/Design",
            "agentic" to "Agentic",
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
                // Subtle dual-tone radial studio atmosphere behind the hero
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            heroAccent.copy(alpha = if (colors.isDark) 0.13f else 0.09f),
                            heroAccent.copy(alpha = 0.03f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.14f),
                        radius = size.width * 0.85f,
                    ),
                    radius = size.width * 0.85f,
                    center = Offset(size.width * 0.5f, size.height * 0.14f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            colors.violet.copy(alpha = if (colors.isDark) 0.07f else 0.04f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.88f, size.height * 0.28f),
                        radius = size.width * 0.52f,
                    ),
                    radius = size.width * 0.52f,
                    center = Offset(size.width * 0.88f, size.height * 0.28f),
                )
            }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = studioDensity.listPaddingH, vertical = studioDensity.listPaddingV),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = enterProgress.coerceIn(0f, 1f)
                    translationY = enterOffsetPx
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Sleek Top Telemetry Strip (Model + Thinking + Key Pool Status)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                StudioInteractiveSurface(
                    onClick = { onOpenDialog(StudioDialog.ModelSelector) },
                    shape = RoundedCornerShape(50),
                    color = colors.card.copy(alpha = 0.92f),
                    borderColor = colors.border,
                    pressedBorderColor = heroAccent.copy(alpha = 0.6f),
                    pressedScale = 0.96f,
                    modifier = Modifier
                        .weight(1f, fill = false)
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
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = heroAccent.copy(alpha = 0.14f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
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
                }

                val keyAccent = when {
                    keysHealthy -> colors.emerald
                    else -> colors.amber
                }
                val keyStatusText = when {
                    activeKeyCount <= 0 -> "Setup Keys"
                    totalCount > 0 -> "$readyCount/$totalCount Keys"
                    else -> "$activeKeyCount Keys"
                }
                StudioInteractiveSurface(
                    onClick = { onOpenDialog(StudioDialog.Settings(initialTab = 0)) },
                    shape = RoundedCornerShape(50),
                    color = keyAccent.copy(alpha = 0.11f),
                    borderColor = keyAccent.copy(alpha = 0.36f),
                    pressedBorderColor = keyAccent,
                    pressedScale = 0.96f,
                    modifier = Modifier.testTag("welcome_key_status_pill"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PulsingStatusDot(
                            color = keyAccent,
                            active = keysHealthy,
                            size = 6.5.dp,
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

            Spacer(Modifier.height(studioDensity.cardPadding))

            // 2. Editorial Hero Showcase Card with Ambient Ring & Capability Strip
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.card.copy(alpha = 0.88f),
                border = BorderStroke(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        listOf(
                            heroAccent.copy(alpha = 0.32f),
                            colors.border,
                        ),
                    ),
                ),
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        heroAccent.copy(alpha = 0.14f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.5f, 0f),
                                    radius = size.width * 0.72f,
                                ),
                                radius = size.width * 0.72f,
                                center = Offset(size.width * 0.5f, 0f),
                            )
                        },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = studioDensity.bubblePaddingH + 2.dp,
                                vertical = studioDensity.cardPadding + 2.dp,
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        StudioGradientHairline(
                            accent = heroAccent,
                            alpha = 0.75f,
                            modifier = Modifier.padding(bottom = 14.dp),
                        )

                        Box(contentAlignment = Alignment.Center) {
                            val inf = rememberInfiniteTransition(label = "hero_halo")
                            val haloScale by inf.animateFloat(
                                initialValue = 0.96f,
                                targetValue = 1.06f,
                                animationSpec = infiniteRepeatable(
                                    tween(2200, easing = FastOutSlowInEasing),
                                    RepeatMode.Reverse,
                                ),
                                label = "hero_halo_scale",
                            )
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .scale(haloScale)
                                    .background(
                                        Brush.radialGradient(
                                            listOf(
                                                heroAccent.copy(alpha = 0.24f),
                                                Color.Transparent,
                                            ),
                                        ),
                                        CircleShape,
                                    )
                                    .border(1.dp, heroAccent.copy(alpha = 0.22f), RoundedCornerShape(22.dp)),
                            )
                            AdamStudioBrandMark(
                                size = 56.dp,
                                cornerRadius = 16.dp,
                                showGlow = true,
                            )
                        }

                        Spacer(Modifier.height(12.dp))

                        Surface(
                            shape = RoundedCornerShape(50),
                            color = heroAccent.copy(alpha = 0.11f),
                            border = BorderStroke(1.dp, heroAccent.copy(alpha = 0.28f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(Icons.Filled.AutoAwesome, null, tint = heroAccent, modifier = Modifier.size(11.dp))
                                Text(
                                    text = "AI WORKSTATION",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    letterSpacing = 1.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = heroAccent,
                                )
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        Text(
                            text = "Adam Studio Workspace",
                            style = MaterialTheme.typography.displaySmall,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.4).sp,
                            color = colors.foreground,
                            textAlign = TextAlign.Center,
                        )

                        Spacer(Modifier.height(6.dp))

                        Text(
                            text = "Ruang kerja multimodal dengan Live Thinking, Multi-Key Rotation, Emergent E1 App Builder, & Cloud VM IDE.",
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = colors.mutedForeground,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(max = 440.dp),
                        )

                        Spacer(Modifier.height(14.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            HeroSpecChip("Live SSE", colors.primary)
                            HeroSpecChip("Remotion Reels", colors.violet)
                            HeroSpecChip("Multi-File IDE", colors.emerald)
                            HeroSpecChip("Daytona VM", colors.amber)
                        }
                    }
                }
            }

            // Missing API Key Setup Callout
            if (activeKeyCount == 0) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.amber.copy(alpha = 0.09f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.36f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(colors.amber.copy(alpha = 0.16f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.Key, null, tint = colors.amber, modifier = Modifier.size(18.dp))
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.missing_keys_banner_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.amber,
                            )
                            Text(
                                text = stringResource(R.string.missing_keys_banner_desc),
                                style = MaterialTheme.typography.bodySmall,
                                fontSize = 11.5.sp,
                                color = colors.mutedForeground,
                            )
                        }
                        StudioInteractiveSurface(
                            onClick = { onOpenDialog(StudioDialog.Settings(initialTab = 0)) },
                            shape = RoundedCornerShape(11.dp),
                            color = colors.amber.copy(alpha = 0.22f),
                            borderColor = colors.amber.copy(alpha = 0.48f),
                            pressedScale = 0.94f,
                            modifier = Modifier.testTag("welcome_setup_key_button"),
                        ) {
                            Text(
                                text = "Atur",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.amber,
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(studioDensity.sectionSpacing))

            // 3. Mode Workspace Switcher (3 Rich Mode Cards: Chat + Emergent E1 + Reanimate)
            WelcomeSectionLabel(
                title = "MODE WORKSPACE",
                trailing = when (builderMode) {
                    BuilderMode.EMERGENT -> "Agent Builder Aktif"
                    BuilderMode.REANIMATE -> "Remotion Studio Aktif"
                    BuilderMode.CHAT -> "Chat & Canvas Aktif"
                },
                trailingAccent = heroAccent,
            )
            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WorkspaceModeCard(
                    title = stringResource(R.string.mode_chat),
                    subtitle = "Diskusi, riset & Canvas",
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
                    title = stringResource(R.string.mode_emergent),
                    subtitle = "Multi-file & Cloud VM",
                    badge = "AGENT",
                    selected = builderMode == BuilderMode.EMERGENT,
                    accent = colors.emerald,
                    icon = Icons.Filled.RocketLaunch,
                    onClick = { onSelectBuilderMode(BuilderMode.EMERGENT) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_mode_emergent"),
                )
            }
            Spacer(Modifier.height(9.dp))
            WorkspaceModeCard(
                title = stringResource(R.string.mode_reanimate),
                subtitle = "Video animasi TikTok, Reels & Remotion TSX",
                badge = "REMOTION",
                selected = builderMode == BuilderMode.REANIMATE,
                accent = colors.violet,
                icon = Icons.Filled.MovieCreation,
                onClick = { onSelectBuilderMode(BuilderMode.REANIMATE) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("welcome_mode_reanimate"),
            )

            Spacer(Modifier.height(studioDensity.compactPadding))

            // 4. Quick Launch 2x2 Dock (No Truncation, Clear Icon Badges + Subtitles)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                WorkspaceUtilityTile(
                    title = "Studio IDE",
                    subtitle = "Editor & Live Preview",
                    icon = Icons.Filled.Devices,
                    accent = colors.violet,
                    onClick = onOpenWorkspace,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_mode_ide"),
                )
                WorkspaceUtilityTile(
                    title = "Repo GitHub",
                    subtitle = "Clone & Sync Repo",
                    icon = Icons.Filled.Source,
                    accent = colors.primary,
                    onClick = { onOpenDialog(StudioDialog.GitHubConnector) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_github_button"),
                )
            }
            Spacer(Modifier.height(studioDensity.itemSpacing * 0.75f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                WorkspaceUtilityTile(
                    title = "Impor AI Studio",
                    subtitle = "JSON & Riwayat Chat",
                    icon = Icons.Filled.UploadFile,
                    accent = colors.primary,
                    onClick = { onOpenDialog(StudioDialog.ImportChat) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_import_button"),
                )
                WorkspaceUtilityTile(
                    title = "Command",
                    subtitle = "Pintasan & Aksi Cepat",
                    icon = Icons.Filled.KeyboardCommandKey,
                    accent = colors.emerald,
                    onClick = { onOpenDialog(StudioDialog.CommandPalette) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_command_button"),
                )
            }

            Spacer(Modifier.height(studioDensity.sectionSpacing + 2.dp))

            // 5. Starter Blueprints & Prompts Section
            WelcomeSectionLabel(
                title = "BLUEPRINT & PROMPT CEPAT",
                trailing = "${visiblePrompts.size} template",
                trailingAccent = colors.mutedForeground,
            )
            Spacer(Modifier.height(9.dp))

            Surface(
                shape = RoundedCornerShape(50),
                color = colors.card,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val haptic = LocalHapticFeedback.current
                    categories.forEach { (catId, label) ->
                        val selected = selectedCategory == catId
                        val interaction = remember { MutableInteractionSource() }
                        val pressed by interaction.collectIsPressedAsState()
                        val catScale by animateFloatAsState(
                            targetValue = if (pressed) 0.93f else 1f,
                            animationSpec = spring(stiffness = Spring.StiffnessMedium),
                            label = "cat_scale",
                        )
                        val bg by animateColorAsState(
                            targetValue = if (selected) heroAccent else Color.Transparent,
                            animationSpec = spring(stiffness = Spring.StiffnessMedium),
                            label = "cat_bg",
                        )
                        val fg by animateColorAsState(
                            targetValue = if (selected) colors.primaryForeground else colors.mutedForeground,
                            animationSpec = spring(stiffness = Spring.StiffnessMedium),
                            label = "cat_fg",
                        )
                        Box(
                            modifier = Modifier
                                .scale(catScale)
                                .clip(RoundedCornerShape(50))
                                .background(bg)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    selectedCategory = catId
                                }
                                .padding(horizontal = 13.dp, vertical = 7.dp)
                                .testTag("welcome_cat_$catId"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = fg,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(studioDensity.itemSpacing))

            AnimatedContent(
                targetState = visiblePrompts,
                transitionSpec = {
                    fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                },
                label = "welcome_prompt_list",
            ) { prompts ->
                Column(verticalArrangement = Arrangement.spacedBy(studioDensity.compactPadding)) {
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

            Spacer(Modifier.height(10.dp))
        }
    }
}

