package com.adamstudio.workspace.ui.sheets.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AdsClick
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.WebAsset
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.sanitizeExternalTunnelUrl
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.studioLazyVerticalScrollbar
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

internal data class WorkspaceConsoleEntry(
    val id: String,
    val level: String,
    val message: String,
)

internal enum class IdeViewport(val label: String, val badge: String) {
    FULL("Full", "100% Responsive"),
    DESKTOP("Desktop", "1280×800 Scaled"),
    TABLET("Tablet", "768×1024"),
    MOBILE("375px", "375×812 Mobile"),
}

@Composable
internal fun WorkspacePreviewControlsBar(
    workspace: VirtualWorkspace,
    hasDaytonaKey: Boolean,
    daytonaBusy: Boolean,
    selectedPort: Int,
    showPortMenu: Boolean,
    viewport: IdeViewport,
    showSandboxConsole: Boolean,
    sandboxErrorCount: Int,
    sandboxLogsCount: Int,
    onShowPortMenuChange: (Boolean) -> Unit,
    onSelectPort: (Int) -> Unit,
    preferBundlePreview: Boolean = true,
    onTogglePreferBundle: (Boolean) -> Unit = {},
    onDeployPreview: (Int) -> Unit,
    onDeployPreviewWithMode: (Int, Boolean) -> Unit = { port, _ -> onDeployPreview(port) },
    isRemotionProject: Boolean = false,
    remotionAudioCount: Int = 0,
    onRenderRemotionMp4: () -> Unit = {},
    onSelectViewport: (IdeViewport) -> Unit,
    inspectorEnabled: Boolean = false,
    onToggleInspector: () -> Unit = {},
    canUseLocalPreview: Boolean = false,
    localPreviewActive: Boolean = false,
    onToggleLocalPreview: () -> Unit = {},
    onToggleSandboxConsole: () -> Unit,
    onReload: () -> Unit,
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.cardElevated)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val vmLive = !workspace.daytonaPreviewUrl.isNullOrBlank()
        val vmTint = when {
            vmLive -> colors.emerald
            hasDaytonaKey -> colors.primary
            else -> colors.amber
        }
        Surface(
            shape = RoundedCornerShape(9.dp),
            color = vmTint.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, vmTint.copy(alpha = 0.45f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                PulsingStatusDot(color = vmTint, active = vmLive, size = 6.dp)
                Icon(Icons.Filled.Cloud, null, modifier = Modifier.size(13.dp), tint = vmTint)
                Text(
                    text = when {
                        vmLive -> "Daytona VM"
                        hasDaytonaKey -> "VM Idle"
                        else -> "Setup Daytona"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = vmTint,
                )
            }
        }

        if (hasDaytonaKey) {
            Box {
                StudioInteractiveSurface(
                    onClick = { onShowPortMenuChange(true) },
                    shape = RoundedCornerShape(9.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    pressedScale = 0.94f,
                ) {
                    Text(
                        text = ":$selectedPort",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
                DropdownMenu(
                    expanded = showPortMenu,
                    onDismissRequest = { onShowPortMenuChange(false) },
                    containerColor = colors.popover,
                ) {
                    listOf(5173, 3000, 8000, 8080, 4321, 5000).forEach { port ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Port :$port",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    color = if (port == selectedPort) colors.emerald else colors.foreground,
                                    fontWeight = if (port == selectedPort) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            },
                            onClick = {
                                onSelectPort(port)
                                onShowPortMenuChange(false)
                            },
                        )
                    }
                }
            }

            StudioInteractiveSurface(
                onClick = { onTogglePreferBundle(!preferBundlePreview) },
                enabled = !daytonaBusy,
                shape = RoundedCornerShape(9.dp),
                color = if (preferBundlePreview) colors.emerald.copy(alpha = 0.14f) else colors.amber.copy(alpha = 0.14f),
                borderColor = if (preferBundlePreview) colors.emerald.copy(alpha = 0.45f) else colors.amber.copy(alpha = 0.45f),
                pressedScale = 0.94f,
                modifier = Modifier.testTag("preview_bundle_mode_chip"),
            ) {
                Text(
                    text = if (preferBundlePreview) "Fast" else "HMR",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (preferBundlePreview) colors.emerald else colors.amber,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }

            StudioInteractiveSurface(
                onClick = { onDeployPreviewWithMode(selectedPort, preferBundlePreview) },
                enabled = !daytonaBusy,
                shape = RoundedCornerShape(9.dp),
                color = colors.primary.copy(alpha = 0.14f),
                borderColor = colors.primary.copy(alpha = 0.45f),
                pressedScale = 0.94f,
            ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(13.dp), tint = colors.primary)
                        Text(
                            text = if (workspace.daytonaPreviewUrl.isNullOrBlank()) "Run in Daytona" else "Redeploy",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                    }
                }
        }

        if (isRemotionProject) {
            StudioInteractiveSurface(
                onClick = onRenderRemotionMp4,
                enabled = !daytonaBusy && workspace.files.isNotEmpty(),
                shape = RoundedCornerShape(9.dp),
                color = colors.violet.copy(alpha = 0.16f),
                borderColor = colors.violet.copy(alpha = 0.5f),
                pressedScale = 0.94f,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("workspace_render_remotion_mp4_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        Icons.Filled.MovieCreation,
                        contentDescription = "Buka Remotion Render & Audio Studio",
                        modifier = Modifier.size(13.dp),
                        tint = colors.violet,
                    )
                    Text(
                        text = if (remotionAudioCount > 0) "Render • ${remotionAudioCount} Audio" else "Render Studio",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.violet,
                    )
                }
            }
        }

        if (canUseLocalPreview && !vmLive) {
            StudioInteractiveSurface(
                onClick = onToggleLocalPreview,
                shape = RoundedCornerShape(9.dp),
                color = if (localPreviewActive) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                borderColor = if (localPreviewActive) colors.emerald.copy(alpha = 0.5f) else colors.border,
                pressedScale = 0.94f,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("workspace_local_preview_chip"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PulsingStatusDot(color = colors.emerald, active = localPreviewActive, size = 6.dp)
                    Text(
                        text = if (localPreviewActive) "Local ON" else "Local",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (localPreviewActive) colors.emerald else colors.foreground,
                    )
                }
            }
        }

        IdeViewport.entries.forEach { vp ->
            val active = viewport == vp
            val vpBg by animateColorAsState(
                targetValue = if (active) colors.primary.copy(alpha = 0.16f) else colors.secondary,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "ide_vp_bg",
            )
            val vpBorder by animateColorAsState(
                targetValue = if (active) colors.primary.copy(alpha = 0.55f) else colors.border,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "ide_vp_border",
            )
            StudioInteractiveSurface(
                onClick = { onSelectViewport(vp) },
                shape = RoundedCornerShape(9.dp),
                color = vpBg,
                borderColor = vpBorder,
                pressedScale = 0.94f,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("workspace_vp_${vp.name.lowercase()}"),
            ) {
                val icon = when (vp) {
                    IdeViewport.FULL -> Icons.Filled.WebAsset
                    IdeViewport.DESKTOP -> Icons.Filled.DesktopWindows
                    IdeViewport.TABLET -> Icons.Filled.TabletAndroid
                    IdeViewport.MOBILE -> Icons.Filled.PhoneAndroid
                }
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        icon,
                        contentDescription = vp.badge,
                        modifier = Modifier.size(13.dp),
                        tint = if (active) colors.primary else colors.mutedForeground,
                    )
                    Text(
                        text = vp.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) colors.primary else colors.foreground,
                    )
                }
            }
        }

        if (vmLive || localPreviewActive) {
            val inspectBg by animateColorAsState(
                targetValue = if (inspectorEnabled) colors.primary else colors.secondary,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "ws_inspect_bg",
            )
            val inspectBorder by animateColorAsState(
                targetValue = if (inspectorEnabled) colors.primary else colors.border,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "ws_inspect_border",
            )
            StudioInteractiveSurface(
                onClick = onToggleInspector,
                shape = RoundedCornerShape(9.dp),
                color = inspectBg,
                borderColor = inspectBorder,
                pressedScale = 0.94f,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("workspace_preview_inspector_toggle"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (inspectorEnabled) {
                        PulsingStatusDot(color = colors.primaryForeground, size = 6.dp)
                    }
                    Icon(
                        Icons.Filled.AdsClick,
                        contentDescription = if (inspectorEnabled) "Matikan Target Elemen" else "Tandai Elemen UI untuk AI",
                        modifier = Modifier.size(13.dp),
                        tint = if (inspectorEnabled) colors.primaryForeground else colors.foreground,
                    )
                    Text(
                        text = if (inspectorEnabled) "Target ON" else "Target",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (inspectorEnabled) colors.primaryForeground else colors.foreground,
                    )
                }
            }
        }

        val consoleTint = if (sandboxErrorCount > 0) colors.destructive else colors.emerald
        StudioInteractiveSurface(
            onClick = onToggleSandboxConsole,
            shape = RoundedCornerShape(9.dp),
            color = if (showSandboxConsole) consoleTint.copy(alpha = 0.16f) else colors.secondary,
            borderColor = if (showSandboxConsole || sandboxErrorCount > 0) consoleTint.copy(alpha = 0.5f) else colors.border,
            pressedScale = 0.94f,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    Icons.Filled.Terminal,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = if (showSandboxConsole || sandboxErrorCount > 0) consoleTint else colors.foreground,
                )
                Text(
                    text = if (sandboxLogsCount > 0) "Console ($sandboxLogsCount)" else "Console",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = if (showSandboxConsole || sandboxErrorCount > 0) consoleTint else colors.foreground,
                )
            }
        }

        StudioInteractiveSurface(
            onClick = onReload,
            shape = RoundedCornerShape(9.dp),
            color = colors.secondary,
            borderColor = colors.border,
            pressedScale = 0.94f,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(13.dp), tint = colors.foreground)
                Text("Reload", style = MaterialTheme.typography.labelSmall, color = colors.foreground)
            }
        }
    }
}

