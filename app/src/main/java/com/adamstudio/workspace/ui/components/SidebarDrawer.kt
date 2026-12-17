package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.adamstudio.workspace.ui.theme.paletteForSkin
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
    var telemetryExpanded by remember { mutableStateOf(true) }
    var searchFocused by remember { mutableStateOf(false) }
    val collapsedBuckets = remember { mutableStateMapOf<String, Boolean>() }
    val listState = rememberLazyListState()

    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(colors.card)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            colors.primary.copy(alpha = 0.09f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.25f, 0f),
                        radius = size.width * 0.85f,
                    ),
                    radius = size.width * 0.85f,
                    center = Offset(size.width * 0.25f, 0f),
                )
            }
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        StudioGradientHairline(accent = colors.primary, alpha = 0.55f, height = 1.dp)
        // Top Brand Row: A✦ + Adam Studio [IDE] + session count + X close button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = density.listPaddingH,
                    end = density.listPaddingH - 4.dp,
                    top = density.listPaddingV,
                    bottom = density.compactPadding,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                AdamStudioBrandMark(size = 38.dp, cornerRadius = 11.dp, showGlow = true)
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.foreground,
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = colors.primary.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                        ) {
                            Text(
                                text = "IDE",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.primary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                    Text(
                        text = "${telemetrySummary.totalSessions} sesi • ${telemetrySummary.totalMessages} pesan",
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.5.sp,
                        color = colors.mutedForeground,
                    )
                }
            }

            if (onCloseDrawer != null) {
                StudioInteractiveSurface(
                    onClick = onCloseDrawer,
                    shape = CircleShape,
                    color = colors.secondary,
                    borderColor = colors.border,
                    pressedScale = 0.88f,
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Tutup drawer",
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        // Primary Action Row: [+ New Chat] + [Import] + [⌘ Command]
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
            val newChatShape = RoundedCornerShape(13.dp)
            val newChatGradientEnd = remember(colors.primary, colors.violet) {
                lerp(colors.primary, colors.violet, 0.22f)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .scale(newChatScale)
                    .height(42.dp)
                    .clip(newChatShape)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(colors.primary, newChatGradientEnd),
                        ),
                    )
                    .border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = 0.16f),
                        shape = newChatShape,
                    )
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
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.action_new_chat),
                        tint = colors.primaryForeground,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "New Chat",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primaryForeground,
                    )
                }
            }

            SidebarSquareAction(
                icon = Icons.Filled.UploadFile,
                contentDescription = "Impor Chat",
                tint = colors.primary,
                onClick = onOpenImport,
                testTag = "sidebar_import_button",
            )
            SidebarSquareAction(
                icon = Icons.Filled.KeyboardCommandKey,
                contentDescription = "Command Palette",
                tint = colors.foreground,
                onClick = onOpenCommandPalette,
                testTag = "sidebar_command_button",
            )
        }

        Spacer(Modifier.height(density.compactPadding))

        // Focus-Reactive Search Bar
        val searchBorder by animateColorAsState(
            targetValue = if (searchFocused || searchQuery.isNotEmpty()) colors.primary.copy(alpha = 0.6f) else colors.border,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "sidebar_search_border",
        )
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.background.copy(alpha = 0.78f),
            border = BorderStroke(if (searchFocused) 1.3.dp else 1.dp, searchBorder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = density.listPaddingH)
                .height(if (isCompact) 36.dp else 40.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = if (searchFocused || searchQuery.isNotEmpty()) colors.primary else colors.mutedForeground,
                    modifier = Modifier.size(17.dp),
                )
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "Cari judul, isi, repo…",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            maxLines = 1,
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
                    enter = fadeIn() + scaleIn(initialScale = 0.7f),
                    exit = fadeOut() + scaleOut(targetScale = 0.7f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(colors.secondary)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSearchChange("")
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Bersihkan pencarian",
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(density.compactPadding))

        // Filter Pills with animated states & live counts
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = density.listPaddingH),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SidebarFilter.entries.forEach { filter ->
                val count = when (filter) {
                    SidebarFilter.ALL -> telemetrySummary.totalSessions
                    SidebarFilter.PINNED -> telemetrySummary.pinnedCount
                    SidebarFilter.EMERGENT -> telemetrySummary.emergentCount
                    SidebarFilter.REANIMATE -> telemetrySummary.reanimateCount
                    SidebarFilter.GITHUB -> telemetrySummary.githubCount
                    SidebarFilter.CANVAS -> telemetrySummary.canvasCount
                }
                val selected = activeFilter == filter
                val pillBg by animateColorAsState(
                    targetValue = if (selected) colors.primary else colors.background.copy(alpha = 0.55f),
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "filter_bg",
                )
                val pillBorder by animateColorAsState(
                    targetValue = if (selected) colors.primary else colors.border,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "filter_border",
                )
                val pillInteraction = remember { MutableInteractionSource() }
                val pillPressed by pillInteraction.collectIsPressedAsState()
                val pillScale by animateFloatAsState(
                    targetValue = if (pillPressed) 0.93f else 1f,
                    animationSpec = spring(stiffness = Spring.StiffnessMedium),
                    label = "filter_scale",
                )

                Surface(
                    shape = RoundedCornerShape(50),
                    color = pillBg,
                    border = BorderStroke(1.dp, pillBorder),
                    modifier = Modifier
                        .scale(pillScale)
                        .height(30.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable(
                            interactionSource = pillInteraction,
                            indication = null,
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onFilterChange(filter)
                        }
                        .testTag("sidebar_filter_${filter.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = filter.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) colors.primaryForeground else colors.foreground.copy(alpha = 0.85f),
                        )
                        if (count > 0) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (selected) colors.primaryForeground.copy(alpha = 0.18f) else colors.secondary,
                            ) {
                                Text(
                                    text = "$count",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) colors.primaryForeground else colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 0.5.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(9.dp))
        HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

        // Grouped Session List with visible scrollbar
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .studioLazyVerticalScrollbar(
                    listState = listState,
                    thumbColor = colors.primary.copy(alpha = 0.65f),
                ),
            contentPadding = PaddingValues(
                start = density.listPaddingH - 4.dp,
                end = density.listPaddingH - 2.dp,
                top = density.listPaddingV - 2.dp,
                bottom = density.listPaddingV,
            ),
            verticalArrangement = Arrangement.spacedBy(if (isCompact) 3.dp else 5.dp),
        ) {
            if (groups.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .background(colors.secondary, CircleShape)
                                .border(1.dp, colors.border, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (searchQuery.isNotBlank()) Icons.Filled.Search else Icons.Filled.ChatBubbleOutline,
                                contentDescription = null,
                                tint = colors.mutedForeground,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Text(
                            text = if (searchQuery.isNotBlank()) "Tidak ada sesi yang cocok." else "Belum ada riwayat sesi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                        )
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
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { collapsedBuckets[group.bucket.name] = !isCollapsed }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = colors.mutedForeground,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .rotate(chevronRot),
                                )
                                Text(
                                    text = group.bucket.label.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.85.sp,
                                    color = colors.mutedForeground,
                                )
                            }
                            HorizontalDivider(
                                modifier = Modifier.weight(1f),
                                color = colors.border.copy(alpha = 0.45f),
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.background.copy(alpha = 0.7f),
                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                            ) {
                                Text(
                                    text = "${group.items.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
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

        // Collapsible Telemetry Bento Dock + Compact Footer Bar
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        AnimatedVisibility(
            visible = telemetryExpanded,
            enter = expandVertically() + fadeIn(),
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
            val readyKeys = keyPoolSummary?.ready ?: activeKeyCount
            val totalKeys = keyPoolSummary?.total ?: activeKeyCount
            val keyStatusLabel = if (totalKeys > 0) "$readyKeys/$totalKeys Ready" else "Belum Diisi"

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
                        label = "Key Pool",
                        value = keyStatusLabel,
                        valueColor = if (readyKeys > 0) colors.emerald else colors.amber,
                        liveActive = readyKeys > 0,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenSettings,
                    )
                    TelemetryBentoCard(
                        icon = Icons.Filled.Storage,
                        iconTint = colors.primary,
                        label = "Storage · Skin",
                        value = "Room · ${skin.label}",
                        valueColor = colors.foreground,
                        skinPreview = skin,
                        modifier = Modifier.weight(1f),
                        onClick = onCycleSkin,
                    )
                }
            }
        }

        // Bottom Footer Bar
        HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = if (isCompact) 4.dp else 6.dp),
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
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        telemetryExpanded = !telemetryExpanded
                    }
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = "Toggle telemetry",
                    tint = colors.mutedForeground,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(chevronRotation),
                )
                Text(
                    text = "${StudioFormatUtils.formatCompactTokens(telemetrySummary.totalTokens)} tok",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = colors.mutedForeground,
                )
                Text("•", color = colors.mutedForeground, style = MaterialTheme.typography.labelSmall)
                Text(
                    text = summaryCost,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = colors.emerald,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SidebarFooterIconBtn(
                    icon = Icons.Filled.BookmarkBorder,
                    contentDescription = "Bookmarks",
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

