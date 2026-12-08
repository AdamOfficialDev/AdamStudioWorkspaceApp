package com.adamstudio.workspace.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.StreamMetrics
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.StudioDialog

@Composable
fun ChatMessageList(
    messages: List<ChatMessage>,
    streamState: ActiveStreamState,
    playingTtsMessageId: String?,
    hasWorkspaceFiles: Boolean,
    onOpenArtifact: (ArtifactItem) -> Unit,
    onOpenWorkspace: () -> Unit,
    onSubmitClarification: (String, String) -> Unit,
    onContinueMessage: (String) -> Unit,
    onEditUserMessage: (String, String) -> Unit,
    onRegenerateAssistant: (String) -> Unit,
    onQuoteText: (String, Boolean) -> Unit,
    onToggleStar: (String) -> Unit,
    onToggleSpeak: (String, String) -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, streamState.content.length, streamState.toolEvents.size) {
        if (messages.isNotEmpty()) {
            listState.scrollToItem(messages.lastIndex)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(messages, key = { it.id }) { msg ->
            val isActiveStreaming = streamState.isStreaming && streamState.messageId == msg.id
            if (msg.role == "user") {
                UserMessageBubble(
                    message = msg,
                    onEdit = { newText -> onEditUserMessage(msg.id, newText) },
                    onPreviewImage = { att ->
                        if (!att.data.isNullOrBlank()) {
                            onOpenDialog(StudioDialog.ImagePreview(att.data, att.mimeType, att.name))
                        }
                    },
                )
            } else {
                val effectiveContent = if (isActiveStreaming) streamState.content else msg.content
                val effectiveThought = if (isActiveStreaming) streamState.thought else msg.thought.orEmpty()
                val effectiveTools = if (isActiveStreaming) streamState.toolEvents else msg.toolEvents.orEmpty()
                val effectiveClarification = if (isActiveStreaming) streamState.clarification else msg.clarification
                val effectivePlan = if (isActiveStreaming) streamState.plan else msg.plan
                val effectiveGrounding = if (isActiveStreaming) streamState.grounding else msg.grounding
                val effectiveUsage = if (isActiveStreaming) streamState.usage else msg.usage
                val effectiveMetrics = if (isActiveStreaming) streamState.metrics else msg.metrics

                AssistantMessageCard(
                    message = msg,
                    isStreaming = isActiveStreaming,
                    statusText = if (isActiveStreaming) streamState.statusText else "",
                    content = effectiveContent,
                    thought = effectiveThought,
                    toolEvents = effectiveTools,
                    clarification = effectiveClarification,
                    plan = effectivePlan,
                    grounding = effectiveGrounding,
                    usage = effectiveUsage,
                    metrics = effectiveMetrics,
                    isSpeaking = playingTtsMessageId == msg.id,
                    hasWorkspaceFiles = hasWorkspaceFiles,
                    onOpenArtifact = onOpenArtifact,
                    onOpenWorkspace = onOpenWorkspace,
                    onSubmitClarification = { summary -> onSubmitClarification(msg.id, summary) },
                    onContinue = { onContinueMessage(msg.id) },
                    onRegenerate = { onRegenerateAssistant(msg.id) },
                    onQuote = { explain -> onQuoteText(effectiveContent, explain) },
                    onToggleStar = { onToggleStar(msg.id) },
                    onToggleSpeak = { onToggleSpeak(msg.id, effectiveContent) },
                )
            }
        }
    }
}

