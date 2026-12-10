package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelInfo
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.paletteForSkin
import kotlinx.coroutines.launch

@Composable
internal fun StudioHubPopoverDialog(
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
