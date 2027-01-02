package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.DensityMode
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.domain.SidebarFilter
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import com.adamstudio.workspace.ui.viewmodel.SidebarGroup
import com.adamstudio.workspace.ui.viewmodel.WorkspaceTelemetrySummary
import java.text.NumberFormat
import java.util.Locale

@Composable
fun SidebarContent(
    groups: List<SidebarGroup>,
    activeConversationId: String?,
    activeStreamingConvIds: Set<String> = emptySet(),
    searchQuery: String,
    activeFilter: SidebarFilter,
    skin: ThemeSkin,
    telemetrySummary: WorkspaceTelemetrySummary,
    keyPoolSummary: KeyPoolStatusSummary?,
    activeKeyCount: Int,
    onSearchChange: (String) -> Unit,
    onFilterChange: (SidebarFilter) -> Unit,
    onSelectConversation: (String) -> Unit,
    onNewChat: () -> Unit,
    onTogglePin: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onCycleSkin: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenCommandPalette: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onCloseDrawer: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val isCompact = density.mode == DensityMode.COMPACT
    val haptic = LocalHapticFeedback.current
    var renamingConv by remember { mutableStateOf<Conversation?>(null) }
    var renameText by remember { mutableStateOf("") }
    // List-first default: keep telemetry bento collapsed so more sessions fit above the fold
    var telemetryExpanded by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    val collapsedBuckets = remember { mutableStateMapOf<String, Boolean>() }
    val listState = rememberLazyListState()

    val readyKeys = keyPoolSummary?.ready ?: activeKeyCount
    val totalKeys = keyPoolSummary?.total ?: activeKeyCount
    val matchingCount = remember(groups) { groups.sumOf { it.items.size } }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(colors.card)
            .drawBehind {
                // Soft top-left studio ambient glow
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            colors.primary.copy(alpha = if (colors.isDark) 0.11f else 0.06f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.18f, 0f),
                        radius = size.width * 0.90f,
                    ),
                    radius = size.width * 0.90f,
                    center = Offset(size.width * 0.18f, 0f),
                )
                // Subtle bottom-right emerald wash
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            colors.emerald.copy(alpha = if (colors.isDark) 0.05f else 0.03f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.92f, size.height * 0.96f),
                        radius = size.width * 0.65f,
                    ),
                    radius = size.width * 0.65f,
                    center = Offset(size.width * 0.92f, size.height * 0.96f),
                )
                // Crisp trailing hairline separator against main canvas
                drawLine(
                    color = colors.border.copy(alpha = if (colors.isDark) 0.46f else 0.65f),
                    start = Offset(size.width - 0.5f, 0f),
                    end = Offset(size.width - 0.5f, size.height),
                    strokeWidth = 1f,
                )
            }
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Elevated Brand Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = density.listPaddingH,
                    end = 4.dp,
                    top = (density.listPaddingV - 1.dp).coerceAtLeast(8.dp),
                    bottom = 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(colors.primary.copy(alpha = if (colors.isDark) 0.14f else 0.10f))
                        .border(0.75.dp, colors.primary.copy(alpha = 0.28f), RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    AdamStudioBrandMark(size = 32.dp, cornerRadius = 10.dp, showGlow = false)
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = colors.primary.copy(alpha = 0.14f),
                            border = BorderStroke(0.75.dp, colors.primary.copy(alpha = 0.34f)),
                        ) {
                            Text(
                                text = "STUDIO",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.7.sp,
                                color = colors.primary,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "${telemetrySummary.totalSessions} sesi · ${telemetrySummary.totalMessages} pesan",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            color = colors.mutedForeground,
                            maxLines = 1,
                        )
                        if (activeStreamingConvIds.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.emerald.copy(alpha = 0.14f),
                                border = BorderStroke(0.65.dp, colors.emerald.copy(alpha = 0.34f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 5.5.dp, vertical = 1.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                                ) {
                                    PulsingStatusDot(color = colors.emerald, active = true, size = 4.5.dp)
                                    Text(
                                        text = "${activeStreamingConvIds.size} aktif",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.emerald,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (onCloseDrawer != null) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCloseDrawer()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = colors.secondary.copy(alpha = 0.72f),
                        border = BorderStroke(0.75.dp, colors.border.copy(alpha = 0.55f)),
                        modifier = Modifier.size(32.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Tutup panel",
                                tint = colors.mutedForeground,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        // Primary Action Deck: [+ Sesi Baru] + [Impor] + [Perintah Cepat]
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = density.listPaddingH),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val newChatInteraction = remember { MutableInteractionSource() }
            val newChatPressed by newChatInteraction.collectIsPressedAsState()
            val newChatScale by animateFloatAsState(
                targetValue = if (newChatPressed) 0.96f else 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
                label = "new_chat_scale",
            )
            val newChatShape = RoundedCornerShape(12.dp)
            val newChatGradientEnd = remember(colors.primary, colors.violet) {
                lerp(colors.primary, colors.violet, 0.28f)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 48.dp)
                    .scale(newChatScale)
                    .clip(newChatShape)
                    .clickable(
                        interactionSource = newChatInteraction,
                        indication = null,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNewChat()
                    }
                    .testTag("sidebar_new_chat_button"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(newChatShape)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(colors.primary, newChatGradientEnd),
                            ),
                        )
                        .border(
                            width = 0.9.dp,
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = if (colors.isDark) 0.34f else 0.58f),
                                    colors.primary.copy(alpha = 0.45f),
                                ),
                            ),
                            shape = newChatShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(colors.primaryForeground.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = stringResource(R.string.action_new_chat),
                                tint = colors.primaryForeground,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                        Text(
                            text = "Sesi Baru",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primaryForeground,
                            maxLines = 1,
                        )
                    }
                }
            }

            SidebarSquareAction(
                icon = Icons.Filled.UploadFile,
                contentDescription = "Impor Sesi",
                tint = colors.primary,
                onClick = onOpenImport,
                testTag = "sidebar_import_button",
            )
            SidebarSquareAction(
                icon = Icons.Filled.KeyboardCommandKey,
                contentDescription = "Perintah Cepat",
                tint = colors.foreground,
                onClick = onOpenCommandPalette,
                testTag = "sidebar_command_button",
            )
        }

        Spacer(Modifier.height(if (isCompact) 7.dp else 9.dp))

        // Focus-Reactive Search Capsule with live match badge
        val searchBorder by animateColorAsState(
            targetValue = when {
                searchFocused || searchQuery.isNotEmpty() -> colors.primary.copy(alpha = 0.66f)
                else -> colors.border.copy(alpha = 0.42f)
            },
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "sidebar_search_border",
        )
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.background.copy(alpha = if (colors.isDark) 0.80f else 0.90f),
            border = BorderStroke(0.9.dp, searchBorder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = density.listPaddingH)
                .height(if (isCompact) 39.dp else 42.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = if (searchFocused || searchQuery.isNotEmpty()) colors.primary else colors.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "Cari sesi, isi, atau repo…",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.foreground),
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { searchFocused = it.isFocused }
                            .testTag("sidebar_search_input"),
                    )
                }
                AnimatedVisibility(
                    visible = searchQuery.isNotEmpty(),
                    enter = fadeIn() + scaleIn(initialScale = 0.72f),
                    exit = fadeOut() + scaleOut(targetScale = 0.72f),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.primary.copy(alpha = 0.14f))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "$matchingCount",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.primary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSearchChange("")
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .background(colors.secondary, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Bersihkan pencarian",
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(if (isCompact) 2.dp else 4.dp))

        // Mode-Tinted Filter Pills with embedded count chip & right-edge scroll fade
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .studioHorizontalEndFade(edgeColor = colors.card, fadeWidth = 28.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = density.listPaddingH, vertical = 0.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SidebarFilter.entries.forEach { filter ->
                    val count = when (filter) {
                        SidebarFilter.ALL -> telemetrySummary.totalSessions
                        SidebarFilter.PINNED -> telemetrySummary.pinnedCount
                        SidebarFilter.EMERGENT -> telemetrySummary.emergentCount
                        SidebarFilter.REANIMATE -> telemetrySummary.reanimateCount
                        SidebarFilter.HARNESS -> telemetrySummary.harnessCount
                        SidebarFilter.GITHUB -> telemetrySummary.githubCount
                        SidebarFilter.CANVAS -> telemetrySummary.canvasCount
                    }
                    val filterAccent = when (filter) {
                        SidebarFilter.EMERGENT -> colors.emerald
                        SidebarFilter.REANIMATE -> colors.violet
                        SidebarFilter.HARNESS, SidebarFilter.PINNED -> colors.amber
                        else -> colors.primary
                    }
                    val selected = activeFilter == filter
                    val pillBg by animateColorAsState(
                        targetValue = if (selected) {
                            filterAccent.copy(alpha = if (colors.isDark) 0.17f else 0.12f)
                        } else {
                            colors.secondary.copy(alpha = if (colors.isDark) 0.28f else 0.44f)
                        },
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "filter_bg",
                    )
                    val pillBorder by animateColorAsState(
                        targetValue = if (selected) {
                            filterAccent.copy(alpha = 0.44f)
                        } else {
                            colors.border.copy(alpha = if (colors.isDark) 0.20f else 0.30f)
                        },
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                        label = "filter_border",
                    )
                    val pillInteraction = remember { MutableInteractionSource() }
                    val pillPressed by pillInteraction.collectIsPressedAsState()
                    val pillScale by animateFloatAsState(
                        targetValue = if (pillPressed) 0.94f else 1f,
                        animationSpec = spring(stiffness = Spring.StiffnessMedium),
                        label = "filter_scale",
                    )
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .scale(pillScale)
                            .clip(RoundedCornerShape(50))
                            .clickable(
                                interactionSource = pillInteraction,
                                indication = null,
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onFilterChange(filter)
                            }
                            .testTag("sidebar_filter_${filter.id}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            modifier = Modifier
                                .background(pillBg, RoundedCornerShape(50))
                                .border(0.75.dp, pillBorder, RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = filter.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) filterAccent else colors.mutedForeground,
                                maxLines = 1,
                                softWrap = false,
                            )
                            if (count > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(
                                            if (selected) {
                                                filterAccent.copy(alpha = 0.18f)
                                            } else {
                                                colors.background.copy(alpha = if (colors.isDark) 0.55f else 0.72f)
                                            },
                                        )
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = "$count",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) filterAccent else colors.mutedForeground.copy(alpha = 0.78f),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.size(16.dp))
            }
        }

        HorizontalDivider(color = colors.border.copy(alpha = 0.36f))

        // Grouped Session List
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .studioLazyVerticalScrollbar(
                    listState = listState,
                    thumbColor = colors.primary.copy(alpha = 0.55f),
                ),
            contentPadding = PaddingValues(
                start = (density.listPaddingH - 6.dp).coerceAtLeast(6.dp),
                end = (density.listPaddingH - 6.dp).coerceAtLeast(6.dp),
                top = 8.dp,
                bottom = 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(if (isCompact) 2.dp else 3.dp),
        ) {
            if (groups.isEmpty()) {
                item {
                    val isFiltered = searchQuery.isNotBlank() || activeFilter != SidebarFilter.ALL
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 42.dp, horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(colors.secondary.copy(alpha = 0.45f))
                                .border(0.8.dp, colors.border.copy(alpha = 0.45f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isFiltered) Icons.Filled.Search else Icons.Filled.ChatBubbleOutline,
                                contentDescription = null,
                                tint = colors.primary.copy(alpha = 0.78f),
                                modifier = Modifier.size(21.dp),
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = if (isFiltered) "Tidak ada sesi yang cocok" else "Belum ada riwayat sesi",
                                style = MaterialTheme.typography.titleSmall,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground.copy(alpha = 0.90f),
                            )
                            Text(
                                text = if (isFiltered) {
                                    "Ubah kata kunci atau kembalikan filter ke Semua."
                                } else {
                                    "Mulai percakapan baru untuk membangun proyek."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontSize = 11.5.sp,
                                color = colors.mutedForeground,
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = colors.primary.copy(alpha = 0.14f),
                            border = BorderStroke(0.8.dp, colors.primary.copy(alpha = 0.34f)),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(50))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (isFiltered) {
                                        onSearchChange("")
                                        onFilterChange(SidebarFilter.ALL)
                                    } else {
                                        onNewChat()
                                    }
                                },
                        ) {
                            Text(
                                text = if (isFiltered) "Reset Filter" else "Mulai Sesi Baru",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            } else {
                groups.forEach { group ->
                    val isCollapsed = collapsedBuckets[group.bucket.name] == true
                    item(key = "header-${group.bucket.name}") {
                        val chevronRot by animateFloatAsState(
                            targetValue = if (isCollapsed) -90f else 0f,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "bucket_chevron",
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { collapsedBuckets[group.bucket.name] = !isCollapsed }
                                .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowDown,
                                contentDescription = null,
                                tint = colors.mutedForeground.copy(alpha = 0.72f),
                                modifier = Modifier
                                    .size(13.dp)
                                    .rotate(chevronRot),
                            )
                            Text(
                                text = group.bucket.label.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.9.sp,
                                color = colors.mutedForeground.copy(alpha = 0.82f),
                            )
                            HorizontalDivider(
                                modifier = Modifier.weight(1f),
                                color = colors.border.copy(alpha = if (colors.isDark) 0.24f else 0.36f),
                            )
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.secondary.copy(alpha = 0.55f))
                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    text = "${group.items.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.mutedForeground.copy(alpha = 0.85f),
                                )
                            }
                        }
                    }
                    if (!isCollapsed) {
                        items(group.items, key = { it.id }) { conv ->
                            SidebarConversationRow(
                                conv = conv,
                                isActive = conv.id == activeConversationId,
                                isStreaming = activeStreamingConvIds.contains(conv.id),
                                searchQuery = searchQuery,
                                onClick = { onSelectConversation(conv.id) },
                                onTogglePin = { onTogglePin(conv.id) },
                                onRenameClick = {
                                    renamingConv = conv
                                    renameText = conv.title
                                },
                                onDelete = { onDelete(conv.id) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }

        // Collapsible Telemetry Bento Dock
        AnimatedVisibility(
            visible = telemetryExpanded,
            enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            val formattedTokens = remember(telemetrySummary.totalTokens) {
                NumberFormat.getNumberInstance(Locale.US).format(telemetrySummary.totalTokens)
            }
            val costFormatted = if (telemetrySummary.totalCostUsd <= 0.0) {
                "$0.0000"
            } else {
                "$${"%.4f".format(Locale.US, telemetrySummary.totalCostUsd)}"
            }
            val keyStatusLabel = if (totalKeys > 0) "$readyKeys/$totalKeys Siap" else "Belum Diisi"

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.background.copy(alpha = if (colors.isDark) 0.25f else 0.35f)),
            ) {
                HorizontalDivider(color = colors.border.copy(alpha = 0.40f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = density.cardPadding - 2.dp, vertical = density.compactPadding),
                    verticalArrangement = Arrangement.spacedBy(if (isCompact) 5.dp else 6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TelemetryBentoCard(
                            icon = Icons.Filled.Memory,
                            iconTint = colors.primary,
                            label = "Total Token",
                            value = "$formattedTokens tok",
                            valueColor = colors.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        TelemetryBentoCard(
                            icon = Icons.Filled.AutoAwesome,
                            iconTint = colors.emerald,
                            label = "Est. Biaya",
                            value = costFormatted,
                            valueColor = colors.emerald,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TelemetryBentoCard(
                            icon = Icons.Filled.Key,
                            iconTint = colors.amber,
                            label = "Pool Kunci",
                            value = keyStatusLabel,
                            valueColor = if (readyKeys > 0) colors.emerald else colors.amber,
                            liveActive = readyKeys > 0,
                            modifier = Modifier.weight(1f),
                            onClick = onOpenSettings,
                        )
                        TelemetryBentoCard(
                            icon = Icons.Filled.Storage,
                            iconTint = colors.primary,
                            label = "Lokal · Tema",
                            value = "Room · ${skin.label}",
                            valueColor = colors.foreground,
                            skinPreview = skin,
                            modifier = Modifier.weight(1f),
                            onClick = onCycleSkin,
                        )
                    }
                }
            }
        }

        // Recessed Telemetry & Action Footer Dock
        HorizontalDivider(color = colors.border.copy(alpha = 0.42f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background.copy(alpha = if (colors.isDark) 0.42f else 0.54f))
                .padding(start = 8.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val summaryCost = if (telemetrySummary.totalCostUsd <= 0.0) {
                "$0.00"
            } else {
                "$${"%.3f".format(Locale.US, telemetrySummary.totalCostUsd)}"
            }
            val chevronRotation by animateFloatAsState(
                targetValue = if (telemetryExpanded) 0f else 180f,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "footer_telemetry_chevron",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        telemetryExpanded = !telemetryExpanded
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (telemetryExpanded) {
                        colors.primary.copy(alpha = 0.12f)
                    } else {
                        colors.cardElevated.copy(alpha = 0.65f)
                    },
                    border = BorderStroke(
                        0.8.dp,
                        if (telemetryExpanded) {
                            colors.primary.copy(alpha = 0.36f)
                        } else {
                            colors.border.copy(alpha = 0.48f)
                        },
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Tampilkan statistik",
                            tint = if (telemetryExpanded) colors.primary else colors.mutedForeground,
                            modifier = Modifier
                                .size(14.dp)
                                .rotate(chevronRotation),
                        )
                        Text(
                            text = "${StudioFormatUtils.formatCompactTokens(telemetrySummary.totalTokens)} tok",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.foreground.copy(alpha = 0.88f),
                            maxLines = 1,
                        )
                        Text("·", color = colors.mutedForeground.copy(alpha = 0.50f), style = MaterialTheme.typography.labelSmall)
                        Text(
                            text = summaryCost,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.emerald,
                            maxLines = 1,
                        )
                        if (totalKeys > 0) {
                            Text("·", color = colors.mutedForeground.copy(alpha = 0.50f), style = MaterialTheme.typography.labelSmall)
                            Box(
                                modifier = Modifier
                                    .size(5.5.dp)
                                    .background(if (readyKeys > 0) colors.emerald else colors.amber, CircleShape),
                            )
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.secondary.copy(alpha = if (colors.isDark) 0.42f else 0.56f),
                border = BorderStroke(0.75.dp, colors.border.copy(alpha = 0.36f)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    SidebarFooterIconBtn(
                        icon = Icons.Filled.BookmarkBorder,
                        contentDescription = "Markah",
                        onClick = onOpenBookmarks,
                        testTag = "sidebar_bookmarks_button",
                    )
                    SidebarFooterIconBtn(
                        icon = Icons.Filled.Palette,
                        contentDescription = "Ganti Tema",
                        onClick = onCycleSkin,
                        testTag = "sidebar_theme_cycle_button",
                    )
                    SidebarFooterIconBtn(
                        icon = Icons.Filled.Settings,
                        contentDescription = stringResource(R.string.action_settings),
                        onClick = onOpenSettings,
                        testTag = "sidebar_settings_button",
                    )
                }
            }
        }
    }

    renamingConv?.let { target ->
        StudioAnimatedDialogShell(
            onDismiss = { renamingConv = null },
            maxWidth = 440.dp,
            maxHeight = 360.dp,
            accentColor = colors.primary,
        ) {
            StudioDialogHeader(
                icon = Icons.Filled.Edit,
                title = "Ubah Nama Sesi",
                subtitle = "Berikan judul baru yang ringkas agar mudah dicari kembali.",
                accent = colors.primary,
                onDismiss = { renamingConv = null },
            )
            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                StudioInputField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = "Judul Sesi",
                    placeholder = "Masukkan judul sesi…",
                    leadingIcon = Icons.Filled.ChatBubbleOutline,
                    singleLine = true,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StudioSecondaryButton(
                        text = "Batal",
                        onClick = { renamingConv = null },
                        modifier = Modifier.weight(1f),
                    )
                    StudioPrimaryButton(
                        text = "Simpan",
                        enabled = renameText.isNotBlank(),
                        onClick = {
                            onRename(target.id, renameText.trim())
                            renamingConv = null
                        },
                        modifier = Modifier.weight(1.25f),
                    )
                }
            }
        }
    }
}
