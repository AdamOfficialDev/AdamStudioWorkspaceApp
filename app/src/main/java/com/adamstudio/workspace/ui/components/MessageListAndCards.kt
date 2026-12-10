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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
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
import com.adamstudio.workspace.data.local.StudioRepository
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
import com.adamstudio.workspace.ui.theme.StudioColors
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
    workspacePlan: EmergentPlan? = null,
    jumpToMessageId: String? = null,
    highlightedMessageId: String? = null,
    onJumpHandled: () -> Unit = {},
    onClearHighlight: () -> Unit = {},
    onSaveImageToWorkspace: (Attachment) -> Unit = {},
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

    val sessionKey = messages.firstOrNull()?.id
    var visibleLimit by remember(sessionKey) { mutableIntStateOf(40) }
    val hiddenCount = (messages.size - visibleLimit).coerceAtLeast(0)
    val visibleMessages = remember(messages, visibleLimit) {
        if (messages.size <= visibleLimit) messages else messages.takeLast(visibleLimit)
    }
    val hasHiddenHeader = hiddenCount > 0
    val lastListItemIndex = (visibleMessages.size + if (hasHiddenHeader) 1 else 0) - 1

    val showScrollToBottom by remember(lastListItemIndex) {
        derivedStateOf { listState.canScrollForward && visibleMessages.isNotEmpty() }
    }

    var lastHandledSessionKey by remember { mutableStateOf<String?>(null) }
    var lastHandledTailId by remember { mutableStateOf<String?>(null) }
    val currentTailId = visibleMessages.lastOrNull()?.id

    LaunchedEffect(sessionKey, currentTailId) {
        if (visibleMessages.isEmpty() || lastListItemIndex < 0) return@LaunchedEffect
        val isSessionSwitch = lastHandledSessionKey != sessionKey
        val isNewBottomMessage = !isSessionSwitch && lastHandledTailId != currentTailId
        lastHandledSessionKey = sessionKey
        lastHandledTailId = currentTailId
        if (isSessionSwitch) {
            if (jumpToMessageId == null) {
                listState.scrollToItem(lastListItemIndex, scrollOffset = 100_000)
            }
        } else if (isNewBottomMessage && jumpToMessageId == null) {
            listState.animateScrollToItem(lastListItemIndex)
        }
    }

    LaunchedEffect(jumpToMessageId, messages.size) {
        val targetId = jumpToMessageId ?: return@LaunchedEffect
        val fullIdx = messages.indexOfFirst { it.id == targetId }
        if (fullIdx < 0) {
            onJumpHandled()
            return@LaunchedEffect
        }
        val neededLimit = messages.size - fullIdx + 6
        if (visibleLimit < neededLimit) {
            visibleLimit = neededLimit
            delay(90)
        }
        val effectiveVis = if (messages.size <= visibleLimit) messages else messages.takeLast(visibleLimit)
        val hasHeaderNow = messages.size > visibleLimit
        val visIdx = effectiveVis.indexOfFirst { it.id == targetId }
        if (visIdx >= 0) {
            val itemIdx = visIdx + if (hasHeaderNow) 1 else 0
            listState.animateScrollToItem(itemIdx)
        }
        onJumpHandled()
    }

    LaunchedEffect(highlightedMessageId) {
        if (highlightedMessageId != null) {
            delay(2600)
            onClearHighlight()
        }
    }

    LaunchedEffect(streamState.isStreaming, streamState.messageId) {
        if (!streamState.isStreaming) return@LaunchedEffect
        snapshotFlow {
            Triple(streamState.content.length, streamState.thought.length, streamState.toolEvents.size)
        }.collect {
            delay(110)
            val totalItems = listState.layoutInfo.totalItemsCount
            if (totalItems > 0) {
                val lastVis = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                if (!listState.canScrollForward || lastVis >= totalItems - 2) {
                    listState.scrollToItem(totalItems - 1, scrollOffset = 100_000)
                }
            }
        }
    }

    val activeStreamMsgId = if (streamState.isStreaming) streamState.messageId else null
    val latestPlanMsgId = remember(visibleMessages, streamState.isStreaming, streamState.messageId, streamState.plan) {
        visibleMessages.lastOrNull { msg ->
            msg.role == "assistant" && (
                msg.plan != null || (streamState.isStreaming && streamState.messageId == msg.id && streamState.plan != null)
            )
        }?.id
    }
    val latestPlanRef = remember(visibleMessages, latestPlanMsgId, workspacePlan, streamState.isStreaming, streamState.messageId, streamState.plan) {
        when {
            streamState.isStreaming && streamState.plan != null -> streamState.plan
            latestPlanMsgId != null && workspacePlan != null -> workspacePlan
            latestPlanMsgId != null -> visibleMessages.find { it.id == latestPlanMsgId }?.plan
            else -> workspacePlan
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (hasHiddenHeader) {
                item(key = "load_older_messages_pill", contentType = "load_older_pill") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val stepCount = minOf(40, hiddenCount)
                        StudioInteractiveSurface(
                            onClick = { visibleLimit += 40 },
                            shape = RoundedCornerShape(50),
                            color = colors.card,
                            borderColor = colors.border,
                            pressedScale = 0.95f,
                            modifier = Modifier.testTag("load_older_messages_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Schedule,
                                    contentDescription = null,
                                    tint = colors.primary,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "Muat $stepCount pesan lama ($hiddenCount tersisa)",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.foreground,
                                )
                            }
                        }
                        if (hiddenCount > 40) {
                            StudioInteractiveSurface(
                                onClick = { visibleLimit = messages.size },
                                shape = RoundedCornerShape(50),
                                color = colors.secondary,
                                borderColor = colors.border,
                                pressedScale = 0.95f,
                            ) {
                                Text(
                                    text = "Semua",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.mutedForeground,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                }
            }

            items(
                items = visibleMessages,
                key = { it.id },
                contentType = { it.role },
            ) { msg ->
                val isMsgHighlighted = highlightedMessageId == msg.id
                if (msg.role == "user") {
                    UserMessageBubble(
                        message = msg,
                        isHighlighted = isMsgHighlighted,
                        onEdit = { newText -> onEditUserMessage(msg.id, newText) },
                        onOpenArtifact = onOpenArtifact,
                        onPreviewImage = { att ->
                            if (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank()) {
                                onOpenDialog(
                                    StudioDialog.ImagePreview(
                                        dataBase64 = att.data.orEmpty(),
                                        mimeType = att.mimeType,
                                        title = att.name,
                                        filePath = att.previewUri,
                                    ),
                                )
                            }
                        },
                        onPreviewPdf = { att ->
                            if (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank()) {
                                onOpenDialog(
                                    StudioDialog.PdfPreview(
                                        dataBase64 = att.data.orEmpty(),
                                        title = att.name,
                                        filePath = att.previewUri,
                                    ),
                                )
                            }
                        },
                        onPreviewMedia = { att, isVideo ->
                            if (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank()) {
                                onOpenDialog(
                                    StudioDialog.MediaPreview(
                                        dataBase64 = att.data.orEmpty(),
                                        mimeType = att.mimeType,
                                        title = att.name,
                                        filePath = att.previewUri,
                                        isVideo = isVideo,
                                    ),
                                )
                            }
                        },
                    )
                } else {
                    val isActiveStreaming = activeStreamMsgId == msg.id
                    val effectiveContent = if (isActiveStreaming) streamState.content else msg.content
                    val effectiveThought = if (isActiveStreaming) streamState.thought else msg.thought.orEmpty()
                    val effectiveTools = if (isActiveStreaming) streamState.toolEvents else msg.toolEvents.orEmpty()
                    val effectiveAttachments = if (isActiveStreaming) {
                        streamState.attachments.ifEmpty { msg.attachments.orEmpty() }
                    } else {
                        msg.attachments.orEmpty()
                    }
                    val effectiveClarification = if (isActiveStreaming) streamState.clarification else msg.clarification
                    val rawEffectivePlan = when {
                        isActiveStreaming -> streamState.plan ?: msg.plan
                        msg.id == latestPlanMsgId && workspacePlan != null -> workspacePlan
                        else -> msg.plan
                    }
                    val isSupersededIncompletePlan = !isActiveStreaming &&
                        msg.id != latestPlanMsgId &&
                        rawEffectivePlan != null &&
                        rawEffectivePlan.status != "ready" &&
                        latestPlanRef != null &&
                        (
                            rawEffectivePlan.title == latestPlanRef.title ||
                                rawEffectivePlan.tasks.any { oldT -> latestPlanRef.tasks.any { it.id == oldT.id } }
                            )
                    val effectivePlan = if (isSupersededIncompletePlan) null else rawEffectivePlan
                    val effectiveGrounding = if (isActiveStreaming) streamState.grounding else msg.grounding
                    val effectiveUsage = if (isActiveStreaming) streamState.usage else msg.usage
                    val effectiveMetrics = if (isActiveStreaming) streamState.metrics else msg.metrics

                    AssistantMessageCard(
                        message = msg,
                        isStreaming = isActiveStreaming,
                        isHighlighted = isMsgHighlighted,
                        statusText = if (isActiveStreaming) streamState.statusText else "",
                        content = effectiveContent,
                        thought = effectiveThought,
                        toolEvents = effectiveTools,
                        attachments = effectiveAttachments,
                        clarification = effectiveClarification,
                        plan = effectivePlan,
                        planSupersededNotice = isSupersededIncompletePlan,
                        grounding = effectiveGrounding,
                        usage = effectiveUsage,
                        metrics = effectiveMetrics,
                        isSpeaking = playingTtsMessageId == msg.id,
                        hasWorkspaceFiles = hasWorkspaceFiles,
                        onOpenArtifact = onOpenArtifact,
                        onOpenWorkspace = onOpenWorkspace,
                        onOpenDialog = onOpenDialog,
                        onSaveImageToWorkspace = onSaveImageToWorkspace,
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
                            if (lastListItemIndex >= 0) {
                                listState.scrollToItem(lastListItemIndex, scrollOffset = 100_000)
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
    isHighlighted: Boolean = false,
    onEdit: (String) -> Unit,
    onOpenArtifact: (ArtifactItem) -> Unit,
    onPreviewImage: (Attachment) -> Unit,
    onPreviewPdf: (Attachment) -> Unit,
    onPreviewMedia: (Attachment, Boolean) -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var editing by remember { mutableStateOf(false) }
    var editDraft by remember(message.id, message.content) { mutableStateOf(message.content) }
    var copied by remember { mutableStateOf(false) }
    val highlightBorderColor by animateColorAsState(
        targetValue = if (isHighlighted) colors.primary else colors.border,
        animationSpec = tween(250),
        label = "user_highlight_border",
    )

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
                    border = BorderStroke(if (isHighlighted) 2.dp else 1.dp, highlightBorderColor),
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
                                    if (att.kind == "image" && (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank())) {
                                        Box(
                                            modifier = Modifier
                                                .size(76.dp)
                                                .clip(RoundedCornerShape(11.dp))
                                                .border(1.dp, colors.border, RoundedCornerShape(11.dp))
                                                .clickable { onPreviewImage(att) },
                                        ) {
                                            StudioCoilAttachmentImage(
                                                attachment = att,
                                                contentDescription = att.name,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                            if (att.mimeType.equals("image/webp", ignoreCase = true) || att.size > 0L) {
                                                val tagText = buildString {
                                                    if (att.mimeType.equals("image/webp", ignoreCase = true)) append("WEBP")
                                                    if (att.size > 0L) {
                                                        if (isNotEmpty()) append(" • ")
                                                        append(StudioFormatUtils.formatBytes(att.size))
                                                    }
                                                }
                                                Surface(
                                                    shape = RoundedCornerShape(topStart = 6.dp),
                                                    color = Color.Black.copy(alpha = 0.65f),
                                                    modifier = Modifier.align(Alignment.BottomEnd),
                                                ) {
                                                    Text(
                                                        text = tagText,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 8.sp,
                                                        color = Color.White,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        val isPdf = att.kind.equals("pdf", ignoreCase = true) ||
                                            att.mimeType.equals("application/pdf", ignoreCase = true) ||
                                            att.name.endsWith(".pdf", ignoreCase = true)
                                        val isAudio = att.kind.equals("audio", ignoreCase = true) ||
                                            att.mimeType.startsWith("audio/", ignoreCase = true)
                                        val isVideo = att.kind.equals("video", ignoreCase = true) ||
                                            att.mimeType.startsWith("video/", ignoreCase = true)
                                        val hasPayload = !att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank()
                                        val canPreviewPdf = isPdf && hasPayload
                                        val canPlayMedia = (isAudio || isVideo) && hasPayload
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(
                                                    when {
                                                        canPreviewPdf -> colors.amber.copy(alpha = 0.12f)
                                                        canPlayMedia -> colors.primary.copy(alpha = 0.12f)
                                                        else -> colors.secondary
                                                    },
                                                )
                                                .then(
                                                    when {
                                                        canPreviewPdf -> Modifier
                                                            .border(1.dp, colors.amber.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                                            .clickable { onPreviewPdf(att) }
                                                        canPlayMedia -> Modifier
                                                            .border(1.dp, colors.primary.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                                            .clickable { onPreviewMedia(att, isVideo) }
                                                        else -> Modifier
                                                    },
                                                )
                                                .padding(horizontal = 9.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(
                                                imageVector = when {
                                                    isPdf -> Icons.Filled.PictureAsPdf
                                                    isVideo -> Icons.Filled.Videocam
                                                    isAudio -> Icons.Filled.Audiotrack
                                                    else -> Icons.Filled.AttachFile
                                                },
                                                contentDescription = when {
                                                    canPreviewPdf -> "Buka pratinjau PDF"
                                                    canPlayMedia -> "Putar lampiran media"
                                                    else -> null
                                                },
                                                tint = if (isPdf) colors.amber else colors.primary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = att.name,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                color = colors.foreground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (canPreviewPdf) {
                                                Text(
                                                    text = "• Buka",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.amber,
                                                )
                                            } else if (canPlayMedia) {
                                                Text(
                                                    text = "• Putar",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.primary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        MarkdownRenderer(
                            markdown = message.content,
                            messageId = message.id,
                            onOpenArtifact = onOpenArtifact,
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
        StudioAnimatedDialogShell(
            onDismiss = { editing = false },
            maxWidth = 480.dp,
            accentColor = colors.primary,
        ) {
            StudioDialogHeader(
                icon = Icons.Filled.Edit,
                title = "Edit & Kirim Ulang",
                subtitle = "Perbarui prompt Anda lalu kirim ulang percakapan dari titik ini.",
                accent = colors.primary,
                onDismiss = { editing = false },
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                StudioInputField(
                    value = editDraft,
                    onValueChange = { editDraft = it },
                    label = "Isi Prompt",
                    placeholder = "Tulis ulang pesan Anda…",
                    singleLine = false,
                    minLines = 3,
                    maxLines = 8,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StudioSecondaryButton(
                        text = "Batal",
                        onClick = { editing = false },
                        modifier = Modifier.weight(1f),
                    )
                    StudioPrimaryButton(
                        text = "Kirim Ulang",
                        enabled = editDraft.isNotBlank(),
                        onClick = {
                            editing = false
                            onEdit(editDraft)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantMessageCard(
    message: ChatMessage,
    isStreaming: Boolean,
    isHighlighted: Boolean = false,
    statusText: String,
    content: String,
    thought: String,
    toolEvents: List<ToolTraceItem>,
    attachments: List<Attachment> = emptyList(),
    clarification: EmergentClarification?,
    plan: EmergentPlan?,
    planSupersededNotice: Boolean = false,
    grounding: GroundingMetadataInfo?,
    usage: TokenUsage?,
    metrics: StreamMetrics?,
    isSpeaking: Boolean,
    hasWorkspaceFiles: Boolean,
    onOpenArtifact: (ArtifactItem) -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenDialog: (StudioDialog) -> Unit = {},
    onSaveImageToWorkspace: (Attachment) -> Unit = {},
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

            if (message.isDemo) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.amber.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.38f)),
                ) {
                    Text(
                        text = "DEMO",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.amber,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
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

        // Indented Process & Neat Response Bubble aligned cleanly under the header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (thought.isNotBlank()) {
                ThinkingCard(
                    thought = thought,
                    isStreaming = isStreaming && content.isBlank(),
                    durationMs = metrics?.thinkingDurationMs,
                    messageId = message.id,
                    onOpenArtifact = onOpenArtifact,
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
                    isStreaming = isStreaming,
                    isInterrupted = !isStreaming && (message.stopped || !message.error.isNullOrBlank()),
                    onContinuePlan = onContinue,
                )
            } else if (planSupersededNotice) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.cardElevated.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, colors.border.copy(alpha = 0.75f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.RocketLaunch,
                            contentDescription = null,
                            tint = colors.emerald,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "Emergent Build Plan dilanjutkan pada kartu progres di bawah.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                        )
                    }
                }
            }

            val showTypingPlaceholder = content.isBlank() && attachments.isEmpty() && isStreaming && thought.isBlank() && toolEvents.isEmpty()
            val showInterruptedNotice = !isStreaming && !planSupersededNotice && message.stopped && message.error.isNullOrBlank()
            val showResponseBubble = content.isNotBlank() ||
                attachments.isNotEmpty() ||
                showTypingPlaceholder ||
                grounding != null ||
                !message.error.isNullOrBlank() ||
                showInterruptedNotice

            if (showResponseBubble) {
                val assistantBubbleShape = RoundedCornerShape(
                    topStart = 6.dp,
                    topEnd = 18.dp,
                    bottomEnd = 18.dp,
                    bottomStart = 18.dp,
                )
                val assistantHighlightColor by animateColorAsState(
                    targetValue = when {
                        isHighlighted -> colors.primary
                        isStreaming -> colors.primary.copy(alpha = 0.34f)
                        showInterruptedNotice -> colors.amber.copy(alpha = 0.42f)
                        else -> colors.border
                    },
                    animationSpec = tween(250),
                    label = "assistant_highlight_border",
                )
                Surface(
                    shape = assistantBubbleShape,
                    color = colors.card,
                    border = BorderStroke(
                        width = if (isHighlighted) 2.dp else 1.dp,
                        color = assistantHighlightColor,
                    ),
                    shadowElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StudioGradientHairline(
                            accent = when {
                                isHighlighted || isStreaming -> colors.primary
                                showInterruptedNotice -> colors.amber
                                else -> colors.border
                            },
                            alpha = if (isHighlighted || isStreaming || showInterruptedNotice) 0.55f else 0.25f,
                            height = 1.dp,
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 15.dp, vertical = 13.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (content.isNotBlank()) {
                                MarkdownRenderer(
                                    markdown = content,
                                    messageId = message.id,
                                    onOpenArtifact = onOpenArtifact,
                                )
                            } else if (showTypingPlaceholder) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    modifier = Modifier.padding(vertical = 4.dp),
                                ) {
                                    StreamingTypingDots(color = colors.primary)
                                    Text(
                                        text = statusText.ifBlank { "Menghubungkan ke Gemini SSE…" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.mutedForeground,
                                    )
                                }
                            }

                            if (attachments.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    attachments.forEach { att ->
                                        val isImg = att.kind == "image" && (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank())
                                        val isAudio = att.kind.equals("audio", ignoreCase = true) || att.mimeType.startsWith("audio/", ignoreCase = true)
                                        val isVideo = att.kind.equals("video", ignoreCase = true) || att.mimeType.startsWith("video/", ignoreCase = true)
                                        if (isImg) {
                                            Surface(
                                                shape = RoundedCornerShape(14.dp),
                                                color = colors.secondary.copy(alpha = 0.55f),
                                                border = BorderStroke(1.dp, colors.border),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Column(modifier = Modifier.fillMaxWidth()) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .heightIn(min = 140.dp, max = 280.dp)
                                                            .clickable {
                                                                onOpenDialog(
                                                                    StudioDialog.ImagePreview(
                                                                        dataBase64 = att.data.orEmpty(),
                                                                        mimeType = att.mimeType,
                                                                        title = att.name,
                                                                        filePath = att.previewUri,
                                                                    ),
                                                                )
                                                            },
                                                    ) {
                                                        StudioCoilAttachmentImage(
                                                            attachment = att,
                                                            contentDescription = att.name,
                                                            contentScale = ContentScale.Fit,
                                                            modifier = Modifier.fillMaxSize(),
                                                        )
                                                        Surface(
                                                            shape = RoundedCornerShape(8.dp),
                                                            color = Color.Black.copy(alpha = 0.62f),
                                                            modifier = Modifier
                                                                .align(Alignment.TopEnd)
                                                                .padding(8.dp),
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Filled.ZoomIn,
                                                                    contentDescription = "Perbesar gambar",
                                                                    tint = Color.White,
                                                                    modifier = Modifier.size(13.dp),
                                                                )
                                                                Text(
                                                                    text = "Zoom",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    fontSize = 10.sp,
                                                                    color = Color.White,
                                                                )
                                                            }
                                                        }
                                                    }
                                                    Row(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                    ) {
                                                        Column(modifier = Modifier.weight(1f)) {
                                                            Text(
                                                                text = att.name,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontFamily = JetBrainsMonoFontFamily,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                            Text(
                                                                text = StudioFormatUtils.formatBytes(att.size),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontSize = 10.sp,
                                                                color = colors.mutedForeground,
                                                            )
                                                        }
                                                        Spacer(Modifier.width(8.dp))
                                                        StudioInteractiveSurface(
                                                            onClick = { onSaveImageToWorkspace(att) },
                                                            shape = RoundedCornerShape(10.dp),
                                                            color = colors.primary.copy(alpha = 0.14f),
                                                            borderColor = colors.primary.copy(alpha = 0.42f),
                                                            pressedScale = 0.96f,
                                                            modifier = Modifier.testTag("save_generated_image_${att.id}"),
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Filled.Save,
                                                                    contentDescription = "Simpan ke public/assets/",
                                                                    tint = colors.primary,
                                                                    modifier = Modifier.size(14.dp),
                                                                )
                                                                Text(
                                                                    text = "Simpan ke public/assets/",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    fontWeight = FontWeight.SemiBold,
                                                                    color = colors.primary,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        } else if (isAudio || isVideo) {
                                            StudioInteractiveSurface(
                                                onClick = {
                                                    onOpenDialog(
                                                        StudioDialog.MediaPreview(
                                                            dataBase64 = att.data.orEmpty(),
                                                            mimeType = att.mimeType,
                                                            title = att.name,
                                                            filePath = att.previewUri,
                                                            isVideo = isVideo,
                                                        ),
                                                    )
                                                },
                                                shape = RoundedCornerShape(12.dp),
                                                color = colors.primary.copy(alpha = 0.1f),
                                                borderColor = colors.primary.copy(alpha = 0.35f),
                                                pressedScale = 0.97f,
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = if (isVideo) Icons.Filled.Videocam else Icons.Filled.Audiotrack,
                                                        contentDescription = "Putar media",
                                                        tint = colors.primary,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                    Text(
                                                        text = "${att.name} • Putar",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = colors.foreground,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (grounding != null) {
                                if (content.isNotBlank() || attachments.isNotEmpty()) {
                                    androidx.compose.material3.HorizontalDivider(
                                        color = colors.border.copy(alpha = 0.55f),
                                    )
                                }
                                GroundingSourcesBlock(grounding = grounding)
                            }

                            if (!message.error.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.destructive.copy(alpha = 0.11f),
                                    border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.42f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(11.dp),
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
                            } else if (showInterruptedNotice) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.amber.copy(alpha = 0.10f),
                                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.36f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Schedule,
                                            contentDescription = null,
                                            tint = colors.amber,
                                            modifier = Modifier.size(17.dp),
                                        )
                                        Text(
                                            text = message.statusText?.takeIf { it.isNotBlank() }
                                                ?: "Progres & respons tersimpan lokal — siap dilanjutkan dari titik terakhir.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.foreground.copy(alpha = 0.9f),
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(
                                            onClick = onContinue,
                                            modifier = Modifier.testTag("assistant_banner_continue_button_${message.id}"),
                                        ) {
                                            Text("Lanjutkan", color = colors.emerald, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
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
    messageId: String = "thought",
    onOpenArtifact: (ArtifactItem) -> Unit = {},
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var expanded by remember(isStreaming) { mutableStateOf(isStreaming) }
    var copiedThought by remember { mutableStateOf(false) }

    LaunchedEffect(copiedThought) {
        if (copiedThought) {
            delay(1800)
            copiedThought = false
        }
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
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
            isStreaming -> colors.primary.copy(alpha = 0.58f)
            expanded -> colors.primary.copy(alpha = 0.36f)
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

    val thoughtScrollState = rememberScrollState()
    val canScrollUp by remember { derivedStateOf { thoughtScrollState.value > 4 } }
    val canScrollDown by remember { derivedStateOf { thoughtScrollState.value < thoughtScrollState.maxValue - 4 } }

    LaunchedEffect(thought.length, isStreaming, expanded) {
        if (expanded && isStreaming && thoughtScrollState.maxValue > 0) {
            delay(65)
            thoughtScrollState.scrollTo(thoughtScrollState.maxValue)
        }
    }

    Surface(
        shape = RoundedCornerShape(15.dp),
        color = colors.card,
        border = BorderStroke(1.dp, borderTint),
        modifier = Modifier
            .fillMaxWidth()
            .scale(cardScale)
            .clip(RoundedCornerShape(15.dp)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        expanded = !expanded
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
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
                        border = BorderStroke(1.dp, if (isStreaming) colors.primary.copy(alpha = 0.35f) else colors.border),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (isStreaming) {
                                PulsingStatusDot(color = colors.primary, active = true, size = 5.dp)
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Schedule,
                                    contentDescription = null,
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(11.dp),
                                )
                            }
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

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (expanded) {
                        StudioAnimatedCopyPill(
                            copied = copiedThought,
                            idleLabel = "Salin",
                            copiedLabel = "Tersalin",
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("reasoning", thought.trim()))
                                copiedThought = true
                            },
                        )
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
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(160)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
                exit = fadeOut(tween(120)) + shrinkVertically(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp, max = 260.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .studioVerticalScrollbar(
                                        scrollState = thoughtScrollState,
                                        thumbColor = colors.primary,
                                        endPadding = 3.dp,
                                    )
                                    .verticalScroll(thoughtScrollState)
                                    .padding(start = 11.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 3.dp)
                                        .width(2.5.dp)
                                        .height(22.dp)
                                        .background(colors.primary.copy(alpha = 0.52f), CircleShape),
                                )
                                MarkdownRenderer(
                                    markdown = thought.trim(),
                                    messageId = "$messageId-thought",
                                    onOpenArtifact = onOpenArtifact,
                                    compact = true,
                                    baseColor = colors.mutedForeground,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            if (canScrollUp) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(16.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(colors.background.copy(alpha = 0.9f), Color.Transparent),
                                            ),
                                        ),
                                )
                            }
                            if (canScrollDown) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(18.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(Color.Transparent, colors.background.copy(alpha = 0.92f)),
                                            ),
                                        ),
                                )
                            }
                        }
                    }

                    if (thoughtScrollState.maxValue > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Gulir panel untuk baca reasoning lengkap",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = colors.mutedForeground.copy(alpha = 0.78f),
                            )
                            val pct = ((thoughtScrollState.value.toFloat() / thoughtScrollState.maxValue.toFloat()) * 100f)
                                .toInt()
                                .coerceIn(0, 100)
                            Text(
                                text = "$pct%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.primary.copy(alpha = 0.85f),
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class ToolVisualMeta(
    val badge: String,
    val verb: String,
    val icon: ImageVector,
    val accent: Color,
)

@Composable
private fun rememberToolVisualMeta(name: String): ToolVisualMeta {
    val colors = LocalStudioColors.current
    return remember(name, colors) {
        val lower = name.lowercase()
        when {
            lower.contains("patch") || lower.contains("replace") || lower.contains("edit") -> ToolVisualMeta(
                badge = "PATCH",
                verb = "Mem-patch",
                icon = Icons.Filled.AutoFixHigh,
                accent = colors.amber,
            )
            lower.contains("write") || lower.contains("create") -> ToolVisualMeta(
                badge = "TULIS",
                verb = "Menulis",
                icon = Icons.Filled.Edit,
                accent = colors.emerald,
            )
            lower.contains("read") || lower.contains("get_file") -> ToolVisualMeta(
                badge = "BACA",
                verb = "Membaca",
                icon = Icons.Filled.Visibility,
                accent = colors.primary,
            )
            lower.contains("list") -> ToolVisualMeta(
                badge = "LIST",
                verb = "Memindai",
                icon = Icons.Filled.FolderOpen,
                accent = colors.primary,
            )
            lower.contains("search") -> ToolVisualMeta(
                badge = "CARI",
                verb = "Mencari",
                icon = Icons.Filled.Search,
                accent = colors.violet,
            )
            lower.contains("init") || lower.contains("scaffold") -> ToolVisualMeta(
                badge = "SCAFFOLD",
                verb = "Inisialisasi",
                icon = Icons.Filled.AutoFixHigh,
                accent = colors.emerald,
            )
            lower.contains("verify") -> ToolVisualMeta(
                badge = "VERIFIKASI",
                verb = "Memverifikasi",
                icon = Icons.Filled.Verified,
                accent = colors.emerald,
            )
            lower.contains("delete") || lower.contains("remove") -> ToolVisualMeta(
                badge = "HAPUS",
                verb = "Menghapus",
                icon = Icons.Filled.DeleteOutline,
                accent = colors.destructive,
            )
            lower.contains("sandbox") || lower.contains("daytona") || lower.contains("exec") -> ToolVisualMeta(
                badge = "VM",
                verb = "Eksekusi VM",
                icon = Icons.Filled.Terminal,
                accent = colors.primary,
            )
            lower.contains("plan") || lower.contains("task") || lower.contains("clarification") -> ToolVisualMeta(
                badge = "PLAN",
                verb = "Menyusun Plan",
                icon = Icons.Filled.RocketLaunch,
                accent = colors.violet,
            )
            else -> ToolVisualMeta(
                badge = "TOOL",
                verb = "Menjalankan",
                icon = Icons.Filled.Build,
                accent = colors.emerald,
            )
        }
    }
}

@Composable
fun ToolTraceCard(events: List<ToolTraceItem>) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val hasRunning = remember(events) { events.any { it.status == "running" } }
    val errorCount = remember(events) { events.count { it.status == "error" } }
    var expanded by remember(hasRunning) { mutableStateOf(hasRunning) }
    val expandedDiffIds = remember { mutableStateMapOf<String, Boolean>() }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val cardScale by animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "tool_card_scale",
    )
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "tool_chevron",
    )

    val activeEvent = remember(events) { events.lastOrNull { it.status == "running" } ?: events.lastOrNull() }
    val activeMeta = activeEvent?.let { rememberToolVisualMeta(it.name) }
    val cardAccent = when {
        errorCount > 0 && !hasRunning -> colors.destructive
        hasRunning && activeMeta != null -> activeMeta.accent
        else -> colors.emerald
    }
    val borderTint by animateColorAsState(
        targetValue = when {
            hasRunning -> cardAccent.copy(alpha = 0.58f)
            errorCount > 0 -> colors.destructive.copy(alpha = 0.45f)
            expanded -> cardAccent.copy(alpha = 0.36f)
            else -> colors.border
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "tool_border",
    )

    val isGitHubTrace = remember(events) {
        events.any { it.name.contains("github", ignoreCase = true) || it.name.contains("repo", ignoreCase = true) }
    }
    val doneCount = remember(events) { events.count { it.status != "running" } }

    val breakdownSummary = remember(events) {
        val reads = events.count {
            val l = it.name.lowercase()
            l.contains("read") || l.contains("list") || l.contains("search")
        }
        val writes = events.count {
            val l = it.name.lowercase()
            l.contains("write") || l.contains("patch") || l.contains("create")
        }
        val checks = events.count {
            val l = it.name.lowercase()
            l.contains("verify") || l.contains("sandbox") || l.contains("exec")
        }
        listOfNotNull(
            reads.takeIf { it > 0 }?.let { "$it baca" },
            writes.takeIf { it > 0 }?.let { "$it edit" },
            checks.takeIf { it > 0 }?.let { "$it exec" },
        ).joinToString(" • ")
    }

    val traceScrollState = rememberScrollState()
    val canScrollUp by remember { derivedStateOf { traceScrollState.value > 4 } }
    val canScrollDown by remember { derivedStateOf { traceScrollState.value < traceScrollState.maxValue - 4 } }

    LaunchedEffect(events.size, activeEvent?.status, expanded) {
        if (expanded && hasRunning && traceScrollState.maxValue > 0) {
            delay(65)
            traceScrollState.animateScrollTo(traceScrollState.maxValue)
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.card,
        border = BorderStroke(1.dp, borderTint),
        shadowElevation = if (hasRunning) 4.dp else 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .scale(cardScale)
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(
                accent = cardAccent,
                alpha = if (hasRunning) 0.72f else 0.35f,
                height = 1.2.dp,
            )

            // Header clickable row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        expanded = !expanded
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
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
                            .size(30.dp)
                            .background(cardAccent.copy(alpha = 0.14f), RoundedCornerShape(9.dp))
                            .border(1.dp, cardAccent.copy(alpha = 0.3f), RoundedCornerShape(9.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (hasRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = cardAccent,
                            )
                        } else {
                            Icon(
                                imageVector = if (isGitHubTrace) Icons.Filled.FolderOpen else (activeMeta?.icon ?: Icons.Filled.Terminal),
                                contentDescription = null,
                                tint = cardAccent,
                                modifier = Modifier.size(15.dp),
                            )
                        }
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
                                text = when {
                                    hasRunning && activeMeta != null -> "${activeMeta.verb}…"
                                    isGitHubTrace -> "GitHub Workspace Trace"
                                    else -> "Aktivitas Workspace & Agent"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = cardAccent.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, cardAccent.copy(alpha = 0.28f)),
                            ) {
                                Text(
                                    text = "$doneCount/${events.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cardAccent,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }

                        val subtext = when {
                            hasRunning && activeEvent != null ->
                                "${activeEvent.name}(${activeEvent.argsSummary.ifBlank { "…" }})"
                            errorCount > 0 ->
                                "$errorCount step bermasalah • ${breakdownSummary.ifBlank { "${events.size} panggilan tool" }}"
                            breakdownSummary.isNotBlank() -> breakdownSummary
                            else -> "${events.size} panggilan tool selesai"
                        }
                        Text(
                            text = subtext,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = if (hasRunning) JetBrainsMonoFontFamily else MaterialTheme.typography.labelSmall.fontFamily,
                            fontSize = 10.5.sp,
                            color = if (errorCount > 0 && !hasRunning) colors.destructive else colors.mutedForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.width(8.dp))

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
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .studioVerticalScrollbar(
                                        scrollState = traceScrollState,
                                        thumbColor = cardAccent,
                                        endPadding = 3.dp,
                                    )
                                    .verticalScroll(traceScrollState)
                                    .padding(
                                        start = 8.dp,
                                        end = if (traceScrollState.maxValue > 0) 12.dp else 8.dp,
                                        top = 8.dp,
                                        bottom = 8.dp,
                                    ),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                events.forEachIndexed { idx, ev ->
                                    val meta = rememberToolVisualMeta(ev.name)
                                    val isRunningStep = ev.status == "running"
                                    val isErrorStep = ev.status == "error"
                                    val stepColor = when {
                                        isRunningStep -> meta.accent
                                        isErrorStep -> colors.destructive
                                        else -> meta.accent
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = when {
                                            isRunningStep -> meta.accent.copy(alpha = 0.09f)
                                            isErrorStep -> colors.destructive.copy(alpha = 0.08f)
                                            else -> colors.card.copy(alpha = 0.78f)
                                        },
                                        border = BorderStroke(
                                            width = 0.9.dp,
                                            color = when {
                                                isRunningStep -> meta.accent.copy(alpha = 0.45f)
                                                isErrorStep -> colors.destructive.copy(alpha = 0.4f)
                                                else -> colors.border.copy(alpha = 0.65f)
                                            },
                                        ),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.Top,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .padding(top = 2.dp)
                                                    .size(20.dp)
                                                    .background(stepColor.copy(alpha = 0.13f), CircleShape),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                when {
                                                    isRunningStep -> CircularProgressIndicator(
                                                        modifier = Modifier.size(12.dp),
                                                        strokeWidth = 1.8.dp,
                                                        color = meta.accent,
                                                    )
                                                    isErrorStep -> Icon(
                                                        imageVector = Icons.Filled.Error,
                                                        contentDescription = null,
                                                        tint = colors.destructive,
                                                        modifier = Modifier.size(13.dp),
                                                    )
                                                    else -> Icon(
                                                        imageVector = meta.icon,
                                                        contentDescription = null,
                                                        tint = meta.accent,
                                                        modifier = Modifier.size(12.dp),
                                                    )
                                                }
                                            }

                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        modifier = Modifier.weight(1f),
                                                    ) {
                                                        Surface(
                                                            shape = RoundedCornerShape(5.dp),
                                                            color = stepColor.copy(alpha = 0.15f),
                                                            border = BorderStroke(0.8.dp, stepColor.copy(alpha = 0.35f)),
                                                        ) {
                                                            Text(
                                                                text = meta.badge,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontFamily = JetBrainsMonoFontFamily,
                                                                fontSize = 8.5.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = stepColor,
                                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                                                            )
                                                        }
                                                        Text(
                                                            text = ev.argsSummary.ifBlank { ev.name },
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            color = colors.foreground,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }

                                                    ev.durationMs?.let { ms ->
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(
                                                            text = "${ms}ms",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontFamily = JetBrainsMonoFontFamily,
                                                            fontSize = 9.5.sp,
                                                            color = colors.mutedForeground,
                                                        )
                                                    }
                                                }

                                                if (ev.argsSummary.isNotBlank()) {
                                                    Text(
                                                        text = "#${idx + 1} • ${ev.name}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 9.5.sp,
                                                        color = colors.mutedForeground.copy(alpha = 0.8f),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }

                                                ev.resultSummary?.takeIf { it.isNotBlank() }?.let { res ->
                                                    Text(
                                                        text = res,
                                                        style = MaterialTheme.typography.bodySmall.copy(
                                                            fontSize = 11.sp,
                                                            lineHeight = 15.sp,
                                                        ),
                                                        color = if (isErrorStep) colors.destructive else colors.mutedForeground,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }

                                                val diffLines = ev.diffLines.orEmpty()
                                                if (diffLines.isNotEmpty()) {
                                                    val isDiffExpanded = expandedDiffIds[ev.id] == true
                                                    Spacer(Modifier.height(2.dp))
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        StudioInteractiveSurface(
                                                            onClick = { expandedDiffIds[ev.id] = !isDiffExpanded },
                                                            shape = RoundedCornerShape(7.dp),
                                                            color = colors.secondary,
                                                            borderColor = if (isDiffExpanded) colors.primary.copy(alpha = 0.45f) else colors.border,
                                                            pressedScale = 0.96f,
                                                            modifier = Modifier.testTag("tool_diff_toggle_${ev.id}"),
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                            ) {
                                                                Icon(
                                                                    imageVector = if (isDiffExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                                                    contentDescription = "Toggle diff file",
                                                                    tint = colors.primary,
                                                                    modifier = Modifier.size(13.dp),
                                                                )
                                                                Text(
                                                                    text = if (isDiffExpanded) "Tutup Diff" else "Lihat Diff",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    fontSize = 10.sp,
                                                                    fontWeight = FontWeight.SemiBold,
                                                                    color = colors.foreground,
                                                                )
                                                                if (ev.diffAdded > 0) {
                                                                    Text(
                                                                        text = "+${ev.diffAdded}",
                                                                        style = MaterialTheme.typography.labelSmall,
                                                                        fontFamily = JetBrainsMonoFontFamily,
                                                                        fontSize = 9.5.sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        color = colors.emerald,
                                                                    )
                                                                }
                                                                if (ev.diffRemoved > 0) {
                                                                    Text(
                                                                        text = "-${ev.diffRemoved}",
                                                                        style = MaterialTheme.typography.labelSmall,
                                                                        fontFamily = JetBrainsMonoFontFamily,
                                                                        fontSize = 9.5.sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        color = colors.destructive,
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }

                                                    AnimatedVisibility(
                                                        visible = isDiffExpanded,
                                                        enter = fadeIn(tween(140)) + expandVertically(),
                                                        exit = fadeOut(tween(100)) + shrinkVertically(),
                                                    ) {
                                                        Surface(
                                                            shape = RoundedCornerShape(8.dp),
                                                            color = colors.codeBackground,
                                                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(top = 4.dp),
                                                        ) {
                                                            Column(
                                                                modifier = Modifier
                                                                    .fillMaxWidth()
                                                                    .horizontalScroll(rememberScrollState())
                                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                                verticalArrangement = Arrangement.spacedBy(1.dp),
                                                            ) {
                                                                diffLines.forEach { dLine ->
                                                                    val lineBg = when {
                                                                        dLine.startsWith("+") -> colors.emerald.copy(alpha = 0.14f)
                                                                        dLine.startsWith("-") -> colors.destructive.copy(alpha = 0.15f)
                                                                        dLine.startsWith("@@") -> colors.primary.copy(alpha = 0.10f)
                                                                        else -> Color.Transparent
                                                                    }
                                                                    val lineFg = when {
                                                                        dLine.startsWith("+") -> colors.emerald
                                                                        dLine.startsWith("-") -> colors.destructive
                                                                        dLine.startsWith("@@") -> colors.primary
                                                                        else -> colors.mutedForeground
                                                                    }
                                                                    Text(
                                                                        text = dLine,
                                                                        style = MaterialTheme.typography.labelSmall,
                                                                        fontFamily = JetBrainsMonoFontFamily,
                                                                        fontSize = 10.sp,
                                                                        lineHeight = 14.sp,
                                                                        color = lineFg,
                                                                        modifier = Modifier
                                                                            .background(lineBg, RoundedCornerShape(3.dp))
                                                                            .padding(horizontal = 4.dp, vertical = 1.dp),
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (canScrollUp) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(14.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(colors.background.copy(alpha = 0.9f), Color.Transparent),
                                            ),
                                        ),
                                )
                            }
                            if (canScrollDown) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(16.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(Color.Transparent, colors.background.copy(alpha = 0.92f)),
                                            ),
                                        ),
                                )
                            }
                        }
                    }

                    if (traceScrollState.maxValue > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Gulir untuk melihat semua ${events.size} step",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = colors.mutedForeground.copy(alpha = 0.8f),
                            )
                            val pct = ((traceScrollState.value.toFloat() / traceScrollState.maxValue.toFloat()) * 100f)
                                .toInt()
                                .coerceIn(0, 100)
                            Text(
                                text = "$pct%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = cardAccent.copy(alpha = 0.9f),
                            )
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
    val haptic = LocalHapticFeedback.current
    val accent = colors.emerald

    val selectedOptions = remember(clarification.id) { mutableStateMapOf<String, Set<String>>() }
    val customInputs = remember(clarification.id) { mutableStateMapOf<String, String>() }
    var submittedExpanded by remember(clarification.id) { mutableStateOf(true) }

    val totalQuestions = clarification.questions.size
    val answeredCount = clarification.questions.count { q ->
        !selectedOptions[q.id].isNullOrEmpty() || !customInputs[q.id]?.trim().isNullOrEmpty()
    }
    val hasAnyRecommended = remember(clarification.questions) {
        clarification.questions.any { q -> q.options.any { it.recommended } }
    }
    val progressRatio by animateFloatAsState(
        targetValue = when {
            clarification.submitted -> 1f
            totalQuestions > 0 -> (answeredCount.toFloat() / totalQuestions.toFloat()).coerceIn(0.04f, 1f)
            else -> 1f
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "clarification_progress",
    )

    val questionsScrollState = rememberScrollState()

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.cardElevated,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    accent.copy(alpha = 0.56f),
                    colors.border,
                    colors.border.copy(alpha = 0.78f),
                ),
            ),
        ),
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.13f),
                                accent.copy(alpha = 0.03f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.22f, 0f),
                            radius = size.width * 0.72f,
                        ),
                        radius = size.width * 0.72f,
                        center = Offset(size.width * 0.22f, 0f),
                    )
                },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = accent, alpha = 0.9f, height = 1.5.dp)

                // 1. Editorial Hero Header
                Column(
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                    ) {
                        Box(modifier = Modifier.size(40.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                accent.copy(alpha = 0.24f),
                                                accent.copy(alpha = 0.08f),
                                            ),
                                        ),
                                        RoundedCornerShape(13.dp),
                                    )
                                    .border(1.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(13.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (clarification.submitted) Icons.Filled.CheckCircle else Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                            if (!clarification.submitted) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(3.dp),
                                ) {
                                    PulsingStatusDot(color = accent, active = true, size = 7.dp)
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "EMERGENT BRIEF",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    letterSpacing = 0.8.sp,
                                    color = accent,
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = accent.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.36f)),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (!clarification.submitted) {
                                            PulsingStatusDot(color = accent, active = true, size = 5.dp)
                                        }
                                        Text(
                                            text = when {
                                                clarification.submitted -> "CONFIRMED"
                                                totalQuestions > 0 -> "$answeredCount/$totalQuestions TERJAWAB"
                                                else -> "SIAP"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accent,
                                        )
                                    }
                                }
                            }

                            Text(
                                text = clarification.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.foreground,
                            )

                            clarification.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                                MarkdownInlineText(
                                    text = sub,
                                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                                    color = colors.mutedForeground,
                                )
                            }
                        }
                    }

                    // 2. AI Architecture Recommendation Banner (when provided)
                    if (!clarification.submitted && !clarification.recommendation.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = colors.background.copy(alpha = 0.62f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.34f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.AutoFixHigh,
                                            contentDescription = null,
                                            tint = accent,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "REKOMENDASI ARSITEKTUR AI",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accent,
                                        )
                                    }
                                    if (hasAnyRecommended) {
                                        StudioInteractiveSurface(
                                            onClick = {
                                                clarification.questions.forEach { q ->
                                                    val recIds = q.options.filter { it.recommended }.map { it.id }
                                                    val picks = when {
                                                        q.type == "multiple" && recIds.isNotEmpty() -> recIds.toSet()
                                                        recIds.isNotEmpty() -> setOf(recIds.first())
                                                        q.options.isNotEmpty() -> setOf(q.options.first().id)
                                                        else -> emptySet()
                                                    }
                                                    if (picks.isNotEmpty()) {
                                                        selectedOptions[q.id] = picks
                                                    }
                                                }
                                            },
                                            shape = RoundedCornerShape(50),
                                            color = accent.copy(alpha = 0.14f),
                                            borderColor = accent.copy(alpha = 0.4f),
                                            pressedScale = 0.94f,
                                        ) {
                                            Text(
                                                text = "Auto-isi Rekomendasi",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = accent,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                }
                                MarkdownInlineText(
                                    text = clarification.recommendation,
                                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.5.sp),
                                    color = colors.foreground.copy(alpha = 0.9f),
                                )
                            }
                        }
                    }

                    // 3. Completion Progress Bar (for multi-question specs)
                    if (!clarification.submitted && totalQuestions > 1) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(colors.background.copy(alpha = 0.9f))
                                    .border(0.5.dp, colors.border, CircleShape),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(progressRatio)
                                        .height(5.dp)
                                        .clip(CircleShape)
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(accent.copy(alpha = 0.72f), accent),
                                            ),
                                        ),
                                )
                            }
                            Text(
                                text = if (answeredCount == totalQuestions) {
                                    "Semua pertanyaan telah diisi. Siap bangun aplikasi."
                                } else {
                                    "Opsional: bagian yang belum dipilih otomatis memakai rekomendasi AI."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = if (answeredCount == totalQuestions) accent else colors.mutedForeground,
                            )
                        }
                    }
                }

                if (clarification.submitted) {
                    HorizontalDivider(color = colors.border.copy(alpha = 0.6f))
                    val rawSummary = clarification.submittedSummary.orEmpty().ifBlank { "Jawaban klarifikasi dikirim." }
                    val parsedBullets = remember(rawSummary) {
                        rawSummary.lineSequence()
                            .map { it.trim() }
                            .filter { it.startsWith("- ") }
                            .map { line ->
                                val body = line.removePrefix("- ").trim()
                                val colon = body.indexOf(':')
                                if (colon > 0) {
                                    body.substring(0, colon).trim() to body.substring(colon + 1).trim()
                                } else {
                                    "" to body
                                }
                            }
                            .toList()
                    }

                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { submittedExpanded = !submittedExpanded }
                                .padding(horizontal = 2.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Icon(Icons.Filled.CheckCircle, null, tint = accent, modifier = Modifier.size(16.dp))
                                Text(
                                    text = if (parsedBullets.isNotEmpty()) {
                                        "Spesifikasi Terpilih (${parsedBullets.size})"
                                    } else {
                                        "Instruksi Terkonfirmasi"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.foreground,
                                )
                            }
                            Icon(
                                imageVector = if (submittedExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = null,
                                tint = colors.mutedForeground,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        AnimatedVisibility(visible = submittedExpanded) {
                            Surface(
                                shape = RoundedCornerShape(13.dp),
                                color = colors.background.copy(alpha = 0.65f),
                                border = BorderStroke(1.dp, accent.copy(alpha = 0.3f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (parsedBullets.isNotEmpty()) {
                                    val sumScroll = rememberScrollState()
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 220.dp)
                                            .verticalScroll(sumScroll)
                                            .studioVerticalScrollbar(
                                                scrollState = sumScroll,
                                                thumbColor = accent,
                                                trackColor = colors.border.copy(alpha = 0.25f),
                                            )
                                            .padding(11.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        parsedBullets.forEach { (qLabel, aLabel) ->
                                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                if (qLabel.isNotBlank()) {
                                                    Text(
                                                        text = qLabel,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontSize = 10.5.sp,
                                                        color = colors.mutedForeground,
                                                    )
                                                }
                                                Text(
                                                    text = aLabel,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    color = accent,
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    MarkdownInlineText(
                                        text = rawSummary,
                                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                        color = colors.foreground,
                                        modifier = Modifier.padding(11.dp),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                    // 4. Scrollable Questions Viewport with Visible Scrollbar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 430.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(questionsScrollState)
                                .studioVerticalScrollbar(
                                    scrollState = questionsScrollState,
                                    thumbColor = accent,
                                    trackColor = colors.border.copy(alpha = 0.28f),
                                )
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            clarification.questions.forEachIndexed { qIdx, q ->
                                val isMultiple = q.type == "multiple"
                                val curSet = selectedOptions[q.id].orEmpty()
                                val customVal = customInputs[q.id].orEmpty()
                                val isAnswered = curSet.isNotEmpty() || customVal.isNotBlank()

                                Surface(
                                    shape = RoundedCornerShape(15.dp),
                                    color = colors.background.copy(alpha = 0.56f),
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = if (isAnswered) accent.copy(alpha = 0.4f) else colors.border,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        // Question Header with Step Badge + Type Tag
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.Top,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (isAnswered) accent.copy(alpha = 0.18f) else colors.secondary,
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (isAnswered) accent.copy(alpha = 0.45f) else colors.border,
                                                ),
                                            ) {
                                                Text(
                                                    text = "%02d".format(qIdx + 1),
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isAnswered) accent else colors.mutedForeground,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                                )
                                            }
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                MarkdownInlineText(
                                                    text = q.question,
                                                    style = MaterialTheme.typography.labelLarge.copy(lineHeight = 18.sp),
                                                    color = colors.foreground,
                                                )
                                            }
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = colors.secondary,
                                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.8f)),
                                            ) {
                                                Text(
                                                    text = when (q.type) {
                                                        "multiple" -> "MULTI"
                                                        "input" -> "INPUT"
                                                        else -> "PILIH 1"
                                                    },
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 8.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.mutedForeground,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }

                                        // Options List with Radio / Checkbox Indicators
                                        q.options.forEach { opt ->
                                            val isChosen = curSet.contains(opt.id)
                                            val optBg by animateColorAsState(
                                                targetValue = when {
                                                    isChosen -> accent.copy(alpha = 0.14f)
                                                    opt.recommended -> colors.card.copy(alpha = 0.92f)
                                                    else -> colors.card.copy(alpha = 0.65f)
                                                },
                                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                label = "clar_opt_bg",
                                            )
                                            val optBorder by animateColorAsState(
                                                targetValue = when {
                                                    isChosen -> accent
                                                    opt.recommended -> accent.copy(alpha = 0.34f)
                                                    else -> colors.border.copy(alpha = 0.85f)
                                                },
                                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                label = "clar_opt_border",
                                            )

                                            StudioInteractiveSurface(
                                                onClick = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    selectedOptions[q.id] = if (isMultiple) {
                                                        if (isChosen) curSet - opt.id else curSet + opt.id
                                                    } else {
                                                        setOf(opt.id)
                                                    }
                                                },
                                                shape = RoundedCornerShape(12.dp),
                                                color = optBg,
                                                borderColor = optBorder,
                                                borderWidth = if (isChosen) 1.4.dp else 1.dp,
                                                pressedScale = 0.98f,
                                                hapticEnabled = false,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 11.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.Top,
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                ) {
                                                    // Animated Radio / Checkbox Control
                                                    Box(
                                                        modifier = Modifier
                                                            .padding(top = 1.dp)
                                                            .size(19.dp)
                                                            .clip(if (isMultiple) RoundedCornerShape(6.dp) else CircleShape)
                                                            .background(
                                                                if (isChosen) accent else colors.background.copy(alpha = 0.8f),
                                                            )
                                                            .border(
                                                                width = 1.4.dp,
                                                                color = if (isChosen) accent else colors.mutedForeground.copy(alpha = 0.55f),
                                                                shape = if (isMultiple) RoundedCornerShape(6.dp) else CircleShape,
                                                            ),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        if (isChosen) {
                                                            if (isMultiple) {
                                                                Icon(
                                                                    imageVector = Icons.Filled.Check,
                                                                    contentDescription = null,
                                                                    tint = colors.primaryForeground,
                                                                    modifier = Modifier.size(13.dp),
                                                                )
                                                            } else {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .size(7.dp)
                                                                        .background(colors.primaryForeground, CircleShape),
                                                                )
                                                            }
                                                        }
                                                    }

                                                    Column(
                                                        modifier = Modifier.weight(1f),
                                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                                    ) {
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            Text(
                                                                text = opt.label,
                                                                style = MaterialTheme.typography.labelMedium,
                                                                fontWeight = if (isChosen) FontWeight.Bold else FontWeight.SemiBold,
                                                                color = if (isChosen) colors.foreground else colors.foreground.copy(alpha = 0.92f),
                                                                modifier = Modifier.weight(1f, fill = false),
                                                            )
                                                            if (opt.recommended) {
                                                                Surface(
                                                                    shape = RoundedCornerShape(50),
                                                                    color = accent.copy(alpha = 0.14f),
                                                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                                                                ) {
                                                                    Row(
                                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                                                                        verticalAlignment = Alignment.CenterVertically,
                                                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                                    ) {
                                                                        Box(
                                                                            modifier = Modifier
                                                                                .size(4.5.dp)
                                                                                .background(accent, CircleShape),
                                                                        )
                                                                        Text(
                                                                            text = "Rekomendasi",
                                                                            style = MaterialTheme.typography.labelSmall,
                                                                            fontSize = 9.5.sp,
                                                                            fontWeight = FontWeight.SemiBold,
                                                                            color = accent,
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                        opt.description?.takeIf { it.isNotBlank() }?.let { desc ->
                                                            MarkdownInlineText(
                                                                text = desc,
                                                                style = MaterialTheme.typography.bodySmall.copy(
                                                                    fontSize = 11.5.sp,
                                                                    lineHeight = 16.sp,
                                                                ),
                                                                color = colors.mutedForeground,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        if (q.allowCustomInput || q.type == "input") {
                                            StudioInputField(
                                                value = customVal,
                                                onValueChange = { customInputs[q.id] = it },
                                                placeholder = q.placeholder ?: "Tambahkan detail / preferensi kustom…",
                                                leadingIcon = Icons.Filled.Edit,
                                                singleLine = false,
                                                minLines = 1,
                                                maxLines = 3,
                                                accent = accent,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                    // 5. Sticky Bottom Action Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        StudioSecondaryButton(
                            text = "Pakai AI",
                            icon = Icons.Filled.AutoAwesome,
                            onClick = {
                                onSubmit("Langsung bangun aplikasi dengan semua rekomendasi arsitektur AI terbaikmu.")
                            },
                            tint = colors.foreground,
                            borderColor = colors.border,
                            modifier = Modifier.weight(0.88f),
                        )
                        StudioPrimaryButton(
                            text = "Bangun Sekarang",
                            icon = Icons.Filled.RocketLaunch,
                            accent = colors.emerald,
                            onClick = {
                                val summary = clarification.questions.joinToString("\n") { q ->
                                    val picked = selectedOptions[q.id].orEmpty().mapNotNull { id ->
                                        q.options.find { it.id == id }?.label
                                    }
                                    val custom = customInputs[q.id]?.trim().orEmpty()
                                    val combined = (picked + listOfNotNull(custom.ifBlank { null })).ifEmpty {
                                        listOf(
                                            q.options.firstOrNull { it.recommended }?.label
                                                ?: q.options.firstOrNull()?.label
                                                ?: "Rekomendasi default AI",
                                        )
                                    }
                                    "- ${q.question}: ${combined.joinToString(", ")}"
                                }
                                onSubmit("Berikut spesifikasi yang saya pilih:\n$summary\n\nSilakan bangun aplikasinya sekarang.")
                            },
                            modifier = Modifier
                                .weight(1.32f)
                                .testTag("submit_clarification_button"),
                        )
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
    isStreaming: Boolean = false,
    isInterrupted: Boolean = false,
    onContinuePlan: (() -> Unit)? = null,
) {
    val colors = LocalStudioColors.current
    val phases = listOf("planning" to "Plan", "building" to "Build", "verifying" to "Verify", "ready" to "Ready")

    val isPlanIncomplete = plan.status.lowercase() in setOf("planning", "building", "verifying")
    val isLivePhase = isStreaming && isPlanIncomplete
    val isPausedPhase = !isStreaming && isInterrupted && isPlanIncomplete

    val statusAccent by animateColorAsState(
        targetValue = when {
            isPausedPhase -> colors.amber
            plan.status.equals("ready", ignoreCase = true) -> colors.emerald
            plan.status.equals("verifying", ignoreCase = true) -> colors.amber
            plan.status.equals("building", ignoreCase = true) -> colors.primary
            plan.status.equals("error", ignoreCase = true) -> colors.destructive
            else -> colors.violet
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "plan_status_accent",
    )
    val statusBadgeText = when {
        isPausedPhase -> "TERJEDA"
        plan.status.equals("ready", ignoreCase = true) -> "READY"
        plan.status.equals("verifying", ignoreCase = true) -> "VERIFYING"
        plan.status.equals("building", ignoreCase = true) -> "BUILDING"
        plan.status.equals("error", ignoreCase = true) -> "ERROR"
        else -> "PLANNING"
    }

    val totalTasks = plan.tasks.size
    val doneTasks = remember(plan.tasks) { plan.tasks.count { it.status == "completed" } }
    val rawProgress = remember(plan.tasks, plan.status) {
        when {
            plan.status.equals("ready", ignoreCase = true) -> 1f
            totalTasks > 0 -> {
                val weighted = plan.tasks.sumOf {
                    when (it.status) {
                        "completed" -> 1.0
                        "in_progress" -> 0.45
                        else -> 0.0
                    }
                }
                (weighted / totalTasks.toDouble()).toFloat().coerceIn(0.06f, 1f)
            }
            plan.status.equals("verifying", ignoreCase = true) -> 0.78f
            plan.status.equals("building", ignoreCase = true) -> 0.46f
            else -> 0.16f
        }
    }
    val progressAnim by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "plan_progress",
    )
    val percentLabel = (progressAnim * 100f).toInt().coerceIn(0, 100)
    val activePhaseIdx = when (plan.status.lowercase()) {
        "ready" -> 3
        "verifying" -> 2
        "building" -> 1
        else -> 0
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.cardElevated,
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    statusAccent.copy(alpha = 0.52f),
                    colors.border,
                    colors.border.copy(alpha = 0.75f),
                ),
            ),
        ),
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                statusAccent.copy(alpha = 0.13f),
                                statusAccent.copy(alpha = 0.03f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.25f, 0f),
                            radius = size.width * 0.7f,
                        ),
                        radius = size.width * 0.7f,
                        center = Offset(size.width * 0.25f, 0f),
                    )
                },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = statusAccent, alpha = 0.9f, height = 1.5.dp)
                Column(
                    modifier = Modifier.padding(15.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // 1. Hero Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(11.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(modifier = Modifier.size(40.dp)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.linearGradient(
                                                listOf(
                                                    statusAccent.copy(alpha = 0.24f),
                                                    statusAccent.copy(alpha = 0.08f),
                                                ),
                                            ),
                                            RoundedCornerShape(13.dp),
                                        )
                                        .border(1.dp, statusAccent.copy(alpha = 0.42f), RoundedCornerShape(13.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (plan.status == "ready") Icons.Filled.CheckCircle else Icons.Filled.RocketLaunch,
                                        contentDescription = null,
                                        tint = statusAccent,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                                if (isLivePhase) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(3.dp),
                                    ) {
                                        PulsingStatusDot(color = statusAccent, active = true, size = 7.dp)
                                    }
                                }
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "EMERGENT PLAN",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 9.5.sp,
                                        letterSpacing = 0.8.sp,
                                        color = statusAccent,
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = statusAccent.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, statusAccent.copy(alpha = 0.36f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (isLivePhase) {
                                                PulsingStatusDot(color = statusAccent, active = true, size = 5.dp)
                                            }
                                            Text(
                                                text = statusBadgeText,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = statusAccent,
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = plan.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.foreground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (isPausedPhase && onContinuePlan != null) {
                                Spacer(Modifier.width(4.dp))
                                StudioInteractiveSurface(
                                    onClick = onContinuePlan,
                                    shape = RoundedCornerShape(11.dp),
                                    color = colors.emerald.copy(alpha = 0.16f),
                                    borderColor = colors.emerald.copy(alpha = 0.55f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier.testTag("plan_card_continue_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Lanjutkan tahap build plan",
                                            tint = colors.emerald,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "Lanjutkan",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.emerald,
                                        )
                                    }
                                }
                            }

                            if (hasWorkspaceFiles) {
                                val ideGradientEnd = remember(colors.emerald, colors.primary) {
                                    lerp(colors.emerald, colors.primary, 0.28f)
                                }
                                StudioInteractiveSurface(
                                    onClick = onOpenIde,
                                    shape = RoundedCornerShape(11.dp),
                                    color = Color.Transparent,
                                    borderColor = colors.emerald.copy(alpha = 0.7f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier
                                        .background(
                                            Brush.horizontalGradient(listOf(colors.emerald, ideGradientEnd)),
                                            RoundedCornerShape(11.dp),
                                        )
                                        .testTag("plan_card_open_ide_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Code,
                                            contentDescription = null,
                                            tint = colors.primaryForeground,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "Buka IDE",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.primaryForeground,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 2. Summary Block
                    if (plan.summary.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(11.dp),
                            color = colors.background.copy(alpha = 0.52f),
                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.65f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            MarkdownInlineText(
                                text = plan.summary,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                color = colors.mutedForeground,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                            )
                        }
                    }

                    // 3. Tech Stack Chips
                    if (plan.stack.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            plan.stack.forEachIndexed { idx, tech ->
                                val dotColor = when (idx % 3) {
                                    0 -> statusAccent
                                    1 -> colors.primary
                                    else -> colors.violet
                                }
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = colors.background.copy(alpha = 0.78f),
                                    border = BorderStroke(1.dp, colors.border),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(5.dp)
                                                .background(dotColor, CircleShape),
                                        )
                                        Text(
                                            text = tech,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            color = colors.foreground.copy(alpha = 0.9f),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 4. Progress Track + Connected 4-Stage Pipeline Stepper
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Pipeline Build",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = colors.mutedForeground,
                            )
                            Text(
                                text = if (totalTasks > 0) "$doneTasks/$totalTasks tugas • $percentLabel%" else "$percentLabel%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.5.sp,
                                color = statusAccent,
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(colors.background.copy(alpha = 0.92f))
                                .border(0.5.dp, colors.border, CircleShape),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(progressAnim)
                                    .height(6.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.horizontalGradient(
                                            colors = listOf(
                                                statusAccent,
                                                lerp(statusAccent, colors.emerald, 0.35f),
                                            ),
                                        ),
                                    ),
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            phases.forEachIndexed { idx, (_, label) ->
                                val completedStage = idx < activePhaseIdx || (idx == activePhaseIdx && plan.status == "ready")
                                val currentStage = idx == activePhaseIdx && plan.status != "ready"
                                val reached = idx <= activePhaseIdx
                                val nodeColor by animateColorAsState(
                                    targetValue = when {
                                        completedStage -> colors.emerald
                                        currentStage -> statusAccent
                                        else -> colors.border
                                    },
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    label = "stage_node_$idx",
                                )

                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .background(
                                                color = if (reached) nodeColor.copy(alpha = 0.16f) else colors.background,
                                                shape = CircleShape,
                                            )
                                            .border(
                                                width = if (currentStage) 1.5.dp else 1.dp,
                                                color = nodeColor,
                                                shape = CircleShape,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        when {
                                            completedStage -> Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = colors.emerald,
                                                modifier = Modifier.size(11.dp),
                                            )
                                            currentStage -> PulsingStatusDot(color = statusAccent, active = true, size = 6.dp)
                                            else -> Box(
                                                modifier = Modifier
                                                    .size(5.dp)
                                                    .background(colors.mutedForeground.copy(alpha = 0.4f), CircleShape),
                                            )
                                        }
                                    }
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        fontWeight = if (reached) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (reached) colors.foreground else colors.mutedForeground,
                                    )
                                }

                                if (idx < phases.lastIndex) {
                                    val connectorActive = idx < activePhaseIdx
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 4.dp)
                                            .padding(bottom = 16.dp)
                                            .height(2.dp)
                                            .background(
                                                color = if (connectorActive) colors.emerald.copy(alpha = 0.65f) else colors.border,
                                                shape = CircleShape,
                                            ),
                                    )
                                }
                            }
                        }
                    }

                    // 5. Scrollable Task Timeline Cards with visible scrollbar
                    if (plan.tasks.isNotEmpty()) {
                        val tasksScrollState = rememberScrollState()
                        val activeTaskIdx = remember(plan.tasks) {
                            plan.tasks.indexOfFirst { it.status == "in_progress" }
                                .takeIf { it >= 0 }
                                ?: plan.tasks.indexOfLast { it.status == "completed" }.coerceAtLeast(0)
                        }
                        val canTaskScrollUp by remember { derivedStateOf { tasksScrollState.value > 4 } }
                        val canTaskScrollDown by remember { derivedStateOf { tasksScrollState.value < tasksScrollState.maxValue - 4 } }

                        LaunchedEffect(activeTaskIdx, plan.status, plan.tasks.size) {
                            if (isLivePhase && tasksScrollState.maxValue > 0 && plan.tasks.size > 1) {
                                delay(80)
                                val ratio = activeTaskIdx.toFloat() / (plan.tasks.size - 1).coerceAtLeast(1).toFloat()
                                val targetPx = (tasksScrollState.maxValue * ratio).toInt().coerceIn(0, tasksScrollState.maxValue)
                                tasksScrollState.animateScrollTo(targetPx)
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 250.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .studioVerticalScrollbar(
                                            scrollState = tasksScrollState,
                                            thumbColor = statusAccent,
                                            endPadding = 2.dp,
                                        )
                                        .verticalScroll(tasksScrollState)
                                        .padding(end = if (tasksScrollState.maxValue > 0) 10.dp else 0.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    plan.tasks.forEachIndexed { idx, task ->
                                        val isDone = task.status == "completed"
                                        val isRunning = task.status == "in_progress"
                                        val isFailed = task.status == "failed"

                                        val taskAccent = when {
                                            isDone -> colors.emerald
                                            isRunning -> statusAccent
                                            isFailed -> colors.destructive
                                            else -> colors.mutedForeground
                                        }
                                        val taskBg = when {
                                            isRunning -> statusAccent.copy(alpha = 0.09f)
                                            isFailed -> colors.destructive.copy(alpha = 0.08f)
                                            else -> colors.background.copy(alpha = 0.68f)
                                        }
                                        val taskBorder = when {
                                            isRunning -> statusAccent.copy(alpha = 0.42f)
                                            isFailed -> colors.destructive.copy(alpha = 0.4f)
                                            isDone -> colors.emerald.copy(alpha = 0.22f)
                                            else -> colors.border.copy(alpha = 0.75f)
                                        }
                                        val taskStatusLabel = when {
                                            isDone -> "Selesai"
                                            isRunning && isPausedPhase -> "Terjeda"
                                            isRunning -> "Aktif"
                                            isFailed -> "Gagal"
                                            else -> "Antre"
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = taskBg,
                                            border = BorderStroke(1.dp, taskBorder),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier.size(20.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    when {
                                                        isDone -> Icon(
                                                            imageVector = Icons.Filled.CheckCircle,
                                                            contentDescription = null,
                                                            tint = colors.emerald,
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                        isRunning && isPausedPhase -> Icon(
                                                            imageVector = Icons.Filled.Schedule,
                                                            contentDescription = "Tahap terjeda",
                                                            tint = colors.amber,
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                        isRunning -> CircularProgressIndicator(
                                                            modifier = Modifier.size(14.dp),
                                                            strokeWidth = 2.dp,
                                                            color = statusAccent,
                                                        )
                                                        isFailed -> Icon(
                                                            imageVector = Icons.Filled.Error,
                                                            contentDescription = null,
                                                            tint = colors.destructive,
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                        else -> Box(
                                                            modifier = Modifier
                                                                .size(16.dp)
                                                                .border(1.dp, colors.border, CircleShape),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            Text(
                                                                text = "${idx + 1}",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontFamily = JetBrainsMonoFontFamily,
                                                                fontSize = 8.5.sp,
                                                                color = colors.mutedForeground,
                                                            )
                                                        }
                                                    }
                                                }

                                                Column(
                                                    modifier = Modifier.weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    MarkdownInlineText(
                                                        text = task.title,
                                                        style = MaterialTheme.typography.bodySmall.copy(
                                                            fontWeight = if (isRunning) FontWeight.SemiBold else FontWeight.Medium,
                                                        ),
                                                        color = if (isDone) colors.mutedForeground else colors.foreground,
                                                    )
                                                    if (!task.detail.isNullOrBlank()) {
                                                        MarkdownInlineText(
                                                            text = task.detail,
                                                            style = MaterialTheme.typography.labelSmall.copy(
                                                                fontSize = 10.5.sp,
                                                                lineHeight = 14.sp,
                                                            ),
                                                            color = colors.mutedForeground.copy(alpha = 0.85f),
                                                        )
                                                    }
                                                }

                                                Surface(
                                                    shape = RoundedCornerShape(50),
                                                    color = taskAccent.copy(alpha = 0.12f),
                                                    border = BorderStroke(0.8.dp, taskAccent.copy(alpha = 0.3f)),
                                                ) {
                                                    Text(
                                                        text = taskStatusLabel,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        color = taskAccent,
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                if (canTaskScrollUp) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .fillMaxWidth()
                                            .height(12.dp)
                                            .background(
                                                Brush.verticalGradient(
                                                    colors = listOf(colors.cardElevated.copy(alpha = 0.85f), Color.Transparent),
                                                ),
                                            ),
                                    )
                                }
                                if (canTaskScrollDown) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .height(14.dp)
                                            .background(
                                                Brush.verticalGradient(
                                                    colors = listOf(Color.Transparent, colors.cardElevated.copy(alpha = 0.9f)),
                                                ),
                                            ),
                                    )
                                }
                            }

                            if (tasksScrollState.maxValue > 0) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Gulir timeline (${plan.tasks.size} tugas)",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = colors.mutedForeground.copy(alpha = 0.8f),
                                    )
                                    val pct = ((tasksScrollState.value.toFloat() / tasksScrollState.maxValue.toFloat()) * 100f)
                                        .toInt()
                                        .coerceIn(0, 100)
                                    Text(
                                        text = "$pct%",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = statusAccent.copy(alpha = 0.9f),
                                    )
                                }
                            }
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
