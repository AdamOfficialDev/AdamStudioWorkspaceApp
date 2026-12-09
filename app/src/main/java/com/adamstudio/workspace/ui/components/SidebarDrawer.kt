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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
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

    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(colors.card)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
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
                            Text(
                                text = "$count",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = if (selected) colors.primaryForeground.copy(alpha = 0.85f) else colors.mutedForeground,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

        // Grouped Session List
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (groups.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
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
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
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
                                    letterSpacing = 0.8.sp,
                                    color = colors.mutedForeground,
                                )
                            }
                            Text(
                                text = "${group.items.size}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                color = colors.mutedForeground.copy(alpha = 0.75f),
                            )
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
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val snippet = remember(conv, searchQuery) {
        if (searchQuery.isBlank()) null else StudioFormatUtils.extractSearchSnippet(conv, searchQuery)
    }
    val isEmergent = remember(conv) { StudioFormatUtils.convIsEmergent(conv) }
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
            isActive -> colors.primary.copy(alpha = 0.13f)
            pressed -> colors.secondary.copy(alpha = 0.7f)
            else -> Color.Transparent
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "conv_row_bg",
    )
    val rowBorder by animateColorAsState(
        targetValue = if (isActive) colors.primary.copy(alpha = 0.42f) else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "conv_row_border",
    )
    val accentHeight by animateDpAsState(
        targetValue = if (isActive) 22.dp else 0.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "conv_accent_h",
    )

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = rowBg,
        border = if (isActive) BorderStroke(1.dp, rowBorder) else null,
        modifier = modifier
            .fillMaxWidth()
            .scale(rowScale)
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .testTag("sidebar_conv_${conv.id}"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isActive) {
                Box(
                    modifier = Modifier
                        .padding(start = 3.dp)
                        .width(3.dp)
                        .height(accentHeight)
                        .background(
                            if (isEmergent) colors.emerald else colors.primary,
                            CircleShape,
                        ),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (isActive) 7.dp else 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (isEmergent || conv.githubProject != null) Icons.Filled.Code else Icons.Filled.ChatBubbleOutline,
                        contentDescription = null,
                        tint = if (isEmergent) colors.emerald else colors.primary,
                        modifier = Modifier.size(16.dp),
                    )
                if (conv.pinned) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = null,
                        tint = colors.amber,
                        modifier = Modifier.size(12.dp),
                    )
                }
                Text(
                    text = conv.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontSize = 13.5.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isActive) colors.primary else colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = StudioFormatUtils.formatRelativeShort(conv.updatedAt),
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.5.sp,
                    color = colors.mutedForeground,
                )

                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreHoriz,
                            contentDescription = "Aksi sesi",
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        modifier = Modifier.background(colors.popover),
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (conv.pinned) "Lepas Pin" else "Sematkan") },
                            leadingIcon = { Icon(Icons.Filled.PushPin, null, modifier = Modifier.size(16.dp)) },
                            onClick = { menuOpen = false; onTogglePin() },
                        )
                        DropdownMenuItem(
                            text = { Text("Ubah Nama") },
                            leadingIcon = { Icon(Icons.Filled.Edit, null, modifier = Modifier.size(16.dp)) },
                            onClick = { menuOpen = false; onRenameClick() },
                        )
                        DropdownMenuItem(
                            text = { Text("Hapus", color = colors.destructive) },
                            leadingIcon = { Icon(Icons.Filled.Delete, null, tint = colors.destructive, modifier = Modifier.size(16.dp)) },
                            onClick = { menuOpen = false; confirmDelete = true },
                        )
                    }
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
                    modifier = Modifier.padding(start = 24.dp, end = 8.dp),
                )
            } else {
                // Metadata pill badges row matching Screenshot 1
                Row(
                    modifier = Modifier
                        .padding(start = 24.dp, end = 6.dp)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    // Model tag badge (e.g. H4)
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = colors.secondary,
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Text(
                            text = StudioFormatUtils.shortModelTag(conv.model),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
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
                            shape = RoundedCornerShape(5.dp),
                            color = colors.emerald.copy(alpha = 0.14f),
                        ) {
                            Text(
                                text = if (fileCount > 0) "E1·${fileCount}f" else "E1",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.emerald,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                            )
                        }
                    }

                    conv.githubProject?.let { gh ->
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = colors.violet.copy(alpha = 0.15f),
                        ) {
                            Text(
                                text = gh.repo,
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = colors.violet,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                            )
                        }
                    }

                    if (conv.compactedContext != null) {
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = colors.amber.copy(alpha = 0.14f),
                        ) {
                            Text(
                                text = "Mem",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = colors.amber,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = colors.card,
            title = { Text("Hapus Percakapan?", color = colors.foreground) },
            text = {
                Text(
                    text = "Percakapan \"${conv.title}\" dan file workspace lokalnya akan dihapus permanen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.mutedForeground,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.destructive,
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Hapus")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Batal", color = colors.mutedForeground)
                }
            },
        )
    }
}
}
