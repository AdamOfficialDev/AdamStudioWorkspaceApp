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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.AccountTree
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
                .background(Color.Black.copy(alpha = 0.44f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val modeAccent = when (currentMode) {
                BuilderMode.EMERGENT -> colors.emerald
                BuilderMode.REANIMATE -> colors.violet
                BuilderMode.HARNESS_BUILDER -> colors.amber
                BuilderMode.CHAT -> colors.primary
            }
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.popover,
                border = BorderStroke(
                    width = 0.9.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (colors.isDark) 0.16f else 0.80f),
                            colors.border.copy(alpha = 0.65f),
                        ),
                    ),
                ),
                shadowElevation = 18.dp,
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = (1f - p) * 32f
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        modeAccent.copy(alpha = if (colors.isDark) 0.11f else 0.07f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.5f, 0f),
                                    radius = size.width * 0.85f,
                                ),
                                radius = size.width * 0.85f,
                                center = Offset(size.width * 0.5f, 0f),
                            )
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SheetDragHandle()
                    Text(
                        text = "PILIH MODE KERJA",
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.9.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(horizontal = 4.dp),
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

                    ComposerOptionCard(
                        icon = Icons.Filled.AccountTree,
                        title = "Harness Builder",
                        badge = "Agent Systems",
                        description = "Rancang, bangun & uji agent harness runnable + spek portabel AGENT_HARNESS.md.",
                        accent = colors.amber,
                        selected = currentMode == BuilderMode.HARNESS_BUILDER,
                        onClick = { onSelectMode(BuilderMode.HARNESS_BUILDER) },
                    )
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
                .background(Color.Black.copy(alpha = 0.44f * p.coerceIn(0f, 1f)))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.popover,
                border = BorderStroke(
                    width = 0.9.dp,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (colors.isDark) 0.16f else 0.80f),
                            colors.border.copy(alpha = 0.65f),
                        ),
                    ),
                ),
                shadowElevation = 18.dp,
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = (1f - p) * 32f
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        colors.primary.copy(alpha = if (colors.isDark) 0.10f else 0.06f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.5f, 0f),
                                    radius = size.width * 0.85f,
                                ),
                                radius = size.width * 0.85f,
                                center = Offset(size.width * 0.5f, 0f),
                            )
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SheetDragHandle()
                    Text(
                        text = "LAMPIRKAN FILE",
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.9.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    ComposerOptionCard(
                        icon = Icons.Filled.Image,
                        title = "Gambar / Video",
                        badge = "WebP Otomatis",
                        description = "Pemilih foto tanpa izin khusus • gambar dikompresi ke WebP ringan.",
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

@Composable
internal fun SheetDragHandle() {
    val colors = LocalStudioColors.current
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(36.dp)
                .height(4.dp)
                .background(colors.mutedForeground.copy(alpha = 0.28f), CircleShape),
        )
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
        shape = RoundedCornerShape(16.dp),
        color = if (selected) accent.copy(alpha = 0.11f) else colors.background.copy(alpha = 0.56f),
        borderColor = if (selected) accent.copy(alpha = 0.48f) else colors.border.copy(alpha = 0.55f),
        borderWidth = if (selected) 1.2.dp else 1.dp,
        pressedScale = 0.98f,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = accent.copy(alpha = if (selected) 0.18f else 0.12f),
                border = BorderStroke(0.75.dp, accent.copy(alpha = if (selected) 0.42f else 0.25f)),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = accent, modifier = Modifier.size(19.dp))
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
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) accent else colors.foreground,
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = accent.copy(alpha = 0.12f),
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
