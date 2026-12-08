package com.adamstudio.workspace.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Source
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.domain.SidebarFilter
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.SidebarGroup

@Composable
fun SidebarContent(
    groups: List<SidebarGroup>,
    activeConversationId: String?,
    searchQuery: String,
    activeFilter: SidebarFilter,
    skin: ThemeSkin,
    onSearchChange: (String) -> Unit,
    onFilterChange: (SidebarFilter) -> Unit,
    onSelectConversation: (String) -> Unit,
    onNewChat: () -> Unit,
    onTogglePin: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onCycleSkin: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    var renamingConv by remember { mutableStateOf<Conversation?>(null) }
    var renameText by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(colors.card)
            .padding(top = 12.dp),
    ) {
        // Brand + New Chat
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(colors.primary.copy(alpha = 0.16f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.foreground,
                    )
                    Text(
                        text = "Android Studio Workspace",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.mutedForeground,
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.primary,
                modifier = Modifier
                    .height(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onNewChat() }
                    .testTag("sidebar_new_chat_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = stringResource(R.string.action_new_chat),
                        tint = colors.primaryForeground,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Baru",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.primaryForeground,
                    )
                }
            }
        }

        // Search Bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            singleLine = true,
            placeholder = { Text("Cari chat, repo, atau kode…", style = MaterialTheme.typography.bodySmall) },
            leadingIcon = {
                Icon(Icons.Filled.Search, contentDescription = null, tint = colors.mutedForeground, modifier = Modifier.size(18.dp))
            },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .testTag("sidebar_search_input"),
        )

        // Filter Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SidebarFilter.entries.forEach { filter ->
                val selected = activeFilter == filter
                FilterChip(
                    selected = selected,
                    onClick = { onFilterChange(filter) },
                    label = { Text(filter.label, style = MaterialTheme.typography.labelSmall) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.primary.copy(alpha = 0.18f),
                        selectedLabelColor = colors.primary,
                    ),
                )
            }
        }

        HorizontalDivider(color = colors.border.copy(alpha = 0.6f), modifier = Modifier.padding(top = 4.dp))

        // Grouped Session List
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                    item(key = "header-${group.bucket.name}") {
                        Text(
                            text = group.bucket.label.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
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
                        )
                    }
                }
            }
        }

        // Footer Controls
        HorizontalDivider(color = colors.border)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.secondary,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onCycleSkin() }
                    .testTag("sidebar_theme_cycle_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(colors.primary, CircleShape),
                    )
                    Text(
                        text = skin.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Filled.Palette, null, tint = colors.mutedForeground, modifier = Modifier.size(15.dp))
                }
            }

            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .size(48.dp)
                    .background(colors.secondary, RoundedCornerShape(12.dp))
                    .testTag("sidebar_settings_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.action_settings),
                    tint = colors.foreground,
                )
            }
        }
    }

    renamingConv?.let { target ->
        AlertDialog(
            onDismissRequest = { renamingConv = null },
            containerColor = colors.card,
            title = { Text("Ubah Nama Sesi") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRename(target.id, renameText)
                        renamingConv = null
                    },
                ) { Text("Simpan") }
            },
            dismissButton = {
                TextButton(onClick = { renamingConv = null }) { Text("Batal") }
            },
        )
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
) {
    val colors = LocalStudioColors.current
    var menuOpen by remember { mutableStateOf(false) }
    val snippet = remember(conv, searchQuery) {
        if (searchQuery.isBlank()) null else StudioFormatUtils.extractSearchSnippet(conv, searchQuery)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isActive) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.35f),
        border = BorderStroke(
            width = 1.dp,
            color = if (isActive) colors.primary.copy(alpha = 0.45f) else colors.border.copy(alpha = 0.45f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .testTag("sidebar_conv_${conv.id}"),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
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
                        color = if (isActive) colors.primary else colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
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
                        modifier = Modifier.padding(top = 2.dp),
                    )
                } else {
                    Row(
                        modifier = Modifier.padding(top = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = StudioFormatUtils.shortModelTag(conv.model),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = colors.mutedForeground,
                        )
                        Text("•", color = colors.mutedForeground, style = MaterialTheme.typography.labelSmall)
                        Text(
                            text = StudioFormatUtils.formatRelativeShort(conv.updatedAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                        )
                        if (StudioFormatUtils.convIsEmergent(conv)) {
                            Icon(Icons.Filled.Code, null, tint = colors.emerald, modifier = Modifier.size(12.dp))
                        }
                        if (StudioFormatUtils.convHasGitHub(conv)) {
                            Icon(Icons.Filled.Source, null, tint = colors.primary, modifier = Modifier.size(12.dp))
                        }
                        if (StudioFormatUtils.convHasCanvas(conv)) {
                            Icon(Icons.Filled.Layers, null, tint = colors.violet, modifier = Modifier.size(12.dp))
                        }
                    }
                }
            }

            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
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
                        onClick = { menuOpen = false; onDelete() },
                    )
                }
            }
        }
    }
}
