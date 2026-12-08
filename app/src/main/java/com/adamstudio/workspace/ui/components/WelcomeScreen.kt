package com.adamstudio.workspace.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Source
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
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
        "design" to "Design",
        "coding" to "Coding",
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top Status Pills
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.card,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpenDialog(StudioDialog.ModelSelector) }
                        .testTag("welcome_model_pill"),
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
                            color = colors.foreground,
                        )
                        if (thinkingEnabled && thinkingLevel != ThinkingLevel.OFF) {
                            Row(
                                modifier = Modifier
                                    .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(50))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(Icons.Filled.Psychology, null, tint = colors.primary, modifier = Modifier.size(11.dp))
                                Text(
                                    text = thinkingLevel.id,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.primary,
                                )
                            }
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (activeKeyCount > 0) colors.emerald.copy(alpha = 0.1f) else colors.amber.copy(alpha = 0.12f),
                    border = BorderStroke(
                        1.dp,
                        if (activeKeyCount > 0) colors.emerald.copy(alpha = 0.35f) else colors.amber.copy(alpha = 0.4f),
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpenDialog(StudioDialog.Settings(initialTab = 0)) }
                        .testTag("welcome_key_status_pill"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(if (readyCount > 0) colors.emerald else colors.amber, CircleShape),
                        )
                        Text(
                            text = if (activeKeyCount > 0) "$readyCount/$activeKeyCount Keys" else "Setup API Key",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (activeKeyCount > 0) colors.emerald else colors.amber,
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // Hero Brand Logo
            BrandHeroEmblem()

            Spacer(Modifier.height(14.dp))

            Text(
                text = "Adam Studio Workspace",
                style = MaterialTheme.typography.headlineMedium,
                color = colors.foreground,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Workspace AI engineering Android dengan Live Thinking, Multi-Key Rotation, Emergent Multi-File IDE, GitHub Sync, & Daytona Cloud VM.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.mutedForeground,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 460.dp),
            )

            // Missing API Key Setup Card
            if (activeKeyCount == 0) {
                Spacer(Modifier.height(16.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.amber.copy(alpha = 0.11f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Filled.Key, null, tint = colors.amber, modifier = Modifier.size(22.dp))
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
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.amber.copy(alpha = 0.22f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onOpenDialog(StudioDialog.Settings(initialTab = 0)) }
                                .testTag("welcome_setup_key_button"),
                        ) {
                            Text(
                                text = "Atur",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.amber,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            // 2-Mode Switcher Cards (AI Chat vs Emergent E1)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ModeSelectorCard(
                    title = stringResource(R.string.mode_chat),
                    tag = "SSE Direct",
                    description = "Reasoning, Canvas Artifacts & Search",
                    selected = builderMode == BuilderMode.CHAT,
                    accent = colors.primary,
                    icon = Icons.Filled.ChatBubble,
                    onClick = { onSelectBuilderMode(BuilderMode.CHAT) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_mode_chat"),
                )
                ModeSelectorCard(
                    title = stringResource(R.string.mode_emergent),
                    tag = "App Builder",
                    description = "Clarify → Plan → Multi-File IDE",
                    selected = builderMode == BuilderMode.EMERGENT,
                    accent = colors.emerald,
                    icon = Icons.Filled.RocketLaunch,
                    onClick = { onSelectBuilderMode(BuilderMode.EMERGENT) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("welcome_mode_emergent"),
                )
            }

            Spacer(Modifier.height(10.dp))

            // Quick Connect Actions (GitHub + Import)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.primary.copy(alpha = 0.09f),
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onOpenDialog(StudioDialog.GitHubConnector) }
                        .testTag("welcome_github_button"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(Icons.Filled.Source, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                        Text("Repo GitHub", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.card,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onOpenDialog(StudioDialog.ImportChat) }
                        .testTag("welcome_import_button"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(Icons.Filled.FileUpload, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                        Text("Impor History", style = MaterialTheme.typography.labelLarge, color = colors.foreground)
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // Category Filter Tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                categories.forEach { (catId, label) ->
                    FilterChip(
                        selected = selectedCategory == catId,
                        onClick = { selectedCategory = catId },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.primary,
                            selectedLabelColor = colors.primaryForeground,
                        ),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Starter Prompt Cards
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
private fun BrandHeroEmblem() {
    val colors = LocalStudioColors.current
    Box(
        modifier = Modifier
            .size(64.dp)
            .background(
                brush = Brush.linearGradient(listOf(colors.primary.copy(alpha = 0.24f), colors.violet.copy(alpha = 0.18f))),
                shape = RoundedCornerShape(18.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(34.dp)) {
            val w = size.width
            val h = size.height
            val path = Path().apply {
                moveTo(w * 0.5f, h * 0.08f)
                lineTo(w * 0.88f, h * 0.86f)
                lineTo(w * 0.66f, h * 0.86f)
                lineTo(w * 0.5f, h * 0.48f)
                lineTo(w * 0.34f, h * 0.86f)
                lineTo(w * 0.12f, h * 0.86f)
                close()
            }
            drawPath(
                path = path,
                color = colors.primary,
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
            )
            drawCircle(
                color = colors.emerald,
                radius = 3.5.dp.toPx(),
                center = Offset(w * 0.5f, h * 0.72f),
            )
        }
    }
}

@Composable
private fun ModeSelectorCard(
    title: String,
    tag: String,
    description: String,
    selected: Boolean,
    accent: androidx.compose.ui.graphics.Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) accent.copy(alpha = 0.10f) else colors.card,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accent.copy(alpha = 0.65f) else colors.border,
        ),
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable { onClick() },
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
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
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = tag,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) accent else colors.mutedForeground,
                    modifier = Modifier
                        .background(colors.background.copy(alpha = 0.6f), RoundedCornerShape(50))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
            Spacer(Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
                maxLines = 2,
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
    val accent = if (item.builderMode == BuilderMode.EMERGENT) colors.emerald else colors.primary

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.card,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable { onSend() }
            .testTag("starter_card_${item.id}"),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(accent.copy(alpha = 0.14f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (item.builderMode == BuilderMode.EMERGENT) Icons.Filled.RocketLaunch else Icons.Filled.Code,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = item.category.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                        )
                        item.badge?.let { badge ->
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onPrefill,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = "Edit di Composer",
                        tint = colors.mutedForeground,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = "Kirim Prompt",
                    tint = colors.primary,
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedForeground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
