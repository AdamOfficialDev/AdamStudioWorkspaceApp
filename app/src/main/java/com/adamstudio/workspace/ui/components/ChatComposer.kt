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
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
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
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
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
    val targetAccent = if (builderMode == BuilderMode.EMERGENT) colors.emerald else colors.primary
    val borderColor by animateColorAsState(
        targetValue = when {
            isRecordingAudio -> colors.destructive.copy(alpha = 0.75f)
            isFocused -> targetAccent.copy(alpha = 0.65f)
            builderMode == BuilderMode.EMERGENT -> colors.emerald.copy(alpha = 0.42f)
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
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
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
                    visible = isFocused || builderMode == BuilderMode.EMERGENT,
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
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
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
                                    text = if (builderMode == BuilderMode.EMERGENT) {
                                        "Jelaskan aplikasi yang ingin dibangun Emergent E1…"
                                    } else {
                                        "Tanya $modelId…"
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
                                color = if (builderMode == BuilderMode.EMERGENT) {
                                    colors.emerald.copy(alpha = 0.14f)
                                } else {
                                    colors.secondary.copy(alpha = 0.85f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (builderMode == BuilderMode.EMERGENT) {
                                        colors.emerald.copy(alpha = 0.55f)
                                    } else {
                                        colors.border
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
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (mode == BuilderMode.EMERGENT) {
                                                    Icons.Filled.RocketLaunch
                                                } else {
                                                    Icons.Filled.ChatBubbleOutline
                                                },
                                                contentDescription = "Switch mode",
                                                tint = if (mode == BuilderMode.EMERGENT) colors.emerald else colors.foreground,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Text(
                                                text = if (mode == BuilderMode.EMERGENT) "E1" else "Chat",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (mode == BuilderMode.EMERGENT) colors.emerald else colors.foreground,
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

@Composable
private fun ComposerIconPill(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    tint: Color,
    enabled: Boolean = true,
    activeColor: Color? = null,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = LocalStudioColors.current
    val highlight = activeColor ?: colors.primary
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.88f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "pill_scale",
    )
    val bg by animateColorAsState(
        targetValue = if (active) highlight.copy(alpha = 0.14f) else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pill_bg",
    )
    val border by animateColorAsState(
        targetValue = if (active) highlight.copy(alpha = 0.72f) else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pill_border",
    )

    Surface(
        shape = RoundedCornerShape(11.dp),
        color = bg,
        border = BorderStroke(1.2.dp, border),
        modifier = Modifier
            .scale(scale)
            .size(36.dp)
            .clip(RoundedCornerShape(11.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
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
private fun RecordingWaveformBars(tint: Color) {
    val inf = rememberInfiniteTransition(label = "rec_wave")
    val b1 by inf.animateFloat(0.3f, 1f, infiniteRepeatable(tween(340, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "w1")
    val b2 by inf.animateFloat(0.95f, 0.25f, infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "w2")
    val b3 by inf.animateFloat(0.4f, 0.9f, infiniteRepeatable(tween(290, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "w3")
    val b4 by inf.animateFloat(0.85f, 0.35f, infiniteRepeatable(tween(380, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "w4")

    Row(
        modifier = Modifier.height(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
    ) {
        listOf(b1, b2, b3, b4).forEach { frac ->
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height((14 * frac).dp)
                    .background(tint, CircleShape),
            )
        }
    }
}

@Composable
private fun QuickConfigPopoverDialog(
    modelId: String,
    draft: String,
    isEnhancingPrompt: Boolean,
    settings: AppSettings,
    onDismiss: () -> Unit,
    onOpenModelSelector: () -> Unit,
    onOpenTemplates: () -> Unit,
    onEnhancePrompt: () -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onSelectPersona: (String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val modelInfo = remember(modelId) { ModelCatalog.getModelInfo(modelId) }
    val thinkingCaps = remember(modelId) { ModelCatalog.getModelThinkingCapabilities(modelId) }
    val validThinking = remember(modelId, settings.thinkingLevel) {
        ModelCatalog.resolveValidThinkingLevel(modelId, settings.thinkingLevel)
    }
    val thinkingSwitchOn = thinkingCaps.supported && settings.includeThoughts && validThinking != ThinkingLevel.OFF
    val activePreset = remember(settings.activePersonaId) {
        PersonaCatalog.PRESETS.firstOrNull { it.id == settings.activePersonaId } ?: PersonaCatalog.PRESETS.first()
    }

    val enterAnim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enterAnim.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val p = enterAnim.value

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.52f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 14.dp, vertical = 68.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.popover,
                border = BorderStroke(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(colors.primary.copy(alpha = 0.36f), colors.border),
                    ),
                ),
                shadowElevation = 28.dp,
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val s = 0.94f + (0.06f * p)
                        scaleX = s
                        scaleY = s
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(colors.primary.copy(alpha = 0.13f), Color.Transparent),
                                    center = Offset(size.width * 0.5f, 0f),
                                    radius = size.width * 0.72f,
                                ),
                                radius = size.width * 0.72f,
                                center = Offset(size.width * 0.5f, 0f),
                            )
                        },
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StudioGradientHairline(accent = colors.primary, alpha = 0.85f)

                        // Header Bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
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
                                        .size(30.dp)
                                        .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(9.dp))
                                        .border(1.dp, colors.primary.copy(alpha = 0.30f), RoundedCornerShape(9.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Filled.Tune, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                }
                                Column {
                                    Text(
                                        text = "Quick Studio",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.foreground,
                                    )
                                    val statusSummary = buildList {
                                        if (settings.enableGoogleSearch) add("Web")
                                        if (settings.enableUrlContext) add("URL")
                                        if (thinkingSwitchOn) add(ModelCatalog.THINKING_LEVEL_META[validThinking]?.label ?: "Think")
                                        if (settings.demoMode) add("Demo")
                                    }.ifEmpty { listOf("Standard") }.joinToString(" • ")
                                    Text(
                                        text = statusSummary,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.5.sp,
                                        color = colors.mutedForeground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            StudioInteractiveSurface(
                                onClick = onDismiss,
                                shape = CircleShape,
                                color = colors.secondary.copy(alpha = 0.85f),
                                borderColor = colors.border,
                                pressedScale = 0.9f,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Tutup Quick Studio",
                                        tint = colors.mutedForeground,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

                        val scrollState = rememberScrollState()
                        Column(
                            modifier = Modifier
                                .heightIn(max = 560.dp)
                                .studioVerticalScrollbar(
                                    scrollState = scrollState,
                                    thumbColor = colors.primary.copy(alpha = 0.65f),
                                    width = 2.5.dp,
                                    alwaysVisibleWhenScrollable = false,
                                )
                                .verticalScroll(scrollState)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            // 1. Model AI Selector Card
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "MODEL AI",
                                    style = MaterialTheme.typography.labelSmall,
                                    letterSpacing = 0.85.sp,
                                    color = colors.mutedForeground,
                                )
                                StudioInteractiveSurface(
                                    onClick = onOpenModelSelector,
                                    shape = RoundedCornerShape(15.dp),
                                    color = colors.background.copy(alpha = 0.72f),
                                    borderColor = colors.primary.copy(alpha = 0.28f),
                                    pressedScale = 0.975f,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("quick_config_model_button"),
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
                                                .size(34.dp)
                                                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                                                .border(1.dp, colors.primary.copy(alpha = 0.28f), RoundedCornerShape(10.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Filled.AutoAwesome, null, tint = colors.primary, modifier = Modifier.size(17.dp))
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
                                                    text = modelInfo.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colors.foreground,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (modelInfo.isNew) {
                                                    Surface(
                                                        shape = RoundedCornerShape(50),
                                                        color = colors.emerald.copy(alpha = 0.16f),
                                                        border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.35f)),
                                                    ) {
                                                        Text(
                                                            text = "NEW",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = colors.emerald,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                                                        )
                                                    }
                                                }
                                            }
                                            Text(
                                                text = "${modelInfo.contextLabel} • Ketuk untuk ganti",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.5.sp,
                                                color = colors.mutedForeground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Icon(Icons.Filled.ChevronRight, null, tint = colors.mutedForeground, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }

                            // 2. Alat Cepat: Grounding Toggles vs Prompt Actions
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(
                                    text = "ALAT CEPAT",
                                    style = MaterialTheme.typography.labelSmall,
                                    letterSpacing = 0.85.sp,
                                    color = colors.mutedForeground,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    QuickGroundingToggleCard(
                                        icon = Icons.Filled.Public,
                                        label = "Search Web",
                                        active = settings.enableGoogleSearch,
                                        onClick = {
                                            onUpdateSettings(settings.copy(enableGoogleSearch = !settings.enableGoogleSearch))
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    QuickGroundingToggleCard(
                                        icon = Icons.Filled.Link,
                                        label = "URL Context",
                                        active = settings.enableUrlContext,
                                        onClick = {
                                            onUpdateSettings(settings.copy(enableUrlContext = !settings.enableUrlContext))
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    QuickActionPillButton(
                                        icon = Icons.Filled.Edit,
                                        label = "Templates",
                                        hint = "Slash",
                                        enabled = true,
                                        accent = colors.foreground,
                                        onClick = onOpenTemplates,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val canEnhance = draft.trim().length >= 3 && !isEnhancingPrompt
                                    QuickActionPillButton(
                                        icon = Icons.Filled.AutoFixHigh,
                                        label = if (isEnhancingPrompt) "Enhancing…" else "Enhance",
                                        hint = if (canEnhance) "AI" else "≥3 huruf",
                                        enabled = canEnhance,
                                        accent = colors.primary,
                                        onClick = onEnhancePrompt,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            // 3. Quick Persona: Balanced Horizontal Pill Strip + Active Tagline
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "PERSONA AI",
                                        style = MaterialTheme.typography.labelSmall,
                                        letterSpacing = 0.85.sp,
                                        color = colors.mutedForeground,
                                    )
                                    Text(
                                        text = activePreset.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primary,
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    PersonaCatalog.PRESETS.forEach { preset ->
                                        val selected = settings.activePersonaId == preset.id
                                        val bg by animateColorAsState(
                                            targetValue = if (selected) colors.primary.copy(alpha = 0.16f) else colors.background.copy(alpha = 0.7f),
                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                            label = "persona_bg",
                                        )
                                        val border by animateColorAsState(
                                            targetValue = if (selected) colors.primary else colors.border,
                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                            label = "persona_border",
                                        )
                                        StudioInteractiveSurface(
                                            onClick = { onSelectPersona(preset.id) },
                                            shape = RoundedCornerShape(50),
                                            color = bg,
                                            borderColor = border,
                                            borderWidth = if (selected) 1.3.dp else 1.dp,
                                            pressedScale = 0.95f,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                if (selected) {
                                                    Icon(Icons.Filled.Check, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                                                }
                                                Text(
                                                    text = preset.name,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                    color = if (selected) colors.primary else colors.foreground,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(11.dp),
                                    color = colors.primary.copy(alpha = 0.08f),
                                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.18f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = activePreset.tagline,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        color = colors.mutedForeground,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    )
                                }
                            }

                            // 4. Unified Thinking Mode Card + Segmented Intensity Bar
                            if (thinkingCaps.supported) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = colors.background.copy(alpha = 0.72f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (thinkingSwitchOn) colors.primary.copy(alpha = 0.45f) else colors.border,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(32.dp)
                                                    .background(
                                                        if (thinkingSwitchOn) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                                                        RoundedCornerShape(9.dp),
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Psychology,
                                                    contentDescription = null,
                                                    tint = if (thinkingSwitchOn) colors.primary else colors.mutedForeground,
                                                    modifier = Modifier.size(17.dp),
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text(
                                                        text = "Thinking Mode",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = colors.foreground,
                                                    )
                                                    if (!thinkingCaps.canDisable) {
                                                        Surface(
                                                            shape = RoundedCornerShape(50),
                                                            color = colors.primary.copy(alpha = 0.14f),
                                                        ) {
                                                            Text(
                                                                text = "Wajib",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontSize = 9.sp,
                                                                color = colors.primary,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                            )
                                                        }
                                                    }
                                                }
                                                Text(
                                                    text = if (thinkingSwitchOn) {
                                                        ModelCatalog.THINKING_LEVEL_META[validThinking]?.shortDesc ?: "Penalaran mendalam aktif"
                                                    } else {
                                                        "Respon langsung cepat tanpa jejak thoughts"
                                                    },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontSize = 11.sp,
                                                    color = colors.mutedForeground,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            CompactCapsuleSwitch(
                                                checked = thinkingSwitchOn,
                                                accent = colors.primary,
                                                onCheckedChange = { checked ->
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    val targetLevel = if (checked) {
                                                        if (validThinking == ThinkingLevel.OFF) thinkingCaps.defaultLevel else validThinking
                                                    } else {
                                                        if (thinkingCaps.canDisable) ThinkingLevel.OFF else thinkingCaps.supportedLevels.first()
                                                    }
                                                    onUpdateSettings(
                                                        settings.copy(
                                                            includeThoughts = checked,
                                                            thinkingLevel = targetLevel,
                                                        ),
                                                    )
                                                },
                                            )
                                        }

                                        val displayLevels = thinkingCaps.supportedLevels.filter { it != ThinkingLevel.OFF }
                                        AnimatedVisibility(
                                            visible = displayLevels.isNotEmpty() && (thinkingSwitchOn || !thinkingCaps.canDisable),
                                            enter = fadeIn(tween(150)) + expandVertically(),
                                            exit = fadeOut(tween(110)) + shrinkVertically(),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(11.dp),
                                                color = colors.secondary.copy(alpha = 0.65f),
                                                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.7f)),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(3.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                ) {
                                                    displayLevels.forEach { lvl ->
                                                        val sel = validThinking == lvl && settings.includeThoughts
                                                        val metaLabel = ModelCatalog.THINKING_LEVEL_META[lvl]?.label ?: lvl.id
                                                        val segBg by animateColorAsState(
                                                            targetValue = if (sel) colors.primary.copy(alpha = 0.22f) else Color.Transparent,
                                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                            label = "think_seg_bg",
                                                        )
                                                        val segBorder by animateColorAsState(
                                                            targetValue = if (sel) colors.primary.copy(alpha = 0.65f) else Color.Transparent,
                                                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                                            label = "think_seg_border",
                                                        )
                                                        Surface(
                                                            shape = RoundedCornerShape(9.dp),
                                                            color = segBg,
                                                            border = if (sel) BorderStroke(1.dp, segBorder) else null,
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .clip(RoundedCornerShape(9.dp))
                                                                .clickable {
                                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                    onUpdateSettings(
                                                                        settings.copy(
                                                                            thinkingLevel = lvl,
                                                                            includeThoughts = true,
                                                                        ),
                                                                    )
                                                                },
                                                        ) {
                                                            Box(
                                                                modifier = Modifier.padding(vertical = 8.dp),
                                                                contentAlignment = Alignment.Center,
                                                            ) {
                                                                Text(
                                                                    text = metaLabel,
                                                                    style = MaterialTheme.typography.labelMedium,
                                                                    fontSize = 11.5.sp,
                                                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                                                    color = if (sel) colors.primary else colors.mutedForeground,
                                                                    maxLines = 1,
                                                                    softWrap = false,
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

                            // 5. Demo SSE Mode Toggle Card
                            Surface(
                                shape = RoundedCornerShape(15.dp),
                                color = colors.background.copy(alpha = 0.72f),
                                border = BorderStroke(
                                    1.dp,
                                    if (settings.demoMode) colors.amber.copy(alpha = 0.5f) else colors.border,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(15.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onUpdateSettings(settings.copy(demoMode = !settings.demoMode))
                                    },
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
                                            .background(
                                                if (settings.demoMode) colors.amber.copy(alpha = 0.16f) else colors.secondary,
                                                RoundedCornerShape(9.dp),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Bolt,
                                            contentDescription = null,
                                            tint = if (settings.demoMode) colors.amber else colors.mutedForeground,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Demo SSE Mode",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.foreground,
                                        )
                                        Text(
                                            text = "Simulasi streaming lokal tanpa kuota API",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontSize = 11.sp,
                                            color = colors.mutedForeground,
                                        )
                                    }
                                    CompactCapsuleSwitch(
                                        checked = settings.demoMode,
                                        accent = colors.amber,
                                        onCheckedChange = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onUpdateSettings(settings.copy(demoMode = it))
                                        },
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
private fun ComposerSendStopButton(
    isStreaming: Boolean,
    canSend: Boolean,
    accent: Color,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val buttonWidth by animateDpAsState(
        targetValue = if (isStreaming) 84.dp else 40.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "send_stop_width",
    )
    val scale by animateFloatAsState(
        targetValue = when {
            pressed && (isStreaming || canSend) -> 0.91f
            canSend || isStreaming -> 1f
            else -> 0.96f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "send_stop_scale",
    )
    val arrowLift by animateFloatAsState(
        targetValue = if (pressed && canSend && !isStreaming) -3f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "send_arrow_lift",
    )

    val inf = rememberInfiniteTransition(label = "stop_halo")
    val spinDeg by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "stop_ring_spin",
    )
    val pulseBorder by inf.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.90f,
        animationSpec = infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "stop_border_pulse",
    )

    val shape = RoundedCornerShape(50)
    val gradientEnd = remember(accent, colors.violet) { lerp(accent, colors.violet, 0.28f) }

    val backgroundBrush = when {
        isStreaming -> Brush.horizontalGradient(
            listOf(
                lerp(colors.card, colors.destructive, 0.28f),
                lerp(colors.card, colors.destructive, 0.16f),
            ),
        )
        canSend -> Brush.linearGradient(listOf(accent, gradientEnd))
        else -> Brush.horizontalGradient(
            listOf(
                colors.background.copy(alpha = 0.72f),
                colors.secondary.copy(alpha = 0.65f),
            ),
        )
    }

    val borderStroke = when {
        isStreaming -> BorderStroke(1.2.dp, colors.destructive.copy(alpha = pulseBorder))
        canSend -> BorderStroke(1.dp, Color.White.copy(alpha = 0.24f))
        else -> BorderStroke(1.dp, colors.border.copy(alpha = 0.85f))
    }

    Box(
        modifier = Modifier
            .scale(scale)
            .width(buttonWidth)
            .height(38.dp)
            .clip(shape)
            .background(backgroundBrush, shape)
            .border(borderStroke, shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = isStreaming || canSend,
            ) {
                if (isStreaming) onStop() else onSend()
            }
            .testTag(if (isStreaming) "stop_stream_button" else "send_message_button"),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = isStreaming,
            transitionSpec = {
                (fadeIn(tween(150)) + scaleIn(initialScale = 0.82f))
                    .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.82f))
            },
            label = "send_stop_content",
        ) { streaming ->
            if (streaming) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier.size(20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawArc(
                                color = colors.destructive.copy(alpha = 0.28f),
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
                            )
                            drawArc(
                                color = colors.destructive,
                                startAngle = spinDeg,
                                sweepAngle = 110f,
                                useCenter = false,
                                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(Color.White, RoundedCornerShape(2.dp)),
                        )
                    }
                    Text(
                        text = "Stop",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            } else {
                Icon(
                    imageVector = Icons.Filled.ArrowUpward,
                    contentDescription = stringResource(R.string.action_send),
                    tint = if (canSend) colors.primaryForeground else colors.mutedForeground.copy(alpha = 0.65f),
                    modifier = Modifier
                        .size(19.dp)
                        .graphicsLayer { translationY = arrowLift },
                )
            }
        }
    }
}

@Composable
private fun ComposerModeSelectorDialog(
    currentMode: BuilderMode,
    onDismiss: () -> Unit,
    onSelectMode: (BuilderMode) -> Unit,
) {
    val colors = LocalStudioColors.current
    val accent = if (currentMode == BuilderMode.EMERGENT) colors.emerald else colors.primary
    val enterAnim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enterAnim.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val p = enterAnim.value

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.48f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 14.dp, vertical = 74.dp),
            contentAlignment = Alignment.BottomStart,
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.popover,
                border = BorderStroke(
                    1.dp,
                    Brush.verticalGradient(listOf(accent.copy(alpha = 0.36f), colors.border)),
                ),
                shadowElevation = 26.dp,
                modifier = Modifier
                    .widthIn(max = 390.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val s = 0.94f + (0.06f * p)
                        scaleX = s
                        scaleY = s
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(accent.copy(alpha = 0.13f), Color.Transparent),
                                    center = Offset(size.width * 0.25f, 0f),
                                    radius = size.width * 0.7f,
                                ),
                                radius = size.width * 0.7f,
                                center = Offset(size.width * 0.25f, 0f),
                            )
                        },
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StudioGradientHairline(accent = accent, alpha = 0.8f)
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "PILIH MODE WORKSPACE",
                                style = MaterialTheme.typography.labelSmall,
                                letterSpacing = 0.9.sp,
                                color = colors.mutedForeground,
                            )

                            ComposerOptionCard(
                                icon = Icons.Filled.ChatBubbleOutline,
                                title = "AI Chat",
                                badge = "SSE & Canvas",
                                description = "Diskusi langsung, riset web, analisis file, dan pratinjau HTML Canvas.",
                                accent = colors.primary,
                                selected = currentMode == BuilderMode.CHAT,
                                onClick = { onSelectMode(BuilderMode.CHAT) },
                            )

                            ComposerOptionCard(
                                icon = Icons.Filled.RocketLaunch,
                                title = "Emergent E1",
                                badge = "Multi-File IDE",
                                description = "Agen arsitektur multi-file, timeline build, GitHub sync & Daytona Cloud VM.",
                                accent = colors.emerald,
                                selected = currentMode == BuilderMode.EMERGENT,
                                onClick = { onSelectMode(BuilderMode.EMERGENT) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerAttachDialog(
    onDismiss: () -> Unit,
    onPickVisualMedia: () -> Unit,
    onPickDocuments: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val enterAnim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enterAnim.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val p = enterAnim.value

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.48f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 14.dp, vertical = 74.dp),
            contentAlignment = Alignment.BottomStart,
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.popover,
                border = BorderStroke(
                    1.dp,
                    Brush.verticalGradient(listOf(colors.primary.copy(alpha = 0.35f), colors.border)),
                ),
                shadowElevation = 26.dp,
                modifier = Modifier
                    .widthIn(max = 380.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val s = 0.94f + (0.06f * p)
                        scaleX = s
                        scaleY = s
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StudioGradientHairline(accent = colors.primary, alpha = 0.8f)
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "LAMPIRKAN KONTEKS",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.9.sp,
                            color = colors.mutedForeground,
                        )
                        ComposerOptionCard(
                            icon = Icons.Filled.Image,
                            title = "Gambar / Video",
                            badge = "WebP Auto",
                            description = "Photo Picker zero-permission • gambar otomatis dikompresi ke WebP ringan.",
                            accent = colors.primary,
                            selected = false,
                            onClick = onPickVisualMedia,
                        )
                        ComposerOptionCard(
                            icon = Icons.Filled.Description,
                            title = "PDF, Audio & File Kode",
                            badge = "Dokumen",
                            description = "Lampirkan PDF, rekaman suara, JSON, Kotlin/TS, atau file konfigurasi.",
                            accent = colors.violet,
                            selected = false,
                            onClick = onPickDocuments,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerOptionCard(
    icon: ImageVector,
    title: String,
    badge: String,
    description: String,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalStudioColors.current
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(15.dp),
        color = if (selected) accent.copy(alpha = 0.13f) else colors.background.copy(alpha = 0.68f),
        borderColor = if (selected) accent.copy(alpha = 0.65f) else colors.border,
        borderWidth = if (selected) 1.4.dp else 1.dp,
        pressedScale = 0.97f,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(accent.copy(alpha = 0.15f), RoundedCornerShape(11.dp))
                    .border(1.dp, accent.copy(alpha = 0.30f), RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(19.dp))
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
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) accent else colors.foreground,
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = accent.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.32f)),
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.5.sp,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp),
                        )
                    }
                }
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 11.5.sp,
                    lineHeight = 15.5.sp,
                    color = colors.mutedForeground,
                )
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .background(accent, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(13.dp))
                }
            } else {
                Icon(Icons.Filled.ChevronRight, null, tint = colors.mutedForeground, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun QuickGroundingToggleCard(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val bg by animateColorAsState(
        targetValue = if (active) colors.primary.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.72f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "quick_ground_bg",
    )
    val border by animateColorAsState(
        targetValue = if (active) colors.primary.copy(alpha = 0.65f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "quick_ground_border",
    )
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = bg,
        borderColor = border,
        borderWidth = if (active) 1.3.dp else 1.dp,
        pressedScale = 0.96f,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (active) colors.primary else colors.mutedForeground,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) colors.foreground else colors.mutedForeground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = if (active) colors.primary.copy(alpha = 0.2f) else colors.secondary.copy(alpha = 0.9f),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (active) {
                        PulsingStatusDot(color = colors.primary, active = true, size = 5.dp)
                    }
                    Text(
                        text = if (active) "ON" else "OFF",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (active) colors.primary else colors.mutedForeground,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickActionPillButton(
    icon: ImageVector,
    label: String,
    hint: String,
    enabled: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    val activeAccent = if (accent == colors.foreground) colors.mutedForeground else accent
    StudioInteractiveSurface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(13.dp),
        color = if (enabled && accent != colors.foreground) accent.copy(alpha = 0.12f) else colors.background.copy(alpha = 0.72f),
        borderColor = if (enabled && accent != colors.foreground) accent.copy(alpha = 0.45f) else colors.border,
        pressedScale = 0.96f,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 9.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (enabled) accent else colors.mutedForeground.copy(alpha = 0.42f),
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) colors.foreground else colors.mutedForeground.copy(alpha = 0.45f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = hint,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                color = if (enabled) activeAccent else colors.mutedForeground.copy(alpha = 0.4f),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun CompactCapsuleSwitch(
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalStudioColors.current
    val trackColor by animateColorAsState(
        targetValue = if (checked) accent else colors.secondary,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "compact_switch_track",
    )
    val trackBorder by animateColorAsState(
        targetValue = if (checked) accent.copy(alpha = 0.8f) else colors.border,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "compact_switch_border",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 19.dp else 3.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "compact_switch_thumb",
    )
    Box(
        modifier = Modifier
            .width(40.dp)
            .height(23.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(1.dp, trackBorder, CircleShape)
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .padding(start = thumbOffset)
                .size(17.dp)
                .background(Color.White, CircleShape),
        )
    }
}
