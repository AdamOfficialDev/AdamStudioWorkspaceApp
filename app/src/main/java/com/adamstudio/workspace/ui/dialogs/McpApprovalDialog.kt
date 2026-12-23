package com.adamstudio.workspace.ui.dialogs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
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
import androidx.compose.ui.platform.LocalContext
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
                if (raw.length() <= 3 && raw.toString().length <= 64) {
                    raw.toString() to false
                } else {
                    runCatching { raw.toString(2) }.getOrDefault(raw.toString()) to true
                }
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
    val context = LocalContext.current
    val (serviceLabel, actionLabel) = remember(approval.toolName) {
        formatMcpToolDisplayTitle(approval.toolName)
    }
    val isMetaTool = remember(approval.toolName) {
        isMcpMetaExecutionTool(approval.toolName)
    }
    val parsedArgs = remember(approval.argsJson) {
        parseArgsForDisplay(approval.argsJson)
    }
    val prettyRawJson = remember(approval.argsJson) {
        val trimmed = approval.argsJson.trim()
        if (trimmed.isBlank()) {
            "{}"
        } else {
            runCatching { JSONObject(trimmed).toString(2) }
                .recoverCatching { JSONArray(trimmed).toString(2) }
                .getOrDefault(trimmed)
        }
    }
    var showRawJson by remember(approval.id) {
        mutableStateOf(parsedArgs.isEmpty() && approval.argsJson.isNotBlank() && approval.argsJson.trim() != "{}")
    }
    var copiedRaw by remember(approval.id) { mutableStateOf(false) }

    val accent = if (isMetaTool) colors.amber else colors.emerald
    val glowColor = accent.copy(alpha = if (colors.isDark) 0.2f else 0.11f)

    StudioAnimatedDialogShell(
        onDismiss = { onDecision(approval.id, McpApprovalDecision.DENY) },
        maxWidth = 500.dp,
        maxHeight = 690.dp,
        accentColor = accent,
    ) {
        // Layered Hero Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glowColor, Color.Transparent),
                            center = Offset(size.width * 0.16f, 28f),
                            radius = size.width * 0.78f,
                        ),
                        radius = size.width * 0.78f,
                        center = Offset(size.width * 0.16f, 28f),
                    )
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 14.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(accent.copy(alpha = 0.25f), colors.primary.copy(alpha = 0.14f)),
                            ),
                            RoundedCornerShape(15.dp),
                        )
                        .border(1.dp, accent.copy(alpha = 0.48f), RoundedCornerShape(15.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isMetaTool) Icons.Filled.WarningAmber else Icons.Filled.Security,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(24.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = colors.primary.copy(alpha = 0.14f),
                            border = BorderStroke(0.8.dp, colors.primary.copy(alpha = 0.34f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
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
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = accent.copy(alpha = 0.15f),
                                border = BorderStroke(0.8.dp, accent.copy(alpha = 0.34f)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = serviceLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = accent,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Surface(
                                shape = CircleShape,
                                color = (if (isMetaTool) colors.amber else colors.mutedForeground).copy(alpha = 0.13f),
                                modifier = Modifier.weight(1f),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (isMetaTool) "Akses Luas" else "Perlu Izin",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isMetaTool) colors.amber else colors.mutedForeground,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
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
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(colors.secondary, CircleShape)
                            .border(1.dp, colors.border, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Tolak dan tutup",
                            tint = colors.mutedForeground,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

        // Scrollable Body
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isMetaTool) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.amber.copy(alpha = if (colors.isDark) 0.13f else 0.09f),
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.42f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .background(colors.amber.copy(alpha = 0.18f), RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.WarningAmber,
                                contentDescription = null,
                                tint = colors.amber,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                        Text(
                            text = "Meta-tool gateway ini bisa menjalankan aksi baca maupun tulis (mis. Gmail, Sheets). Kalau kamu pilih Selalu Izinkan, aksi serupa berikutnya akan langsung jalan tanpa bertanya lagi.",
                            style = MaterialTheme.typography.bodySmall,
                            lineHeight = 17.sp,
                            color = colors.foreground.copy(alpha = 0.94f),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Parameters Section Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "DETAIL PERMINTAAN",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = colors.mutedForeground,
                    )
                    if (parsedArgs.isNotEmpty()) {
                        Surface(
                            shape = CircleShape,
                            color = colors.secondary,
                        ) {
                            Text(
                                text = parsedArgs.size.toString(),
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.foreground,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                }

                if (parsedArgs.isNotEmpty()) {
                    StudioInteractiveSurface(
                        onClick = { showRawJson = !showRawJson },
                        shape = RoundedCornerShape(9.dp),
                        color = if (showRawJson) colors.primary.copy(alpha = 0.14f) else colors.cardElevated,
                        borderColor = if (showRawJson) colors.primary.copy(alpha = 0.48f) else colors.border,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("mcp_approval_raw_toggle"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Code,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = if (showRawJson) "Ringkas" else "JSON",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (showRawJson) colors.primary else colors.foreground,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Icon(
                                imageVector = if (showRawJson) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = null,
                                tint = if (showRawJson) colors.primary else colors.mutedForeground,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }

            if (parsedArgs.isEmpty() && !showRawJson) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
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
                AnimatedVisibility(
                    visible = !showRawJson && parsedArgs.isNotEmpty(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Surface(
                        shape = RoundedCornerShape(15.dp),
                        color = colors.background.copy(alpha = if (colors.isDark) 0.62f else 0.9f),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            parsedArgs.forEachIndexed { idx, entry ->
                                if (idx > 0) {
                                    HorizontalDivider(color = colors.border.copy(alpha = 0.48f))
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 13.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = colors.primary.copy(alpha = 0.13f),
                                        border = BorderStroke(0.6.dp, colors.primary.copy(alpha = 0.25f)),
                                    ) {
                                        Text(
                                            text = entry.key,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.primary,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                    Text(
                                        text = entry.displayValue,
                                        fontFamily = if (entry.isMultiline) JetBrainsMonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily,
                                        fontSize = if (entry.isMultiline) 10.5.sp else 12.5.sp,
                                        lineHeight = 17.5.sp,
                                        color = colors.foreground,
                                        maxLines = if (entry.isMultiline) 10 else 5,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showRawJson,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Surface(
                        shape = RoundedCornerShape(15.dp),
                        color = colors.background.copy(alpha = if (colors.isDark) 0.82f else 0.96f),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.cardElevated.copy(alpha = 0.6f))
                                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "payload.json",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.mutedForeground,
                                )
                                IconButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("MCP Payload", prettyRawJson))
                                        copiedRaw = true
                                    },
                                    modifier = Modifier.testTag("mcp_approval_copy_json"),
                                ) {
                                    Icon(
                                        imageVector = if (copiedRaw) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                        contentDescription = "Salin JSON",
                                        tint = if (copiedRaw) colors.emerald else colors.mutedForeground,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            HorizontalDivider(color = colors.border.copy(alpha = 0.5f))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp, max = 230.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                            ) {
                                Text(
                                    text = prettyRawJson,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    lineHeight = 16.sp,
                                    color = colors.foreground,
                                )
                            }
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    tint = colors.mutedForeground.copy(alpha = 0.8f),
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = "Kamu bisa mencabut izin otomatis kapan saja di halaman Connectors (MCP).",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.mutedForeground,
                    lineHeight = 15.sp,
                )
            }
        }

        HorizontalDivider(color = colors.border.copy(alpha = 0.65f))

        // Responsive Decision Footer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated.copy(alpha = 0.48f))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            StudioPrimaryButton(
                text = "Izinkan Sekali",
                icon = Icons.Filled.Check,
                accent = colors.emerald,
                onClick = { onDecision(approval.id, McpApprovalDecision.ALLOW_ONCE) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("mcp_approval_allow_button"),
            )

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val stacked = maxWidth < 300.dp
                if (stacked) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AllowAlwaysButton(
                            accent = if (isMetaTool) colors.amber else colors.primary,
                            onClick = { onDecision(approval.id, McpApprovalDecision.ALLOW_ALWAYS) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("mcp_approval_allow_always_button"),
                        )
                        StudioSecondaryButton(
                            text = "Tolak",
                            icon = Icons.Filled.Close,
                            onClick = { onDecision(approval.id, McpApprovalDecision.DENY) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("mcp_approval_deny_button"),
                        )
                    }
                } else {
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
                                .heightIn(min = 48.dp)
                                .testTag("mcp_approval_deny_button"),
                        )
                        AllowAlwaysButton(
                            accent = if (isMetaTool) colors.amber else colors.primary,
                            onClick = { onDecision(approval.id, McpApprovalDecision.ALLOW_ALWAYS) },
                            modifier = Modifier
                                .weight(1.38f)
                                .testTag("mcp_approval_allow_always_button"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AllowAlwaysButton(
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    StudioInteractiveSurface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.14f),
        borderColor = accent.copy(alpha = 0.48f),
        pressedBorderColor = accent.copy(alpha = 0.82f),
        modifier = modifier.heightIn(min = 48.dp),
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
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Selalu Izinkan",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}
