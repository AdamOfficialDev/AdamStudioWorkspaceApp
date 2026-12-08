package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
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
    var selectedCategory by remember { mutableStateOf("all") }

    val categories = listOf(
        "all" to "All",
        "build" to "Build",
        "coding" to "Coding",
        "design" to "UI/Design",
        "agentic" to "Agentic",
    )

    val visiblePrompts = remember(selectedCategory, builderMode) {
        val base = if (selectedCategory == "all") {
            PersonaCatalog.STARTER_PROMPTS
        } else {
            PersonaCatalog.STARTER_PROMPTS.filter { it.category == selectedCategory }
        }
        if (builderMode == BuilderMode.EMERGENT) {
            base.sortedByDescending { it.builderMode == BuilderMode.EMERGENT }
        } else {
            base
        }
    }

    val readyCount = keyPoolSummary?.ready ?: activeKeyCount
    val totalCount = keyPoolSummary?.total ?: activeKeyCount

    Box(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top Status Pills Row matching Screenshot 4
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                StudioInteractiveSurface(
                    onClick = { onOpenDialog(StudioDialog.ModelSelector) },
                    shape = RoundedCornerShape(50),
                    color = colors.card,
                    borderColor = colors.border,
                    pressedScale = 0.95f,
                    modifier = Modifier.testTag("welcome_model_pill"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Filled.Memory, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                        Text(
                            text = currentModelInfo.id,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.5.sp,
                            color = colors.foreground,
                        )
                        if (thinkingEnabled && thinkingLevel != ThinkingLevel.OFF) {
                            val thinkLabel = ModelCatalog.THINKING_LEVEL_META[thinkingLevel]?.label ?: thinkingLevel.id
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(Icons.Filled.Psychology, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                                Text(
                                    text = thinkLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary,
                                )
                            }
                        }
                    }
                }

                StudioInteractiveSurface(
                    onClick = { onOpenDialog(StudioDialog.Settings(initialTab = 0)) },
                    shape = RoundedCornerShape(50),
                    color = if (activeKeyCount > 0) colors.emerald.copy(alpha = 0.10f) else colors.amber.copy(alpha = 0.12f),
                    borderColor = if (activeKeyCount > 0) colors.emerald.copy(alpha = 0.34f) else colors.amber.copy(alpha = 0.42f),
                    pressedBorderColor = if (activeKeyCount > 0) colors.emerald else colors.amber,
                    pressedScale = 0.95f,
                    modifier = Modifier.testTag("welcome_key_status_pill"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PulsingStatusDot(
                            color = if (readyCount > 0) colors.emerald else colors.amber,
                            active = readyCount > 0,
                            size = 7.dp,
                        )
                        Text(
                            text = if (activeKeyCount > 0) "$readyCount/$totalCount Keys Ready" else "Setup API Key",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.5.sp,
                            color = if (activeKeyCount > 0) colors.emerald else colors.amber,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // App Badge Pill matching Screenshot 4 ("PWA App" -> "Android App")
            Surface(
                shape = RoundedCornerShape(50),
                color = colors.primary.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.30f)),
            ) {
                Text(
                    text = "Studio App",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.primary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }

            Spacer(Modifier.height(14.dp))

            // Center Brand Emblem (A✦ rounded blue square with glow)
            AdamStudioBrandMark(
                size = 64.dp,
                cornerRadius = 18.dp,
                showGlow = true,
            )

            Spacer(Modifier.height(14.dp))

            Text(
                text = "Adam Studio Workspace",
                style = MaterialTheme.typography.displaySmall,
                fontSize = 25.sp,
                fontWeight = FontWeight.Bold,
                color = colors.foreground,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Workspace multimodal dengan Live Thinking, Multi-Key Pool, Emergent App Builder, dan GitHub IDE dalam satu tempat.",
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 13.sp,
                lineHeight = 18.5.sp,
                color = colors.mutedForeground,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 440.dp),
            )

            // Missing API Key Setup Card
            if (activeKeyCount == 0) {
                Spacer(Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.amber.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.38f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Filled.Key, null, tint = colors.amber, modifier = Modifier.size(20.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.missing_keys_banner_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.amber,
                            )
                            Text(
                                text = stringResource(R.string.missing_keys_banner_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.mutedForeground,
                            )
                        }
                        StudioInteractiveSurface(
                            onClick = { onOpenDialog(StudioDialog.Settings(initialTab = 0)) },
                            shape = RoundedCornerShape(10.dp),
                            color = colors.amber.copy(alpha = 0.22f),
                            borderColor = colors.amber.copy(alpha = 0.45f),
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

            Spacer(Modifier.height(20.dp))

            // 3-Column Mode Cards matching Screenshot 4: [AI Chat] [Emergent E1] [Studio IDE]
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                CompactModeTile(
                    title = stringResource(R.string.mode_chat),
                    selected = builderMode == BuilderMode.CHAT,
                    accent = colors.primary,
                    icon = Icons.Filled.ChatBubble,
                    onClick = { onSelectBuilderMode(BuilderMode.CHAT) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_mode_chat"),
                )
                CompactModeTile(
                    title = stringResource(R.string.mode_emergent),
                    selected = builderMode == BuilderMode.EMERGENT,
                    accent = colors.emerald,
                    icon = Icons.Filled.RocketLaunch,
                    onClick = { onSelectBuilderMode(BuilderMode.EMERGENT) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_mode_emergent"),
                )
                CompactModeTile(
                    title = "Studio IDE",
                    selected = false,
                    accent = colors.violet,
                    icon = Icons.Filled.Devices,
                    onClick = onOpenWorkspace,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_mode_ide"),
                )
            }

            Spacer(Modifier.height(10.dp))

            // 3-Column Quick Action Pills matching Screenshot 4: [Repo GitHub] [Impor AI Stu...] [Commands]
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickActionPill(
                    label = "Repo GitHub",
                    icon = Icons.Filled.Source,
                    accent = colors.primary,
                    highlighted = true,
                    onClick = { onOpenDialog(StudioDialog.GitHubConnector) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_github_button"),
                )
                QuickActionPill(
                    label = "Impor AI Stu…",
                    icon = Icons.Filled.UploadFile,
                    accent = colors.primary,
                    highlighted = false,
                    onClick = { onOpenDialog(StudioDialog.ImportChat) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_import_button"),
                )
                QuickActionPill(
                    label = "Command",
                    icon = Icons.Filled.KeyboardCommandKey,
                    accent = colors.emerald,
                    highlighted = false,
                    onClick = { onOpenDialog(StudioDialog.CommandPalette) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_command_button"),
                )
            }

            Spacer(Modifier.height(22.dp))

            // Centered Segmented Category Pill Bar matching Screenshot 4
            Surface(
                shape = RoundedCornerShape(50),
                color = colors.card,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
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
                            targetValue = if (selected) colors.primary else Color.Transparent,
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
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Starter Prompt Cards matching Screenshot 4
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                visiblePrompts.forEach { item ->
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
    }
}

@Composable
private fun CompactModeTile(
    title: String,
    selected: Boolean,
    accent: Color,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val bgColor by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.10f) else colors.card,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mode_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.78f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mode_border",
    )
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        borderColor = borderColor,
        pressedBorderColor = accent,
        borderWidth = if (selected) 1.5.dp else 1.dp,
        pressedScale = 0.96f,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            AnimatedVisibility(visible = selected) {
                StudioGradientHairline(accent = accent, alpha = 0.7f)
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(
                            if (selected) accent else colors.secondary,
                            RoundedCornerShape(10.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (selected) colors.primaryForeground else colors.mutedForeground,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontSize = 13.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QuickActionPill(
    label: String,
    icon: ImageVector,
    accent: Color,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(13.dp),
        color = if (highlighted) accent.copy(alpha = 0.09f) else colors.card,
        borderColor = if (highlighted) accent.copy(alpha = 0.45f) else colors.border,
        pressedBorderColor = accent,
        pressedScale = 0.95f,
        modifier = modifier.height(42.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(15.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontSize = 12.sp,
                color = if (highlighted) colors.primary else colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StarterPromptCard(
    item: StarterPromptItem,
    onSend: () -> Unit,
    onPrefill: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val accent = when {
        item.builderMode == BuilderMode.EMERGENT -> colors.emerald
        item.category == "design" -> colors.primary
        item.category == "agentic" -> colors.violet
        else -> colors.primary
    }
    val icon = when {
        item.builderMode == BuilderMode.EMERGENT -> Icons.Filled.RocketLaunch
        item.category == "design" -> Icons.Filled.Layers
        else -> Icons.Filled.Code
    }
    val categoryBadge = when (item.category) {
        "design" -> "UI/Design"
        "build" -> "Build"
        "coding" -> "Coding"
        "agentic" -> "Agentic"
        else -> item.category
    }

    StudioInteractiveSurface(
        onClick = onSend,
        shape = RoundedCornerShape(18.dp),
        color = colors.card,
        borderColor = colors.border,
        pressedBorderColor = accent.copy(alpha = 0.6f),
        pressedScale = 0.975f,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("starter_card_${item.id}"),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(accent.copy(alpha = 0.13f), RoundedCornerShape(11.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.background.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Text(
                            text = categoryBadge,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = colors.secondary,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onPrefill()
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = "Edit di Composer",
                                tint = colors.mutedForeground,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Filled.NorthEast,
                        contentDescription = "Kirim Prompt",
                        tint = accent,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodySmall,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = colors.mutedForeground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
