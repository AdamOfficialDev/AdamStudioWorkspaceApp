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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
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
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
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
        verticalArrangement = Arrangement.spacedBy(density.compactPadding),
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
            verticalArrangement = Arrangement.spacedBy(density.compactPadding),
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
                                .padding(horizontal = density.bubblePaddingH, vertical = density.bubblePaddingV),
                            verticalArrangement = Arrangement.spacedBy(density.compactPadding),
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
                                val pairedComparisonGroups = remember(attachments) {
                                    attachments
                                        .filter {
                                            it.kind == "image" &&
                                                !it.comparisonGroup.isNullOrBlank() &&
                                                (!it.data.isNullOrBlank() || !it.previewUri.isNullOrBlank())
                                        }
                                        .groupBy { it.comparisonGroup.orEmpty() }
                                        .filterValues { it.size >= 2 }
                                }
                                val firstAttachmentIdByGroup = remember(pairedComparisonGroups) {
                                    pairedComparisonGroups.mapValues { (_, list) -> list.first().id }
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    attachments.forEach { att ->
                                        val isImg = att.kind == "image" && (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank())
                                        val isAudio = att.kind.equals("audio", ignoreCase = true) || att.mimeType.startsWith("audio/", ignoreCase = true)
                                        val isVideo = att.kind.equals("video", ignoreCase = true) || att.mimeType.startsWith("video/", ignoreCase = true)
                                        val groupKey = att.comparisonGroup?.takeIf { it.isNotBlank() }
                                        val pairedItems = if (isImg && groupKey != null) pairedComparisonGroups[groupKey] else null

                                        if (isImg && pairedItems != null && groupKey != null) {
                                            if (att.id == firstAttachmentIdByGroup[groupKey]) {
                                                VisualQaComparisonCard(
                                                    items = pairedItems,
                                                    onOpenPreview = { target ->
                                                        onOpenDialog(
                                                            StudioDialog.ImagePreview(
                                                                dataBase64 = target.data.orEmpty(),
                                                                mimeType = target.mimeType,
                                                                title = "${target.badgeLabel ?: "Preview"} • ${target.viewport ?: target.name}",
                                                                filePath = target.previewUri,
                                                            ),
                                                        )
                                                    },
                                                    onSaveImageToWorkspace = onSaveImageToWorkspace,
                                                )
                                            }
                                        } else if (isImg) {
                                            val badgeAccent = when {
                                                att.badgeLabel.equals("Before", ignoreCase = true) -> colors.amber
                                                att.badgeLabel.equals("After", ignoreCase = true) -> colors.emerald
                                                else -> colors.violet
                                            }
                                            val isWebp = att.mimeType.equals("image/webp", ignoreCase = true)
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
                                                                        title = att.badgeLabel?.let { b -> "$b • ${att.viewport ?: att.name}" } ?: att.name,
                                                                        filePath = att.previewUri,
                                                                    ),
                                                                )
                                                            },
                                                    ) {
                                                        StudioCoilAttachmentImage(
                                                            attachment = att,
                                                            contentDescription = att.badgeLabel?.let { b -> "Screenshot $b ${att.viewport.orEmpty()}" } ?: att.name,
                                                            contentScale = ContentScale.Fit,
                                                            modifier = Modifier.fillMaxSize(),
                                                        )
                                                        if (!att.badgeLabel.isNullOrBlank() || !att.viewport.isNullOrBlank()) {
                                                            Row(
                                                                modifier = Modifier
                                                                    .align(Alignment.TopStart)
                                                                    .padding(8.dp),
                                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                            ) {
                                                                att.badgeLabel?.takeIf { it.isNotBlank() }?.let { badge ->
                                                                    Surface(
                                                                        shape = RoundedCornerShape(8.dp),
                                                                        color = badgeAccent.copy(alpha = 0.88f),
                                                                    ) {
                                                                        Text(
                                                                            text = badge.uppercase(Locale.US),
                                                                            style = MaterialTheme.typography.labelSmall,
                                                                            fontFamily = JetBrainsMonoFontFamily,
                                                                            fontSize = 9.5.sp,
                                                                            fontWeight = FontWeight.Bold,
                                                                            color = Color.White,
                                                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                                                        )
                                                                    }
                                                                }
                                                                att.viewport?.takeIf { it.isNotBlank() }?.let { vp ->
                                                                    Surface(
                                                                        shape = RoundedCornerShape(8.dp),
                                                                        color = Color.Black.copy(alpha = 0.68f),
                                                                    ) {
                                                                        Text(
                                                                            text = vp,
                                                                            style = MaterialTheme.typography.labelSmall,
                                                                            fontFamily = JetBrainsMonoFontFamily,
                                                                            fontSize = 9.5.sp,
                                                                            color = Color.White,
                                                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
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
                                                                        border = BorderStroke(0.8.dp, colors.emerald.copy(alpha = 0.35f)),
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
                                    HorizontalDivider(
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

@Composable
private fun VisualQaComparisonCard(
    items: List<Attachment>,
    onOpenPreview: (Attachment) -> Unit,
    onSaveImageToWorkspace: (Attachment) -> Unit,
) {
    val colors = LocalStudioColors.current
    val sorted = remember(items) {
        items.sortedBy {
            when {
                it.badgeLabel.equals("Before", ignoreCase = true) -> 0
                it.badgeLabel.equals("After", ignoreCase = true) -> 1
                else -> 2
            }
        }
    }
    val viewportTitle = sorted.firstNotNullOfOrNull { it.viewport?.takeIf { v -> v.isNotBlank() } } ?: "Viewport"
    val allWebp = sorted.all { it.mimeType.equals("image/webp", ignoreCase = true) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.secondary.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                        contentDescription = null,
                        tint = colors.violet,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Visual QA • $viewportTitle",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (allWebp) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = colors.emerald.copy(alpha = 0.14f),
                        border = BorderStroke(0.8.dp, colors.emerald.copy(alpha = 0.35f)),
                    ) {
                        Text(
                            text = "WEBP",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.emerald,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                sorted.take(2).forEach { item ->
                    val badgeText = item.badgeLabel?.takeIf { it.isNotBlank() } ?: "Preview"
                    val isBefore = badgeText.equals("Before", ignoreCase = true)
                    val badgeAccent = if (isBefore) colors.amber else colors.emerald

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.card,
                        border = BorderStroke(1.dp, badgeAccent.copy(alpha = 0.42f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(148.dp)
                                    .clickable { onOpenPreview(item) }
                                    .testTag("visual_qa_preview_${item.id}"),
                            ) {
                                StudioCoilAttachmentImage(
                                    attachment = item,
                                    contentDescription = "Screenshot $badgeText $viewportTitle",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = badgeAccent.copy(alpha = 0.9f),
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(6.dp),
                                ) {
                                    Text(
                                        text = badgeText.uppercase(Locale.US),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color.Black.copy(alpha = 0.62f),
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ZoomIn,
                                        contentDescription = "Zoom $badgeText",
                                        tint = Color.White,
                                        modifier = Modifier
                                            .padding(4.dp)
                                            .size(12.dp),
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = StudioFormatUtils.formatBytes(item.size),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    color = colors.mutedForeground,
                                    maxLines = 1,
                                )
                                StudioInteractiveSurface(
                                    onClick = { onSaveImageToWorkspace(item) },
                                    shape = RoundedCornerShape(7.dp),
                                    color = colors.primary.copy(alpha = 0.12f),
                                    borderColor = colors.primary.copy(alpha = 0.35f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier.testTag("save_generated_image_${item.id}"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Save,
                                            contentDescription = "Simpan $badgeText ke workspace",
                                            tint = colors.primary,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            text = "Simpan",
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
            }
        }
    }
}
