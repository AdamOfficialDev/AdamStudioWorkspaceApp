package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun QuickConfigPopoverDialog(
    modelId: String,
    draft: String,
    isEnhancingPrompt: Boolean,
    settings: AppSettings,
    onDismiss: () -> Unit,
    onOpenModelSelector: () -> Unit,
    onOpenTemplates: () -> Unit,
    onEnhancePrompt: () -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onSelectPersona: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val modelInfo = remember(modelId) { ModelCatalog.getModelInfo(modelId) }
    val thinkingCaps = remember(modelId) { ModelCatalog.getModelThinkingCapabilities(modelId) }
    val validThinking = remember(modelId, settings.thinkingLevel) {
        ModelCatalog.resolveValidThinkingLevel(modelId, settings.thinkingLevel)
    }
    val thinkingSwitchOn = thinkingCaps.supported && settings.includeThoughts && validThinking != ThinkingLevel.OFF
    val activePreset = remember(settings.activePersonaId) {
        PersonaCatalog.PRESETS.firstOrNull { it.id == settings.activePersonaId } ?: PersonaCatalog.PRESETS.first()
    }

    val enterAnim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enterAnim.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val p = enterAnim.value

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.52f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.popover,
                border = BorderStroke(
                    width = 0.9.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (colors.isDark) 0.16f else 0.80f),
                            colors.border.copy(alpha = 0.65f),
                        ),
                    ),
                ),
                shadowElevation = 18.dp,
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = (1f - p) * 32f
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
                                        colors.primary.copy(alpha = if (colors.isDark) 0.11f else 0.06f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.5f, 0f),
                                    radius = size.width * 0.85f,
                                ),
                                radius = size.width * 0.85f,
                                center = Offset(size.width * 0.5f, 0f),
                            )
                        },
                ) {
                    Box(modifier = Modifier.padding(top = 10.dp)) {
                        SheetDragHandle()
                    }

                    // Header Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .background(colors.primary.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Filled.Tune, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                            }
                            Column {
                                Text(
                                    text = "Studio Cepat",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                )
                                val statusSummary = buildList {
                                    if (settings.enableGoogleSearch) add("Web")
                                    if (settings.enableUrlContext) add("URL")
                                    if (thinkingSwitchOn) add(ModelCatalog.THINKING_LEVEL_META[validThinking]?.label ?: "Nalar")
                                    if (settings.demoMode) add("Demo")
                                }.ifEmpty { listOf("Standar") }.joinToString(" • ")
                                Text(
                                    text = statusSummary,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.5.sp,
                                    color = colors.mutedForeground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .clickable { onDismiss() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .background(colors.secondary.copy(alpha = 0.72f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Tutup Studio Cepat",
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = colors.border.copy(alpha = 0.40f))

                    val scrollState = rememberScrollState()
                    Column(
                        modifier = Modifier
                            .heightIn(max = 560.dp)
                            .studioVerticalScrollbar(
                                scrollState = scrollState,
                                thumbColor = colors.primary.copy(alpha = 0.55f),
                                width = 2.5.dp,
                                alwaysVisibleWhenScrollable = false,
                            )
                            .verticalScroll(scrollState)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                            // 1. Model AI Selector Card
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "MODEL AI",
                                    style = MaterialTheme.typography.labelSmall,
                                    letterSpacing = 0.85.sp,
                                    color = colors.mutedForeground,
                                )
                                StudioInteractiveSurface(
                                    onClick = onOpenModelSelector,
                                    shape = RoundedCornerShape(15.dp),
                                    color = colors.background.copy(alpha = if (colors.isDark) 0.78f else 0.88f),
                                    borderColor = colors.primary.copy(alpha = 0.36f),
                                    pressedScale = 0.975f,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("quick_config_model_button"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                                                .border(1.dp, colors.primary.copy(alpha = 0.28f), RoundedCornerShape(10.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Filled.AutoAwesome, null, tint = colors.primary, modifier = Modifier.size(17.dp))
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = modelInfo.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.foreground,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (modelInfo.isNew) {
                                                    Surface(
                                                        shape = RoundedCornerShape(50),
                                                        color = colors.emerald.copy(alpha = 0.16f),
                                                        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                                                    ) {
                                                        Text(
                                                            text = "BARU",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = colors.emerald,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                                                        )
                                                    }
                                                }
                                            }
                                            Text(
                                                text = "${modelInfo.contextLabel} • Ketuk untuk ubah",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.5.sp,
                                                color = colors.mutedForeground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Icon(Icons.Filled.ChevronRight, null, tint = colors.mutedForeground, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }

                            // 2. Alat Cepat: Grounding Toggles vs Prompt Actions
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(
                                    text = "ALAT CEPAT",
                                    style = MaterialTheme.typography.labelSmall,
                                    letterSpacing = 0.85.sp,
                                    color = colors.mutedForeground,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    QuickGroundingToggleCard(
                                        icon = Icons.Filled.Public,
                                        label = "Pencarian Web",
                                        active = settings.enableGoogleSearch,
                                        onClick = {
                                            onUpdateSettings(settings.copy(enableGoogleSearch = !settings.enableGoogleSearch))
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    QuickGroundingToggleCard(
                                        icon = Icons.Filled.Link,
                                        label = "Konteks URL",
                                        active = settings.enableUrlContext,
                                        onClick = {
                                            onUpdateSettings(settings.copy(enableUrlContext = !settings.enableUrlContext))
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    QuickActionPillButton(
                                        icon = Icons.Filled.Edit,
                                        label = "Templat",
                                        hint = "Slash",
                                        enabled = true,
                                        accent = colors.foreground,
                                        onClick = onOpenTemplates,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val canEnhance = draft.trim().length >= 3 && !isEnhancingPrompt
                                    QuickActionPillButton(
                                        icon = Icons.Filled.AutoFixHigh,
                                        label = if (isEnhancingPrompt) "Memperkuat…" else "Perkuat",
                                        hint = if (canEnhance) "AI" else "≥3 huruf",
                                        enabled = canEnhance,
                                        accent = colors.primary,
                                        onClick = onEnhancePrompt,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            // 3. Quick Persona: Balanced Horizontal Pill Strip + Active Tagline
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "PERSONA AI",
                                        style = MaterialTheme.typography.labelSmall,
                                        letterSpacing = 0.85.sp,
                                        color = colors.mutedForeground,
                                    )
                                    Text(
                                        text = activePreset.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primary,
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .studioHorizontalEndFade(colors.popover)
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    PersonaCatalog.PRESETS.forEach { preset ->
                                        val selected = settings.activePersonaId == preset.id
                                        val bg by animateColorAsState(
                                            targetValue = if (selected) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.56f),
                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                            label = "persona_bg",
                                        )
                                        val border by animateColorAsState(
                                            targetValue = if (selected) colors.primary.copy(alpha = 0.55f) else colors.border.copy(alpha = 0.55f),
                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                            label = "persona_border",
                                        )
                                        StudioInteractiveSurface(
                                            onClick = { onSelectPersona(preset.id) },
                                            shape = RoundedCornerShape(50),
                                            color = bg,
                                            borderColor = border,
                                            borderWidth = if (selected) 1.2.dp else 1.dp,
                                            pressedScale = 0.96f,
                                            modifier = Modifier.minimumInteractiveComponentSize(),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                if (selected) {
                                                    Icon(Icons.Filled.Check, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                                                }
                                                Text(
                                                    text = preset.name,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                    color = if (selected) colors.primary else colors.foreground,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(11.dp),
                                    color = colors.primary.copy(alpha = 0.07f),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = activePreset.tagline,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        color = colors.mutedForeground,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    )
                                }
                            }

                            // 4. Unified Thinking Mode Card + Segmented Intensity Bar
                            if (thinkingCaps.supported) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = colors.background.copy(alpha = 0.72f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (thinkingSwitchOn) colors.primary.copy(alpha = 0.45f) else colors.border,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(32.dp)
                                                    .background(
                                                        if (thinkingSwitchOn) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                                                        RoundedCornerShape(9.dp),
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Psychology,
                                                    contentDescription = null,
                                                    tint = if (thinkingSwitchOn) colors.primary else colors.mutedForeground,
                                                    modifier = Modifier.size(17.dp),
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text(
                                                        text = "Mode Penalaran",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.foreground,
                                                    )
                                                    if (!thinkingCaps.canDisable) {
                                                        Surface(
                                                            shape = RoundedCornerShape(50),
                                                            color = colors.primary.copy(alpha = 0.14f),
                                                        ) {
                                                            Text(
                                                                text = "Wajib",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontSize = 9.sp,
                                                                color = colors.primary,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                            )
                                                        }
                                                    }
                                                }
                                                Text(
                                                    text = if (thinkingSwitchOn) {
                                                        ModelCatalog.THINKING_LEVEL_META[validThinking]?.shortDesc ?: "Penalaran mendalam aktif"
                                                    } else {
                                                        "Respon langsung cepat tanpa jejak penalaran"
                                                    },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontSize = 11.sp,
                                                    color = colors.mutedForeground,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            CompactCapsuleSwitch(
                                                checked = thinkingSwitchOn,
                                                accent = colors.primary,
                                                onCheckedChange = { checked ->
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    val targetLevel = if (checked) {
                                                        if (validThinking == ThinkingLevel.OFF) thinkingCaps.defaultLevel else validThinking
                                                    } else {
                                                        if (thinkingCaps.canDisable) ThinkingLevel.OFF else thinkingCaps.supportedLevels.first()
                                                    }
                                                    onUpdateSettings(
                                                        settings.copy(
                                                            includeThoughts = checked,
                                                            thinkingLevel = targetLevel,
                                                        ),
                                                    )
                                                },
                                            )
                                        }

                                        val displayLevels = thinkingCaps.supportedLevels.filter { it != ThinkingLevel.OFF }
                                        AnimatedVisibility(
                                            visible = displayLevels.isNotEmpty() && (thinkingSwitchOn || !thinkingCaps.canDisable),
                                            enter = fadeIn(tween(150)) + expandVertically(),
                                            exit = fadeOut(tween(110)) + shrinkVertically(),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = colors.secondary.copy(alpha = 0.44f),
                                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.42f)),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                val quickThinkColumns = when {
                                                    displayLevels.size <= 3 -> displayLevels.size.coerceAtLeast(1)
                                                    displayLevels.size == 4 -> 2
                                                    else -> 3
                                                }
                                                StudioBalancedGrid(
                                                    items = displayLevels,
                                                    columns = quickThinkColumns,
                                                    horizontalSpacing = 6.dp,
                                                    verticalSpacing = 6.dp,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(6.dp),
                                                ) { lvl ->
                                                    val sel = validThinking == lvl && (settings.includeThoughts || !thinkingCaps.canDisable)
                                                    val metaLabel = ModelCatalog.THINKING_LEVEL_META[lvl]?.label ?: lvl.id
                                                    val segBg by animateColorAsState(
                                                        targetValue = if (sel) colors.primary.copy(alpha = 0.16f) else colors.background.copy(alpha = 0.56f),
                                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                        label = "think_seg_bg",
                                                    )
                                                    val segBorder by animateColorAsState(
                                                        targetValue = if (sel) colors.primary.copy(alpha = 0.68f) else colors.border.copy(alpha = 0.58f),
                                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                        label = "think_seg_border",
                                                    )
                                                    Surface(
                                                        shape = RoundedCornerShape(9.dp),
                                                        color = segBg,
                                                        border = BorderStroke(if (sel) 1.2.dp else 1.dp, segBorder),
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .minimumInteractiveComponentSize()
                                                            .testTag("quick_config_thinking_level_${lvl.id}")
                                                            .clip(RoundedCornerShape(9.dp))
                                                            .clickable {
                                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                onUpdateSettings(
                                                                    settings.copy(
                                                                        thinkingLevel = lvl,
                                                                        includeThoughts = true,
                                                                    ),
                                                                )
                                                            },
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(horizontal = 6.dp, vertical = 10.dp),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            Text(
                                                                text = metaLabel,
                                                                style = MaterialTheme.typography.labelMedium,
                                                                fontSize = 11.5.sp,
                                                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                                                color = if (sel) colors.primary else colors.foreground.copy(alpha = 0.78f),
                                                                maxLines = 1,
                                                                softWrap = false,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // 5. Mode Demo SSE Toggle Card
                            Surface(
                                shape = RoundedCornerShape(15.dp),
                                color = colors.background.copy(alpha = 0.56f),
                                border = BorderStroke(
                                    1.dp,
                                    if (settings.demoMode) colors.amber.copy(alpha = 0.44f) else colors.border.copy(alpha = 0.55f),
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(15.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onUpdateSettings(settings.copy(demoMode = !settings.demoMode))
                                    },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .background(
                                                if (settings.demoMode) colors.amber.copy(alpha = 0.16f) else colors.secondary,
                                                RoundedCornerShape(9.dp),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Bolt,
                                            contentDescription = null,
                                            tint = if (settings.demoMode) colors.amber else colors.mutedForeground,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Mode Demo SSE",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.foreground,
                                        )
                                        Text(
                                            text = "Simulasi streaming lokal tanpa kuota API",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontSize = 11.sp,
                                            color = colors.mutedForeground,
                                        )
                                    }
                                    CompactCapsuleSwitch(
                                        checked = settings.demoMode,
                                        accent = colors.amber,
                                        onCheckedChange = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onUpdateSettings(settings.copy(demoMode = it))
                                        },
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
private fun QuickGroundingToggleCard(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val bg by animateColorAsState(
        targetValue = if (active) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.72f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "quick_ground_bg",
    )
    val border by animateColorAsState(
        targetValue = if (active) colors.primary.copy(alpha = 0.65f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "quick_ground_border",
    )
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = bg,
        borderColor = border,
        borderWidth = if (active) 1.2.dp else 1.dp,
        pressedScale = 0.97f,
        modifier = modifier.minimumInteractiveComponentSize(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (active) colors.primary else colors.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) colors.foreground else colors.mutedForeground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = if (active) colors.primary.copy(alpha = 0.18f) else colors.secondary.copy(alpha = 0.85f),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (active) {
                        PulsingStatusDot(color = colors.primary, active = true, size = 5.dp)
                    }
                    Text(
                        text = if (active) "AKTIF" else "MATI",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (active) colors.primary else colors.mutedForeground,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickActionPillButton(
    icon: ImageVector,
    label: String,
    hint: String,
    enabled: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val activeAccent = if (accent == colors.foreground) colors.mutedForeground else accent
    StudioInteractiveSurface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(13.dp),
        color = if (enabled && accent != colors.foreground) accent.copy(alpha = 0.11f) else colors.background.copy(alpha = 0.56f),
        borderColor = if (enabled && accent != colors.foreground) accent.copy(alpha = 0.42f) else colors.border.copy(alpha = 0.55f),
        pressedScale = 0.97f,
        modifier = modifier.minimumInteractiveComponentSize(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 9.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (enabled) accent else colors.mutedForeground.copy(alpha = 0.42f),
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) colors.foreground else colors.mutedForeground.copy(alpha = 0.45f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                color = if (enabled) activeAccent else colors.mutedForeground.copy(alpha = 0.4f),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
