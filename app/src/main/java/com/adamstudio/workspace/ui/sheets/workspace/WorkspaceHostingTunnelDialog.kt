package com.adamstudio.workspace.ui.sheets.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.remote.DAYTONA_INTERNAL_PORTS
import com.adamstudio.workspace.data.remote.DaytonaHostingHealth
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedDialogShell
import com.adamstudio.workspace.ui.components.StudioDialogHeader
import com.adamstudio.workspace.ui.components.StudioInputField
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.components.StudioPrimaryButton
import com.adamstudio.workspace.ui.components.StudioSecondaryButton
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@Composable
internal fun HostingPortSelectorRow(
    selectedPort: Int,
    listeningPorts: List<Int>,
    enabled: Boolean,
    onSelectPort: (Int) -> Unit,
) {
    val colors = LocalStudioColors.current
    var showCustomInput by remember { mutableStateOf(false) }
    var customPortText by remember(selectedPort) { mutableStateOf(selectedPort.toString()) }

    val appListeningPorts = remember(listeningPorts) {
        listeningPorts.filter { it !in DAYTONA_INTERNAL_PORTS }.distinct()
    }
    val portOptions = remember(selectedPort, appListeningPorts) {
        (listOf(5173, 3000, 3001, 8000, 8080) + appListeningPorts + listOf(selectedPort))
            .distinct()
            .sortedWith(compareByDescending<Int> { it in appListeningPorts }.thenBy { it })
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Target Port",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = colors.mutedForeground,
            )
            if (appListeningPorts.isNotEmpty()) {
                Text(
                    text = "Aktif: ${appListeningPorts.joinToString(", ") { ":$it" }}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    color = colors.emerald,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            portOptions.forEach { port ->
                val isSelected = selectedPort == port
                val isListening = port in appListeningPorts
                val accent = when {
                    isSelected -> colors.emerald
                    isListening -> colors.primary
                    else -> colors.mutedForeground
                }
                StudioInteractiveSurface(
                    onClick = { onSelectPort(port) },
                    enabled = enabled,
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSelected) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                    borderColor = when {
                        isSelected -> colors.emerald.copy(alpha = 0.55f)
                        isListening -> colors.primary.copy(alpha = 0.4f)
                        else -> colors.border
                    },
                    pressedScale = 0.94f,
                    modifier = Modifier.testTag("hosting_port_chip_$port"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (isListening) {
                            PulsingStatusDot(
                                color = colors.emerald,
                                active = true,
                                size = 5.dp,
                            )
                        }
                        Text(
                            text = ":$port",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            fontWeight = if (isSelected || isListening) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) colors.emerald else accent,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            StudioInteractiveSurface(
                onClick = { showCustomInput = !showCustomInput },
                enabled = enabled,
                shape = RoundedCornerShape(8.dp),
                color = if (showCustomInput) colors.primary.copy(alpha = 0.15f) else colors.secondary,
                borderColor = if (showCustomInput) colors.primary.copy(alpha = 0.45f) else colors.border,
                pressedScale = 0.94f,
                modifier = Modifier.testTag("hosting_custom_port_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Filled.Edit, null, tint = colors.primary, modifier = Modifier.size(11.dp))
                    Text(
                        text = "Custom",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.5.sp,
                        color = colors.primary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        if (showCustomInput) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StudioInputField(
                    value = customPortText,
                    onValueChange = { next ->
                        customPortText = next.filter { it.isDigit() }.take(5)
                    },
                    placeholder = "Port (1024-65535)",
                    monospace = true,
                    accent = colors.emerald,
                    inputTestTag = "hosting_custom_port_input",
                    modifier = Modifier.weight(1f),
                )
                StudioInteractiveSurface(
                    onClick = {
                        val parsed = customPortText.toIntOrNull()
                        if (parsed != null && parsed in 1024..65535) {
                            onSelectPort(parsed)
                            showCustomInput = false
                        }
                    },
                    enabled = enabled && (customPortText.toIntOrNull()?.let { it in 1024..65535 } == true),
                    shape = RoundedCornerShape(9.dp),
                    color = colors.emerald.copy(alpha = 0.16f),
                    borderColor = colors.emerald.copy(alpha = 0.45f),
                    pressedScale = 0.94f,
                    modifier = Modifier
                        .widthIn(min = 64.dp)
                        .testTag("hosting_custom_port_apply"),
                ) {
                    Text(
                        text = "Terapkan",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.emerald,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun HostingHealthCheckStrip(
    checking: Boolean,
    result: DaytonaHostingHealth?,
    errorMessage: String?,
) {
    if (!checking && result == null && errorMessage.isNullOrBlank()) return
    val colors = LocalStudioColors.current
    val ok = result?.ok == true
    val accent = when {
        checking -> colors.primary
        ok -> colors.emerald
        else -> colors.destructive
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = accent.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.36f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hosting_health_result_badge"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (checking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.8.dp,
                    color = accent,
                )
                Text(
                    text = "Memeriksa health check port di VM…",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.foreground,
                )
            } else if (result != null) {
                Icon(
                    imageVector = if (ok) Icons.Filled.CheckCircle else Icons.Filled.HealthAndSafety,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(15.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    val statusLabel = if (result.httpStatus > 0) "HTTP ${result.httpStatus}" else "No HTTP"
                    val listenLabel = if (result.listening) "Listening" else "Port Closed"
                    Text(
                        text = ":${result.port} • $statusLabel • $listenLabel • ${result.latencyMs}ms",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                    )
                    if (result.detail.isNotBlank()) {
                        Text(
                            text = result.detail,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = colors.mutedForeground,
                        )
                    }
                }
            } else if (!errorMessage.isNullOrBlank()) {
                Icon(
                    imageVector = Icons.Filled.ErrorOutline,
                    contentDescription = null,
                    tint = colors.destructive,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.destructive,
                )
            }
        }
    }
}

@Composable
internal fun TunnelConfigDialog(
    visible: Boolean,
    initialToken: String,
    initialCustomUrl: String,
    initialAllowFallback: Boolean,
    onDismiss: () -> Unit,
    onSave: (token: String, customUrl: String, allowFallback: Boolean) -> Unit,
) {
    if (!visible) return
    val colors = LocalStudioColors.current

    var useNamedTunnel by remember(visible, initialToken) { mutableStateOf(initialToken.isNotBlank()) }
    var token by remember(visible, initialToken) { mutableStateOf(initialToken) }
    var customUrl by remember(visible, initialCustomUrl) { mutableStateOf(initialCustomUrl) }
    var allowFallback by remember(visible, initialAllowFallback) { mutableStateOf(initialAllowFallback) }

    StudioAnimatedDialogShell(
        onDismiss = onDismiss,
        accentColor = colors.amber,
        maxWidth = 480.dp,
        maxHeight = 560.dp,
    ) {
        StudioDialogHeader(
            icon = Icons.Filled.Language,
            title = "Konfigurasi Cloudflare Tunnel",
            subtitle = "Pilih Quick Tunnel otomatis, Named Tunnel (Zero Trust), atau Fallback SSH Tunnel",
            badgeText = "TUNNEL",
            accent = colors.amber,
            onDismiss = onDismiss,
        )
        HorizontalDivider(color = colors.border)

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StudioInteractiveSurface(
                    onClick = { useNamedTunnel = false },
                    shape = RoundedCornerShape(10.dp),
                    color = if (!useNamedTunnel) colors.amber.copy(alpha = 0.16f) else colors.secondary,
                    borderColor = if (!useNamedTunnel) colors.amber.copy(alpha = 0.5f) else colors.border,
                    pressedScale = 0.95f,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("tunnel_mode_quick"),
                ) {
                    Text(
                        text = "Quick Tunnel",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (!useNamedTunnel) colors.amber else colors.foreground,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    )
                }
                StudioInteractiveSurface(
                    onClick = { useNamedTunnel = true },
                    shape = RoundedCornerShape(10.dp),
                    color = if (useNamedTunnel) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                    borderColor = if (useNamedTunnel) colors.emerald.copy(alpha = 0.5f) else colors.border,
                    pressedScale = 0.95f,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("tunnel_mode_named"),
                ) {
                    Text(
                        text = "Named Tunnel (Token)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (useNamedTunnel) colors.emerald else colors.foreground,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    )
                }
            }

            if (useNamedTunnel) {
                StudioInputField(
                    value = token,
                    onValueChange = { token = it },
                    label = "Cloudflare Named Tunnel Token",
                    placeholder = "eyJhIjoi...",
                    monospace = true,
                    accent = colors.emerald,
                    showClearButton = true,
                    inputTestTag = "tunnel_config_token_input",
                )
                StudioInputField(
                    value = customUrl,
                    onValueChange = { customUrl = it },
                    label = "Public Hostname URL (Opsional)",
                    placeholder = "https://app.domainanda.com",
                    monospace = true,
                    accent = colors.primary,
                    showClearButton = true,
                    inputTestTag = "tunnel_config_url_input",
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.background.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Quick Tunnel otomatis mencoba IPv4, HTTP/1.1, QUIC, dan fallback SSH jika api.trycloudflare.com memutus koneksi dari subnet VM.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.mutedForeground,
                        modifier = Modifier.padding(11.dp),
                    )
                }
            }

            StudioPremiumSwitchRow(
                title = "Auto-Fallback Tunnel (localhost.run / pinggy)",
                subtitle = "Buka tunnel SSH otomatis jika endpoint trycloudflare.com reset/rate-limited",
                checked = allowFallback,
                onCheckedChange = { allowFallback = it },
                accent = colors.amber,
                modifier = Modifier.testTag("tunnel_config_fallback_switch"),
            )
        }

        HorizontalDivider(color = colors.border)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StudioSecondaryButton(
                text = "Batal",
                onClick = onDismiss,
                modifier = Modifier
                    .weight(0.4f)
                    .testTag("tunnel_config_cancel_button"),
            )
            StudioPrimaryButton(
                text = "Simpan Konfigurasi",
                onClick = {
                    val savedToken = if (useNamedTunnel) token.trim() else ""
                    val savedUrl = if (useNamedTunnel) customUrl.trim() else ""
                    onSave(savedToken, savedUrl, allowFallback)
                    onDismiss()
                },
                icon = Icons.Filled.Save,
                accent = colors.amber,
                modifier = Modifier
                    .weight(0.6f)
                    .testTag("tunnel_config_save_button"),
            )
        }
    }
}