@Composable
private fun UserMessageBubble(
    message: ChatMessage,
    onEdit: (String) -> Unit,
    onPreviewImage: (com.adamstudio.workspace.data.model.Attachment) -> Unit,
) {
    val colors = LocalStudioColors.current
    var editing by remember { mutableStateOf(false) }
    var editDraft by remember(message.id, message.content) { mutableStateOf(message.content) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp),
            color = colors.userBubbleEnd,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .widthIn(max = 540.dp)
                .background(
                    Brush.linearGradient(listOf(colors.userBubbleStart, colors.userBubbleEnd)),
                    RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp),
                ),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                message.visualTarget?.let { vt ->
                    Row(
                        modifier = Modifier
                            .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(Icons.Filled.Code, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                        Text(
                            text = "<${vt.selector}>",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            color = colors.primary,
                        )
                    }
                }

                if (!message.attachments.isNullOrEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        message.attachments.forEach { att ->
                            if (att.kind == "image" && !att.data.isNullOrBlank()) {
                                val bmp = remember(att.id) {
                                    runCatching {
                                        val bytes = Base64.decode(att.data, Base64.DEFAULT)
                                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                                    }.getOrNull()
                                }
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp,
                                        contentDescription = att.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(72.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { onPreviewImage(att) },
                                    )
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .background(colors.secondary, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 9.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(Icons.Filled.AttachFile, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                                    Text(
                                        text = att.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.foreground,
                )

                Row(
                    modifier = Modifier.align(Alignment.End),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Edit & Resend",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.mutedForeground,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                editDraft = message.content
                                editing = true
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }

    if (editing) {
        AlertDialog(
            onDismissRequest = { editing = false },
            containerColor = colors.card,
            title = { Text("Edit & Kirim Ulang") },
            text = {
                OutlinedTextField(
                    value = editDraft,
                    onValueChange = { editDraft = it },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        editing = false
                        onEdit(editDraft)
                    },
                ) { Text("Kirim Ulang") }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text("Batal") }
            },
        )
    }
}

@Composable
private fun AssistantMessageCard(
    message: ChatMessage,
    isStreaming: Boolean,
    statusText: String,
    content: String,
    thought: String,
    toolEvents: List<ToolTraceItem>,
    clarification: EmergentClarification?,
    plan: EmergentPlan?,
    grounding: GroundingMetadataInfo?,
    usage: TokenUsage?,
    metrics: StreamMetrics?,
    isSpeaking: Boolean,
    hasWorkspaceFiles: Boolean,
    onOpenArtifact: (ArtifactItem) -> Unit,
    onOpenWorkspace: () -> Unit,
    onSubmitClarification: (String) -> Unit,
    onContinue: () -> Unit,
    onRegenerate: () -> Unit,
    onQuote: (Boolean) -> Unit,
    onToggleStar: () -> Unit,
    onToggleSpeak: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Header badge row
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .background(colors.primary.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.AutoAwesome, null, tint = colors.primary, modifier = Modifier.size(14.dp))
            }
            Text(
                text = message.model?.let { ModelCatalog.getModelInfo(it).name } ?: "Adam Studio AI",
                style = MaterialTheme.typography.labelLarge,
                color = colors.foreground,
            )
            if (isStreaming && statusText.isNotBlank()) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (thought.isNotBlank()) {
            ThinkingCard(thought = thought, isStreaming = isStreaming && content.isBlank())
        }

        if (toolEvents.isNotEmpty()) {
            ToolTraceCard(events = toolEvents)
        }

        if (clarification != null) {
            EmergentClarificationCard(
                clarification = clarification,
                onSubmit = onSubmitClarification,
            )
        }

        if (plan != null) {
            EmergentPlanCard(
                plan = plan,
                hasWorkspaceFiles = hasWorkspaceFiles,
                onOpenIde = onOpenWorkspace,
            )
        }

        if (content.isNotBlank()) {
            MarkdownRenderer(
                markdown = content,
                messageId = message.id,
                onOpenArtifact = onOpenArtifact,
            )
        } else if (isStreaming && thought.isBlank() && toolEvents.isEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(vertical = 6.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.primary)
                Text(
                    text = statusText.ifBlank { "Menghubungkan ke Gemini SSE…" },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.mutedForeground,
                )
            }
        }

        if (grounding != null) {
            GroundingSourcesBlock(grounding = grounding)
        }

        if (!message.error.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.destructive.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Filled.Error, null, tint = colors.destructive, modifier = Modifier.size(18.dp))
                    Text(
                        text = message.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.destructive,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onContinue) {
                        Text("Lanjutkan")
                    }
                }
            }
        }

        if (!isStreaming) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("reply", content))
                            copied = true
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                            contentDescription = "Copy response",
                            tint = if (copied) colors.emerald else colors.mutedForeground,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    IconButton(onClick = onRegenerate, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Refresh, "Regenerate", tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = { onQuote(false) }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.FormatQuote, "Quote in composer", tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = onToggleSpeak, modifier = Modifier.size(40.dp)) {
                        Icon(
                            imageVector = if (isSpeaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Read aloud",
                            tint = if (isSpeaking) colors.primary else colors.mutedForeground,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    IconButton(onClick = onToggleStar, modifier = Modifier.size(40.dp)) {
                        Icon(
                            imageVector = if (message.starred) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                            contentDescription = "Bookmark message",
                            tint = if (message.starred) colors.amber else colors.mutedForeground,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    if (message.stopped) {
                        TextButton(onClick = onContinue) {
                            Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Lanjutkan", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                // Telemetry badge
                val costStr = ModelCatalog.estimateCostUsd(message.model.orEmpty(), usage)
                val tpsStr = metrics?.tokensPerSec?.let { if (it > 0) "${it.toInt()} tok/s" else null }
                val metaParts = listOfNotNull(
                    usage?.totalTokenCount?.let { "${StudioFormatUtils.formatCompactTokens(it)} tok" },
                    tpsStr,
                    costStr,
                )
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" • "),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = colors.mutedForeground,
                    )
                }
            }
        }
    }
}

