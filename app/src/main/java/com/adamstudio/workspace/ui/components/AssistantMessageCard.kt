package com.adamstudio.workspace.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.StrokeCap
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
import com.adamstudio.workspace.data.model.AgentAttemptLog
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
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun AssistantMessageCard(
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
    isBackgroundRun: Boolean = false,
    currentAttempt: Int = 1,
    currentRound: Int = 1,
    liveRoundDraft: String = "",
    attemptLogs: List<AgentAttemptLog> = emptyList(),
    startedAtMs: Long = 0L,
    backgroundDurationMs: Long? = null,
    onOpenRunInspector: () -> Unit = {},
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
    val density = LocalStudioDensity.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }
    var telemetryExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val modelLabel = remember(message.model) {
        val raw = message.model?.takeIf { it.isNotBlank() } ?: ModelCatalog.DEFAULT_MODEL_ID
        ModelCatalog.getModelInfo(raw).name
    }

    // Soft highlight background only when jumped to from search/bookmarks
    val highlightBg by animateColorAsState(
        targetValue = if (isHighlighted) colors.primary.copy(alpha = 0.08f) else Color.Transparent,
        animationSpec = tween(250),
        label = "assistant_highlight_bg",
    )
    val spineColor by animateColorAsState(
        targetValue = when {
            isStreaming -> colors.primary.copy(alpha = 0.72f)
            isHighlighted -> colors.primary.copy(alpha = 0.50f)
            else -> colors.border.copy(alpha = if (colors.isDark) 0.34f else 0.42f)
        },
        animationSpec = tween(260),
        label = "assistant_spine_color",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(highlightBg)
            .padding(
                horizontal = if (isHighlighted) 10.dp else 2.dp,
                vertical = if (isHighlighted) 8.dp else 2.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(density.compactPadding * 0.75f),
    ) {
        // Editorial Studio Header: 26dp A✦ + model name + DEMO + live status capsule pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AdamStudioBrandMark(
                size = 26.dp,
                cornerRadius = 9.dp,
                showGlow = isStreaming,
            )
            Text(
                text = modelLabel,
                style = MaterialTheme.typography.titleSmall,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (message.isDemo) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.amber.copy(alpha = 0.14f),
                    border = BorderStroke(0.75.dp, colors.amber.copy(alpha = 0.32f)),
                ) {
                    Text(
                        text = "DEMO",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.amber,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (isStreaming && statusText.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colors.primary.copy(alpha = 0.12f),
                    border = BorderStroke(0.75.dp, colors.primary.copy(alpha = 0.32f)),
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        PulsingStatusDot(color = colors.primary, active = true, size = 5.5.dp)
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        val useBackgroundRunPresentation = isBackgroundRun || attemptLogs.isNotEmpty()

        // Architectural Thread Spine + Editorial Content Column (aligned directly beneath 26dp brand mark)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    val x = 13.dp.toPx()
                    val strokeW = if (isStreaming || isHighlighted) 2.dp.toPx() else 1.1.dp.toPx()
                    drawLine(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                spineColor,
                                spineColor.copy(alpha = if (isStreaming) 0.25f else 0.14f),
                            ),
                        ),
                        start = Offset(x, 2.dp.toPx()),
                        end = Offset(x, (size.height - 6.dp.toPx()).coerceAtLeast(4.dp.toPx())),
                        strokeWidth = strokeW,
                        cap = StrokeCap.Round,
                    )
                }
                .padding(start = 24.dp),
            verticalArrangement = Arrangement.spacedBy(density.compactPadding),
        ) {
            if (useBackgroundRunPresentation) {
                BackgroundRunCard(
                    messageId = message.id,
                    isStreaming = isStreaming,
                    hasFinalContent = content.isNotBlank(),
                    isStopped = message.stopped,
                    errorMessage = message.error,
                    statusText = statusText,
                    currentAttempt = currentAttempt,
                    currentRound = currentRound,
                    liveRoundDraft = liveRoundDraft,
                    attemptLogs = attemptLogs,
                    toolEvents = toolEvents,
                    thought = thought,
                    startedAtMs = startedAtMs,
                    durationMs = backgroundDurationMs ?: metrics?.durationMs,
                    onOpenInspector = onOpenRunInspector,
                )
            } else {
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
                    color = colors.cardElevated.copy(alpha = 0.65f),
                    border = BorderStroke(0.75.dp, colors.border.copy(alpha = 0.55f)),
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
                            text = "Rencana Build Emergent dilanjutkan pada kartu progres di bawah.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                        )
                    }
                }
            }

            val showTypingPlaceholder = !useBackgroundRunPresentation &&
                content.isBlank() &&
                attachments.isEmpty() &&
                isStreaming &&
                thought.isBlank() &&
                toolEvents.isEmpty()
            val showInterruptedNotice = !isStreaming && !planSupersededNotice && message.stopped && message.error.isNullOrBlank()

            if (content.isNotBlank()) {
                MarkdownRenderer(
                    markdown = content,
                    messageId = message.id,
                    onOpenArtifact = onOpenArtifact,
                    isStreaming = isStreaming,
                )
            } else if (showTypingPlaceholder) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier.padding(vertical = 6.dp),
                ) {
                    StreamingTypingDots(color = colors.primary)
                    Text(
                        text = statusText.ifBlank { "Menghubungkan ke aliran respons…" },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                    )
                }
            }

            if (attachments.isNotEmpty()) {
                val qaImages = remember(attachments) {
                    attachments.filter { VisualQaOrganizer.isVisualQaScreenshot(it) }
                }
                val regularImages = remember(attachments) {
                    attachments.filter {
                        it.kind == "image" &&
                            (!it.data.isNullOrBlank() || !it.previewUri.isNullOrBlank()) &&
                            !VisualQaOrganizer.isVisualQaScreenshot(it)
                    }
                }
                val otherMedia = remember(attachments) {
                    attachments.filter { att ->
                        val isImg = att.kind == "image" && (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank())
                        !isImg && (
                            att.kind.equals("audio", ignoreCase = true) ||
                                att.mimeType.startsWith("audio/", ignoreCase = true) ||
                                att.kind.equals("video", ignoreCase = true) ||
                                att.mimeType.startsWith("video/", ignoreCase = true)
                            )
                    }
                }
                val regularGallery = remember(regularImages) {
                    VisualQaOrganizer.toGalleryItems(regularImages, includeSaveAttachment = true)
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (qaImages.isNotEmpty()) {
                        VisualQaStudioCard(
                            attachments = qaImages,
                            onOpenGallery = { gallery, initialIdx ->
                                val active = gallery.getOrNull(initialIdx) ?: gallery.firstOrNull()
                                if (active != null) {
                                    onOpenDialog(
                                        StudioDialog.ImagePreview(
                                            dataBase64 = active.dataBase64,
                                            mimeType = active.mimeType,
                                            title = active.title,
                                            filePath = active.filePath,
                                            galleryItems = gallery,
                                            initialIndex = initialIdx,
                                            canSaveToWorkspace = true,
                                            attachment = active.attachment,
                                        ),
                                    )
                                }
                            },
                        )
                    }

                    regularImages.forEachIndexed { idx, att ->
                        val isWebp = att.mimeType.equals("image/webp", ignoreCase = true)
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = colors.card.copy(alpha = 0.8f),
                            border = BorderStroke(0.75.dp, colors.border.copy(alpha = 0.65f)),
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
                                                    galleryItems = regularGallery,
                                                    initialIndex = idx,
                                                    canSaveToWorkspace = true,
                                                    attachment = att,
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
                                                text = "Perbesar",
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
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = StudioFormatUtils.formatBytes(att.size),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = colors.mutedForeground,
                                            )
                                            if (isWebp) {
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = colors.emerald.copy(alpha = 0.14f),
                                                ) {
                                                    Text(
                                                        text = "WEBP",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 8.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = colors.emerald,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    StudioInteractiveSurface(
                                        onClick = { onSaveImageToWorkspace(att) },
                                        shape = RoundedCornerShape(10.dp),
                                        color = colors.primary.copy(alpha = 0.14f),
                                        borderColor = colors.primary.copy(alpha = 0.36f),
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
                                                text = "Simpan ke assets",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    otherMedia.forEach { att ->
                        val isVideo = att.kind.equals("video", ignoreCase = true) || att.mimeType.startsWith("video/", ignoreCase = true)
                        val isAudio = !isVideo && (att.kind.equals("audio", ignoreCase = true) || att.mimeType.startsWith("audio/", ignoreCase = true))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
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
                                borderColor = colors.primary.copy(alpha = 0.32f),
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
                                        text = "${att.name} · Putar",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.foreground,
                                    )
                                }
                            }
                            if (isAudio) {
                                StudioInteractiveSurface(
                                    onClick = { onSaveImageToWorkspace(att) },
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.emerald.copy(alpha = 0.12f),
                                    borderColor = colors.emerald.copy(alpha = 0.34f),
                                    pressedScale = 0.96f,
                                    modifier = Modifier.testTag("save_audio_${att.id}"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Save,
                                            contentDescription = "Simpan ke public/audio/",
                                            tint = colors.emerald,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Text(
                                            text = "Simpan audio",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.emerald,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (grounding != null) {
                GroundingSourcesBlock(grounding = grounding)
            }

            if (!message.error.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.destructive.copy(alpha = 0.10f),
                    border = BorderStroke(0.9.dp, colors.destructive.copy(alpha = 0.38f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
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
                    color = colors.amber.copy(alpha = 0.09f),
                    border = BorderStroke(0.9.dp, colors.amber.copy(alpha = 0.34f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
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

            // Unified 1-Row Editorial Footer: icon-first action rail + collapsible telemetry pill
            AnimatedVisibility(
                visible = !isStreaming,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(120)),
            ) {
                val durationMs = metrics?.durationMs
                val tps = metrics?.tokensPerSec
                val costStr = ModelCatalog.estimateCostUsd(message.model.orEmpty(), usage)
                val tokenLabel = remember(usage) {
                    val p = usage?.promptTokenCount
                    val c = usage?.candidatesTokenCount
                    val cached = usage?.cachedContentTokenCount?.takeIf { it > 0 }
                    val cacheSuffix = cached?.let { " (${StudioFormatUtils.formatCompactTokens(it)} cache)" }.orEmpty()
                    when {
                        p != null && c != null -> "$p/$c$cacheSuffix"
                        usage?.totalTokenCount != null -> "${StudioFormatUtils.formatCompactTokens(usage.totalTokenCount)} tok$cacheSuffix"
                        else -> null
                    }
                }
                val hasTelemetry = (durationMs != null && durationMs > 0L) ||
                    (tps != null && tps > 0.0) ||
                    !tokenLabel.isNullOrBlank() ||
                    !costStr.isNullOrBlank()

                val compactTelemetry = remember(durationMs, tps, costStr) {
                    buildList {
                        if (durationMs != null && durationMs > 0L) {
                            add(
                                if (durationMs >= 1000L) String.format(Locale.US, "%.1fs", durationMs / 1000.0)
                                else "${durationMs}ms",
                            )
                        }
                        if (tps != null && tps > 0.0) {
                            add(String.format(Locale.US, "%.0f t/s", tps))
                        }
                    }.ifEmpty { listOfNotNull(costStr) }.joinToString(" · ")
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    HorizontalDivider(
                        color = colors.border.copy(alpha = 0.24f),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(0.dp),
                        ) {
                            BubbleIconActionItem(
                                icon = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                contentDescription = if (copied) "Tersalin" else "Salin",
                                activeLabel = if (copied) "Tersalin" else null,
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
                            BubbleIconActionItem(
                                icon = if (isSpeaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = if (isSpeaking) "Henti" else "Baca",
                                activeLabel = if (isSpeaking) "Henti" else null,
                                active = isSpeaking,
                                activeColor = colors.primary,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleSpeak()
                                },
                                testTag = "assistant_read_button_${message.id}",
                            )
                            BubbleIconActionItem(
                                icon = if (message.starred) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                                contentDescription = if (message.starred) "Tersimpan" else "Simpan",
                                activeLabel = null,
                                active = message.starred,
                                activeColor = colors.amber,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleStar()
                                },
                                testTag = "assistant_star_button_${message.id}",
                            )
                            BubbleIconActionItem(
                                icon = Icons.Filled.Refresh,
                                contentDescription = "Ulang",
                                activeLabel = null,
                                active = false,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onRegenerate()
                                },
                                testTag = "assistant_regen_button_${message.id}",
                            )
                            BubbleIconActionItem(
                                icon = Icons.Filled.FormatQuote,
                                contentDescription = "Kutip",
                                activeLabel = null,
                                active = false,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onQuote(false)
                                },
                                testTag = "assistant_quote_button_${message.id}",
                            )
                            if (message.stopped) {
                                BubbleIconActionItem(
                                    icon = Icons.Filled.PlayArrow,
                                    contentDescription = "Lanjut",
                                    activeLabel = "Lanjut",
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

                        if (hasTelemetry && compactTelemetry.isNotBlank()) {
                            val chevronRot by animateFloatAsState(
                                targetValue = if (telemetryExpanded) 180f else 0f,
                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                label = "telemetry_chevron",
                            )
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(50))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        telemetryExpanded = !telemetryExpanded
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (telemetryExpanded) colors.secondary else colors.cardElevated.copy(alpha = 0.55f),
                                    border = BorderStroke(
                                        0.75.dp,
                                        if (telemetryExpanded) colors.primary.copy(alpha = 0.32f) else colors.border.copy(alpha = 0.42f),
                                    ),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            text = compactTelemetry,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            color = if (telemetryExpanded) colors.foreground else colors.mutedForeground.copy(alpha = 0.85f),
                                            maxLines = 1,
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.KeyboardArrowDown,
                                            contentDescription = "Detail telemetri",
                                            tint = if (telemetryExpanded) colors.primary else colors.mutedForeground.copy(alpha = 0.75f),
                                            modifier = Modifier
                                                .size(13.dp)
                                                .rotate(chevronRot),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Expanded detailed telemetry chips (progressive disclosure)
                    AnimatedVisibility(
                        visible = telemetryExpanded && hasTelemetry,
                        enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        val tokenAndCost = listOfNotNull(tokenLabel, costStr).joinToString(" · ")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(bottom = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                                    icon = Icons.AutoMirrored.Filled.ShowChart,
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
private fun BubbleIconActionItem(
    icon: ImageVector,
    contentDescription: String,
    activeLabel: String?,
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
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "action_icon_scale",
    )
    val fg by animateColorAsState(
        targetValue = if (active) highlight else colors.mutedForeground,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "action_icon_fg",
    )
    val bg by animateColorAsState(
        targetValue = when {
            active -> highlight.copy(alpha = 0.13f)
            pressed -> colors.secondary.copy(alpha = 0.7f)
            else -> Color.Transparent
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "action_icon_bg",
    )

    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .scale(scale)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .background(bg, RoundedCornerShape(10.dp))
                .padding(horizontal = if (activeLabel != null) 9.dp else 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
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
                    contentDescription = contentDescription,
                    tint = fg,
                    modifier = Modifier.size(16.dp),
                )
            }
            if (activeLabel != null) {
                Text(
                    text = activeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun BubbleActionPillItem(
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
        targetValue = when {
            active -> highlight.copy(alpha = 0.13f)
            pressed -> colors.secondary.copy(alpha = 0.7f)
            else -> Color.Transparent
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "action_pill_bg",
    )
    val fg by animateColorAsState(
        targetValue = if (active) highlight else colors.mutedForeground,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "action_pill_fg",
    )

    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .scale(scale)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .background(bg, RoundedCornerShape(10.dp))
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AnimatedContent(
                targetState = icon,
                transitionSpec = {
                    (fadeIn(tween(120)) + scaleIn(initialScale = 0.78f))
                        .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.78f))
                },
                label = "pill_icon_anim",
            ) { targetIcon ->
                Icon(
                    imageVector = targetIcon,
                    contentDescription = label,
                    tint = fg,
                    modifier = Modifier.size(13.5.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = if (active) fg else colors.mutedForeground,
                maxLines = 1,
            )
        }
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
        color = if (colors.isDark) colors.card.copy(alpha = 0.75f) else colors.card,
        border = BorderStroke(0.85.dp, colors.border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(11.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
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
private fun GroundingSourcesBlock(grounding: GroundingMetadataInfo) {
    val colors = LocalStudioColors.current
    val uriHandler = LocalUriHandler.current

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HorizontalDivider(color = colors.border.copy(alpha = 0.4f))
        if (grounding.webSearchQueries.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                grounding.webSearchQueries.forEach { q ->
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = colors.secondary.copy(alpha = 0.72f),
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
                        color = colors.card.copy(alpha = 0.8f),
                        borderColor = colors.border.copy(alpha = 0.6f),
                        pressedScale = 0.95f,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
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
