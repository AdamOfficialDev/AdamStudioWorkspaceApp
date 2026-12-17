package com.adamstudio.workspace.ui.components

import android.Manifest
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.R
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.DensityMode
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import com.adamstudio.workspace.ui.viewmodel.StudioDialog

@Composable
fun ChatComposer(
    draft: String,
    previousDraftBeforeEnhance: String?,
    isEnhancingPrompt: Boolean,
    attachments: List<Attachment>,
    visualTarget: VisualTarget?,
    modelId: String,
    builderMode: BuilderMode,
    isStreaming: Boolean,
    isRecordingAudio: Boolean,
    recordingSeconds: Int,
    isTranscribing: Boolean,
    transcribeStatus: String,
    settings: AppSettings,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onClearVisualTarget: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onPickVisualMedia: () -> Unit,
    onPickDocuments: () -> Unit,
    onToggleVoiceInput: () -> Unit,
    onCancelRecording: () -> Unit,
    onEnhancePrompt: () -> Unit,
    onUndoEnhance: () -> Unit,
    onToggleBuilderMode: (BuilderMode) -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onSelectPersona: (String) -> Unit,
    onOpenDialog: (StudioDialog) -> Unit,
    onVoicePermissionDenied: () -> Unit,
    onSteer: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val isCompact = density.mode == DensityMode.COMPACT
    val haptic = LocalHapticFeedback.current
    var showAttachMenu by remember { mutableStateOf(false) }
    var showModeMenu by remember { mutableStateOf(false) }
    var showQuickConfig by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            onToggleVoiceInput()
        } else {
            onVoicePermissionDenied()
        }
    }

    val slashMatches = remember(draft) {
        if (!draft.startsWith("/") || draft.contains('\n')) emptyList()
        else {
            val token = draft.split(Regex("\\s")).firstOrNull()?.lowercase().orEmpty()
            PersonaCatalog.SLASH_PROMPTS.filter {
                it.command.startsWith(token) || it.title.lowercase().contains(token.removePrefix("/"))
            }
        }
    }

    val thinkingCaps = remember(modelId) { ModelCatalog.getModelThinkingCapabilities(modelId) }
    val validThinking = remember(modelId, settings.thinkingLevel) {
        ModelCatalog.resolveValidThinkingLevel(modelId, settings.thinkingLevel)
    }
    val thinkingActive = thinkingCaps.supported && settings.includeThoughts && validThinking != ThinkingLevel.OFF
    val canSend = draft.isNotBlank() || attachments.isNotEmpty()
    val estimatedDraftTokens = remember(draft) {
        if (draft.isBlank()) 0 else StudioFormatUtils.estimateTokens(draft)
    }

    // Animated focus & mode border/glow micro-interactions
    val targetAccent = when (builderMode) {
        BuilderMode.EMERGENT -> colors.emerald
        BuilderMode.REANIMATE -> colors.violet
        BuilderMode.CHAT -> colors.primary
    }
    val borderColor by animateColorAsState(
        targetValue = when {
            isRecordingAudio -> colors.destructive.copy(alpha = 0.75f)
            isFocused -> targetAccent.copy(alpha = 0.65f)
            builderMode == BuilderMode.EMERGENT -> colors.emerald.copy(alpha = 0.42f)
            builderMode == BuilderMode.REANIMATE -> colors.violet.copy(alpha = 0.45f)
            else -> colors.border
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "composer_border",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (isFocused || isRecordingAudio) 1.4.dp else 1.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "composer_border_w",
    )
    val cardElevation by animateDpAsState(
        targetValue = if (isFocused) 12.dp else 6.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "composer_elevation",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = density.headerPaddingH, vertical = if (isCompact) 5.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(density.compactPadding),
    ) {
        // Slash Command Autocomplete Popup
        AnimatedVisibility(
            visible = slashMatches.isNotEmpty(),
            enter = fadeIn(tween(160)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(tween(120)) + shrinkVertically(),
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = colors.popover,
                border = BorderStroke(1.dp, colors.border),
                shadowElevation = 14.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StudioGradientHairline(accent = colors.primary, alpha = 0.6f)
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = "SLASH PROMPT TEMPLATES",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.8.sp,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                        slashMatches.take(5).forEach { sp ->
                            StudioInteractiveSurface(
                                onClick = { onDraftChange(sp.template) },
                                shape = RoundedCornerShape(11.dp),
                                color = colors.card,
                                borderColor = colors.border.copy(alpha = 0.7f),
                                pressedScale = 0.975f,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(sp.title, style = MaterialTheme.typography.labelMedium, color = colors.foreground)
                                        Text(sp.description, style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(7.dp),
                                        color = colors.primary.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.3f)),
                                    ) {
                                        Text(
                                            text = sp.command,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = colors.primary,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Main Floating Composer Dock Card
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.card,
            border = BorderStroke(borderWidth, borderColor),
            shadowElevation = cardElevation,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                // Subtle top focus accent hairline
                AnimatedVisibility(
                    visible = isFocused || builderMode.usesEmergentHarness,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(200)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.5.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        Color.Transparent,
                                        targetAccent.copy(alpha = if (isFocused) 0.75f else 0.4f),
                                        Color.Transparent,
                                    )
                                )
                            ),
                    )
                }

                Column(
                    modifier = Modifier.padding(horizontal = density.cardPadding - 1.dp, vertical = density.compactPadding),
                    verticalArrangement = Arrangement.spacedBy(density.compactPadding * 0.8f),
                ) {
                    // Animated Recording / Transcribing Banner
                    AnimatedVisibility(
                        visible = isRecordingAudio || isTranscribing,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = if (isRecordingAudio) colors.destructive.copy(alpha = 0.10f) else colors.primary.copy(alpha = 0.12f),
                            border = BorderStroke(
                                1.dp,
                                if (isRecordingAudio) colors.destructive.copy(alpha = 0.35f) else colors.primary.copy(alpha = 0.35f),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (isTranscribing) {
                                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = colors.primary)
                                    } else {
                                        RecordingWaveformBars(tint = colors.destructive)
                                    }
                                    Text(
                                        text = if (isTranscribing) {
                                            transcribeStatus.ifBlank { "Mentranskrip suara…" }
                                        } else {
                                            "Merekam ${StudioFormatUtils.formatDuration(recordingSeconds).ifBlank { "0:00" }}"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = colors.foreground,
                                    )
                                }
                                if (isRecordingAudio) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        StudioInteractiveSurface(
                                            onClick = onCancelRecording,
                                            shape = RoundedCornerShape(9.dp),
                                            color = colors.background.copy(alpha = 0.72f),
                                            borderColor = colors.border,
                                            pressedScale = 0.93f,
                                        ) {
                                            Text(
                                                text = "Batal",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.mutedForeground,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            )
                                        }
                                        StudioInteractiveSurface(
                                            onClick = onToggleVoiceInput,
                                            shape = RoundedCornerShape(9.dp),
                                            color = colors.primary,
                                            borderColor = Color.White.copy(alpha = 0.16f),
                                            pressedScale = 0.93f,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(Icons.Filled.Check, null, tint = colors.primaryForeground, modifier = Modifier.size(14.dp))
                                                Text("Selesai", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = colors.primaryForeground)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Visual Inspector Target Chip
                    AnimatedVisibility(
                        visible = visualTarget != null,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        visualTarget?.let { vt ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.primary.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Filled.Code, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                                        Text(
                                            text = "Target <${vt.selector}>",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            color = colors.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(onClick = onClearVisualTarget, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Filled.Close, "Clear visual target", tint = colors.mutedForeground, modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                    }

                    // Attachments Strip
                    AnimatedVisibility(
                        visible = attachments.isNotEmpty(),
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            attachments.forEach { att ->
                                val isImage = att.kind == "image" && (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank())
                                val isPdf = (att.kind.equals("pdf", ignoreCase = true) ||
                                    att.mimeType.equals("application/pdf", ignoreCase = true) ||
                                    att.name.endsWith(".pdf", ignoreCase = true)) &&
                                    (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank())
                                val isAudio = (att.kind.equals("audio", ignoreCase = true) ||
                                    att.mimeType.startsWith("audio/", ignoreCase = true)) &&
                                    (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank())
                                val isVideo = (att.kind.equals("video", ignoreCase = true) ||
                                    att.mimeType.startsWith("video/", ignoreCase = true)) &&
                                    (!att.data.isNullOrBlank() || !att.previewUri.isNullOrBlank())
                                val isPlayableMedia = isAudio || isVideo
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.secondary,
                                    border = BorderStroke(
                                        1.dp,
                                        when {
                                            isPdf -> colors.amber.copy(alpha = 0.35f)
                                            isPlayableMedia -> colors.primary.copy(alpha = 0.4f)
                                            else -> colors.border
                                        },
                                    ),
                                    modifier = if (isImage || isPdf || isPlayableMedia) {
                                        Modifier.clip(RoundedCornerShape(12.dp)).clickable {
                                            when {
                                                isImage -> onOpenDialog(
                                                    StudioDialog.ImagePreview(
                                                        dataBase64 = att.data.orEmpty(),
                                                        mimeType = att.mimeType,
                                                        title = att.name,
                                                        filePath = att.previewUri,
                                                    ),
                                                )
                                                isPdf -> onOpenDialog(
                                                    StudioDialog.PdfPreview(
                                                        dataBase64 = att.data.orEmpty(),
                                                        title = att.name,
                                                        filePath = att.previewUri,
                                                    ),
                                                )
                                                isPlayableMedia -> onOpenDialog(
                                                    StudioDialog.MediaPreview(
                                                        dataBase64 = att.data.orEmpty(),
                                                        mimeType = att.mimeType,
                                                        title = att.name,
                                                        filePath = att.previewUri,
                                                        isVideo = isVideo,
                                                    ),
                                                )
                                            }
                                        }
                                    } else {
                                        Modifier
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        when {
                                            isImage -> StudioCoilAttachmentImage(
                                                attachment = att,
                                                contentDescription = att.name,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.size(34.dp).clip(RoundedCornerShape(7.dp)),
                                            )
                                            isPdf -> Icon(Icons.Filled.PictureAsPdf, "Pratinjau PDF", tint = colors.amber, modifier = Modifier.size(16.dp))
                                            isVideo -> Icon(Icons.Filled.Videocam, "Putar Video", tint = colors.primary, modifier = Modifier.size(16.dp))
                                            isAudio -> Icon(Icons.Filled.Audiotrack, "Putar Audio", tint = colors.primary, modifier = Modifier.size(16.dp))
                                            else -> Icon(Icons.Filled.Description, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                        }
                                        Column(modifier = Modifier.widthIn(max = 120.dp)) {
                                            Text(att.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                text = "${if (att.tokenExact) "" else "~"}${att.tokenCount ?: 0} tok",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                color = if (att.tokenExact) colors.emerald else colors.mutedForeground,
                                            )
                                        }
                                        IconButton(
                                            onClick = { onRemoveAttachment(att.id) },
                                            modifier = Modifier.size(24.dp),
                                        ) {
                                            Icon(Icons.Filled.Close, "Remove attachment", tint = colors.mutedForeground, modifier = Modifier.size(14.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Enhance Undo Banner
                    AnimatedVisibility(
                        visible = previousDraftBeforeEnhance != null && !isEnhancingPrompt,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.primary.copy(alpha = 0.09f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Prompt disempurnakan oleh AI", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onUndoEnhance() }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Undo, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                                Text("Undo", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                            }
                        }
                    }

                    // Prompt Input Area with scrollable multi-line & focus tracking
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 36.dp, max = 140.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                        ) {
                            if (draft.isEmpty()) {
                                Text(
                                    text = when {
                                        isStreaming -> "Kirim arahan tambahan ke agen (live steering)…"
                                        builderMode == BuilderMode.EMERGENT -> "Jelaskan aplikasi yang ingin dibangun Emergent E1…"
                                        builderMode == BuilderMode.REANIMATE -> "Deskripsikan video animasi TikTok/Reels atau Remotion…"
                                        else -> "Tanya $modelId…"
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.mutedForeground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = draft,
                                onValueChange = onDraftChange,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.foreground),
                                cursorBrush = SolidColor(targetAccent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { isFocused = it.isFocused }
                                    .testTag("chat_composer_input"),
                            )
                        }

                        // Quick clear button when draft is non-empty
                        AnimatedVisibility(
                            visible = draft.isNotEmpty() && !isStreaming,
                            enter = fadeIn() + scaleIn(initialScale = 0.7f),
                            exit = fadeOut() + scaleOut(targetScale = 0.7f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(colors.secondary)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onDraftChange("")
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Bersihkan teks",
                                    tint = colors.mutedForeground,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }

                    // Smooth Context-Aware Draft Utility Strip (Token estimate + AI Enhance)
                    AnimatedVisibility(
                        visible = draft.isNotBlank() && !isStreaming,
                        enter = fadeIn(tween(140)) + expandVertically(spring(stiffness = Spring.StiffnessMediumLow)),
                        exit = fadeOut(tween(110)) + shrinkVertically(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.background.copy(alpha = 0.6f),
                                    border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                                ) {
                                    Text(
                                        text = "~${StudioFormatUtils.formatCompactTokens(estimatedDraftTokens)} tok",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.5.sp,
                                        color = colors.mutedForeground,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                    )
                                }
                                if (settings.enableGoogleSearch) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.primary.copy(alpha = 0.10f),
                                    ) {
                                        Text(
                                            text = "Web",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 10.sp,
                                            color = colors.primary,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }

                            AnimatedVisibility(
                                visible = draft.trim().length >= 3,
                                enter = fadeIn() + scaleIn(initialScale = 0.85f),
                                exit = fadeOut() + scaleOut(targetScale = 0.85f),
                            ) {
                                val enhanceInteraction = remember { MutableInteractionSource() }
                                val enhancePressed by enhanceInteraction.collectIsPressedAsState()
                                val enhanceScale by animateFloatAsState(
                                    targetValue = if (enhancePressed) 0.94f else 1f,
                                    animationSpec = spring(stiffness = Spring.StiffnessMedium),
                                    label = "enhance_scale",
                                )
                                Surface(
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.primary.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
                                    modifier = Modifier
                                        .scale(enhanceScale)
                                        .height(26.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable(
                                            interactionSource = enhanceInteraction,
                                            indication = null,
                                            enabled = !isEnhancingPrompt,
                                        ) {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onEnhancePrompt()
                                        }
                                        .testTag("composer_enhance_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (isEnhancingPrompt) {
                                            CircularProgressIndicator(modifier = Modifier.size(11.dp), strokeWidth = 1.8.dp, color = colors.primary)
                                        } else {
                                            Icon(Icons.Filled.AutoFixHigh, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                                        }
                                        Text(
                                            text = if (isEnhancingPrompt) "Enhancing…" else "Enhance",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 11.sp,
                                            color = colors.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Bottom Toolbar Row with spring micro-interactions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            // Mode Pill: [💬 Chat v] or [🚀 E1 v]
                            val modeInteraction = remember { MutableInteractionSource() }
                            val modePressed by modeInteraction.collectIsPressedAsState()
                            val modeScale by animateFloatAsState(
                                targetValue = if (modePressed) 0.94f else 1f,
                                animationSpec = spring(stiffness = Spring.StiffnessMedium),
                                label = "mode_scale",
                            )
                            val modeArrowRot by animateFloatAsState(
                                targetValue = if (showModeMenu) 180f else 0f,
                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                label = "mode_arrow",
                            )

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = when (builderMode) {
                                    BuilderMode.EMERGENT -> colors.emerald.copy(alpha = 0.14f)
                                    BuilderMode.REANIMATE -> colors.violet.copy(alpha = 0.15f)
                                    BuilderMode.CHAT -> colors.secondary.copy(alpha = 0.85f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    when (builderMode) {
                                        BuilderMode.EMERGENT -> colors.emerald.copy(alpha = 0.55f)
                                        BuilderMode.REANIMATE -> colors.violet.copy(alpha = 0.55f)
                                        BuilderMode.CHAT -> colors.border
                                    },
                                ),
                                modifier = Modifier
                                    .scale(modeScale)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(
                                        interactionSource = modeInteraction,
                                        indication = null,
                                        enabled = !isStreaming,
                                    ) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        showModeMenu = true
                                    }
                                    .testTag("composer_mode_toggle_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    AnimatedContent(
                                        targetState = builderMode,
                                        transitionSpec = {
                                            (fadeIn(tween(150)) + scaleIn(initialScale = 0.85f))
                                                .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.85f))
                                        },
                                        label = "composer_mode_content",
                                    ) { mode ->
                                        val modeTint = when (mode) {
                                            BuilderMode.EMERGENT -> colors.emerald
                                            BuilderMode.REANIMATE -> colors.violet
                                            BuilderMode.CHAT -> colors.foreground
                                        }
                                        val modeIcon = when (mode) {
                                            BuilderMode.EMERGENT -> Icons.Filled.RocketLaunch
                                            BuilderMode.REANIMATE -> Icons.Filled.MovieCreation
                                            BuilderMode.CHAT -> Icons.Filled.ChatBubbleOutline
                                        }
                                        val modeLabel = when (mode) {
                                            BuilderMode.EMERGENT -> "E1"
                                            BuilderMode.REANIMATE -> "Reanimate"
                                            BuilderMode.CHAT -> "Chat"
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(
                                                imageVector = modeIcon,
                                                contentDescription = "Switch mode",
                                                tint = modeTint,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Text(
                                                text = modeLabel,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = modeTint,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    Icon(
                                        imageVector = Icons.Filled.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = colors.mutedForeground,
                                        modifier = Modifier
                                            .size(14.dp)
                                            .rotate(modeArrowRot),
                                    )
                                }
                            }

                            // Attach Picker
                            ComposerIconPill(
                                icon = Icons.Filled.AttachFile,
                                contentDescription = stringResource(R.string.action_attach),
                                active = attachments.isNotEmpty() || showAttachMenu,
                                tint = if (attachments.isNotEmpty() || showAttachMenu) colors.primary else colors.mutedForeground,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showAttachMenu = true
                                },
                                testTag = "composer_attach_button",
                            )

                            // Glowing Brain Thinking Quick Toggle Button
                            ComposerIconPill(
                                icon = Icons.Filled.Psychology,
                                contentDescription = "Thinking mode",
                                active = thinkingActive,
                                tint = if (thinkingActive) colors.primary else colors.mutedForeground,
                                enabled = thinkingCaps.supported,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (thinkingCaps.canDisable) {
                                        val nextInclude = !settings.includeThoughts
                                        val nextLevel = if (nextInclude && validThinking == ThinkingLevel.OFF) {
                                            thinkingCaps.defaultLevel
                                        } else if (!nextInclude) {
                                            ThinkingLevel.OFF
                                        } else {
                                            validThinking
                                        }
                                        onUpdateSettings(settings.copy(includeThoughts = nextInclude, thinkingLevel = nextLevel))
                                    } else {
                                        showQuickConfig = true
                                    }
                                },
                                testTag = "composer_thinking_button",
                            )

                            // Quick Config Popover Trigger (Alat Cepat)
                            ComposerIconPill(
                                icon = Icons.Filled.Tune,
                                contentDescription = "Alat Cepat & Model",
                                active = showQuickConfig,
                                tint = if (showQuickConfig) colors.foreground else colors.mutedForeground,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showQuickConfig = true
                                },
                                testTag = "composer_quick_config_button",
                            )

                            if (settings.demoMode) {
                                Surface(
                                    shape = RoundedCornerShape(9.dp),
                                    color = colors.amber.copy(alpha = 0.15f),
                                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.4f)),
                                    modifier = Modifier
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable { showQuickConfig = true }
                                        .testTag("composer_demo_badge"),
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "DEMO",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.sp,
                                            color = colors.amber,
                                        )
                                    }
                                }
                            }
                        }

                        // Right Action Group: Mic + Morphing Send / Streaming Stop Capsule
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            ComposerIconPill(
                                icon = Icons.Filled.Mic,
                                contentDescription = stringResource(R.string.action_voice_input),
                                active = isRecordingAudio,
                                activeColor = colors.destructive,
                                tint = if (isRecordingAudio) colors.destructive else colors.mutedForeground,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                },
                                testTag = "composer_mic_button",
                            )

                            AnimatedVisibility(
                                visible = isStreaming && draft.isNotBlank() && attachments.isEmpty() && visualTarget == null,
                                enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.85f),
                                exit = fadeOut(tween(110)) + scaleOut(targetScale = 0.85f),
                            ) {
                                ComposerSteerButton(
                                    accent = targetAccent,
                                    onSteer = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        (onSteer ?: onSend)()
                                    },
                                )
                            }

                            ComposerSendStopButton(
                                isStreaming = isStreaming,
                                canSend = canSend,
                                accent = targetAccent,
                                onSend = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSend()
                                },
                                onStop = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onStop()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showModeMenu) {
        ComposerModeSelectorDialog(
            currentMode = builderMode,
            onDismiss = { showModeMenu = false },
            onSelectMode = { mode ->
                showModeMenu = false
                onToggleBuilderMode(mode)
            },
        )
    }

    if (showAttachMenu) {
        ComposerAttachDialog(
            onDismiss = { showAttachMenu = false },
            onPickVisualMedia = {
                showAttachMenu = false
                onPickVisualMedia()
            },
            onPickDocuments = {
                showAttachMenu = false
                onPickDocuments()
            },
        )
    }

    // Alat Cepat & Model AI Floating Popover
    if (showQuickConfig) {
        QuickConfigPopoverDialog(
            modelId = modelId,
            draft = draft,
            isEnhancingPrompt = isEnhancingPrompt,
            settings = settings,
            onDismiss = { showQuickConfig = false },
            onOpenModelSelector = {
                showQuickConfig = false
                onOpenDialog(StudioDialog.ModelSelector)
            },
            onOpenTemplates = {
                showQuickConfig = false
                onOpenDialog(StudioDialog.Shortcuts)
            },
            onEnhancePrompt = {
                showQuickConfig = false
                onEnhancePrompt()
            },
            onUpdateSettings = onUpdateSettings,
            onSelectPersona = onSelectPersona,
        )
    }
}

