package com.adamstudio.workspace.ui.sheets.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioHorizontalScrollRow
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.StudioPremiumSwitchRow
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun DaytonaHostingAndControlCard(
    workspace: VirtualWorkspace,
    hasVmActive: Boolean,
    vmTelemetry: DaytonaVmTelemetry?,
    daytonaBusy: Boolean,
    selectedPort: Int,
    onDeployProductionHost: (port: Int, alwaysOn: Boolean, makePublic: Boolean, startTunnel: Boolean) -> Unit,
    onDeployDevPreview: (Int) -> Unit,
    onRestartHostingService: (Int) -> Unit,
    onStartQuickTunnel: (Int) -> Unit,
    onUpdateAutoStop: (Int) -> Unit,
    onUpdateAutoArchive: (Int) -> Unit,
    onUpdateAutoDelete: (Int) -> Unit,
    onUpdateSandboxPublic: (Boolean) -> Unit,
    onRestartSandbox: () -> Unit,
    onArchiveSandbox: () -> Unit,
    onStopSandbox: () -> Unit,
    onGenerateSignedUrl: suspend (Int) -> Result<Pair<String, String?>>,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    val effectiveMode = vmTelemetry?.hostingMode ?: workspace.hostingMode
    val isProdMode = effectiveMode.equals("production", ignoreCase = true)
    val effectiveAutoStop = vmTelemetry?.autoStopInterval ?: if (workspace.hostingAlwaysOn) 0 else 15
    val isAlwaysOn = effectiveAutoStop == 0 || workspace.hostingAlwaysOn
    val isPublic = vmTelemetry?.isPublic ?: workspace.hostingPublic
    val effectiveTunnelUrl = vmTelemetry?.hostingTunnelUrl ?: workspace.hostingTunnelUrl

    var copiedUrl by remember { mutableStateOf(false) }
    var copiedSigned by remember { mutableStateOf(false) }
    var copiedTunnel by remember { mutableStateOf(false) }
    var signedError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(copiedUrl) {
        if (copiedUrl) {
            delay(1800)
            copiedUrl = false
        }
    }
    LaunchedEffect(copiedSigned) {
        if (copiedSigned) {
            delay(2000)
            copiedSigned = false
        }
    }
    LaunchedEffect(copiedTunnel) {
        if (copiedTunnel) {
            delay(1800)
            copiedTunnel = false
        }
    }

    fun copyClipboard(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.card,
        border = BorderStroke(1.dp, if (isProdMode) colors.emerald.copy(alpha = 0.48f) else colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("daytona_hosting_control_card"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StudioGradientHairline(accent = if (isProdMode) colors.emerald else colors.primary, alpha = 0.72f)
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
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
                        Icon(
                            imageVector = Icons.Filled.Public,
                            contentDescription = null,
                            tint = if (isProdMode) colors.emerald else colors.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Direct Hosting & VM Control",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.foreground,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        HostingStatusBadge(
                            text = if (isProdMode) "PROD HOST" else "DEV PREVIEW",
                            accent = if (isProdMode) colors.emerald else colors.primary,
                            testTag = "hosting_mode_badge",
                        )
                        if (isAlwaysOn) {
                            HostingStatusBadge(
                                text = "ALWAYS-ON",
                                accent = colors.emerald,
                                testTag = "hosting_always_on_badge",
                            )
                        }
                    }
                }

                // Live Supervisor & Visibility Strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val supAlive = vmTelemetry?.hostingSupervisorAlive == true
                    val supLabel = when {
                        supAlive -> "Supervisor UP • ${vmTelemetry.hostingRestartCount}x restart"
                        vmTelemetry?.devServerRunning == true -> "Live Process UP"
                        hasVmActive -> "Process Standby"
                        else -> "VM Belum Aktif"
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.background.copy(alpha = 0.75f),
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            PulsingStatusDot(
                                color = if (supAlive || vmTelemetry?.devServerRunning == true) colors.emerald else colors.amber,
                                active = supAlive || vmTelemetry?.devServerRunning == true,
                                size = 6.dp,
                            )
                            Text(
                                text = supLabel,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.foreground,
                            )
                        }
                    }
                    HostingStatusBadge(
                        text = if (isPublic) "PUBLIC" else "PRIVATE",
                        accent = if (isPublic) colors.emerald else colors.amber,
                        testTag = "hosting_visibility_badge",
                    )
                    HostingStatusBadge(
                        text = if (effectiveAutoStop == 0) "AUTO-STOP 0m" else "AUTO-STOP ${effectiveAutoStop}m",
                        accent = if (effectiveAutoStop == 0) colors.emerald else colors.mutedForeground,
                        testTag = "hosting_autostop_badge",
                    )
                }

                // Primary Hosting Action Cluster
                StudioHorizontalScrollRow(accent = colors.emerald) {
                    StudioInteractiveSurface(
                        onClick = { onDeployProductionHost(selectedPort, true, isPublic, false) },
                        enabled = !daytonaBusy,
                        shape = RoundedCornerShape(10.dp),
                        color = colors.emerald,
                        borderColor = colors.emerald,
                        pressedScale = 0.95f,
                        modifier = Modifier.testTag("hosting_deploy_prod_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.Filled.RocketLaunch, null, tint = colors.primaryForeground, modifier = Modifier.size(14.dp))
                            Text(
                                text = "Host Production :$selectedPort",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primaryForeground,
                            )
                        }
                    }

                    StudioInteractiveSurface(
                        onClick = { onDeployDevPreview(selectedPort) },
                        enabled = !daytonaBusy,
                        shape = RoundedCornerShape(10.dp),
                        color = colors.primary.copy(alpha = 0.14f),
                        borderColor = colors.primary.copy(alpha = 0.42f),
                        pressedScale = 0.95f,
                        modifier = Modifier.testTag("hosting_deploy_dev_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Filled.PlayArrow, null, tint = colors.primary, modifier = Modifier.size(14.dp))
                            Text(
                                text = "Dev Preview",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                            )
                        }
                    }

                    if (hasVmActive) {
                        StudioInteractiveSurface(
                            onClick = { onRestartHostingService(selectedPort) },
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.secondary,
                            borderColor = colors.border,
                            pressedScale = 0.95f,
                            modifier = Modifier.testTag("hosting_restart_service_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Filled.RestartAlt, null, tint = colors.foreground, modifier = Modifier.size(14.dp))
                                Text("Restart App", style = MaterialTheme.typography.labelSmall, color = colors.foreground)
                            }
                        }

                        StudioInteractiveSurface(
                            onClick = { onStartQuickTunnel(selectedPort) },
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(10.dp),
                            color = colors.amber.copy(alpha = 0.14f),
                            borderColor = colors.amber.copy(alpha = 0.4f),
                            pressedScale = 0.95f,
                            modifier = Modifier.testTag("hosting_start_tunnel_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Filled.Language, null, tint = colors.amber, modifier = Modifier.size(14.dp))
                                Text(
                                    text = if (effectiveTunnelUrl.isNullOrBlank()) "Cloudflare Tunnel" else "Refresh Tunnel",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.amber,
                                )
                            }
                        }
                    }
                }

                // Public URL & Signed Link Box
                val previewUrl = workspace.daytonaPreviewUrl
                if (!previewUrl.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.background.copy(alpha = 0.78f),
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = previewUrl,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    color = colors.emerald,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                StudioAnimatedCopyPill(
                                    copied = copiedUrl,
                                    idleLabel = "Copy",
                                    copiedLabel = "Copied",
                                    onClick = {
                                        copyClipboard("hosting-url", previewUrl)
                                        copiedUrl = true
                                    },
                                    modifier = Modifier.testTag("hosting_copy_url_button"),
                                )
                                StudioInteractiveSurface(
                                    onClick = { runCatching { uriHandler.openUri(previewUrl) } },
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.primary.copy(alpha = 0.14f),
                                    borderColor = colors.primary.copy(alpha = 0.4f),
                                    pressedScale = 0.94f,
                                    modifier = Modifier.testTag("hosting_open_browser_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = colors.primary, modifier = Modifier.size(12.dp))
                                        Text("Open", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (hasVmActive) {
                                    StudioInteractiveSurface(
                                        onClick = {
                                            scope.launch {
                                                signedError = null
                                                onGenerateSignedUrl(selectedPort)
                                                    .onSuccess { (url, _) ->
                                                        copyClipboard("signed-preview-url", url)
                                                        copiedSigned = true
                                                    }
                                                    .onFailure { signedError = it.message }
                                            }
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.secondary,
                                        borderColor = colors.border,
                                        pressedScale = 0.94f,
                                        modifier = Modifier.testTag("hosting_signed_url_button"),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Filled.Key, null, tint = colors.amber, modifier = Modifier.size(12.dp))
                                            Text(
                                                text = if (copiedSigned) "Signed URL Disalin!" else "Signed Link (1h)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (copiedSigned) colors.emerald else colors.foreground,
                                            )
                                        }
                                    }
                                }
                                if (!effectiveTunnelUrl.isNullOrBlank()) {
                                    StudioInteractiveSurface(
                                        onClick = { runCatching { uriHandler.openUri(effectiveTunnelUrl) } },
                                        shape = RoundedCornerShape(8.dp),
                                        color = colors.amber.copy(alpha = 0.14f),
                                        borderColor = colors.amber.copy(alpha = 0.45f),
                                        pressedScale = 0.94f,
                                        modifier = Modifier.testTag("hosting_open_tunnel_button"),
                                    ) {
                                        Text(
                                            text = "CF: ${effectiveTunnelUrl.removePrefix("https://")}",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            color = colors.amber,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                    StudioAnimatedCopyPill(
                                        copied = copiedTunnel,
                                        idleLabel = "Copy CF",
                                        copiedLabel = "Copied",
                                        onClick = {
                                            copyClipboard("cloudflare-tunnel-url", effectiveTunnelUrl)
                                            copiedTunnel = true
                                        },
                                        modifier = Modifier.testTag("hosting_copy_tunnel_button"),
                                    )
                                }
                            }
                            if (!signedError.isNullOrBlank()) {
                                Text(
                                    text = signedError.orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.destructive,
                                )
                            }
                        }
                    }
                }

                // Always-On & Sandbox Lifecycle Rules
                if (hasVmActive) {
                    StudioPremiumSwitchRow(
                        title = "Always-On VM (Anti Sleep)",
                        subtitle = "Atur autoStopInterval = 0 agar VM tetap hidup 24/7",
                        checked = isAlwaysOn,
                        onCheckedChange = { wantAlwaysOn ->
                            onUpdateAutoStop(if (wantAlwaysOn) 0 else 15)
                        },
                        accent = colors.emerald,
                        modifier = Modifier.testTag("hosting_always_on_switch"),
                    )

                    StudioPremiumSwitchRow(
                        title = "Public Hosting URL",
                        subtitle = "Izinkan akses URL preview publik langsung tanpa preview token",
                        checked = isPublic,
                        onCheckedChange = onUpdateSandboxPublic,
                        accent = colors.primary,
                        modifier = Modifier.testTag("hosting_public_switch"),
                    )

                    LifecyclePresetRow(
                        title = "Auto-Stop",
                        options = listOf(0 to "0m (Always)", 15 to "15m", 60 to "60m", 360 to "6h"),
                        selected = effectiveAutoStop,
                        accent = colors.emerald,
                        testTagPrefix = "autostop_chip_",
                        onSelect = onUpdateAutoStop,
                    )

                    LifecyclePresetRow(
                        title = "Auto-Archive",
                        options = listOf(0 to "Max (0)", 60 to "1h", 1440 to "24h", 10080 to "7d"),
                        selected = vmTelemetry?.autoArchiveInterval,
                        accent = colors.primary,
                        testTagPrefix = "autoarchive_chip_",
                        onSelect = onUpdateAutoArchive,
                    )

                    LifecyclePresetRow(
                        title = "Auto-Delete",
                        options = listOf(-1 to "Never (-1)", 1440 to "24h", 10080 to "7d"),
                        selected = vmTelemetry?.autoDeleteInterval,
                        accent = colors.amber,
                        testTagPrefix = "autodelete_chip_",
                        onSelect = onUpdateAutoDelete,
                    )

                    // VM Power Controls
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        StudioInteractiveSurface(
                            onClick = onRestartSandbox,
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(9.dp),
                            color = colors.primary.copy(alpha = 0.14f),
                            borderColor = colors.primary.copy(alpha = 0.4f),
                            pressedScale = 0.95f,
                            modifier = Modifier.testTag("vm_restart_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Filled.PowerSettingsNew, null, tint = colors.primary, modifier = Modifier.size(13.dp))
                                Text("Restart VM", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                            }
                        }

                        StudioInteractiveSurface(
                            onClick = onArchiveSandbox,
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(9.dp),
                            color = colors.secondary,
                            borderColor = colors.border,
                            pressedScale = 0.95f,
                            modifier = Modifier.testTag("vm_archive_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Filled.Archive, null, tint = colors.foreground, modifier = Modifier.size(13.dp))
                                Text("Archive VM", style = MaterialTheme.typography.labelSmall, color = colors.foreground)
                            }
                        }

                        StudioInteractiveSurface(
                            onClick = onStopSandbox,
                            enabled = !daytonaBusy,
                            shape = RoundedCornerShape(9.dp),
                            color = colors.destructive.copy(alpha = 0.14f),
                            borderColor = colors.destructive.copy(alpha = 0.4f),
                            pressedScale = 0.95f,
                            modifier = Modifier.testTag("vm_stop_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Filled.Stop, null, tint = colors.destructive, modifier = Modifier.size(13.dp))
                                Text("Stop VM", style = MaterialTheme.typography.labelSmall, color = colors.destructive)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HostingStatusBadge(
    text: String,
    accent: Color,
    testTag: String,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.15f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.38f)),
        modifier = Modifier.testTag(testTag),
    ) {
        Text(
            text = text,
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = accent,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun LifecyclePresetRow(
    title: String,
    options: List<Pair<Int, String>>,
    selected: Int?,
    accent: Color,
    testTagPrefix: String,
    onSelect: (Int) -> Unit,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "$title:",
            style = MaterialTheme.typography.labelSmall,
            color = colors.mutedForeground,
        )
        options.forEach { (value, label) ->
            val active = selected == value
            StudioInteractiveSurface(
                onClick = { onSelect(value) },
                shape = RoundedCornerShape(8.dp),
                color = if (active) accent.copy(alpha = 0.16f) else colors.secondary,
                borderColor = if (active) accent.copy(alpha = 0.5f) else colors.border,
                pressedScale = 0.94f,
                modifier = Modifier.testTag("$testTagPrefix$value"),
            ) {
                Text(
                    text = label,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) accent else colors.foreground,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}
