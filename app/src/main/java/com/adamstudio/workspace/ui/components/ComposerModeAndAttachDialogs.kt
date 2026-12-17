package com.adamstudio.workspace.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun ComposerModeSelectorDialog(
    currentMode: BuilderMode,
    onDismiss: () -> Unit,
    onSelectMode: (BuilderMode) -> Unit,
) {
    val colors = LocalStudioColors.current
    val accent = when (currentMode) {
        BuilderMode.EMERGENT -> colors.emerald
        BuilderMode.REANIMATE -> colors.violet
        BuilderMode.CHAT -> colors.primary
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

                            ComposerOptionCard(
                                icon = Icons.Filled.MovieCreation,
                                title = "Reanimate",
                                badge = "Remotion Video",
                                description = "Buat & edit video animasi TikTok, Reels, & kinetic motion berbasis Remotion TSX.",
                                accent = colors.violet,
                                selected = currentMode == BuilderMode.REANIMATE,
                                onClick = { onSelectMode(BuilderMode.REANIMATE) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ComposerAttachDialog(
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
