package com.adamstudio.workspace.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Source
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.domain.ParsedImportResult
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.UniversalChatImporter
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.components.StudioSectionSurface
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.StudioDialog

@Composable
fun ImportChatDialog(
    onPickImportFile: ((String) -> Unit) -> Unit,
    onImportParsed: (ParsedImportResult) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var rawText by remember { mutableStateOf("") }
    val parsed = remember(rawText) {
        if (rawText.isBlank()) null else UniversalChatImporter.parseImportedChatContent(rawText)
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 650.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.FileUpload,
            title = "Impor Percakapan AI",
            subtitle = "Google AI Studio JSON, ChatGPT, Claude, Backup, atau Markdown/Text.",
            badgeText = parsed?.takeIf { it.ok }?.let { "${it.messages.size} msg" },
            accent = colors.primary,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StudioSectionSurface(accent = colors.primary) {
                StudioSecondaryButton(
                    text = "Pilih File (.json / .md / .txt)",
                    icon = Icons.Filled.FileUpload,
                    tint = colors.primary,
                    borderColor = colors.primary.copy(alpha = 0.42f),
                    onClick = { onPickImportFile { content -> rawText = content } },
                    modifier = Modifier.testTag("import_pick_file_button"),
                )

                StudioInputField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    label = "Atau paste teks / JSON di sini",
                    placeholder = "{ \"chunkedPrompt\": ... } atau transkrip Markdown…",
                    singleLine = false,
                    minLines = 6,
                    maxLines = 10,
                    monospace = true,
                    inputTestTag = "import_paste_input",
                )
            }

            parsed?.let { p ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (p.ok) colors.emerald.copy(alpha = 0.12f) else colors.destructive.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, if (p.ok) colors.emerald.copy(alpha = 0.55f) else colors.destructive.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (p.ok) {
                            Text("Format: ${p.sourceLabel ?: "Terdeteksi"}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.emerald)
                            Text("Judul: ${p.title ?: "Imported Session"}", style = MaterialTheme.typography.bodySmall, color = colors.foreground)
                            Text("${p.messages.size} pesan • ~${StudioFormatUtils.formatCompactTokens(p.estimatedTokens)} token", style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                        } else {
                            Text(p.error ?: "Format tidak dikenali", style = MaterialTheme.typography.bodySmall, color = colors.destructive)
                        }
                    }
                }
            }

            StudioPrimaryButton(
                text = "Impor Sekarang",
                icon = Icons.Filled.FileUpload,
                enabled = parsed?.ok == true,
                onClick = {
                    if (parsed != null && parsed.ok) {
                        onImportParsed(parsed)
                        onDismiss()
                    }
                },
                modifier = Modifier.testTag("import_confirm_button"),
            )
        }
    }
}

