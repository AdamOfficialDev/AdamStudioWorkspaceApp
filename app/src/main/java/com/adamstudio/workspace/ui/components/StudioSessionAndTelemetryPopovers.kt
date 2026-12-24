package com.adamstudio.workspace.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ModelInfo
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.ContextTelemetry
import java.util.Locale

@Composable
internal fun ActiveSessionPopoverDialog(
    conversation: Conversation,
    currentModelInfo: ModelInfo,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onTogglePin: () -> Unit,
    onOpenContextManager: () -> Unit,
    onExportMarkdown: () -> Unit,
    onExportJson: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val isEmergent = conversation.builderMode == BuilderMode.EMERGENT
    val isReanimate = conversation.builderMode == BuilderMode.REANIMATE
    val isHarnessBuilder = conversation.builderMode == BuilderMode.HARNESS_BUILDER
    val accent = when {
        conversation.pinned -> colors.amber
        isEmergent -> colors.emerald
        isReanimate -> colors.violet
        isHarnessBuilder -> colors.amber
        else -> colors.primary
    }
    val totalPrompt = remember(conversation.messages) {
        conversation.messages.sumOf { it.usage?.promptTokenCount ?: 0 }
    }
    val totalOut = remember(conversation.messages) {
        conversation.messages.sumOf { it.usage?.candidatesTokenCount ?: 0 }
    }
    val totalCached = remember(conversation.messages) {
        conversation.messages.sumOf { it.usage?.cachedContentTokenCount ?: 0 }
    }
    val totalCost = remember(conversation.messages, conversation.model) {
        conversation.messages.sumOf {
            ModelCatalog.estimateCostNumber(it.model ?: conversation.model, it.usage)
        }
    }
    val filesCount = conversation.workspace?.files?.size ?: 0

    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        animProgress.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val p = animProgress.value
    val popScale = 0.94f + (0.06f * p)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.50f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .statusBarsPadding()
                .padding(top = 54.dp, start = 14.dp, end = 14.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.popover,
                border = BorderStroke(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(
                            accent.copy(alpha = 0.36f),
                            colors.border,
                            colors.border.copy(alpha = 0.6f),
                        ),
                    ),
                ),
                shadowElevation = 28.dp,
                modifier = Modifier
                    .widthIn(min = 290.dp, max = 400.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = popScale
                        scaleY = popScale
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
                                    colors = listOf(
                                        accent.copy(alpha = 0.14f),
                                        accent.copy(alpha = 0.04f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.3f, 0f),
                                    radius = size.width * 0.72f,
                                ),
                                radius = size.width * 0.72f,
                                center = Offset(size.width * 0.3f, 0f),
                            )
                        },
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        StudioGradientHairline(accent = accent, alpha = 0.85f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(15.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // Session Hero Info Row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(accent.copy(alpha = 0.22f), accent.copy(alpha = 0.08f)),
                                                ),
                                                RoundedCornerShape(12.dp),
                                            )
                                            .border(1.dp, accent.copy(alpha = 0.34f), RoundedCornerShape(12.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = when {
                                                conversation.pinned -> Icons.Filled.PushPin
                                                isEmergent -> Icons.Filled.RocketLaunch
                                                isReanimate -> Icons.Filled.MovieCreation
                                                isHarnessBuilder -> Icons.Filled.AccountTree
                                                else -> Icons.Filled.AutoAwesome
                                            },
                                            contentDescription = null,
                                            tint = accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            text = conversation.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.foreground,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = accent.copy(alpha = 0.14f),
                                                border = BorderStroke(1.dp, accent.copy(alpha = 0.32f)),
                                            ) {
                                                Text(
                                                    text = when {
                                                        isEmergent -> "EMERGENT E1"
                                                        isReanimate -> "REANIMATE"
                                                        isHarnessBuilder -> "HARNESS BUILDER"
                                                        else -> "AI CHAT"
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = accent,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp),
                                                )
                                            }
                                            Text(
                                                text = currentModelInfo.name,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.mutedForeground,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onDismiss,
                                    shape = CircleShape,
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                    pressedScale = 0.88f,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Filled.Close, "Tutup", tint = colors.mutedForeground, modifier = Modifier.size(15.dp))
                                    }
                                }
                            }

                            // Session Telemetry Bento Strip
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SessionStatTile(
                                    label = "Pesan",
                                    value = "${conversation.messages.size}",
                                    accent = colors.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                SessionStatTile(
                                    label = if (totalCached > 0) "Token (${StudioFormatUtils.formatCompactTokens(totalCached)}c)" else "Token",
                                    value = StudioFormatUtils.formatCompactTokens(totalPrompt + totalOut),
                                    accent = colors.violet,
                                    modifier = Modifier.weight(1f),
                                )
                                SessionStatTile(
                                    label = if (filesCount > 0) "File / Biaya" else "Est. Biaya",
                                    value = if (totalCost <= 0.0) {
                                        if (filesCount > 0) "${filesCount}f" else "$0.00"
                                    } else {
                                        "$${String.format(Locale.US, "%.4f", totalCost)}"
                                    },
                                    accent = colors.emerald,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

                            Text(
                                text = "KELOLA SESI",
                                style = MaterialTheme.typography.labelSmall,
                                letterSpacing = 0.9.sp,
                                color = colors.mutedForeground,
                            )

                            // Primary Quick Toggle Tiles: Sematkan & Ubah Judul
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val pinActive = conversation.pinned
                                StudioInteractiveSurface(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onTogglePin()
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (pinActive) colors.amber.copy(alpha = 0.14f) else colors.background.copy(alpha = 0.68f),
                                    borderColor = if (pinActive) colors.amber.copy(alpha = 0.55f) else colors.border,
                                    pressedScale = 0.96f,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .background(
                                                    (if (pinActive) colors.amber else colors.mutedForeground).copy(alpha = 0.14f),
                                                    RoundedCornerShape(9.dp),
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.PushPin,
                                                contentDescription = null,
                                                tint = if (pinActive) colors.amber else colors.foreground,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = if (pinActive) "Tersemat" else "Sematkan",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (pinActive) colors.amber else colors.foreground,
                                                maxLines = 1,
                                            )
                                            Text(
                                                text = if (pinActive) "Ketuk lepas pin" else "Prioritas atas",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = colors.mutedForeground,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }

                                StudioInteractiveSurface(
                                    onClick = onRename,
                                    shape = RoundedCornerShape(14.dp),
                                    color = colors.background.copy(alpha = 0.68f),
                                    borderColor = colors.border,
                                    pressedScale = 0.96f,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(9.dp)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Filled.Edit, null, tint = colors.primary, modifier = Modifier.size(15.dp))
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Ubah Judul",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.foreground,
                                                maxLines = 1,
                                            )
                                            Text(
                                                text = "Ganti nama",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = colors.mutedForeground,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }

                            // Context Manager shortcut row
                            StudioInteractiveSurface(
                                onClick = onOpenContextManager,
                                shape = RoundedCornerShape(14.dp),
                                color = colors.background.copy(alpha = 0.68f),
                                borderColor = colors.border,
                                pressedScale = 0.975f,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Icon(Icons.Filled.Memory, null, tint = colors.primary, modifier = Modifier.size(16.dp))
                                        Text(
                                            text = "Context Window & Ringkasan",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.foreground,
                                        )
                                    }
                                    Icon(Icons.Filled.ChevronRight, null, tint = colors.mutedForeground, modifier = Modifier.size(16.dp))
                                }
                            }

                            HorizontalDivider(color = colors.border.copy(alpha = 0.55f))

                            // Export Dual Strip
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                StudioSecondaryButton(
                                    text = "Export .md",
                                    icon = Icons.Filled.FileUpload,
                                    tint = colors.foreground,
                                    onClick = onExportMarkdown,
                                    modifier = Modifier.weight(1f),
                                )
                                StudioSecondaryButton(
                                    text = "Export .json",
                                    icon = Icons.Filled.Code,
                                    tint = colors.primary,
                                    borderColor = colors.primary.copy(alpha = 0.36f),
                                    onClick = onExportJson,
                                    modifier = Modifier.weight(1f),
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
private fun SessionStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val colors = LocalStudioColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.background.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = colors.mutedForeground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 12.5.sp,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ContextTelemetryPopoverDialog(
    telemetry: ContextTelemetry,
    onDismiss: () -> Unit,
    onOpenContextManager: () -> Unit,
) {
    val colors = LocalStudioColors.current
    val accent = when {
        telemetry.isOverFreeTier -> colors.amber
        telemetry.isCompacted -> colors.emerald
        else -> colors.primary
    }
    val fillFraction = (telemetry.usagePct / 100f).coerceIn(0.03f, 1f)
    val animatedFill by animateFloatAsState(
        targetValue = fillFraction,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "ctx_bar_fill",
    )

    val animProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        animProgress.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val p = animProgress.value
    val popScale = 0.94f + (0.06f * p)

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
                .statusBarsPadding()
                .padding(top = 54.dp, start = 16.dp, end = 12.dp),
            contentAlignment = Alignment.TopEnd,
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.popover,
                border = BorderStroke(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(accent.copy(alpha = 0.35f), colors.border),
                    ),
                ),
                shadowElevation = 26.dp,
                modifier = Modifier
                    .widthIn(min = 270.dp, max = 350.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = popScale
                        scaleY = popScale
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StudioGradientHairline(accent = accent, alpha = 0.8f)
                    Column(
                        modifier = Modifier.padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .background(accent.copy(alpha = 0.14f), RoundedCornerShape(9.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Filled.Memory, null, tint = accent, modifier = Modifier.size(16.dp))
                                }
                                Column {
                                    Text(
                                        text = "Context Telemetry",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.foreground,
                                    )
                                    Text(
                                        text = telemetry.modeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.mutedForeground,
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = accent.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, accent.copy(alpha = 0.36f)),
                            ) {
                                Text(
                                    text = "${telemetry.usagePct}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    color = accent,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(colors.background),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(animatedFill)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(50))
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(accent, lerp(accent, colors.violet, 0.28f)),
                                            ),
                                        ),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${StudioFormatUtils.formatCompactTokens(telemetry.tokenEstimate)} terpakai",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.foreground,
                                )
                                Text(
                                    text = "Limit ${StudioFormatUtils.formatCompactTokens(telemetry.contextLimit)} tok",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = colors.mutedForeground,
                                )
                            }
                        }

                        if (telemetry.isOverFreeTier) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.amber.copy(alpha = 0.11f),
                                border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.35f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Filled.Warning, null, tint = colors.amber, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = "Melebihi batas 250k TPM Free Tier. Aktifkan Smart Rolling atau ringkas konteks.",
                                        style = MaterialTheme.typography.labelSmall,
                                        lineHeight = 15.sp,
                                        color = colors.amber,
                                    )
                                }
                            }
                        }

                        StudioPrimaryButton(
                            text = "Buka Context Manager",
                            icon = Icons.Filled.Terminal,
                            accent = accent,
                            onClick = onOpenContextManager,
                        )
                    }
                }
            }
        }
    }
}