@Composable
internal fun WorkspaceCloudUrlBar(
    visible: Boolean,
    displayUrl: String,
    cloudUrlWithToken: String?,
    copiedPreviewUrl: Boolean,
    context: Context,
    uriHandler: UriHandler,
    onCopiedUrl: () -> Unit,
    onOpenVmTab: () -> Unit,
    hostingMode: String = "dev",
    hostingAlwaysOn: Boolean = false,
    hostingTunnelUrl: String? = null,
) {
    val colors = LocalStudioColors.current
    val cleanTunnelUrl = sanitizeExternalTunnelUrl(hostingTunnelUrl)?.takeIf { it.startsWith("https://") }
    AnimatedVisibility(visible = visible && (cloudUrlWithToken != null || cleanTunnelUrl != null)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.card)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PulsingStatusDot(color = colors.emerald, size = 6.dp)
            Icon(Icons.Filled.Link, null, tint = colors.primary, modifier = Modifier.size(14.dp))
            if (hostingMode.equals("production", ignoreCase = true)) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = colors.emerald.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, colors.emerald.copy(alpha = 0.45f)),
                ) {
                    Text(
                        text = "PROD",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.emerald,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
            if (hostingAlwaysOn) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = colors.primary.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.4f)),
                ) {
                    Text(
                        text = "ALWAYS-ON",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = cleanTunnelUrl ?: displayUrl,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                color = colors.mutedForeground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            StudioAnimatedCopyPill(
                copied = copiedPreviewUrl,
                idleLabel = "URL",
                copiedLabel = "Copied",
                onClick = {
                    val copyTarget = cleanTunnelUrl ?: cloudUrlWithToken.orEmpty()
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("daytona-preview-url", copyTarget))
                    onCopiedUrl()
                },
            )
            StudioInteractiveSurface(
                onClick = onOpenVmTab,
                shape = RoundedCornerShape(8.dp),
                color = colors.secondary,
                borderColor = colors.border,
                pressedScale = 0.94f,
            ) {
                Text(
                    text = "VM",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.emerald,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                )
            }
            StudioInteractiveSurface(
                onClick = {
                    val targetUrl = cleanTunnelUrl ?: cloudUrlWithToken.orEmpty()
                    if (targetUrl.isNotBlank()) {
                        runCatching { uriHandler.openUri(targetUrl) }
                    }
                },
                shape = RoundedCornerShape(8.dp),
                color = colors.primary.copy(alpha = 0.14f),
                borderColor = colors.primary.copy(alpha = 0.4f),
                pressedScale = 0.94f,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(12.dp), tint = colors.primary)
                    Text(
                        text = "Browser",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceBuildErrorBanner(
    buildError: String?,
    planTitle: String?,
    onCloseSheet: () -> Unit,
    onFixWithAi: (String, String) -> Unit,
) {
    val colors = LocalStudioColors.current
    AnimatedVisibility(visible = buildError != null) {
        Surface(
            color = colors.destructive.copy(alpha = 0.12f),
            border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.45f)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StudioGradientHairline(accent = colors.destructive, alpha = 0.55f)
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.Error, null, tint = colors.destructive, modifier = Modifier.size(18.dp))
                    Text(
                        text = buildError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.foreground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    StudioInteractiveSurface(
                        onClick = {
                            val err = buildError.orEmpty()
                            onCloseSheet()
                            onFixWithAi(err, planTitle ?: "Emergent Workspace")
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = colors.primary,
                        borderColor = colors.primary,
                        pressedScale = 0.95f,
                        modifier = Modifier.testTag("workspace_fix_error_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Filled.AutoFixHigh, null, modifier = Modifier.size(14.dp), tint = colors.primaryForeground)
                            Text(
                                text = "Auto-Fix",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primaryForeground,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceSandboxConsoleDrawer(
    visible: Boolean,
    consoleFilter: String,
    filteredConsoleLogs: List<WorkspaceConsoleEntry>,
    consoleListState: LazyListState,
    hasDaytonaKey: Boolean,
    hasVmActive: Boolean,
    onFilterChange: (String) -> Unit,
    onFetchDevLogsAndOpenTerminal: () -> Unit,
    onClearLogs: () -> Unit,
) {
    val colors = LocalStudioColors.current
    AnimatedVisibility(visible = visible) {
        Surface(
            color = colors.codeBackground,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth()
                .height(195.dp),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.cardElevated)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Filled.Terminal, null, tint = colors.emerald, modifier = Modifier.size(14.dp))
                    Text(
                        text = "Console",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.foreground,
                    )
                    listOf("all" to "Semua", "error" to "Error", "warn" to "Warn").forEach { (key, label) ->
                        val active = consoleFilter == key
                        Surface(
                            onClick = { onFilterChange(key) },
                            shape = RoundedCornerShape(6.dp),
                            color = if (active) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                        ) {
                            Text(
                                text = label,
                                fontSize = 9.5.sp,
                                color = if (active) colors.emerald else colors.mutedForeground,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            )
                        }
                    }
                    if (hasDaytonaKey && hasVmActive) {
                        StudioInteractiveSurface(
                            onClick = onFetchDevLogsAndOpenTerminal,
                            shape = RoundedCornerShape(7.dp),
                            color = colors.primary.copy(alpha = 0.14f),
                            borderColor = colors.primary.copy(alpha = 0.4f),
                            pressedScale = 0.94f,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(Icons.Filled.Description, null, tint = colors.primary, modifier = Modifier.size(11.dp))
                                Text("VM Logs", fontSize = 10.sp, color = colors.primary)
                            }
                        }
                    }
                    StudioInteractiveSurface(
                        onClick = onClearLogs,
                        shape = RoundedCornerShape(7.dp),
                        color = colors.secondary,
                        borderColor = colors.border,
                        pressedScale = 0.94f,
                    ) {
                        Text(
                            text = "Clear",
                            fontSize = 10.sp,
                            color = colors.mutedForeground,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
                HorizontalDivider(color = colors.border)
                if (filteredConsoleLogs.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "Menunggu output console.log / runtime preview…",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedForeground,
                        )
                    }
                } else {
                    LazyColumn(
                        state = consoleListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .studioLazyVerticalScrollbar(consoleListState, thumbColor = colors.emerald)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(filteredConsoleLogs, key = { it.id }) { log ->
                            val logTint = when (log.level) {
                                "error" -> colors.destructive
                                "warn" -> colors.amber
                                else -> colors.emerald
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "[${log.level.uppercase()}]",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = logTint,
                                )
                                Text(
                                    text = log.message,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    color = colors.foreground,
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
