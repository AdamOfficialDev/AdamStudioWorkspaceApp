package com.adamstudio.workspace.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ActiveStreamState
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

@Composable
fun ChatMessageList(
    messages: List<ChatMessage>,
    streamState: ActiveStreamState,
    playingTtsMessageId: String?,
    hasWorkspaceFiles: Boolean,
    conversationId: String? = null,
    workspacePlan: EmergentPlan? = null,
    jumpToMessageId: String? = null,
    highlightedMessageId: String? = null,
    onJumpHandled: () -> Unit = {},
    onClearHighlight: () -> Unit = {},
    onSaveImageToWorkspace: (Attachment) -> Unit = {},
    onOpenArtifact: (ArtifactItem) -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenRunInspector: (String) -> Unit = {},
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
    val density = LocalStudioDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val scopedStream = if (conversationId == null || streamState.conversationId == conversationId) {
        streamState
    } else {
        ActiveStreamState()
    }

    val sessionKey = conversationId ?: messages.firstOrNull()?.id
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

    LaunchedEffect(scopedStream.isStreaming, scopedStream.messageId) {
        if (!scopedStream.isStreaming) return@LaunchedEffect
        snapshotFlow {
            Triple(
                scopedStream.content.length + scopedStream.liveRoundDraft.length,
                scopedStream.thought.length,
                scopedStream.toolEvents.size + scopedStream.attemptLogs.size,
            )
        }
            .conflate()
            .collect { (textLen, thoughtLen, _) ->
                val layoutInfo = listState.layoutInfo
                val totalItems = layoutInfo.totalItemsCount
                if (totalItems > 0) {
                    val lastVisItem = layoutInfo.visibleItemsInfo.lastOrNull()
                    val isLastItemVisible = lastVisItem != null && lastVisItem.index >= totalItems - 1
                    val isNearBottom = !listState.canScrollForward || (lastVisItem != null && lastVisItem.index >= totalItems - 2)
                    val needsScroll = if (isLastItemVisible) {
                        (lastVisItem.offset + lastVisItem.size) > layoutInfo.viewportEndOffset
                    } else {
                        isNearBottom
                    }
                    if (needsScroll) {
                        runCatching {
                            listState.scrollToItem(totalItems - 1, scrollOffset = 100_000)
                        }
                    }
                }
                val totalChars = textLen + thoughtLen
                val scrollDelayMs = when {
                    totalChars >= 48_000 -> 350L
                    totalChars >= 16_000 -> 220L
                    else -> 140L
                }
                delay(scrollDelayMs)
            }
    }

    val activeStreamMsgId = if (scopedStream.isStreaming) scopedStream.messageId else null
    val latestPlanMsgId = remember(visibleMessages, scopedStream.isStreaming, scopedStream.messageId, scopedStream.plan) {
        visibleMessages.lastOrNull { msg ->
            msg.role == "assistant" && (
                msg.plan != null || (scopedStream.isStreaming && scopedStream.messageId == msg.id && scopedStream.plan != null)
            )
        }?.id
    }
    val latestPlanRef = remember(visibleMessages, latestPlanMsgId, workspacePlan, scopedStream.isStreaming, scopedStream.messageId, scopedStream.plan) {
        when {
            scopedStream.isStreaming && scopedStream.plan != null -> scopedStream.plan
            latestPlanMsgId != null && workspacePlan != null -> workspacePlan
            latestPlanMsgId != null -> visibleMessages.find { it.id == latestPlanMsgId }?.plan
            else -> workspacePlan
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .studioVerticalEdgeFade(
                edgeColor = colors.background,
                topHeight = 12.dp,
                bottomHeight = 16.dp,
            ),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = density.listPaddingH,
                end = density.listPaddingH,
                top = density.listPaddingV,
                bottom = density.listPaddingV * 2,
            ),
            verticalArrangement = Arrangement.spacedBy(density.messageSpacing),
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
                    val hasLiveOverlay = isActiveStreaming || (scopedStream.messageId == msg.id && !msg.stopped)
                    val effectiveContent = if (hasLiveOverlay) scopedStream.content else msg.content
                    val effectiveThought = if (hasLiveOverlay) scopedStream.thought else msg.thought.orEmpty()
                    val effectiveTools = if (hasLiveOverlay) scopedStream.toolEvents else msg.toolEvents.orEmpty()
                    val effectiveAttachments = if (hasLiveOverlay) {
                        scopedStream.attachments.ifEmpty { msg.attachments.orEmpty() }
                    } else {
                        msg.attachments.orEmpty()
                    }
                    val effectiveClarification = when {
                        msg.clarification?.submitted == true -> msg.clarification
                        hasLiveOverlay && scopedStream.clarification?.submitted == true -> scopedStream.clarification
                        hasLiveOverlay -> scopedStream.clarification ?: msg.clarification
                        else -> msg.clarification
                    }
                    val rawEffectivePlan = when {
                        hasLiveOverlay -> scopedStream.plan ?: msg.plan
                        msg.id == latestPlanMsgId && workspacePlan != null -> workspacePlan
                        else -> msg.plan
                    }
                    val isSupersededIncompletePlan = !hasLiveOverlay &&
                        msg.id != latestPlanMsgId &&
                        rawEffectivePlan != null &&
                        rawEffectivePlan.status != "ready" &&
                        latestPlanRef != null &&
                        (
                            rawEffectivePlan.title == latestPlanRef.title ||
                                rawEffectivePlan.tasks.any { oldT -> latestPlanRef.tasks.any { it.id == oldT.id } }
                            )
                    val effectivePlan = if (isSupersededIncompletePlan) null else rawEffectivePlan
                    val effectiveGrounding = if (hasLiveOverlay) scopedStream.grounding else msg.grounding
                    val effectiveUsage = if (hasLiveOverlay) scopedStream.usage else msg.usage
                    val effectiveMetrics = if (hasLiveOverlay) scopedStream.metrics else msg.metrics
                    val effectiveIsBackgroundRun = if (hasLiveOverlay) scopedStream.isBackgroundRun else msg.isBackgroundRun
                    val effectiveAttemptLogs = if (hasLiveOverlay) scopedStream.attemptLogs else msg.attemptLogs.orEmpty()
                    val effectiveAttempt = if (hasLiveOverlay) scopedStream.currentAttempt else (effectiveAttemptLogs.maxOfOrNull { it.attempt } ?: 1)
                    val effectiveRound = if (hasLiveOverlay) scopedStream.currentRound else (effectiveAttemptLogs.maxOfOrNull { it.round } ?: 1)
                    val effectiveLiveDraft = if (hasLiveOverlay) scopedStream.liveRoundDraft else ""
                    val effectiveStartedAt = if (hasLiveOverlay) scopedStream.startedAtMs else 0L
                    val effectiveBgDuration = if (hasLiveOverlay) null else msg.backgroundDurationMs

                    AssistantMessageCard(
                        message = msg,
                        isStreaming = isActiveStreaming,
                        isHighlighted = isMsgHighlighted,
                        statusText = if (hasLiveOverlay) scopedStream.statusText else "",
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
                        isBackgroundRun = effectiveIsBackgroundRun,
                        currentAttempt = effectiveAttempt,
                        currentRound = effectiveRound,
                        liveRoundDraft = effectiveLiveDraft,
                        attemptLogs = effectiveAttemptLogs,
                        startedAtMs = effectiveStartedAt,
                        backgroundDurationMs = effectiveBgDuration,
                        onOpenRunInspector = { onOpenRunInspector(msg.id) },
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

        // Floating Glassy Scroll-to-Bottom Capsule (48dp touch target, live pulsing indicator when streaming)
        AnimatedVisibility(
            visible = showScrollToBottom,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.82f, animationSpec = spring(stiffness = Spring.StiffnessMedium)),
            exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.82f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp),
        ) {
            val scrollInteraction = remember { MutableInteractionSource() }
            val scrollPressed by scrollInteraction.collectIsPressedAsState()
            val scrollScale by animateFloatAsState(
                targetValue = if (scrollPressed) 0.90f else 1f,
                animationSpec = spring(stiffness = Spring.StiffnessMedium),
                label = "scroll_btn_scale",
            )
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .scale(scrollScale)
                    .clip(RoundedCornerShape(50))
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
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.cardElevated,
                    border = BorderStroke(
                        width = if (scopedStream.isStreaming) 1.1.dp else 1.dp,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                if (scopedStream.isStreaming) {
                                    colors.primary.copy(alpha = 0.72f)
                                } else {
                                    if (colors.isDark) Color.White.copy(alpha = 0.16f) else colors.border
                                },
                                if (scopedStream.isStreaming) {
                                    colors.primary.copy(alpha = 0.35f)
                                } else {
                                    colors.border
                                },
                            ),
                        ),
                    ),
                    shadowElevation = if (colors.isDark) 8.dp else 3.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (scopedStream.isStreaming) {
                            PulsingStatusDot(color = colors.primary, active = true, size = 6.dp)
                            Text(
                                text = "Streaming",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                            )
                        } else {
                            Text(
                                text = "Terbaru",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.foreground.copy(alpha = 0.88f),
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.ArrowDownward,
                            contentDescription = "Gulir ke bawah",
                            tint = if (scopedStream.isStreaming) colors.primary else colors.foreground,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
    }
}
