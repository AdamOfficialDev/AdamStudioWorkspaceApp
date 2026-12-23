package com.adamstudio.workspace.ui.dialogs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.McpApprovalDecision
import com.adamstudio.workspace.data.model.McpPendingApproval
import com.adamstudio.workspace.data.model.formatMcpToolDisplayTitle
import com.adamstudio.workspace.data.model.isMcpMetaExecutionTool
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import org.json.JSONArray
import org.json.JSONObject

private data class ParsedArgEntry(
    val key: String,
    val displayValue: String,
    val isMultiline: Boolean = false,
)

private fun parseArgsForDisplay(argsJson: String): List<ParsedArgEntry> {
    val trimmed = argsJson.trim()
    if (trimmed.isEmpty() || trimmed == "{}") return emptyList()
    val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()
    val entries = mutableListOf<ParsedArgEntry>()
    val keys = obj.keys()
    while (keys.hasNext() && entries.size < 16) {
        val key = keys.next()
        val raw = obj.opt(key)
        val (valueStr, multiline) = when (raw) {
            null, JSONObject.NULL -> "-" to false
            is JSONObject -> runCatching { raw.toString(2) }.getOrDefault(raw.toString()) to true
            is JSONArray -> {
                val pretty = if (raw.length() <= 3 && raw.toString().length <= 64) {
                    raw.toString() to false
                } else {
                    runCatching { raw.toString(2) }.getOrDefault(raw.toString()) to true
                }
                pretty
            }
            else -> {
                val s = raw.toString()
                s to (s.contains('\n') || s.length > 72)
            }
        }
        entries.add(ParsedArgEntry(key = key, displayValue = valueStr.take(600), isMultiline = multiline))
    }
    return entries
}

