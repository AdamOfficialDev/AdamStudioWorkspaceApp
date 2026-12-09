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
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelInfo
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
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
            val barHeight = if (isTight) 50.dp else 54.dp
            val itemGap = if (isTight) 5.dp else 7.dp
            val pillHeight = if (isTight) 32.dp else 34.dp
            val iconBtnSize = if (isTight) 34.dp else 36.dp

            // Smart auto-shrink rules so right telemetry & actions never clip the session capsule
            val showIdeBadgeInsideCapsule = activeConversation?.builderMode == BuilderMode.EMERGENT &&
                (!isTight || (workspaceFilesCount == 0 && !streamState.isStreaming))
            val showContextNumber = !isTight || (!streamState.isStreaming && workspaceFilesCount == 0 && artifactsCount == 0)
            val showStreamTps = !isTight && workspaceFilesCount == 0 && artifactsCount == 0

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeight)
                    .padding(horizontal = if (isTight) 10.dp else 12.dp),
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
                    val isPinned = activeConversation?.pinned == true
                    val capsuleAccent = when {
                        isPinned -> colors.amber
                        isEmergent -> colors.emerald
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
                            streamState.isStreaming -> capsuleAccent.copy(alpha = 0.45f)
                            isEmergent -> colors.emerald.copy(alpha = 0.34f)
                            else -> colors.border
                        },
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "capsule_border",
                    )
                    val capsuleBg by animateColorAsState(
                        targetValue = when {
                            showSessionMenu -> lerp(colors.card, capsuleAccent, 0.12f)
                            isEmergent -> lerp(colors.card, colors.emerald, 0.06f)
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
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colors.emerald.copy(alpha = 0.15f),
                                    border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.36f)),
                                ) {
                                    Text(
                                        text = "E1",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.emerald,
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
                        visible = streamState.isStreaming,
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

        if (streamState.isStreaming) {
            HeaderStreamingShimmerBar(
                accent = if (activeConversation?.builderMode == BuilderMode.EMERGENT) colors.emerald else colors.primary,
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
        val accent = if (activeConversation.builderMode == BuilderMode.EMERGENT) colors.emerald else colors.primary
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
                badgeText = if (activeConversation.builderMode == BuilderMode.EMERGENT) "E1" else "CHAT",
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

@Composable
private fun HeaderIconButton(
    icon: ImageVector,
    contentDescription: String,
    size: androidx.compose.ui.unit.Dp,
    shape: androidx.compose.ui.graphics.Shape,
    active: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = LocalStudioColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "hdr_btn_scale",
    )
    val border by animateColorAsState(
        targetValue = if (active) colors.primary.copy(alpha = 0.65f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "hdr_btn_border",
    )
    val bg by animateColorAsState(
        targetValue = if (active) colors.primary.copy(alpha = 0.12f) else colors.card,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "hdr_btn_bg",
    )

    Surface(
        shape = shape,
        color = bg,
        border = BorderStroke(1.dp, border),
        modifier = Modifier
            .scale(scale)
            .size(size)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .testTag(testTag),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (active) colors.primary else colors.foreground,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun StudioHubPopoverDialog(
    currentModelInfo: ModelInfo,
    thinkingLevel: ThinkingLevel,
    readyCount: Int,
    activeKeyCount: Int,
    skin: ThemeSkin,
    zenMode: Boolean,
    hasActiveConversation: Boolean,
    githubRepoLabel: String?,
    onDismiss: () -> Unit,
    onSelectModel: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenGitHub: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenCommandPalette: () -> Unit,
    onCycleSkin: () -> Unit,
    onToggleZenMode: () -> Unit,
    onOpenContextOrShortcuts: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val keysSummaryText = if (activeKeyCount > 0) "$readyCount Keys Ready" else "0 Keys"
    val thinkLabel = ModelCatalog.THINKING_LEVEL_META[thinkingLevel]?.label ?: thinkingLevel.id
    val skinPalette = remember(skin) { paletteForSkin(skin) }

    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch {
            animProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        }
    }
    val p = animProgress.value
    val popScale = 0.94f + (0.06f * p)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.48f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .statusBarsPadding()
                .padding(top = 54.dp, end = 12.dp, start = 16.dp),
            contentAlignment = Alignment.TopEnd,
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.popover,
                border = BorderStroke(1.dp, colors.border),
                shadowElevation = 24.dp,
                modifier = Modifier
                    .widthIn(min = 280.dp, max = 365.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = popScale
                        scaleY = popScale
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StudioGradientHairline(accent = colors.primary, alpha = 0.72f)
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Model selector card + Skin Swatch Pill
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StudioInteractiveSurface(
                                onClick = onSelectModel,
                                shape = RoundedCornerShape(14.dp),
                                color = colors.background.copy(alpha = 0.65f),
                                borderColor = colors.border,
                                modifier = Modifier.weight(1f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .background(colors.primary.copy(alpha = 0.16f), CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.AutoAwesome,
                                            contentDescription = null,
                                            tint = colors.primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = currentModelInfo.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.foreground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = buildAnnotatedString {
                                                append(if (activeKeyCount > 0) "$readyCount Keys  •  " else "0 Keys  •  ")
                                                withStyle(SpanStyle(color = colors.primary, fontWeight = FontWeight.Medium)) {
                                                    append(thinkLabel)
                                                }
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            fontSize = 11.sp,
                                            color = colors.mutedForeground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Filled.ChevronRight,
                                        contentDescription = null,
                                        tint = colors.mutedForeground,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }

                            StudioInteractiveSurface(
                                onClick = onCycleSkin,
                                shape = RoundedCornerShape(50),
                                color = colors.background.copy(alpha = 0.72f),
                                borderColor = colors.border,
                                pressedScale = 0.93f,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Box(modifier = Modifier.size(7.dp).background(skinPalette.primary, CircleShape))
                                        Box(modifier = Modifier.size(7.dp).background(skinPalette.emerald, CircleShape))
                                    }
                                    Text(
                                        text = skin.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.foreground,
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                        // Section: WORKSPACE & TOOLS
                        Text(
                            text = "WORKSPACE & TOOLS",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.9.sp,
                            color = colors.mutedForeground,
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HubToolTile(
                                    icon = Icons.Filled.Code,
                                    title = "IDE & VM",
                                    subtitle = "Workspace File",
                                    accent = colors.emerald,
                                    onClick = onOpenWorkspace,
                                    modifier = Modifier.weight(1f),
                                )
                                HubToolTile(
                                    icon = Icons.Filled.Source,
                                    title = "GitHub",
                                    subtitle = githubRepoLabel ?: "Hubungkan Repo",
                                    accent = colors.primary,
                                    onClick = onOpenGitHub,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HubToolTile(
                                    icon = Icons.Filled.UploadFile,
                                    title = "Import",
                                    subtitle = ".json / .md",
                                    accent = colors.violet,
                                    onClick = onOpenImport,
                                    modifier = Modifier.weight(1f),
                                )
                                HubToolTile(
                                    icon = Icons.Filled.Bookmark,
                                    title = "Bookmarks",
                                    subtitle = "Pesan Ditandai",
                                    accent = colors.amber,
                                    onClick = onOpenBookmarks,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        // Section: TAMPILAN & AKSI CEPAT
                        Text(
                            text = "TAMPILAN & AKSI CEPAT",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.9.sp,
                            color = colors.mutedForeground,
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            StudioInteractiveSurface(
                                onClick = onOpenCommandPalette,
                                shape = RoundedCornerShape(14.dp),
                                color = colors.background.copy(alpha = 0.65f),
                                borderColor = colors.border,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(Icons.Filled.KeyboardCommandKey, null, tint = colors.primary, modifier = Modifier.size(17.dp))
                                        Text("Command Palette", style = MaterialTheme.typography.labelLarge, color = colors.foreground)
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(7.dp),
                                        color = colors.secondary,
                                        border = BorderStroke(1.dp, colors.border),
                                    ) {
                                        Text(
                                            text = "Ctrl+K",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = colors.mutedForeground,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                StudioInteractiveSurface(
                                    onClick = onCycleSkin,
                                    shape = RoundedCornerShape(14.dp),
                                    color = colors.background.copy(alpha = 0.65f),
                                    borderColor = colors.border,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Icon(Icons.Filled.Palette, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                            Text(
                                                text = skin.label,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = colors.foreground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Box(modifier = Modifier.size(7.dp).background(skinPalette.background, CircleShape))
                                            Box(modifier = Modifier.size(7.dp).background(skinPalette.primary, CircleShape))
                                        }
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onToggleZenMode,
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (zenMode) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.65f),
                                    borderColor = if (zenMode) colors.primary.copy(alpha = 0.52f) else colors.border,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (zenMode) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                                contentDescription = null,
                                                tint = if (zenMode) colors.primary else colors.mutedForeground,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = "Zen Mode",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (zenMode) colors.primary else colors.foreground,
                                            )
                                        }
                                        if (zenMode) {
                                            Icon(Icons.Filled.Check, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                                        } else {
                                            Text(
                                                text = "Ctrl+\\",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.5.sp,
                                                color = colors.mutedForeground,
                                            )
                                        }
                                    }
                                }
                            }

                            StudioInteractiveSurface(
                                onClick = onOpenContextOrShortcuts,
                                shape = RoundedCornerShape(14.dp),
                                color = colors.background.copy(alpha = 0.65f),
                                borderColor = colors.border,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (hasActiveConversation) Icons.Filled.Terminal else Icons.Filled.Keyboard,
                                            contentDescription = null,
                                            tint = colors.primary,
                                            modifier = Modifier.size(17.dp),
                                        )
                                        Text(
                                            text = if (hasActiveConversation) "Context Window Manager" else "Slash Templates & Pintasan",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.foreground,
                                        )
                                    }
                                    Icon(Icons.Filled.ChevronRight, null, tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                                }
                            }
                        }

                        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PulsingStatusDot(
                                    color = if (readyCount > 0) colors.emerald else colors.amber,
                                    active = readyCount > 0,
                                    size = 8.dp,
                                )
                                Text(
                                    text = keysSummaryText,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = if (readyCount > 0) colors.emerald else colors.amber,
                                )
                            }

                            StudioInteractiveSurface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onOpenSettings()
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = colors.secondary,
                                borderColor = colors.border,
                                pressedScale = 0.94f,
                                modifier = Modifier.testTag("hub_settings_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(Icons.Filled.Settings, null, tint = colors.primary, modifier = Modifier.size(15.dp))
                                    Text("Settings", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderStreamingShimmerBar(
    accent: Color,
    trackColor: Color,
) {
    val inf = rememberInfiniteTransition(label = "header_stream_bar")
    val offset by inf.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(1150, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "stream_shimmer_x",
    )
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp),
    ) {
        drawRect(color = trackColor)
        val bandWidth = size.width * 0.42f
        val startX = (size.width * offset) - bandWidth / 2f
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color.Transparent,
                    accent.copy(alpha = 0.85f),
                    accent,
                    accent.copy(alpha = 0.85f),
                    Color.Transparent,
                ),
                startX = startX,
                endX = startX + bandWidth,
            ),
            topLeft = Offset(startX.coerceAtLeast(0f), 0f),
            size = size.copy(
                width = (bandWidth).coerceAtMost(size.width),
            ),
        )
    }
}

@Composable
private fun HubToolTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "hub_tile_scale",
    )
    val border by animateColorAsState(
        targetValue = if (pressed) accent.copy(alpha = 0.55f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "hub_tile_border",
    )

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.background.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, border),
        modifier = modifier
            .scale(scale)
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(accent.copy(alpha = 0.14f), RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
            }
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
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.5.sp,
                    color = colors.mutedForeground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ActiveSessionPopoverDialog(
    conversation: Conversation,
    currentModelInfo: ModelInfo,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onTogglePin: () -> Unit,
    onOpenContextManager: () -> Unit,
    onExportMarkdown: () -> Unit,
    onExportJson: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val isEmergent = conversation.builderMode == BuilderMode.EMERGENT
    val accent = when {
        conversation.pinned -> colors.amber
        isEmergent -> colors.emerald
        else -> colors.primary
    }
    val totalPrompt = remember(conversation.messages) {
        conversation.messages.sumOf { it.usage?.promptTokenCount ?: 0 }
    }
    val totalOut = remember(conversation.messages) {
        conversation.messages.sumOf { it.usage?.candidatesTokenCount ?: 0 }
    }
    val totalCost = remember(conversation.messages, conversation.model) {
        conversation.messages.sumOf {
            ModelCatalog.estimateCostNumber(it.model ?: conversation.model, it.usage)
        }
    }
    val filesCount = conversation.workspace?.files?.size ?: 0

    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        animProgress.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val p = animProgress.value
    val popScale = 0.94f + (0.06f * p)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.50f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .statusBarsPadding()
                .padding(top = 54.dp, start = 14.dp, end = 14.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.popover,
                border = BorderStroke(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(
                            accent.copy(alpha = 0.36f),
                            colors.border,
                            colors.border.copy(alpha = 0.6f),
                        ),
                    ),
                ),
                shadowElevation = 28.dp,
                modifier = Modifier
                    .widthIn(min = 290.dp, max = 400.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = popScale
                        scaleY = popScale
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        accent.copy(alpha = 0.14f),
                                        accent.copy(alpha = 0.04f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.3f, 0f),
                                    radius = size.width * 0.72f,
                                ),
                                radius = size.width * 0.72f,
                                center = Offset(size.width * 0.3f, 0f),
                            )
                        },
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StudioGradientHairline(accent = accent, alpha = 0.85f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(15.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // Session Hero Info Row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(accent.copy(alpha = 0.22f), accent.copy(alpha = 0.08f)),
                                                ),
                                                RoundedCornerShape(12.dp),
                                            )
                                            .border(1.dp, accent.copy(alpha = 0.34f), RoundedCornerShape(12.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = when {
                                                conversation.pinned -> Icons.Filled.PushPin
                                                isEmergent -> Icons.Filled.RocketLaunch
                                                else -> Icons.Filled.AutoAwesome
                                            },
                                            contentDescription = null,
                                            tint = accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            text = conversation.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.foreground,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = accent.copy(alpha = 0.14f),
                                                border = BorderStroke(1.dp, accent.copy(alpha = 0.32f)),
                                            ) {
                                                Text(
                                                    text = if (isEmergent) "EMERGENT E1" else "AI CHAT",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = accent,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp),
                                                )
                                            }
                                            Text(
                                                text = currentModelInfo.name,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.mutedForeground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onDismiss,
                                    shape = CircleShape,
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                    pressedScale = 0.88f,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Filled.Close, "Tutup", tint = colors.mutedForeground, modifier = Modifier.size(15.dp))
                                    }
                                }
                            }

                            // Session Telemetry Bento Strip
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SessionStatTile(
                                    label = "Pesan",
                                    value = "${conversation.messages.size}",
                                    accent = colors.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                SessionStatTile(
                                    label = "Token",
                                    value = StudioFormatUtils.formatCompactTokens(totalPrompt + totalOut),
                                    accent = colors.violet,
                                    modifier = Modifier.weight(1f),
                                )
                                SessionStatTile(
                                    label = if (filesCount > 0) "File / Biaya" else "Est. Biaya",
                                    value = if (totalCost <= 0.0) {
                                        if (filesCount > 0) "${filesCount}f" else "$0.00"
                                    } else {
                                        "$${"%.4f".format(totalCost)}"
                                    },
                                    accent = colors.emerald,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                            Text(
                                text = "KELOLA SESI",
                                style = MaterialTheme.typography.labelSmall,
                                letterSpacing = 0.9.sp,
                                color = colors.mutedForeground,
                            )

                            // Primary Quick Toggle Tiles: Sematkan & Ubah Judul
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val pinActive = conversation.pinned
                                StudioInteractiveSurface(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onTogglePin()
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (pinActive) colors.amber.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.68f),
                                    borderColor = if (pinActive) colors.amber.copy(alpha = 0.55f) else colors.border,
                                    pressedScale = 0.96f,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .background(
                                                    (if (pinActive) colors.amber else colors.mutedForeground).copy(alpha = 0.14f),
                                                    RoundedCornerShape(9.dp),
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.PushPin,
                                                contentDescription = null,
                                                tint = if (pinActive) colors.amber else colors.foreground,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = if (pinActive) "Tersemat" else "Sematkan",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (pinActive) colors.amber else colors.foreground,
                                                maxLines = 1,
                                            )
                                            Text(
                                                text = if (pinActive) "Ketuk lepas pin" else "Prioritas atas",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = colors.mutedForeground,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onRename,
                                    shape = RoundedCornerShape(14.dp),
                                    color = colors.background.copy(alpha = 0.68f),
                                    borderColor = colors.border,
                                    pressedScale = 0.96f,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(9.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Filled.Edit, null, tint = colors.primary, modifier = Modifier.size(15.dp))
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Ubah Judul",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.foreground,
                                                maxLines = 1,
                                            )
                                            Text(
                                                text = "Ganti nama",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = colors.mutedForeground,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }

                            // Context Manager shortcut row
                            StudioInteractiveSurface(
                                onClick = onOpenContextManager,
                                shape = RoundedCornerShape(14.dp),
                                color = colors.background.copy(alpha = 0.68f),
                                borderColor = colors.border,
                                pressedScale = 0.975f,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Icon(Icons.Filled.Memory, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                        Text(
                                            text = "Context Window & Ringkasan",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.foreground,
                                        )
                                    }
                                    Icon(Icons.Filled.ChevronRight, null, tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                                }
                            }

                            HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

                            // Export Dual Strip
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                StudioSecondaryButton(
                                    text = "Export .md",
                                    icon = Icons.Filled.FileUpload,
                                    tint = colors.foreground,
                                    onClick = onExportMarkdown,
                                    modifier = Modifier.weight(1f),
                                )
                                StudioSecondaryButton(
                                    text = "Export .json",
                                    icon = Icons.Filled.Code,
                                    tint = colors.primary,
                                    borderColor = colors.primary.copy(alpha = 0.36f),
                                    onClick = onExportJson,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.background.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = colors.mutedForeground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 12.5.sp,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ContextTelemetryPopoverDialog(
    telemetry: ContextTelemetry,
    onDismiss: () -> Unit,
    onOpenContextManager: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val accent = when {
        telemetry.isOverFreeTier -> colors.amber
        telemetry.isCompacted -> colors.emerald
        else -> colors.primary
    }
    val fillFraction = (telemetry.usagePct / 100f).coerceIn(0.03f, 1f)
    val animatedFill by animateFloatAsState(
        targetValue = fillFraction,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "ctx_bar_fill",
    )

    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        animProgress.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val p = animProgress.value
    val popScale = 0.94f + (0.06f * p)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.48f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .statusBarsPadding()
                .padding(top = 54.dp, start = 16.dp, end = 12.dp),
            contentAlignment = Alignment.TopEnd,
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.popover,
                border = BorderStroke(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(accent.copy(alpha = 0.35f), colors.border),
                    ),
                ),
                shadowElevation = 26.dp,
                modifier = Modifier
                    .widthIn(min = 270.dp, max = 350.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = popScale
                        scaleY = popScale
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StudioGradientHairline(accent = accent, alpha = 0.8f)
                    Column(
                        modifier = Modifier.padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .background(accent.copy(alpha = 0.14f), RoundedCornerShape(9.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Filled.Memory, null, tint = accent, modifier = Modifier.size(16.dp))
                                }
                                Column {
                                    Text(
                                        text = "Context Telemetry",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.foreground,
                                    )
                                    Text(
                                        text = telemetry.modeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.mutedForeground,
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = accent.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, accent.copy(alpha = 0.36f)),
                            ) {
                                Text(
                                    text = "${telemetry.usagePct}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    color = accent,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(colors.background),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(animatedFill)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(50))
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(accent, lerp(accent, colors.violet, 0.28f)),
                                            ),
                                        ),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${StudioFormatUtils.formatCompactTokens(telemetry.tokenEstimate)} terpakai",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.foreground,
                                )
                                Text(
                                    text = "Limit ${StudioFormatUtils.formatCompactTokens(telemetry.contextLimit)} tok",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.mutedForeground,
                                )
                            }
                        }

                        if (telemetry.isOverFreeTier) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.amber.copy(alpha = 0.11f),
                                border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.35f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Filled.Warning, null, tint = colors.amber, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = "Melebihi batas 250k TPM Free Tier. Aktifkan Smart Rolling atau ringkas konteks.",
                                        style = MaterialTheme.typography.labelSmall,
                                        lineHeight = 15.sp,
                                        color = colors.amber,
                                    )
                                }
                            }
                        }

                        StudioPrimaryButton(
                            text = "Buka Context Manager",
                            icon = Icons.Filled.Terminal,
                            accent = accent,
                            onClick = onOpenContextManager,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContextGaugeRing(pct: Int, warning: Boolean, compacted: Boolean) {
    val colors = LocalStudioColors.current
    val strokeColor = when {
        warning -> colors.amber
        compacted -> colors.emerald
        else -> colors.primary
    }
    val animatedSweep by animateFloatAsState(
        targetValue = ((pct.coerceIn(5, 100)) / 100f) * 360f,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "gauge_sweep",
    )
    Canvas(modifier = Modifier.size(15.dp)) {
        drawArc(
            color = strokeColor.copy(alpha = 0.22f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            style = Stroke(width = 2.3.dp.toPx(), cap = StrokeCap.Round),
        )
        drawArc(
            color = strokeColor,
            startAngle = -90f,
            sweepAngle = animatedSweep,
            useCenter = false,
            style = Stroke(width = 2.3.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun StreamEqualizerStopPill(
    tps: Double?,
    showTps: Boolean,
    statusText: String,
    height: androidx.compose.ui.unit.Dp,
    onStop: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.93f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "hdr_stop_scale",
    )
    val inf = rememberInfiniteTransition(label = "eq")
    val h1 by inf.animateFloat(0.35f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "b1")
    val h2 by inf.animateFloat(0.95f, 0.3f, infiniteRepeatable(tween(510), RepeatMode.Reverse), label = "b2")
    val h3 by inf.animateFloat(0.45f, 0.9f, infiniteRepeatable(tween(370), RepeatMode.Reverse), label = "b3")
    val pulseGlow by inf.animateFloat(0.32f, 0.72f, infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "stop_glow")

    Surface(
        shape = RoundedCornerShape(50),
        color = colors.destructive.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, colors.destructive.copy(alpha = pulseGlow)),
        modifier = Modifier
            .scale(scale)
            .height(height)
            .clip(RoundedCornerShape(50))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) { onStop() }
            .testTag("header_stop_stream_button"),
    ) {
        Row(
            modifier = Modifier.padding(start = 9.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.height(12.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                listOf(h1, h2, h3).forEach { frac ->
                    Box(
                        modifier = Modifier
                            .width(2.5.dp)
                            .height((12 * frac).dp)
                            .background(colors.primary, CircleShape),
                    )
                }
            }
            if (showTps && tps != null && tps > 0.0 && statusText.isBlank()) {
                Text(
                    text = "${tps.toInt()}/s",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = colors.foreground,
                )
            }
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .background(colors.destructive, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Stop,
                    contentDescription = stringResource(R.string.action_stop),
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}
