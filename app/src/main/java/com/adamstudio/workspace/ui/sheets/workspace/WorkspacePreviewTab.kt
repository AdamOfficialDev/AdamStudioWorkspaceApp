package com.adamstudio.workspace.ui.sheets.workspace

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Link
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioAnimatedCopyPill
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.components.studioLazyVerticalScrollbar
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.URLEncoder

private data class WorkspaceConsoleEntry(
    val id: String,
    val level: String,
    val message: String,
)

private fun dispatchWorkspaceBridgeMessage(
    raw: String,
    mainHandler: Handler,
    onBuildError: (String) -> Unit,
    onBuildOk: () -> Unit,
    onConsole: (String, String) -> Unit,
) {
    runCatching {
        val obj = JSONObject(raw)
        val type = obj.optString("type")
        val payload = obj.optJSONObject("payload") ?: JSONObject()
        mainHandler.post {
            when (type) {
                "build-error" -> onBuildError(payload.optString("error", "Runtime/build error"))
                "build-ok" -> onBuildOk()
                "console" -> {
                    val level = payload.optString("level", "log")
                    val msg = payload.optString("message", "")
                    if (msg.isNotBlank()) onConsole(level, msg)
                }
            }
        }
    }
}

private enum class IdeViewport(val label: String, val badge: String) {
    FULL("Full", "100% Responsive"),
    TABLET("Tablet", "768×1024"),
    MOBILE("375px", "375×812 Mobile"),
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WorkspacePreviewTab(
    workspace: VirtualWorkspace,
    daytonaBusy: Boolean,
    hasDaytonaKey: Boolean,
    selectedPort: Int,
    onSelectPort: (Int) -> Unit,
    onDeployPreview: (Int) -> Unit,
    onFetchDevLogsAndOpenTerminal: () -> Unit,
    onOpenVmTab: () -> Unit,
    onCloseSheet: () -> Unit,
    onFixWithAi: (String, String) -> Unit,
) {
    val colors = LocalStudioColors.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var useCloudVmPreview by remember(workspace.daytonaPreviewUrl) {
        mutableStateOf(!workspace.daytonaPreviewUrl.isNullOrBlank())
    }
    var showPortMenu by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IdeViewport.FULL) }
    var buildError by remember(workspace.updatedAt) { mutableStateOf(workspace.lastBuildError) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var showSandboxConsole by remember { mutableStateOf(false) }
    var consoleFilter by remember { mutableStateOf("all") } // all | error | warn
    val sandboxLogs = remember(workspace.projectId) { mutableStateListOf<WorkspaceConsoleEntry>() }
    val consoleListState = rememberLazyListState()
    var copiedPreviewUrl by remember { mutableStateOf(false) }

    LaunchedEffect(copiedPreviewUrl) {
        if (copiedPreviewUrl) {
            delay(1800)
            copiedPreviewUrl = false
        }
    }

    val compiledHtml = remember(workspace.files, workspace.updatedAt, reloadNonce) {
        WorkspaceEngine.compileWorkspaceToHtml(workspace).first
    }
    val cloudUrlWithToken = remember(workspace.daytonaPreviewUrl, workspace.daytonaPreviewToken, workspace.deployNonce, reloadNonce) {
        val base = workspace.daytonaPreviewUrl ?: return@remember null
        val token = workspace.daytonaPreviewToken
        if (token.isNullOrBlank()) {
            base
        } else {
            val sep = if (base.contains('?')) '&' else '?'
            "${base}${sep}token=${URLEncoder.encode(token, "UTF-8")}"
        }
    }

    val sandboxErrorCount = sandboxLogs.count { it.level == "error" }
    val filteredConsoleLogs = remember(sandboxLogs.size, consoleFilter) {
        when (consoleFilter) {
            "error" -> sandboxLogs.filter { it.level == "error" }
            "warn" -> sandboxLogs.filter { it.level == "warn" || it.level == "error" }
            else -> sandboxLogs.toList()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Preview Controls Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val sandboxBg by animateColorAsState(
                targetValue = if (!useCloudVmPreview) colors.emerald.copy(alpha = 0.16f) else colors.secondary,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "sandbox_bg",
            )
            val sandboxBorder by animateColorAsState(
                targetValue = if (!useCloudVmPreview) colors.emerald.copy(alpha = 0.6f) else colors.border,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "sandbox_border",
            )
            StudioInteractiveSurface(
                onClick = { useCloudVmPreview = false },
                shape = RoundedCornerShape(9.dp),
                color = sandboxBg,
                borderColor = sandboxBorder,
                pressedScale = 0.94f,
            ) {
                Text(
                    text = "Sandbox",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (!useCloudVmPreview) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (!useCloudVmPreview) colors.emerald else colors.foreground,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }

            if (!workspace.daytonaPreviewUrl.isNullOrBlank()) {
                val vmBg by animateColorAsState(
                    targetValue = if (useCloudVmPreview) colors.primary.copy(alpha = 0.18f) else colors.secondary,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "vm_bg",
                )
                val vmBorder by animateColorAsState(
                    targetValue = if (useCloudVmPreview) colors.primary.copy(alpha = 0.6f) else colors.border,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "vm_border",
                )
                StudioInteractiveSurface(
                    onClick = { useCloudVmPreview = true },
                    shape = RoundedCornerShape(9.dp),
                    color = vmBg,
                    borderColor = vmBorder,
                    pressedScale = 0.94f,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        PulsingStatusDot(color = colors.emerald, active = useCloudVmPreview, size = 6.dp)
                        Icon(Icons.Filled.Cloud, null, modifier = Modifier.size(13.dp), tint = colors.primary)
                        Text(
                            text = "Daytona VM",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                    }
                }
            }

            if (hasDaytonaKey) {
                Box {
                    StudioInteractiveSurface(
                        onClick = { showPortMenu = true },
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
                        onDismissRequest = { showPortMenu = false },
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
                                    showPortMenu = false
                                },
                            )
                        }
                    }
                }

                StudioInteractiveSurface(
                    onClick = { onDeployPreview(selectedPort) },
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
                    onClick = { viewport = vp },
                    shape = RoundedCornerShape(9.dp),
                    color = vpBg,
                    borderColor = vpBorder,
                    pressedScale = 0.94f,
                ) {
                    val icon = when (vp) {
                        IdeViewport.FULL -> Icons.Filled.WebAsset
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
                            contentDescription = null,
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

            val consoleTint = if (sandboxErrorCount > 0) colors.destructive else colors.emerald
            StudioInteractiveSurface(
                onClick = { showSandboxConsole = !showSandboxConsole },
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
                        text = if (sandboxLogs.isNotEmpty()) "Console (${sandboxLogs.size})" else "Console",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (showSandboxConsole || sandboxErrorCount > 0) consoleTint else colors.foreground,
                    )
                }
            }

            StudioInteractiveSurface(
                onClick = {
                    buildError = null
                    reloadNonce += 1
                },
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

        // Active Daytona Cloud VM URL Bar
        AnimatedVisibility(visible = useCloudVmPreview && cloudUrlWithToken != null) {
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
                Text(
                    text = workspace.daytonaPreviewUrl.orEmpty(),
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
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("daytona-preview-url", cloudUrlWithToken.orEmpty()))
                        copiedPreviewUrl = true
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
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }
                StudioInteractiveSurface(
                    onClick = {
                        runCatching { uriHandler.openUri(cloudUrlWithToken.orEmpty()) }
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
                        )
                    }
                }
            }
        }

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
                                onFixWithAi(err, workspace.plan?.title ?: "Emergent Workspace")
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

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.background)
                .padding(if (viewport == IdeViewport.FULL) 0.dp else 12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            val targetWidth = when (viewport) {
                IdeViewport.FULL -> maxWidth
                IdeViewport.TABLET -> minOf(maxWidth, 560.dp)
                IdeViewport.MOBILE -> minOf(maxWidth, 360.dp)
            }
            val animatedWidth by animateDpAsState(
                targetValue = targetWidth,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "workspace_vp_width",
            )
            val frameShape = if (viewport == IdeViewport.FULL) RoundedCornerShape(0.dp) else RoundedCornerShape(22.dp)

            val targetTag = if (useCloudVmPreview && cloudUrlWithToken != null) {
                "url:$cloudUrlWithToken:${workspace.deployNonce}:$reloadNonce"
            } else {
                "html:$compiledHtml"
            }
            var previewLoadError by remember(targetTag) { mutableStateOf<String?>(null) }
            val previewHeaders = remember(workspace.daytonaPreviewToken) {
                buildMap {
                    put("x-daytona-skip-preview-warning", "true")
                    workspace.daytonaPreviewToken?.takeIf { it.isNotBlank() }?.let {
                        put("x-daytona-preview-token", it)
                    }
                }
            }
            Surface(
                shape = frameShape,
                color = colors.card,
                border = if (viewport == IdeViewport.FULL) null else BorderStroke(1.5.dp, colors.border),
                shadowElevation = if (viewport == IdeViewport.FULL) 0.dp else 12.dp,
                modifier = Modifier
                    .width(animatedWidth)
                    .fillMaxHeight()
                    .clip(frameShape),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (viewport != IdeViewport.FULL) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.cardElevated)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = viewport.badge,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = colors.mutedForeground,
                            )
                            Box(
                                modifier = Modifier
                                    .width(34.dp)
                                    .height(4.dp)
                                    .background(colors.border, CircleShape),
                            )
                            Text(
                                text = if (useCloudVmPreview) "DAYTONA" else "SANDBOX",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.sp,
                                color = if (useCloudVmPreview) colors.primary else colors.emerald,
                            )
                        }
                        HorizontalDivider(color = colors.border)
                    }
                    if (previewLoadError != null && useCloudVmPreview) {
                        Surface(
                            color = colors.amber.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.38f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Filled.Error, null, tint = colors.amber, modifier = Modifier.size(16.dp))
                                Text(
                                    text = previewLoadError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.foreground,
                                    modifier = Modifier.weight(1f),
                                )
                                StudioInteractiveSurface(
                                    onClick = onFetchDevLogsAndOpenTerminal,
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.secondary,
                                    borderColor = colors.border,
                                ) {
                                    Text(
                                        text = "Logs",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.foreground,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                                StudioInteractiveSurface(
                                    onClick = {
                                        previewLoadError = null
                                        reloadNonce += 1
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.primary.copy(alpha = 0.14f),
                                    borderColor = colors.primary.copy(alpha = 0.4f),
                                ) {
                                    Text(
                                        text = "Muat Ulang",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                    AndroidView(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                @Suppress("DEPRECATION")
                                run {
                                    settings.allowFileAccessFromFileURLs = false
                                    settings.allowUniversalAccessFromFileURLs = false
                                }
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                webChromeClient = WebChromeClient()
                                val allowedCloudHost = cloudUrlWithToken?.let { runCatching { Uri.parse(it).host?.lowercase() }.getOrNull() }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        val reqUri = request?.url ?: return true
                                        val scheme = reqUri.scheme?.lowercase().orEmpty()
                                        if (scheme in setOf("file", "content", "javascript", "intent", "vbscript", "data")) {
                                            return true
                                        }
                                        if (reqUri.toString() == "about:blank") return false
                                        val host = reqUri.host?.lowercase().orEmpty()
                                        if (host == "adamstudio.local") return false
                                        if (allowedCloudHost != null && host == allowedCloudHost && (scheme == "https" || (scheme == "http" && (host == "localhost" || host == "127.0.0.1")))) {
                                            return false
                                        }
                                        return true
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            val desc = error?.description?.toString().orEmpty()
                                            previewLoadError = if (desc.isNotBlank()) {
                                                "Preview VM belum merespons ($desc). Coba Muat Ulang atau cek Dev Logs."
                                            } else {
                                                "Preview VM gagal dimuat. Pastikan dev server berjalan di port $selectedPort."
                                            }
                                        }
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        errorResponse: WebResourceResponse?,
                                    ) {
                                        if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 200) >= 500) {
                                            previewLoadError = "Server VM mengembalikan HTTP ${errorResponse?.statusCode}. Periksa Dev Logs."
                                        }
                                    }
                                }
                                if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                                    WebViewCompat.addWebMessageListener(
                                        this,
                                        "AdamBridge",
                                        setOf("https://adamstudio.local"),
                                    ) { _, message, sourceOrigin, isMainFrame, _ ->
                                        if (isMainFrame && sourceOrigin.toString() == "https://adamstudio.local") {
                                            val raw = message.data ?: return@addWebMessageListener
                                            dispatchWorkspaceBridgeMessage(
                                                raw = raw,
                                                mainHandler = mainHandler,
                                                onBuildError = { err ->
                                                    buildError = err
                                                    sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), "error", err))
                                                },
                                                onBuildOk = { buildError = null },
                                                onConsole = { lvl, msg ->
                                                    sandboxLogs.add(WorkspaceConsoleEntry(StudioFormatUtils.generateId(), lvl, msg))
                                                },
                                            )
                                        }
                                    }
                                }
                                tag = targetTag
                                if (useCloudVmPreview && cloudUrlWithToken != null) {
                                    loadUrl(cloudUrlWithToken, previewHeaders)
                                } else {
                                    loadDataWithBaseURL("https://adamstudio.local/", compiledHtml, "text/html", "UTF-8", null)
                                }
                            }
                        },
                        update = { wv ->
                            if (wv.tag != targetTag) {
                                wv.tag = targetTag
                                previewLoadError = null
                                if (useCloudVmPreview && cloudUrlWithToken != null) {
                                    wv.loadUrl(cloudUrlWithToken, previewHeaders)
                                } else {
                                    wv.loadDataWithBaseURL("https://adamstudio.local/", compiledHtml, "text/html", "UTF-8", null)
                                }
                            }
                        },
                    )
                }
            }
        }

        // Collapsible Live Sandbox Console Drawer
        AnimatedVisibility(visible = showSandboxConsole) {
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
                                onClick = { consoleFilter = key },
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
                        if (hasDaytonaKey && !workspace.daytonaSandboxId.isNullOrBlank()) {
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
                            onClick = { sandboxLogs.clear() },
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
}