@Composable
internal fun McpApprovalDialog(
    approval: McpPendingApproval,
    onDecision: (approvalId: String, decision: McpApprovalDecision) -> Unit,
) {
    val colors = LocalStudioColors.current
    val (serviceLabel, actionLabel) = remember(approval.toolName) {
        formatMcpToolDisplayTitle(approval.toolName)
    }
    val isMetaTool = remember(approval.toolName) {
        isMcpMetaExecutionTool(approval.toolName)
    }
    val parsedArgs = remember(approval.argsJson) {
        parseArgsForDisplay(approval.argsJson)
    }
    var showRawJson by remember(approval.id) {
        mutableStateOf(parsedArgs.isEmpty() && approval.argsJson.isNotBlank() && approval.argsJson.trim() != "{}")
    }

    val accent = if (isMetaTool) colors.amber else colors.emerald
    val glowColor = accent.copy(alpha = if (colors.isDark) 0.18f else 0.1f)

    StudioAnimatedDialogShell(
        onDismiss = { onDecision(approval.id, McpApprovalDecision.DENY) },
        maxWidth = 490.dp,
        maxHeight = 650.dp,
        accentColor = accent,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glowColor, Color.Transparent),
                            center = Offset(size.width * 0.18f, 24f),
                            radius = size.width * 0.72f,
                        ),
                        radius = size.width * 0.72f,
                        center = Offset(size.width * 0.18f, 24f),
                    )
                },
        ) {
            StudioGradientHairline(accent = accent, alpha = 0.9f, height = 2.dp)

            // Layered Hero Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    accent.copy(alpha = 0.24f),
                                    colors.primary.copy(alpha = 0.14f),
                                ),
                            ),
                            RoundedCornerShape(14.dp),
                        )
                        .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = colors.primary.copy(alpha = 0.14f),
                            border = BorderStroke(0.8.dp, colors.primary.copy(alpha = 0.32f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Hub,
                                    contentDescription = null,
                                    tint = colors.primary,
                                    modifier = Modifier.size(11.dp),
                                )
                                Text(
                                    text = approval.connectorName,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = accent.copy(alpha = 0.14f),
                        ) {
                            Text(
                                text = serviceLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }

                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.foreground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = approval.toolName,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.5.sp,
                        color = colors.mutedForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconButton(
                    onClick = { onDecision(approval.id, McpApprovalDecision.DENY) },
                    modifier = Modifier.testTag("mcp_approval_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Tolak dan tutup",
                        tint = colors.mutedForeground,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isMetaTool) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.amber.copy(alpha = if (colors.isDark) 0.12f else 0.09f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.36f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = colors.amber,
                            modifier = Modifier.size(17.dp).padding(top = 1.dp),
                        )
                        Text(
                            text = "Meta-tool gateway ini bisa menjalankan aksi baca maupun tulis (mis. Gmail, Sheets). Kalau kamu pilih Selalu Izinkan, aksi serupa berikutnya akan langsung jalan tanpa bertanya lagi.",
                            style = MaterialTheme.typography.bodySmall,
                            lineHeight = 17.sp,
                            color = colors.foreground.copy(alpha = 0.92f),
                        )
                    }
                }
            }

            // Parameter Section Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "DETAIL PERMINTAAN",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = colors.mutedForeground,
                )

                if (parsedArgs.isNotEmpty()) {
                    StudioInteractiveSurface(
                        onClick = { showRawJson = !showRawJson },
                        shape = RoundedCornerShape(8.dp),
                        color = colors.cardElevated,
                        borderColor = colors.border,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("mcp_approval_raw_toggle"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Code,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = if (showRawJson) "Ringkas" else "JSON",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.foreground,
                            )
                            Icon(
                                imageVector = if (showRawJson) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = null,
                                tint = colors.mutedForeground,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }

            if (parsedArgs.isEmpty() && !showRawJson) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.cardElevated,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Tidak ada parameter tambahan untuk aksi ini.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            } else {
                AnimatedVisibility(visible = !showRawJson && parsedArgs.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.background.copy(alpha = if (colors.isDark) 0.58f else 0.85f),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            parsedArgs.forEachIndexed { idx, entry ->
                                if (idx > 0) {
                                    HorizontalDivider(color = colors.border.copy(alpha = 0.5f))
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = colors.primary.copy(alpha = 0.12f),
                                    ) {
                                        Text(
                                            text = entry.key,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.primary,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                    Text(
                                        text = entry.displayValue,
                                        fontFamily = if (entry.isMultiline) JetBrainsMonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily,
                                        fontSize = if (entry.isMultiline) 10.5.sp else 12.5.sp,
                                        lineHeight = 17.sp,
                                        color = colors.foreground,
                                        maxLines = if (entry.isMultiline) 8 else 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = showRawJson) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp, max = 220.dp)
                            .background(colors.background.copy(alpha = if (colors.isDark) 0.78f else 0.94f), RoundedCornerShape(14.dp))
                            .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                    ) {
                        Text(
                            text = approval.argsJson.ifBlank { "{}" },
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            lineHeight = 16.sp,
                            color = colors.foreground,
                        )
                    }
                }
            }

            Text(
                text = "Kamu bisa mencabut izin otomatis kapan saja di halaman Connectors (MCP).",
                style = MaterialTheme.typography.labelSmall,
                color = colors.mutedForeground,
            )
        }

        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated.copy(alpha = 0.45f))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StudioPrimaryButton(
                text = "Izinkan Sekali",
                icon = Icons.Filled.Check,
                accent = colors.emerald,
                onClick = { onDecision(approval.id, McpApprovalDecision.ALLOW_ONCE) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("mcp_approval_allow_button"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioSecondaryButton(
                    text = "Tolak",
                    icon = Icons.Filled.Close,
                    onClick = { onDecision(approval.id, McpApprovalDecision.DENY) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("mcp_approval_deny_button"),
                )

                StudioInteractiveSurface(
                    onClick = { onDecision(approval.id, McpApprovalDecision.ALLOW_ALWAYS) },
                    shape = RoundedCornerShape(12.dp),
                    color = colors.primary.copy(alpha = 0.14f),
                    borderColor = colors.primary.copy(alpha = 0.45f),
                    pressedBorderColor = colors.primary.copy(alpha = 0.78f),
                    modifier = Modifier
                        .weight(1.35f)
                        .heightIn(min = 48.dp)
                        .testTag("mcp_approval_allow_always_button"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VerifiedUser,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Selalu Izinkan",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
        }
    }
}