@Composable
fun BookmarksDialog(
    conversations: List<Conversation>,
    onSelectConversation: (String) -> Unit,
    onUnstarMessage: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val starred = remember(conversations) {
        conversations.flatMap { conv ->
            conv.messages.filter { it.starred }.map { msg -> conv to msg }
        }.sortedByDescending { it.second.createdAt }
    }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 620.dp,
        accentColor = colors.amber,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Bookmark,
            title = "Pesan Ditandai",
            subtitle = "Lompat langsung ke jawaban penting di seluruh sesi.",
            badgeText = "${starred.size}",
            accent = colors.amber,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        if (starred.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(colors.amber.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                        .border(1.dp, colors.amber.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Bookmark, null, tint = colors.amber, modifier = Modifier.size(21.dp))
                }
                Text("Belum ada pesan yang di-bookmark.", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                Text("Tekan ikon Bintang pada respons AI untuk menyimpannya di sini.", style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(starred, key = { "${it.first.id}:${it.second.id}" }) { (conv, msg) ->
                    StudioInteractiveSurface(
                        onClick = {
                            onSelectConversation(conv.id)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = colors.card,
                        borderColor = colors.border,
                        pressedScale = 0.975f,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(13.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(conv.title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.amber, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(msg.content, style = MaterialTheme.typography.bodySmall, color = colors.foreground, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onUnstarMessage(conv.id, msg.id)
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Icons.Filled.Delete, contentDescription = "Hapus bookmark", tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CommandPaletteDialog(
    conversations: List<Conversation>,
    builderMode: BuilderMode,
    onNewChat: () -> Unit,
    onToggleBuilderMode: (BuilderMode) -> Unit,
    onCycleSkin: () -> Unit,
    onToggleZen: () -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
    onSelectConversation: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    var query by remember { mutableStateOf("") }

    data class CmdAction(val id: String, val label: String, val icon: ImageVector, val action: () -> Unit)

    val actions = listOf(
        CmdAction("new", "Percakapan Baru", Icons.Filled.Add) { onNewChat(); onDismiss() },
        CmdAction(
            "mode",
            if (builderMode == BuilderMode.EMERGENT) "Ganti ke Chat Mode" else "Ganti ke Emergent E1 IDE",
            Icons.Filled.RocketLaunch,
        ) {
            onToggleBuilderMode(if (builderMode == BuilderMode.EMERGENT) BuilderMode.CHAT else BuilderMode.EMERGENT)
            onDismiss()
        },
        CmdAction(
            "mode_reanimate",
            if (builderMode == BuilderMode.REANIMATE) "Ganti ke Chat Mode (Keluar Reanimate)" else "Buka Reanimate Mode (Remotion Video)",
            Icons.Filled.MovieCreation,
        ) {
            onToggleBuilderMode(if (builderMode == BuilderMode.REANIMATE) BuilderMode.CHAT else BuilderMode.REANIMATE)
            onDismiss()
        },
        CmdAction(
            "mode_harness_builder",
            if (builderMode == BuilderMode.HARNESS_BUILDER) "Ganti ke Chat Mode (Keluar Harness Builder)" else "Buka Harness Builder (Agent Systems)",
            Icons.Filled.AccountTree,
        ) {
            onToggleBuilderMode(if (builderMode == BuilderMode.HARNESS_BUILDER) BuilderMode.CHAT else BuilderMode.HARNESS_BUILDER)
            onDismiss()
        },
        CmdAction("model", "Pilih Model Gemini", Icons.Filled.AutoAwesome) { onOpenDialog(StudioDialog.ModelSelector) },
        CmdAction("settings", "Pengaturan Studio & API Keys", Icons.Filled.Settings) { onOpenDialog(StudioDialog.Settings(0)) },
        CmdAction("memory", "Manajemen Memori Konteks", Icons.Filled.Memory) { onOpenDialog(StudioDialog.ContextManager) },
        CmdAction("github", "Hubungkan Repository GitHub", Icons.Filled.Source) { onOpenDialog(StudioDialog.GitHubConnector) },
        CmdAction("connectors", "Konektor MCP (Composio / Remote)", Icons.Filled.Memory) { onOpenDialog(StudioDialog.Connectors) },
        CmdAction("import", "Impor Percakapan JSON/MD", Icons.Filled.FileUpload) { onOpenDialog(StudioDialog.ImportChat) },
        CmdAction("bookmarks", "Lihat Bookmark", Icons.Filled.Bookmark) { onOpenDialog(StudioDialog.Bookmarks) },
        CmdAction("skin", "Ganti Tema Warna", Icons.Filled.Palette) { onCycleSkin(); onDismiss() },
        CmdAction("zen", "Toggle Mode Zen", Icons.Filled.Fullscreen) { onToggleZen(); onDismiss() },
    )

    val q = query.trim().lowercase()
    val filteredActions = actions.filter { q.isEmpty() || it.label.lowercase().contains(q) }
    val filteredConvs = conversations.filter { q.isEmpty() || it.title.lowercase().contains(q) }.take(8)

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 610.dp,
        accentColor = colors.primary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StudioInputField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Cari perintah atau percakapan…",
                leadingIcon = Icons.Filled.Search,
                singleLine = true,
                inputTestTag = "command_palette_search",
                trailingContent = if (query.isNotEmpty()) {
                    {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(colors.secondary)
                                .clickable { query = "" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Bersihkan", tint = colors.mutedForeground, modifier = Modifier.size(12.dp))
                        }
                    }
                } else null,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = CircleShape,
                color = colors.secondary,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable { onDismiss() },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Close, contentDescription = "Tutup", tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                }
            }
        }
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        LazyColumn(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(filteredActions, key = { it.id }) { item ->
                StudioInteractiveSurface(
                    onClick = item.action,
                    shape = RoundedCornerShape(13.dp),
                    color = colors.card,
                    borderColor = colors.border,
                    pressedScale = 0.975f,
                    modifier = Modifier.fillMaxWidth(),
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
                                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(9.dp))
                                .border(1.dp, colors.primary.copy(alpha = 0.25f), RoundedCornerShape(9.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(item.icon, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                        }
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colors.foreground,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                    }
                }
            }

            if (filteredConvs.isNotEmpty()) {
                item {
                    Text(
                        text = "PERCAKAPAN TERKINI",
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.8.sp,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(top = 8.dp, bottom = 3.dp, start = 4.dp),
                    )
                }
                items(filteredConvs, key = { "conv-${it.id}" }) { conv ->
                    StudioInteractiveSurface(
                        onClick = {
                            onSelectConversation(conv.id)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = colors.card,
                        borderColor = colors.border,
                        pressedScale = 0.975f,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = conv.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colors.secondary,
                            ) {
                                Text(
                                    text = StudioFormatUtils.shortModelTag(conv.model),
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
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
fun ShortcutsDialog(
    onInsertSlashTemplate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalStudioColors.current
    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        maxWidth = 540.dp,
        maxHeight = 600.dp,
        accentColor = colors.primary,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Keyboard,
            title = "Slash Commands & Tips Studio",
            subtitle = "Ketuk perintah untuk langsung menyisipkannya ke composer.",
            badgeText = "${PersonaCatalog.SLASH_PROMPTS.size} cmds",
            accent = colors.primary,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border.copy(alpha = 0.7f))

        LazyColumn(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(PersonaCatalog.SLASH_PROMPTS, key = { it.command }) { sp ->
                StudioInteractiveSurface(
                    onClick = {
                        onInsertSlashTemplate(sp.template)
                        onDismiss()
                    },
                    shape = RoundedCornerShape(14.dp),
                    color = colors.card,
                    borderColor = colors.border,
                    pressedScale = 0.975f,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = colors.primary.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                        ) {
                            Text(
                                text = sp.command,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.primary,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(sp.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.foreground)
                            Text(sp.description, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}
