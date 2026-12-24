package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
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
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.DensityMode
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelInfo
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import com.adamstudio.workspace.ui.theme.paletteForSkin
import com.adamstudio.workspace.ui.viewmodel.ContextTelemetry
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import kotlinx.coroutines.launch

@Composable
fun StudioHeader(
    zenMode: Boolean,
    showDrawerButton: Boolean,
    activeConversation: Conversation?,
    currentModelInfo: ModelInfo,
    thinkingLevel: ThinkingLevel,
    streamState: ActiveStreamState,
    contextTelemetry: ContextTelemetry,
    artifactsCount: Int,
    keyPoolSummary: KeyPoolStatusSummary?,
    activeKeyCount: Int,
    skin: ThemeSkin,
    demoMode: Boolean = false,
    activeConnectorsCount: Int = 0,
    onOpenDrawer: () -> Unit,
    onToggleZenMode: () -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onTogglePinConversation: (String) -> Unit,
    onExportMarkdown: () -> Unit,
    onExportJson: () -> Unit,
    onStopStream: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenLatestArtifact: () -> Unit,
    onCycleSkin: () -> Unit,
    onNewChat: () -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val isCompact = density.mode == DensityMode.COMPACT
    val haptic = LocalHapticFeedback.current
    var showSessionMenu by remember { mutableStateOf(false) }
    var showContextMenu by remember { mutableStateOf(false) }
    var showHubMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember(activeConversation?.id) {
        mutableStateOf(activeConversation?.title.orEmpty())
    }

    val workspaceFilesCount = activeConversation?.workspace?.files?.size ?: 0
    val githubProject = activeConversation?.githubProject
    val readyCount = keyPoolSummary?.ready ?: activeKeyCount

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        colors.background,
                        colors.background.copy(alpha = 0.94f),
                    ),
                ),
            ),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
        ) {
            val isTight = maxWidth < 370.dp
            val isWide = maxWidth >= 640.dp
            val barHeight = if (isTight) density.headerHeightTight else density.headerHeightNormal
            val itemGap = if (isTight || isCompact) 5.dp else 7.dp
            val pillHeight = when {
                isTight && isCompact -> 29.dp
                isCompact || isTight -> 31.dp
                else -> 34.dp
            }
            val iconBtnSize = when {
                isTight && isCompact -> 31.dp
                isCompact || isTight -> 33.dp
                else -> 36.dp
            }

            val isStreamActiveForHeader = streamState.isStreaming &&
                (activeConversation == null || streamState.conversationId == activeConversation.id)
            // Smart auto-shrink rules so right telemetry & actions never clip the session capsule
            val headerBuilderMode = activeConversation?.builderMode
            val showIdeBadgeInsideCapsule = (headerBuilderMode == BuilderMode.EMERGENT || headerBuilderMode == BuilderMode.REANIMATE || headerBuilderMode == BuilderMode.HARNESS_BUILDER) &&
                (!isTight || (workspaceFilesCount == 0 && !isStreamActiveForHeader))
            val showContextNumber = !isTight || (!isStreamActiveForHeader && workspaceFilesCount == 0 && artifactsCount == 0)
            val showStreamTps = !isTight && workspaceFilesCount == 0 && artifactsCount == 0

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeight)
                    .padding(horizontal = if (isTight) (density.headerPaddingH - 2.dp) else density.headerPaddingH),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(itemGap),
            ) {
                // Left Drawer Toggle Button
                if (!zenMode && showDrawerButton) {
                    HeaderIconButton(
                        icon = Icons.Filled.Menu,
                        contentDescription = stringResource(R.string.action_open_drawer),
                        size = iconBtnSize,
                        shape = RoundedCornerShape(11.dp),
                        active = false,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenDrawer()
                        },
                        testTag = "drawer_menu_button",
                    )
                }

                // Auto-Shrinking Brand / Session Capsule Pill
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val isEmergent = activeConversation?.builderMode == BuilderMode.EMERGENT
                    val isReanimate = activeConversation?.builderMode == BuilderMode.REANIMATE
                    val isHarnessBuilder = activeConversation?.builderMode == BuilderMode.HARNESS_BUILDER
                    val isPinned = activeConversation?.pinned == true
                    val capsuleAccent = when {
                        isPinned -> colors.amber
                        isEmergent -> colors.emerald
                        isReanimate -> colors.violet
                        isHarnessBuilder -> colors.amber
                        else -> colors.primary
                    }
                    val capsuleInteraction = remember { MutableInteractionSource() }
                    val capsulePressed by capsuleInteraction.collectIsPressedAsState()
                    val capsuleScale by animateFloatAsState(
                        targetValue = if (capsulePressed) 0.965f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "capsule_scale",
                    )
                    val capsuleArrowRot by animateFloatAsState(
                        targetValue = if (showSessionMenu) 180f else 0f,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "capsule_arrow",
                    )
                    val capsuleBorder by animateColorAsState(
                        targetValue = when {
                            showSessionMenu -> capsuleAccent.copy(alpha = 0.72f)
                            isStreamActiveForHeader -> capsuleAccent.copy(alpha = 0.45f)
                            isHarnessBuilder -> colors.amber.copy(alpha = 0.36f)
                            isEmergent -> colors.emerald.copy(alpha = 0.34f)
                            isReanimate -> colors.violet.copy(alpha = 0.36f)
                            else -> colors.border
                        },
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "capsule_border",
                    )
                    val capsuleBg by animateColorAsState(
                        targetValue = when {
                            showSessionMenu -> lerp(colors.card, capsuleAccent, 0.12f)
                            isHarnessBuilder -> lerp(colors.card, colors.amber, 0.07f)
                            isEmergent -> lerp(colors.card, colors.emerald, 0.06f)
                            isReanimate -> lerp(colors.card, colors.violet, 0.07f)
                            else -> colors.card
                        },
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "capsule_bg",
                    )

                    Surface(
                        shape = RoundedCornerShape(50),
                        color = capsuleBg,
                        border = BorderStroke(if (showSessionMenu) 1.2.dp else 1.dp, capsuleBorder),
                        modifier = Modifier
                            .scale(capsuleScale)
                            .widthIn(max = if (isWide) 330.dp else 255.dp)
                            .height(pillHeight)
                            .clip(RoundedCornerShape(50))
                            .clickable(
                                interactionSource = capsuleInteraction,
                                indication = null,
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (activeConversation != null) showSessionMenu = true
                                else onOpenDialog(StudioDialog.ModelSelector)
                            }
                            .testTag("header_session_capsule"),
                    ) {
                        Row(
                            modifier = Modifier.padding(
                                start = if (isTight) 7.dp else 8.dp,
                                end = if (isTight) 9.dp else 11.dp,
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (isTight) 20.dp else 22.dp)
                                    .background(capsuleAccent.copy(alpha = 0.16f), CircleShape)
                                    .border(1.dp, capsuleAccent.copy(alpha = 0.32f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = when {
                                        isPinned -> Icons.Filled.PushPin
                                        isEmergent -> Icons.Filled.RocketLaunch
                                        isReanimate -> Icons.Filled.MovieCreation
                                        isHarnessBuilder -> Icons.Filled.AccountTree
                                        else -> Icons.Filled.AutoAwesome
                                    },
                                    contentDescription = null,
                                    tint = capsuleAccent,
                                    modifier = Modifier.size(11.dp),
                                )
                            }
                            AnimatedContent(
                                targetState = activeConversation?.title ?: "Adam Studio",
                                transitionSpec = {
                                    fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                                },
                                label = "header_session_title",
                                modifier = Modifier.weight(1f, fill = false),
                            ) { title ->
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontSize = if (isTight) 12.5.sp else 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (demoMode) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colors.amber.copy(alpha = 0.16f),
                                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.36f)),
                                ) {
                                    Text(
                                        text = "DEMO",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.amber,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            if (showIdeBadgeInsideCapsule) {
                                val modeTagColor = when {
                                    isReanimate -> colors.violet
                                    isHarnessBuilder -> colors.amber
                                    else -> colors.emerald
                                }
                                val modeTagText = when {
                                    isReanimate -> "REM"
                                    isHarnessBuilder -> "HRN"
                                    else -> "E1"
                                }
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = modeTagColor.copy(alpha = 0.15f),
                                    border = BorderStroke(1.dp, modeTagColor.copy(alpha = 0.36f)),
                                ) {
                                    Text(
                                        text = modeTagText,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = modeTagColor,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            if (activeConversation != null && !isTight) {
                                Icon(
                                    imageVector = Icons.Filled.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = if (showSessionMenu) capsuleAccent else colors.mutedForeground,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .rotate(capsuleArrowRot),
                                )
                            }
                        }
                    }
                }

                // Right Adaptive Cluster: Streaming Equalizer + Unified IDE/Context Pill + Canvas + Hub
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(itemGap),
                ) {
                    AnimatedVisibility(
                        visible = isStreamActiveForHeader,
                        enter = fadeIn(tween(150)) + expandHorizontally(spring(stiffness = Spring.StiffnessMediumLow)),
                        exit = fadeOut(tween(120)) + shrinkHorizontally(),
                    ) {
                        StreamEqualizerStopPill(
                            tps = streamState.metrics?.tokensPerSec,
                            showTps = showStreamTps,
                            statusText = streamState.statusText,
                            height = pillHeight,
                            onStop = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onStopStream()
                            },
                        )
                    }

                    // Canvas quick pill when artifacts exist
                    if (artifactsCount > 0) {
                        val canvasInteraction = remember { MutableInteractionSource() }
                        val canvasPressed by canvasInteraction.collectIsPressedAsState()
                        val canvasScale by animateFloatAsState(
                            targetValue = if (canvasPressed) 0.93f else 1f,
                            animationSpec = spring(stiffness = Spring.StiffnessMedium),
                            label = "canvas_scale",
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = colors.primary.copy(alpha = 0.13f),
                            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .scale(canvasScale)
                                .height(pillHeight)
                                .clip(RoundedCornerShape(50))
                                .clickable(
                                    interactionSource = canvasInteraction,
                                    indication = null,
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onOpenLatestArtifact()
                                }
                                .testTag("header_open_canvas_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = if (isTight) 7.dp else 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Layers,
                                    contentDescription = "Open Artifact Canvas",
                                    tint = colors.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "$artifactsCount",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary,
                                )
                            }
                        }
                    }

                    // Unified Workspace Files + Context Gauge Pill matching Web Screenshot ([📄 125 | ○ 7.3k])
                    if (workspaceFilesCount > 0 || activeConversation != null) {
                        Box {
                            val pillBg by animateColorAsState(
                                targetValue = when {
                                    contextTelemetry.isOverFreeTier -> colors.amber.copy(alpha = 0.12f)
                                    contextTelemetry.isCompacted -> colors.emerald.copy(alpha = 0.10f)
                                    else -> colors.card
                                },
                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                label = "telemetry_pill_bg",
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = pillBg,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.height(pillHeight),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (workspaceFilesCount > 0) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .clip(RoundedCornerShape(50))
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onOpenWorkspace()
                                                }
                                                .padding(
                                                    start = if (isTight) 8.dp else 10.dp,
                                                    end = if (activeConversation != null) 7.dp else 10.dp,
                                                )
                                                .testTag("header_open_ide_button"),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Description,
                                                contentDescription = stringResource(R.string.action_open_ide),
                                                tint = colors.emerald,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = "$workspaceFilesCount",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                color = colors.emerald,
                                            )
                                        }
                                    }

                                    if (workspaceFilesCount > 0 && activeConversation != null) {
                                        Box(
                                            modifier = Modifier
                                                .width(1.dp)
                                                .height(16.dp)
                                                .background(colors.border),
                                        )
                                    }

                                    if (activeConversation != null) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .clip(RoundedCornerShape(50))
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    showContextMenu = true
                                                }
                                                .padding(
                                                    start = if (workspaceFilesCount > 0) 7.dp else if (isTight) 8.dp else 9.dp,
                                                    end = if (isTight) 8.dp else 10.dp,
                                                )
                                                .testTag("header_context_ring_button"),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            ContextGaugeRing(
                                                pct = contextTelemetry.usagePct,
                                                warning = contextTelemetry.isOverFreeTier,
                                                compacted = contextTelemetry.isCompacted,
                                            )
                                            if (showContextNumber) {
                                                Text(
                                                    text = StudioFormatUtils.formatCompactTokens(contextTelemetry.tokenEstimate),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    color = if (contextTelemetry.isOverFreeTier) colors.amber else colors.mutedForeground,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                        }
                    }

                    // Right Circular Studio Hub Button
                    HeaderIconButton(
                        icon = Icons.Filled.MoreVert,
                        contentDescription = "Menu Studio",
                        size = iconBtnSize,
                        shape = CircleShape,
                        active = showHubMenu,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showHubMenu = true
                        },
                        testTag = "header_studio_hub_button",
                    )
                }
            }
        }

        val showBottomShimmer = streamState.isStreaming &&
            (activeConversation == null || streamState.conversationId == activeConversation.id)
        if (showBottomShimmer) {
            HeaderStreamingShimmerBar(
                accent = when (activeConversation?.builderMode) {
                    BuilderMode.EMERGENT -> colors.emerald
                    BuilderMode.REANIMATE -> colors.violet
                    BuilderMode.HARNESS_BUILDER -> colors.amber
                    else -> colors.primary
                },
                trackColor = colors.border.copy(alpha = 0.45f),
            )
        } else if (activeConversation != null) {
            HorizontalDivider(color = colors.border.copy(alpha = 0.55f), thickness = 1.dp)
        }
    }

    // Floating Studio Hub Popover
    if (showHubMenu) {
        StudioHubPopoverDialog(
            currentModelInfo = currentModelInfo,
            thinkingLevel = thinkingLevel,
            readyCount = readyCount,
            activeKeyCount = activeKeyCount,
            skin = skin,
            zenMode = zenMode,
            hasActiveConversation = activeConversation != null,
            githubRepoLabel = githubProject?.repo,
            activeConnectorsCount = activeConnectorsCount,
            onDismiss = { showHubMenu = false },
            onSelectModel = {
                showHubMenu = false
                onOpenDialog(StudioDialog.ModelSelector)
            },
            onOpenWorkspace = {
                showHubMenu = false
                onOpenWorkspace()
            },
            onOpenGitHub = {
                showHubMenu = false
                onOpenDialog(StudioDialog.GitHubConnector)
            },
            onOpenConnectors = {
                showHubMenu = false
                onOpenDialog(StudioDialog.Connectors)
            },
            onOpenImport = {
                showHubMenu = false
                onOpenDialog(StudioDialog.ImportChat)
            },
            onOpenBookmarks = {
                showHubMenu = false
                onOpenDialog(StudioDialog.Bookmarks)
            },
            onOpenCommandPalette = {
                showHubMenu = false
                onOpenDialog(StudioDialog.CommandPalette)
            },
            onCycleSkin = {
                onCycleSkin()
            },
            onToggleZenMode = {
                showHubMenu = false
                onToggleZenMode()
            },
            onOpenContextOrShortcuts = {
                showHubMenu = false
                if (activeConversation != null) {
                    onOpenDialog(StudioDialog.ContextManager)
                } else {
                    onOpenDialog(StudioDialog.Shortcuts)
                }
            },
            onOpenSettings = {
                showHubMenu = false
                onOpenDialog(StudioDialog.Settings())
            },
        )
    }

    if (showSessionMenu && activeConversation != null) {
        ActiveSessionPopoverDialog(
            conversation = activeConversation,
            currentModelInfo = currentModelInfo,
            onDismiss = { showSessionMenu = false },
            onRename = {
                showSessionMenu = false
                renameDraft = activeConversation.title
                showRenameDialog = true
            },
            onTogglePin = {
                showSessionMenu = false
                onTogglePinConversation(activeConversation.id)
            },
            onOpenContextManager = {
                showSessionMenu = false
                onOpenDialog(StudioDialog.ContextManager)
            },
            onExportMarkdown = {
                showSessionMenu = false
                onExportMarkdown()
            },
            onExportJson = {
                showSessionMenu = false
                onExportJson()
            },
        )
    }

    if (showContextMenu && activeConversation != null) {
        ContextTelemetryPopoverDialog(
            telemetry = contextTelemetry,
            onDismiss = { showContextMenu = false },
            onOpenContextManager = {
                showContextMenu = false
                onOpenDialog(StudioDialog.ContextManager)
            },
        )
    }

    if (showRenameDialog && activeConversation != null) {
        val accent = when (activeConversation.builderMode) {
            BuilderMode.EMERGENT -> colors.emerald
            BuilderMode.REANIMATE -> colors.violet
            BuilderMode.HARNESS_BUILDER -> colors.amber
            BuilderMode.CHAT -> colors.primary
        }
        StudioAnimatedDialogShell(
            onDismiss = { showRenameDialog = false },
            maxWidth = 440.dp,
            maxHeight = 360.dp,
            accentColor = accent,
        ) {
            StudioDialogHeader(
                icon = Icons.Filled.Edit,
                title = "Ubah Judul Sesi",
                subtitle = "Berikan nama ringkas agar sesi mudah dikenali di header & sidebar.",
                badgeText = when (activeConversation.builderMode) {
                    BuilderMode.EMERGENT -> "E1"
                    BuilderMode.REANIMATE -> "REM"
                    BuilderMode.HARNESS_BUILDER -> "HRN"
                    BuilderMode.CHAT -> "CHAT"
                },
                accent = accent,
                onDismiss = { showRenameDialog = false },
            )
            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                StudioInputField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = "Judul Sesi",
                    placeholder = "Masukkan judul sesi baru…",
                    leadingIcon = Icons.Filled.ChatBubbleOutline,
                    singleLine = true,
                    accent = accent,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StudioSecondaryButton(
                        text = "Batal",
                        onClick = { showRenameDialog = false },
                        modifier = Modifier.weight(1f),
                    )
                    StudioPrimaryButton(
                        text = "Simpan Judul",
                        enabled = renameDraft.trim().isNotEmpty(),
                        accent = accent,
                        onClick = {
                            val cleaned = renameDraft.trim()
                            if (cleaned.isNotEmpty()) {
                                onRenameConversation(activeConversation.id, cleaned)
                                showRenameDialog = false
                            }
                        },
                        modifier = Modifier.weight(1.3f),
                    )
                }
            }
        }
    }
}
