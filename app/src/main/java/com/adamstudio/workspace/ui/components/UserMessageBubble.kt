package com.adamstudio.workspace.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.theme.LocalStudioDensity
import kotlinx.coroutines.delay

@Composable
internal fun UserMessageBubble(
    message: ChatMessage,
    isHighlighted: Boolean = false,
    onEdit: (String) -> Unit,
    onOpenArtifact: (ArtifactItem) -> Unit,
    onPreviewImage: (Attachment) -> Unit,
    onPreviewPdf: (Attachment) -> Unit,
    onPreviewMedia: (Attachment, Boolean) -> Unit,
) {
    val colors = LocalStudioColors.current
    val density = LocalStudioDensity.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var editing by remember { mutableStateOf(false) }
    var editDraft by remember(message.id, message.content) { mutableStateOf(message.content) }
    var copied by remember { mutableStateOf(false) }
    val highlightBorderColor by animateColorAsState(
        targetValue = if (isHighlighted) colors.primary else colors.border.copy(alpha = if (colors.isDark) 0.48f else 0.58f),
        animationSpec = tween(250),
        label = "user_highlight_border",
    )

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val attachments = message.attachments.orEmpty()
    val imageAttachments = remember(attachments) {
        attachments.filter { it.kind == "image" && (!it.data.isNullOrBlank() || !it.previewUri.isNullOrBlank()) }
    }
    val nonImageAttachments = remember(attachments) {
        attachments.filterNot { it.kind == "image" && (!it.data.isNullOrBlank() || !it.previewUri.isNullOrBlank()) }
    }

    // Sculpted editorial user bubble with specular top rim and zero excess gap above action strip
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        val bubbleShape = RoundedCornerShape(
            topStart = 20.dp,
            topEnd = 20.dp,
            bottomEnd = 5.dp,
            bottomStart = 20.dp,
        )
        val bubbleStart = remember(colors.userBubbleStart, colors.primary, colors.isDark) {
            if (colors.isDark) lerp(colors.userBubbleStart, colors.primary, 0.07f) else colors.userBubbleStart
        }
        val rimHighlightColor = if (isHighlighted) {
            colors.primary
        } else {
            colors.primary.copy(alpha = if (colors.isDark) 0.38f else 0.42f)
        }
        val bubbleBottomBorder = if (isHighlighted) {
            colors.primary
        } else if (colors.isDark) {
            highlightBorderColor
        } else {
            colors.primary.copy(alpha = 0.24f)
        }
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.CenterEnd,
        ) {
            val maxBubbleWidth = minOf(maxWidth * 0.84f, 520.dp).coerceAtLeast(160.dp)
            Surface(
                shape = bubbleShape,
                color = bubbleStart,
                shadowElevation = 0.dp,
                border = BorderStroke(
                    width = if (isHighlighted) 1.6.dp else 1.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(rimHighlightColor, bubbleBottomBorder),
                    ),
                ),
                modifier = Modifier.widthIn(min = 44.dp, max = maxBubbleWidth),
            ) {
                Column(
                    modifier = Modifier
                        .background(
                            Brush.linearGradient(listOf(bubbleStart, colors.userBubbleEnd)),
                        )
                        .padding(
                            horizontal = density.bubblePaddingH,
                            vertical = (density.bubblePaddingV - 2.dp).coerceAtLeast(8.dp),
                        ),
                    verticalArrangement = Arrangement.spacedBy(density.compactPadding * 0.8f),
                ) {
                message.visualTarget?.let { vt ->
                    Row(
                        modifier = Modifier
                            .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                            .border(0.75.dp, colors.primary.copy(alpha = 0.30f), RoundedCornerShape(8.dp))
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

                // Proportional image preview: larger when single image, horizontal strip when multiple
                if (imageAttachments.isNotEmpty()) {
                    if (imageAttachments.size == 1) {
                        val att = imageAttachments.first()
                        Box(
                            modifier = Modifier
                                .widthIn(max = 260.dp)
                                .heightIn(min = 110.dp, max = 210.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .border(0.75.dp, colors.border.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                                .clickable { onPreviewImage(att) },
                        ) {
                            StudioCoilAttachmentImage(
                                attachment = att,
                                contentDescription = att.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            AttachmentImageTagBadge(att = att, modifier = Modifier.align(Alignment.BottomEnd))
                        }
                    } else {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            imageAttachments.forEach { att ->
                                Box(
                                    modifier = Modifier
                                        .size(86.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .border(0.75.dp, colors.border.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                                        .clickable { onPreviewImage(att) },
                                ) {
                                    StudioCoilAttachmentImage(
                                        attachment = att,
                                        contentDescription = att.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    AttachmentImageTagBadge(att = att, modifier = Modifier.align(Alignment.BottomEnd))
                                }
                            }
                        }
                    }
                }

                if (nonImageAttachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        nonImageAttachments.forEach { att ->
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
                                            else -> colors.secondary.copy(alpha = 0.8f)
                                        },
                                    )
                                    .then(
                                        when {
                                            canPreviewPdf -> Modifier.clickable { onPreviewPdf(att) }
                                            canPlayMedia -> Modifier.clickable { onPreviewMedia(att, isVideo) }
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
                                        text = "· Buka",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.amber,
                                    )
                                } else if (canPlayMedia) {
                                    Text(
                                        text = "· Putar",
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

                MarkdownRenderer(
                    markdown = message.content,
                    messageId = message.id,
                    onOpenArtifact = onOpenArtifact,
                    fillMaxWidth = false,
                )
            }
        }
        }

        // Subtle, borderless inline action strip (no heavy floating card box per user turn)
        Row(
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
private fun AttachmentImageTagBadge(
    att: Attachment,
    modifier: Modifier = Modifier,
) {
    if (!att.mimeType.equals("image/webp", ignoreCase = true) && att.size <= 0L) return
    val tagText = buildString {
        if (att.mimeType.equals("image/webp", ignoreCase = true)) append("WEBP")
        if (att.size > 0L) {
            if (isNotEmpty()) append(" · ")
            append(StudioFormatUtils.formatBytes(att.size))
        }
    }
    Surface(
        shape = RoundedCornerShape(topStart = 7.dp),
        color = Color.Black.copy(alpha = 0.65f),
        modifier = modifier,
    ) {
        Text(
            text = tagText,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 8.5.sp,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
