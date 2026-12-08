package com.adamstudio.workspace.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Attachment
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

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
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val showScrollToBottom by remember {
        derivedStateOf { listState.canScrollForward && messages.isNotEmpty() }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    LaunchedEffect(streamState.content.length, streamState.toolEvents.size) {
        if (messages.isNotEmpty() && !listState.canScrollForward) {
            listState.scrollToItem(messages.lastIndex)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(messages, key = { it.id }) { msg ->
                val isActiveStreaming = streamState.isStreaming && streamState.messageId == msg.id
                Box(modifier = Modifier.animateItem()) {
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

        // Floating Scroll-to-Bottom Pill Button matching Web Studio UI
        AnimatedVisibility(
            visible = showScrollToBottom,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.78f, animationSpec = spring(stiffness = Spring.StiffnessMedium)),
            exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.78f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp),
        ) {
            val scrollInteraction = remember { MutableInteractionSource() }
            val scrollPressed by scrollInteraction.collectIsPressedAsState()
            val scrollScale by animateFloatAsState(
                targetValue = if (scrollPressed) 0.88f else 1f,
                animationSpec = spring(stiffness = Spring.StiffnessMedium),
                label = "scroll_btn_scale",
            )
            Surface(
                shape = CircleShape,
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.border),
                shadowElevation = 10.dp,
                modifier = Modifier
                    .scale(scrollScale)
                    .size(38.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = scrollInteraction,
                        indication = null,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch {
                            if (messages.isNotEmpty()) {
                                listState.animateScrollToItem(messages.lastIndex)
                            }
                        }
                    }
                    .testTag("scroll_to_bottom_button"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.ArrowDownward,
                        contentDescription = "Gulir ke bawah",
                        tint = colors.foreground,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun UserMessageBubble(
    message: ChatMessage,
    onEdit: (String) -> Unit,
    onPreviewImage: (Attachment) -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var editing by remember { mutableStateOf(false) }
    var editDraft by remember(message.id, message.content) { mutableStateOf(message.content) }
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f, fill = false),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                val bubbleShape = RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp)
                Surface(
                    shape = bubbleShape,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, colors.border),
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .widthIn(max = 520.dp)
                        .background(
                            Brush.linearGradient(listOf(colors.userBubbleStart, colors.userBubbleEnd)),
                            bubbleShape,
                        ),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 12.dp),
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
                            lineHeight = 22.sp,
                            color = colors.foreground,
                        )
                    }
                }

                // Floating Pill Action Bar below User Bubble: [📋 Salin | ✏️ Edit]
                Surface(
                    shape = RoundedCornerShape(13.dp),
                    color = colors.card,
                    border = BorderStroke(1.dp, colors.border),
                    shadowElevation = 2.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        BubbleActionPillItem(
                            icon = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                            label = if (copied) "Tersalin" else "Salin",
                            active = copied,
                            activeColor = colors.emerald,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("prompt", message.content))
                                copied = true
                            },
                            testTag = "user_copy_button_${message.id}",
                        )

                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(14.dp)
                                .background(colors.border),
                        )

                        BubbleActionPillItem(
                            icon = Icons.Filled.Edit,
                            label = "Edit",
                            active = false,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                editDraft = message.content
                                editing = true
                            },
                            testTag = "user_edit_button_${message.id}",
                        )
                    }
                }
            }

            // Right-side Circular User Avatar matching Web Screenshot 2
            Surface(
                shape = CircleShape,
                color = colors.primary.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.42f)),
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(30.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Person,
                        contentDescription = "Pengguna",
                        tint = colors.primary,
                        modifier = Modifier.size(16.dp),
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
    val haptic = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val modelLabel = remember(message.model) {
        message.model?.takeIf { it.isNotBlank() } ?: "gemini-4-hydrogen"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Top Header Row: Circular [A✦] + [CPU icon + model-id pill] + streaming status
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AdamStudioBrandMark(
                size = 30.dp,
                cornerRadius = 15.dp,
                showGlow = isStreaming,
            )

            Surface(
                shape = RoundedCornerShape(50),
                color = colors.card,
                border = BorderStroke(1.dp, if (isStreaming) colors.primary.copy(alpha = 0.45f) else colors.border),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Memory,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = modelLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.5.sp,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (isStreaming && statusText.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.primary.copy(alpha = 0.11f),
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.3f)),
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PulsingStatusDot(color = colors.primary, active = true, size = 6.dp)
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Indented Process & Content Body aligned cleanly under the header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (thought.isNotBlank()) {
                ThinkingCard(
                    thought = thought,
                    isStreaming = isStreaming && content.isBlank(),
                    durationMs = metrics?.thinkingDurationMs,
                )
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
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier.padding(vertical = 8.dp),
                ) {
                    StreamingTypingDots(color = colors.primary)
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
                    shape = RoundedCornerShape(13.dp),
                    color = colors.destructive.copy(alpha = 0.11f),
                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.42f)),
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

            // Footer Action Bar + Telemetry Chips matching Web Screenshot 2
            AnimatedVisibility(
                visible = !isStreaming,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(120)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Unified Action Pill Container: [Copy] [Read] [Star] [Regen] [Quote] [Resume]
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.card,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            BubbleActionPillItem(
                                icon = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                label = if (copied) "Copied" else "Copy",
                                active = copied,
                                activeColor = colors.emerald,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("reply", content))
                                    copied = true
                                },
                                testTag = "assistant_copy_button_${message.id}",
                            )

                            BubbleActionPillItem(
                                icon = if (isSpeaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                                label = if (isSpeaking) "Stop" else "Read",
                                active = isSpeaking,
                                activeColor = colors.primary,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleSpeak()
                                },
                                testTag = "assistant_read_button_${message.id}",
                            )

                            BubbleActionPillItem(
                                icon = if (message.starred) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                                label = if (message.starred) "Starred" else "Star",
                                active = message.starred,
                                activeColor = colors.amber,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleStar()
                                },
                                testTag = "assistant_star_button_${message.id}",
                            )

                            BubbleActionPillItem(
                                icon = Icons.Filled.Refresh,
                                label = "Regen",
                                active = false,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onRegenerate()
                                },
                                testTag = "assistant_regen_button_${message.id}",
                            )

                            BubbleActionPillItem(
                                icon = Icons.Filled.FormatQuote,
                                label = "Quote",
                                active = false,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onQuote(false)
                                },
                                testTag = "assistant_quote_button_${message.id}",
                            )

                            if (message.stopped) {
                                BubbleActionPillItem(
                                    icon = Icons.Filled.PlayArrow,
                                    label = "Lanjut",
                                    active = true,
                                    activeColor = colors.emerald,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onContinue()
                                    },
                                    testTag = "assistant_continue_button_${message.id}",
                                )
                            }
                        }
                    }

                    // Separate Telemetry Pill Badges: [⚡ 30911ms] [📈 199.1 tok/s] [41927/994 • $0.0703]
                    val durationMs = metrics?.durationMs
                    val tps = metrics?.tokensPerSec
                    val costStr = ModelCatalog.estimateCostUsd(message.model.orEmpty(), usage)
                    val tokenLabel = remember(usage) {
                        val p = usage?.promptTokenCount
                        val c = usage?.candidatesTokenCount
                        when {
                            p != null && c != null -> "$p/$c"
                            usage?.totalTokenCount != null -> "${StudioFormatUtils.formatCompactTokens(usage.totalTokenCount)} tok"
                            else -> null
                        }
                    }
                    val tokenAndCost = listOfNotNull(tokenLabel, costStr).joinToString(" • ")

                    if ((durationMs != null && durationMs > 0L) || (tps != null && tps > 0.0) || tokenAndCost.isNotBlank()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (durationMs != null && durationMs > 0L) {
                                TelemetryBadgePill(
                                    icon = Icons.Filled.Bolt,
                                    iconTint = colors.amber,
                                    text = "${durationMs}ms",
                                    textColor = colors.mutedForeground,
                                )
                            }

                            if (tps != null && tps > 0.0) {
                                TelemetryBadgePill(
                                    icon = Icons.Filled.ShowChart,
                                    iconTint = colors.emerald,
                                    text = String.format(Locale.US, "%.1f tok/s", tps),
                                    textColor = colors.emerald,
                                )
                            }

                            if (tokenAndCost.isNotBlank()) {
                                TelemetryBadgePill(
                                    icon = null,
                                    iconTint = colors.mutedForeground,
                                    text = tokenAndCost,
                                    textColor = colors.mutedForeground,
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
private fun BubbleActionPillItem(
    icon: ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color? = null,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = LocalStudioColors.current
    val highlight = activeColor ?: colors.primary
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "action_pill_scale",
    )
    val bg by animateColorAsState(
        targetValue = if (active) highlight.copy(alpha = 0.13f) else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "action_pill_bg",
    )
    val fg by animateColorAsState(
        targetValue = if (active) highlight else colors.mutedForeground,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "action_pill_fg",
    )

    Row(
        modifier = Modifier
            .scale(scale)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 9.dp, vertical = 6.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        AnimatedContent(
            targetState = icon,
            transitionSpec = {
                (fadeIn(tween(120)) + scaleIn(initialScale = 0.78f))
                    .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.78f))
            },
            label = "action_icon_anim",
        ) { targetIcon ->
            Icon(
                imageVector = targetIcon,
                contentDescription = label,
                tint = fg,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = if (active) fg else colors.foreground.copy(alpha = 0.85f),
            maxLines = 1,
        )
    }
}

@Composable
private fun TelemetryBadgePill(
    icon: ImageVector?,
    iconTint: Color,
    text: String,
    textColor: Color,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(50),
        color = colors.card,
        border = BorderStroke(1.dp, colors.border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.5.sp,
                color = textColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun StreamingTypingDots(color: Color) {
    val inf = rememberInfiniteTransition(label = "typing_dots")
    val a1 by inf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(420, 0, FastOutSlowInEasing), RepeatMode.Reverse), label = "d1")
    val a2 by inf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(420, 140, FastOutSlowInEasing), RepeatMode.Reverse), label = "d2")
    val a3 by inf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(420, 280, FastOutSlowInEasing), RepeatMode.Reverse), label = "d3")

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(a1, a2, a3).forEach { alpha ->
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .alpha(alpha)
                    .background(color, CircleShape),
            )
        }
    }
}

