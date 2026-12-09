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
import com.adamstudio.workspace.data.model.KeyPoolStatusSummary
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.domain.SidebarFilter
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.paletteForSkin
import com.adamstudio.workspace.ui.viewmodel.SidebarGroup
import com.adamstudio.workspace.ui.viewmodel.WorkspaceTelemetrySummary
import java.text.NumberFormat
import java.util.Locale

@Composable
fun SidebarContent(
    groups: List<SidebarGroup>,
    activeConversationId: String?,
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
                .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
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

        Spacer(Modifier.height(10.dp))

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
                .padding(horizontal = 14.dp)
                .height(40.dp),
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

        Spacer(Modifier.height(10.dp))

        // Filter Pills with animated states & live counts
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SidebarFilter.entries.forEach { filter ->
                val count = when (filter) {
                    SidebarFilter.ALL -> telemetrySummary.totalSessions
                    SidebarFilter.PINNED -> telemetrySummary.pinnedCount
                    SidebarFilter.EMERGENT -> telemetrySummary.emergentCount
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
            contentPadding = PaddingValues(start = 10.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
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
                .padding(horizontal = 10.dp, vertical = 6.dp),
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

@Composable
private fun SidebarFooterIconBtn(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.88f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "sb_footer_scale",
    )
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (pressed) colors.secondary else Color.Transparent,
        modifier = Modifier
            .scale(scale)
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .testTag(testTag),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = colors.mutedForeground,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SidebarSquareAction(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "sb_sq_scale",
    )
    val border by animateColorAsState(
        targetValue = if (pressed) tint.copy(alpha = 0.55f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "sb_sq_border",
    )
    Surface(
        shape = RoundedCornerShape(13.dp),
        color = colors.background.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, border),
        modifier = Modifier
            .scale(scale)
            .size(42.dp)
            .clip(RoundedCornerShape(13.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .testTag(testTag),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun TelemetryBentoCard(
    icon: ImageVector,
    iconTint: Color,
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
    liveActive: Boolean = false,
    skinPreview: ThemeSkin? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && onClick != null) 0.96f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "bento_scale",
    )
    val border by animateColorAsState(
        targetValue = if (pressed && onClick != null) iconTint.copy(alpha = 0.5f) else colors.border.copy(alpha = 0.85f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "bento_border",
    )
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.background.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, border),
        modifier = modifier
            .scale(scale)
            .clip(RoundedCornerShape(12.dp))
            .let { m ->
                if (onClick != null) {
                    m.clickable(interactionSource = interaction, indication = null) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    }
                } else {
                    m
                }
            },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(icon, null, tint = iconTint, modifier = Modifier.size(12.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.5.sp,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (liveActive) {
                    PulsingStatusDot(color = colors.emerald, active = true, size = 6.dp)
                } else if (skinPreview != null) {
                    val pal = remember(skinPreview) { paletteForSkin(skinPreview) }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Box(modifier = Modifier.size(6.dp).background(pal.primary, CircleShape))
                        Box(modifier = Modifier.size(6.dp).background(pal.emerald, CircleShape))
                    }
                }
            }
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.5.sp,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SidebarConversationRow(
    conv: Conversation,
    isActive: Boolean,
    searchQuery: String,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onRenameClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    var actionsExpanded by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val snippet = remember(conv, searchQuery) {
        if (searchQuery.isBlank()) null else StudioFormatUtils.extractSearchSnippet(conv, searchQuery)
    }
    val isEmergent = remember(conv) { StudioFormatUtils.convIsEmergent(conv) }
    val rowAccent = if (isEmergent) colors.emerald else colors.primary
    val fileCount = conv.workspace?.files?.size ?: 0

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val rowScale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "conv_row_scale",
    )
    val rowBg by animateColorAsState(
        targetValue = when {
            isActive -> rowAccent.copy(alpha = 0.12f)
            actionsExpanded -> colors.background.copy(alpha = 0.85f)
            pressed -> colors.secondary.copy(alpha = 0.72f)
            else -> colors.background.copy(alpha = 0.42f)
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "conv_row_bg",
    )
    val rowBorder by animateColorAsState(
        targetValue = when {
            isActive -> rowAccent.copy(alpha = 0.48f)
            actionsExpanded -> colors.border
            else -> colors.border.copy(alpha = 0.45f)
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "conv_row_border",
    )
    val accentHeight by animateDpAsState(
        targetValue = if (isActive) 24.dp else 0.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "conv_accent_h",
    )

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = rowBg,
        border = BorderStroke(if (isActive) 1.2.dp else 1.dp, rowBorder),
        modifier = modifier
            .fillMaxWidth()
            .scale(rowScale)
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .testTag("sidebar_conv_${conv.id}"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .width(3.dp)
                            .height(accentHeight)
                            .background(
                                Brush.verticalGradient(
                                    listOf(rowAccent, lerp(rowAccent, colors.violet, 0.3f)),
                                ),
                                CircleShape,
                            ),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(
                            start = if (isActive) 8.dp else 10.dp,
                            end = 8.dp,
                            top = 9.dp,
                            bottom = 9.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .background(
                                    rowAccent.copy(alpha = if (isActive) 0.18f else 0.11f),
                                    RoundedCornerShape(8.dp),
                                )
                                .border(
                                    1.dp,
                                    rowAccent.copy(alpha = if (isActive) 0.36f else 0.18f),
                                    RoundedCornerShape(8.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = when {
                                    isEmergent -> Icons.Filled.RocketLaunch
                                    conv.githubProject != null -> Icons.Filled.Code
                                    else -> Icons.Filled.ChatBubbleOutline
                                },
                                contentDescription = null,
                                tint = rowAccent,
                                modifier = Modifier.size(14.dp),
                            )
                        }

                        if (conv.pinned) {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .background(colors.amber.copy(alpha = 0.16f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PushPin,
                                    contentDescription = "Tersemat",
                                    tint = colors.amber,
                                    modifier = Modifier.size(10.dp),
                                )
                            }
                        }

                        Text(
                            text = conv.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontSize = 13.5.sp,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isActive) colors.foreground else colors.foreground.copy(alpha = 0.92f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )

                        Text(
                            text = StudioFormatUtils.formatRelativeShort(conv.updatedAt),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = colors.mutedForeground,
                        )

                        val moreBg by animateColorAsState(
                            targetValue = if (actionsExpanded) rowAccent.copy(alpha = 0.16f) else colors.secondary.copy(alpha = 0.65f),
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "row_more_bg",
                        )
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(moreBg)
                                .border(
                                    1.dp,
                                    if (actionsExpanded) rowAccent.copy(alpha = 0.45f) else colors.border.copy(alpha = 0.65f),
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    actionsExpanded = !actionsExpanded
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (actionsExpanded) Icons.Filled.Close else Icons.Filled.MoreHoriz,
                                contentDescription = "Aksi sesi",
                                tint = if (actionsExpanded) rowAccent else colors.mutedForeground,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }

                    if (snippet != null) {
                        val annotated = buildAnnotatedString {
                            append(snippet.before)
                            withStyle(SpanStyle(color = colors.amber, fontWeight = FontWeight.Bold)) {
                                append(snippet.match)
                            }
                            append(snippet.after)
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.mutedForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 34.dp, end = 6.dp),
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .padding(start = 34.dp, end = 4.dp)
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = colors.secondary.copy(alpha = 0.85f),
                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                            ) {
                                Text(
                                    text = StudioFormatUtils.shortModelTag(conv.model),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                )
                            }

                            Text(
                                text = "${conv.messages.size}m",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.mutedForeground,
                            )

                            if (isEmergent) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.emerald.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.30f)),
                                ) {
                                    Text(
                                        text = if (fileCount > 0) "E1·${fileCount}f" else "E1",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.emerald,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                    )
                                }
                            }

                            conv.githubProject?.let { gh ->
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.violet.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, colors.violet.copy(alpha = 0.28f)),
                                ) {
                                    Text(
                                        text = gh.repo,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        color = colors.violet,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                    )
                                }
                            }

                            if (conv.compactedContext != null) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.amber.copy(alpha = 0.14f),
                                ) {
                                    Text(
                                        text = "Mem",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        color = colors.amber,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Inline Expandable Quick-Action Tray replacing stiff stock DropdownMenu
            AnimatedVisibility(
                visible = actionsExpanded,
                enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = colors.border.copy(alpha = 0.55f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.background.copy(alpha = 0.55f))
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SidebarRowQuickActionPill(
                            icon = Icons.Filled.PushPin,
                            label = if (conv.pinned) "Lepas" else "Pin",
                            accent = if (conv.pinned) colors.amber else colors.foreground,
                            active = conv.pinned,
                            onClick = {
                                actionsExpanded = false
                                onTogglePin()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        SidebarRowQuickActionPill(
                            icon = Icons.Filled.Edit,
                            label = "Ubah",
                            accent = colors.primary,
                            active = false,
                            onClick = {
                                actionsExpanded = false
                                onRenameClick()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        SidebarRowQuickActionPill(
                            icon = Icons.Filled.Delete,
                            label = "Hapus",
                            accent = colors.destructive,
                            active = false,
                            onClick = {
                                actionsExpanded = false
                                confirmDelete = true
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        StudioAnimatedDialogShell(
            onDismiss = { confirmDelete = false },
            maxWidth = 420.dp,
            maxHeight = 320.dp,
            accentColor = colors.destructive,
        ) {
            StudioDialogHeader(
                icon = Icons.Filled.Delete,
                title = "Hapus Percakapan?",
                subtitle = "Aksi ini tidak dapat dibatalkan.",
                badgeText = "PERMANEN",
                accent = colors.destructive,
                onDismiss = { confirmDelete = false },
            )
            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.destructive.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Sesi \"${conv.title}\" beserta seluruh pesan dan file workspace lokalnya akan dihapus permanen.",
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 18.sp,
                        color = colors.foreground.copy(alpha = 0.9f),
                        modifier = Modifier.padding(12.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StudioSecondaryButton(
                        text = "Batal",
                        onClick = { confirmDelete = false },
                        modifier = Modifier.weight(1f),
                    )
                    StudioPrimaryButton(
                        text = "Hapus",
                        icon = Icons.Filled.Delete,
                        accent = colors.destructive,
                        contentColor = Color.White,
                        onClick = {
                            confirmDelete = false
                            onDelete()
                        },
                        modifier = Modifier.weight(1.25f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarRowQuickActionPill(
    icon: ImageVector,
    label: String,
    accent: Color,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (active) accent.copy(alpha = 0.16f) else colors.card,
        borderColor = if (active) accent.copy(alpha = 0.5f) else colors.border.copy(alpha = 0.85f),
        pressedScale = 0.94f,
        modifier = modifier.height(34.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (active || accent == colors.destructive) accent else colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
