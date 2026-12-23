package com.adamstudio.workspace.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Hub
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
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
    activeConnectorsCount: Int = 0,
    onDismiss: () -> Unit,
    onSelectModel: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenGitHub: () -> Unit,
    onOpenConnectors: () -> Unit = {},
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
    val innerTileColor = if (colors.isDark) colors.cardElevated else colors.secondary.copy(alpha = 0.72f)
    val keysAccent = if (readyCount > 0) colors.emerald else colors.amber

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
                .background(Color.Black.copy(alpha = (if (colors.isDark) 0.56f else 0.34f) * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .statusBarsPadding()
                .padding(top = 52.dp, end = 12.dp, start = 14.dp, bottom = 20.dp),
            contentAlignment = Alignment.TopEnd,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.popover,
                border = BorderStroke(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            colors.primary.copy(alpha = if (colors.isDark) 0.42f else 0.28f),
                            colors.border,
                        ),
                    ),
                ),
                shadowElevation = if (colors.isDark) 24.dp else 14.dp,
                modifier = Modifier
                    .widthIn(min = 280.dp, max = 380.dp)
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        colors.primary.copy(alpha = if (colors.isDark) 0.14f else 0.06f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.25f, 0f),
                                    radius = size.width * 0.72f,
                                ),
                                radius = size.width * 0.72f,
                                center = Offset(size.width * 0.25f, 0f),
                            )
                        }
                        .verticalScroll(rememberScrollState()),
                ) {
                    StudioGradientHairline(accent = colors.primary, alpha = 0.85f, height = 1.5.dp)

                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // 1. Active Model Hero Card (clean, full-width, zero duplicate skin pill)
                        StudioInteractiveSurface(
                            onClick = onSelectModel,
                            shape = RoundedCornerShape(16.dp),
                            color = innerTileColor,
                            borderColor = colors.primary.copy(alpha = if (colors.isDark) 0.28f else 0.22f),
                            pressedBorderColor = colors.primary.copy(alpha = 0.62f),
                            pressedScale = 0.975f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("hub_model_selector_card"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(11.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .background(
                                            Brush.linearGradient(
                                                listOf(
                                                    colors.primary.copy(alpha = 0.24f),
                                                    colors.violet.copy(alpha = 0.16f),
                                                ),
                                            ),
                                            RoundedCornerShape(12.dp),
                                        )
                                        .border(
                                            0.9.dp,
                                            colors.primary.copy(alpha = 0.36f),
                                            RoundedCornerShape(12.dp),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AutoAwesome,
                                        contentDescription = null,
                                        tint = colors.primary,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = currentModelInfo.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = buildAnnotatedString {
                                            append(if (activeKeyCount > 0) "$readyCount Keys aktif  ·  " else "0 Keys  ·  ")
                                            withStyle(
                                                SpanStyle(
                                                    color = colors.primary,
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                            ) {
                                                append(thinkLabel)
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 11.sp,
                                        color = colors.mutedForeground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .background(colors.background.copy(alpha = if (colors.isDark) 0.65f else 0.9f), CircleShape)
                                        .border(0.75.dp, colors.border, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ChevronRight,
                                        contentDescription = "Pilih model",
                                        tint = colors.mutedForeground,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }

                        // 2. Section: WORKSPACE & TOOLS (crisp 2x2 mobile bento grid)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            HubSectionHeader("WORKSPACE & TOOLS")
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
                            HubToolTile(
                                icon = Icons.Filled.Hub,
                                title = "Connectors (MCP)",
                                subtitle = if (activeConnectorsCount > 0) {
                                    "$activeConnectorsCount konektor aktif"
                                } else {
                                    "Composio · Gmail, Sheets & lainnya"
                                },
                                accent = colors.emerald,
                                onClick = onOpenConnectors,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("hub_connectors_tile"),
                            )
                        }

                        // 3. Section: TAMPILAN & KONTROL (mobile-first, ZERO desktop Ctrl+K / Ctrl+\ shortcuts)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            HubSectionHeader("TAMPILAN & KONTROL")

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                // Single unified Theme Switcher tile
                                StudioInteractiveSurface(
                                    onClick = onCycleSkin,
                                    shape = RoundedCornerShape(14.dp),
                                    color = innerTileColor,
                                    borderColor = colors.border,
                                    pressedBorderColor = colors.primary.copy(alpha = 0.55f),
                                    pressedScale = 0.96f,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 52.dp)
                                        .testTag("hub_theme_button"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 11.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .background(colors.primary.copy(alpha = 0.13f), RoundedCornerShape(9.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Filled.Palette, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(1.dp),
                                        ) {
                                            Text(
                                                text = skin.label,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.foreground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(6.dp)
                                                        .background(skinPalette.background, CircleShape)
                                                        .border(0.6.dp, colors.border, CircleShape),
                                                )
                                                Box(modifier = Modifier.size(6.dp).background(skinPalette.primary, CircleShape))
                                                Box(modifier = Modifier.size(6.dp).background(skinPalette.emerald, CircleShape))
                                            }
                                        }
                                    }
                                }

                                // Clean Zen Mode toggle tile (no desktop shortcut text)
                                StudioInteractiveSurface(
                                    onClick = onToggleZenMode,
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (zenMode) colors.primary.copy(alpha = 0.14f) else innerTileColor,
                                    borderColor = if (zenMode) colors.primary.copy(alpha = 0.52f) else colors.border,
                                    pressedBorderColor = colors.primary.copy(alpha = 0.65f),
                                    pressedScale = 0.96f,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 52.dp)
                                        .testTag("hub_zen_mode_button"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 11.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .background(
                                                    if (zenMode) colors.primary.copy(alpha = 0.2f) else colors.mutedForeground.copy(alpha = 0.12f),
                                                    RoundedCornerShape(9.dp),
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = if (zenMode) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                                contentDescription = null,
                                                tint = if (zenMode) colors.primary else colors.foreground.copy(alpha = 0.85f),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(1.dp),
                                        ) {
                                            Text(
                                                text = "Zen Mode",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (zenMode) colors.primary else colors.foreground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = if (zenMode) "Aktif" else "Layar fokus",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = if (zenMode) colors.primary.copy(alpha = 0.85f) else colors.mutedForeground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (zenMode) {
                                            Icon(Icons.Filled.Check, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                                        }
                                    }
                                }
                            }

                            // Unified Grouped Action Panel (mobile-native, zero keyboard shortcut chips)
                            Surface(
                                shape = RoundedCornerShape(15.dp),
                                color = innerTileColor,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    HubActionRow(
                                        icon = Icons.Filled.KeyboardCommandKey,
                                        title = "Command Palette",
                                        subtitle = "Cari aksi, mode & alat cepat",
                                        accent = colors.primary,
                                        onClick = onOpenCommandPalette,
                                        testTag = "hub_command_palette_row",
                                    )
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                        color = colors.border.copy(alpha = 0.65f),
                                    )
                                    HubActionRow(
                                        icon = if (hasActiveConversation) Icons.Filled.Terminal else Icons.Filled.Keyboard,
                                        title = if (hasActiveConversation) "Context Window Manager" else "Templat Slash",
                                        subtitle = if (hasActiveConversation) "Atur memori & token percakapan" else "Gunakan perintah /cepat di kolom ketik",
                                        accent = colors.violet,
                                        onClick = onOpenContextOrShortcuts,
                                        testTag = "hub_context_or_templates_row",
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                        // 4. Footer Status Pill + Settings CTA
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = keysAccent.copy(alpha = 0.11f),
                                border = BorderStroke(0.85.dp, keysAccent.copy(alpha = 0.30f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    PulsingStatusDot(
                                        color = keysAccent,
                                        active = readyCount > 0,
                                        size = 7.dp,
                                    )
                                    Text(
                                        text = keysSummaryText,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = keysAccent,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }

                            StudioInteractiveSurface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onOpenSettings()
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = colors.primary,
                                borderColor = colors.primary,
                                pressedBorderColor = colors.primary.copy(alpha = 0.7f),
                                pressedScale = 0.94f,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("hub_settings_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Settings,
                                        contentDescription = null,
                                        tint = colors.primaryForeground,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = "Settings",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primaryForeground,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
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
private fun HubSectionHeader(title: String) {
    val colors = LocalStudioColors.current
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.9.sp,
        color = colors.mutedForeground,
        modifier = Modifier.padding(horizontal = 2.dp),
    )
}

@Composable
private fun HubActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .background(accent.copy(alpha = 0.13f), RoundedCornerShape(9.dp))
                .border(0.75.dp, accent.copy(alpha = 0.24f), RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontSize = 13.sp,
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
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = colors.mutedForeground,
            modifier = Modifier.size(17.dp),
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
        targetValue = if (pressed) accent.copy(alpha = 0.58f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "hub_tile_border",
    )
    val tileBg = if (colors.isDark) colors.cardElevated else colors.secondary.copy(alpha = 0.72f)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = tileBg,
        border = BorderStroke(1.dp, border),
        modifier = modifier
            .heightIn(min = 56.dp)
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
                    .size(34.dp)
                    .background(accent.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                    .border(0.75.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(16.dp))
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontSize = 12.5.sp,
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