@Composable
fun ThinkingCard(
    thought: String,
    isStreaming: Boolean,
    durationMs: Long? = null,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    var expanded by remember(isStreaming) { mutableStateOf(isStreaming) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(
        targetValue = if (pressed) 0.982f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "thinking_card_scale",
    )
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "thinking_chevron",
    )
    val borderTint by animateColorAsState(
        targetValue = when {
            isStreaming -> colors.primary.copy(alpha = 0.55f)
            expanded -> colors.primary.copy(alpha = 0.35f)
            else -> colors.border
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "thinking_border",
    )

    val badgeLabel = remember(durationMs, thought.length, isStreaming) {
        when {
            isStreaming -> "Live"
            durationMs != null && durationMs > 0L -> String.format(Locale.US, "%.1fs", durationMs / 1000.0)
            else -> "${StudioFormatUtils.formatCompactTokens(StudioFormatUtils.estimateTokens(thought))} tok"
        }
    }

    Surface(
        shape = RoundedCornerShape(15.dp),
        color = colors.card,
        border = BorderStroke(1.dp, borderTint),
        modifier = Modifier
            .fillMaxWidth()
            .scale(cardScale)
            .clip(RoundedCornerShape(15.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                expanded = !expanded
            },
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                            .size(28.dp)
                            .background(colors.primary.copy(alpha = 0.14f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Psychology,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = if (isStreaming) "Reasoning Process…" else "Reasoning Process",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.background.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Schedule,
                                contentDescription = null,
                                tint = if (isStreaming) colors.primary else colors.mutedForeground,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp,
                                color = if (isStreaming) colors.primary else colors.mutedForeground,
                            )
                        }
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = colors.secondary,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.size(26.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.ChevronRight,
                            contentDescription = "Toggle reasoning",
                            tint = colors.mutedForeground,
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(chevronRot),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(160)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = fadeOut(tween(120)) + shrinkVertically(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(24.dp)
                            .background(colors.primary.copy(alpha = 0.45f), CircleShape),
                    )
                    Text(
                        text = thought.trim(),
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 19.sp,
                        color = colors.mutedForeground,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
fun ToolTraceCard(events: List<ToolTraceItem>) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val hasRunning = remember(events) { events.any { it.status == "running" } }
    var expanded by remember(hasRunning) { mutableStateOf(hasRunning) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(
        targetValue = if (pressed) 0.982f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "tool_card_scale",
    )
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "tool_chevron",
    )
    val borderTint by animateColorAsState(
        targetValue = when {
            hasRunning -> colors.emerald.copy(alpha = 0.55f)
            expanded -> colors.emerald.copy(alpha = 0.35f)
            else -> colors.border
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "tool_border",
    )

    val isGitHubTrace = remember(events) {
        events.any {
            it.name.contains("github", ignoreCase = true) ||
                it.name.contains("repo", ignoreCase = true) ||
                it.name.contains("file", ignoreCase = true)
        }
    }
    val doneCount = remember(events) { events.count { it.status != "running" } }

    Surface(
        shape = RoundedCornerShape(15.dp),
        color = colors.card,
        border = BorderStroke(1.dp, borderTint),
        modifier = Modifier
            .fillMaxWidth()
            .scale(cardScale)
            .clip(RoundedCornerShape(15.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                expanded = !expanded
            },
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                            .size(28.dp)
                            .background(colors.emerald.copy(alpha = 0.14f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (hasRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = colors.emerald,
                            )
                        } else {
                            Icon(
                                imageVector = if (isGitHubTrace) Icons.Filled.FolderOpen else Icons.Filled.Terminal,
                                contentDescription = null,
                                tint = colors.emerald,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                    Text(
                        text = if (isGitHubTrace) "GitHub MCP Trace" else "Agentic Tool Trace",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.background.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Text(
                            text = "$doneCount/${events.size} step",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = if (hasRunning) colors.emerald else colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = colors.secondary,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.size(26.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.ChevronRight,
                            contentDescription = "Toggle tool trace",
                            tint = colors.mutedForeground,
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(chevronRot),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(160)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = fadeOut(tween(120)) + shrinkVertically(),
            ) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    events.forEach { ev ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.background.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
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
        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.42f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(accent = colors.emerald, alpha = 0.65f)
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .background(colors.emerald.copy(alpha = 0.14f), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.RocketLaunch, null, tint = colors.emerald, modifier = Modifier.size(17.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(clarification.title, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                        clarification.subtitle?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                        }
                    }
                }

                if (clarification.submitted) {
                    Surface(
                        shape = RoundedCornerShape(11.dp),
                        color = colors.emerald.copy(alpha = 0.11f),
                        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.3f)),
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
                                val optBg by animateColorAsState(
                                    targetValue = if (isChosen) colors.emerald.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.72f),
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "clar_opt_bg",
                                )
                                val optBorder by animateColorAsState(
                                    targetValue = if (isChosen) colors.emerald else colors.border,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "clar_opt_border",
                                )
                                StudioInteractiveSurface(
                                    onClick = {
                                        selectedOptions[q.id] = if (q.type == "multiple") {
                                            if (isChosen) curSet - opt.id else curSet + opt.id
                                        } else {
                                            setOf(opt.id)
                                        }
                                    },
                                    shape = RoundedCornerShape(11.dp),
                                    color = optBg,
                                    borderColor = optBorder,
                                    borderWidth = if (isChosen) 1.4.dp else 1.dp,
                                    pressedScale = 0.975f,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(opt.label, style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                                                if (opt.recommended) {
                                                    Surface(
                                                        shape = RoundedCornerShape(50),
                                                        color = colors.emerald.copy(alpha = 0.14f),
                                                    ) {
                                                        Text(
                                                            "Rekomendasi",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontSize = 10.sp,
                                                            color = colors.emerald,
                                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                                                        )
                                                    }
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
                                    shape = RoundedCornerShape(11.dp),
                                    placeholder = { Text(q.placeholder ?: "Tambahkan detail kustom (opsional)…") },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onSubmit("Langsung bangun aplikasi dengan semua rekomendasi arsitektur AI terbaikmu.") },
                            shape = RoundedCornerShape(11.dp),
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
                            shape = RoundedCornerShape(11.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("submit_clarification_button"),
                        ) { Text("Bangun Sekarang") }
                    }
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
        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.38f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(accent = colors.emerald, alpha = 0.65f)
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .background(colors.emerald.copy(alpha = 0.14f), RoundedCornerShape(9.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.RocketLaunch, null, tint = colors.emerald, modifier = Modifier.size(16.dp))
                        }
                        Text(plan.title, style = MaterialTheme.typography.titleSmall, color = colors.foreground)
                    }
                    if (hasWorkspaceFiles) {
                        StudioInteractiveSurface(
                            onClick = onOpenIde,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.emerald,
                            borderColor = colors.emerald,
                            pressedScale = 0.94f,
                            modifier = Modifier.testTag("plan_card_open_ide_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Filled.Code, null, tint = colors.primaryForeground, modifier = Modifier.size(14.dp))
                                Text("Buka IDE", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = colors.primaryForeground)
                            }
                        }
                    }
                }

                if (plan.summary.isNotBlank()) {
                    Text(plan.summary, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val activeIdx = phases.indexOfFirst { it.first == plan.status }.coerceAtLeast(0)
                    phases.forEachIndexed { idx, (_, label) ->
                        val reached = idx <= activeIdx
                        val bg by animateColorAsState(
                            targetValue = if (reached) colors.emerald.copy(alpha = 0.16f) else colors.background,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "plan_phase_bg",
                        )
                        val fg by animateColorAsState(
                            targetValue = if (reached) colors.emerald else colors.mutedForeground,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "plan_phase_fg",
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = bg,
                            border = BorderStroke(1.dp, if (reached) colors.emerald.copy(alpha = 0.35f) else colors.border),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (reached) FontWeight.SemiBold else FontWeight.Medium,
                                    color = fg,
                                    modifier = Modifier.padding(vertical = 5.dp, horizontal = 4.dp),
                                )
                            }
                        }
                    }
                }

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
                    StudioInteractiveSurface(
                        onClick = { runCatching { uriHandler.openUri(src.uri) } },
                        shape = RoundedCornerShape(10.dp),
                        color = colors.cardElevated,
                        borderColor = colors.border,
                        pressedScale = 0.95f,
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