@Composable
fun ThinkingCard(thought: String, isStreaming: Boolean) {
    val colors = LocalStudioColors.current
    var expanded by remember(isStreaming) { mutableStateOf(isStreaming) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.violet.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, colors.violet.copy(alpha = 0.28f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { expanded = !expanded },
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Psychology, null, tint = colors.violet, modifier = Modifier.size(16.dp))
                    Text(
                        text = if (isStreaming) "Thinking Process (Live)…" else "Thinking Trace",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.violet,
                    )
                    Text(
                        text = "${thought.length} chars",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = colors.mutedForeground,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = "Toggle thinking",
                    tint = colors.mutedForeground,
                    modifier = Modifier.size(18.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = thought.trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.mutedForeground,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
fun ToolTraceCard(events: List<ToolTraceItem>) {
    val colors = LocalStudioColors.current
    var expanded by remember { mutableStateOf(true) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Terminal, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                    Text("Agentic Tool Execution (${events.size})", style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = colors.mutedForeground,
                    modifier = Modifier.size(18.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    events.forEach { ev ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.background.copy(alpha = 0.6f), RoundedCornerShape(9.dp))
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            when (ev.status) {
                                "running" -> CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = colors.primary)
                                "error" -> Icon(Icons.Filled.Error, null, tint = colors.destructive, modifier = Modifier.size(14.dp))
                                else -> Icon(Icons.Filled.CheckCircle, null, tint = colors.emerald, modifier = Modifier.size(14.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${ev.name}(${ev.argsSummary})",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                ev.resultSummary?.let { res ->
                                    Text(
                                        text = res,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.mutedForeground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            ev.durationMs?.let { ms ->
                                Text(
                                    text = "${ms}ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.mutedForeground,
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
fun EmergentClarificationCard(
    clarification: EmergentClarification,
    onSubmit: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val selectedOptions = remember(clarification.id) { mutableStateMapOf<String, Set<String>>() }
    val customInputs = remember(clarification.id) { mutableStateMapOf<String, String>() }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.RocketLaunch, null, tint = colors.emerald, modifier = Modifier.size(18.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(clarification.title, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                    clarification.subtitle?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                    }
                }
            }

            if (clarification.submitted) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.emerald.copy(alpha = 0.1f),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Filled.CheckCircle, null, tint = colors.emerald, modifier = Modifier.size(16.dp))
                        Text(
                            text = clarification.submittedSummary ?: "Jawaban klarifikasi dikirim.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.foreground,
                        )
                    }
                }
            } else {
                clarification.questions.forEach { q ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(q.question, style = MaterialTheme.typography.labelLarge, color = colors.foreground)
                        q.options.forEach { opt ->
                            val curSet = selectedOptions[q.id].orEmpty()
                            val isChosen = curSet.contains(opt.id)
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isChosen) colors.emerald.copy(alpha = 0.14f) else colors.background,
                                border = BorderStroke(1.dp, if (isChosen) colors.emerald else colors.border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        selectedOptions[q.id] = if (q.type == "multiple") {
                                            if (isChosen) curSet - opt.id else curSet + opt.id
                                        } else {
                                            setOf(opt.id)
                                        }
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(opt.label, style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                                            if (opt.recommended) {
                                                Text(
                                                    "Rekomendasi",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.emerald,
                                                )
                                            }
                                        }
                                        opt.description?.let {
                                            Text(it, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                                        }
                                    }
                                    if (isChosen) {
                                        Icon(Icons.Filled.Check, null, tint = colors.emerald, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                        if (q.allowCustomInput || q.type == "input") {
                            OutlinedTextField(
                                value = customInputs[q.id].orEmpty(),
                                onValueChange = { customInputs[q.id] = it },
                                singleLine = true,
                                placeholder = { Text(q.placeholder ?: "Tambahkan detail kustom (opsional)…") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { onSubmit("Langsung bangun aplikasi dengan semua rekomendasi arsitektur AI terbaikmu.") },
                        modifier = Modifier.weight(1f),
                    ) { Text("Pakai Rekomendasi") }

                    Button(
                        onClick = {
                            val summary = clarification.questions.joinToString("\n") { q ->
                                val picked = selectedOptions[q.id].orEmpty().mapNotNull { id ->
                                    q.options.find { it.id == id }?.label
                                }
                                val custom = customInputs[q.id]?.trim().orEmpty()
                                val combined = (picked + listOfNotNull(custom.ifBlank { null })).ifEmpty {
                                    listOf(q.options.firstOrNull { it.recommended }?.label ?: "Rekomendasi default")
                                }
                                "- ${q.question}: ${combined.joinToString(", ")}"
                            }
                            onSubmit("Berikut spesifikasi yang saya pilih:\n$summary\n\nSilakan bangun aplikasinya sekarang.")
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("submit_clarification_button"),
                    ) { Text("Bangun Sekarang") }
                }
            }
        }
    }
}

@Composable
fun EmergentPlanCard(
    plan: EmergentPlan,
    hasWorkspaceFiles: Boolean,
    onOpenIde: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val phases = listOf("planning" to "Plan", "building" to "Build", "verifying" to "Verify", "ready" to "Ready")

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.RocketLaunch, null, tint = colors.emerald, modifier = Modifier.size(18.dp))
                    Text(plan.title, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                }
                if (hasWorkspaceFiles) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.emerald,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onOpenIde() }
                            .testTag("plan_card_open_ide_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Filled.Code, null, tint = colors.primaryForeground, modifier = Modifier.size(14.dp))
                            Text("Buka IDE", style = MaterialTheme.typography.labelSmall, color = colors.primaryForeground)
                        }
                    }
                }
            }

            if (plan.summary.isNotBlank()) {
                Text(plan.summary, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
            }

            // 4-phase stepper
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val activeIdx = phases.indexOfFirst { it.first == plan.status }.coerceAtLeast(0)
                phases.forEachIndexed { idx, (_, label) ->
                    val reached = idx <= activeIdx
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (reached) colors.emerald.copy(alpha = 0.16f) else colors.background,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (reached) colors.emerald else colors.mutedForeground,
                            modifier = Modifier.padding(vertical = 5.dp, horizontal = 4.dp),
                        )
                    }
                }
            }

            // Tasks
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                plan.tasks.forEach { task ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (task.status) {
                            "completed" -> Icon(Icons.Filled.CheckCircle, null, tint = colors.emerald, modifier = Modifier.size(15.dp))
                            "in_progress" -> CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = colors.primary)
                            "failed" -> Icon(Icons.Filled.Error, null, tint = colors.destructive, modifier = Modifier.size(15.dp))
                            else -> Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .background(colors.border, CircleShape),
                            )
                        }
                        Text(
                            text = task.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (task.status == "completed") colors.mutedForeground else colors.foreground,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GroundingSourcesBlock(grounding: GroundingMetadataInfo) {
    val colors = LocalStudioColors.current
    val uriHandler = LocalUriHandler.current

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (grounding.webSearchQueries.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                grounding.webSearchQueries.forEach { q ->
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.secondary,
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Filled.Search, null, tint = colors.primary, modifier = Modifier.size(12.dp))
                            Text(q, style = MaterialTheme.typography.labelSmall, color = colors.mutedForeground)
                        }
                    }
                }
            }
        }

        if (grounding.sources.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                grounding.sources.forEach { src ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.cardElevated,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { runCatching { uriHandler.openUri(src.uri) } },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.Filled.Link, null, tint = colors.primary, modifier = Modifier.size(12.dp))
                            Text(
                                text = src.title ?: src.uri,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 180.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
