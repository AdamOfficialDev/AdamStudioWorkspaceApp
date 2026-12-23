package com.adamstudio.workspace.ui.sheets

import android.annotation.SuppressLint
import android.os.Handler
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdsClick
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.WebAsset
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.VisualTarget
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.components.PulsingStatusDot
import com.adamstudio.workspace.ui.components.StudioBalancedGrid
import com.adamstudio.workspace.ui.components.StudioGradientHairline
import com.adamstudio.workspace.ui.components.StudioInteractiveSurface
import com.adamstudio.workspace.ui.sheets.workspace.IdeViewport
import com.adamstudio.workspace.ui.sheets.workspace.buildViewportScaleJs
import com.adamstudio.workspace.ui.theme.JetBrainsMonoFontFamily
import com.adamstudio.workspace.ui.theme.LocalStudioColors

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ArtifactPreviewPane(
    isPreviewable: Boolean,
    activeArtifact: ArtifactItem,
    viewport: PreviewViewport,
    onViewportChange: (PreviewViewport) -> Unit,
    inspectorEnabled: Boolean,
    onToggleInspector: () -> Unit,
    onDisableInspector: () -> Unit,
    isDarkPreview: Boolean,
    onToggleDarkPreview: () -> Unit,
    runtimeError: String?,
    onRuntimeErrorChange: (String?) -> Unit,
    reloadNonce: Int,
    onReload: () -> Unit,
    consoleLogs: SnapshotStateList<ArtifactConsoleEntry>,
    errorLogCount: Int,
    onSelectTab: (Int) -> Unit,
    onSendToWorkspace: (ArtifactItem) -> Unit,
    onFixWithAi: (String, String) -> Unit,
    onAttachVisualTarget: (VisualTarget) -> Unit,
    mainHandler: Handler,
    onWebViewReady: (WebView) -> Unit,
) {
    val colors = LocalStudioColors.current

    if (!isPreviewable) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = colors.card,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(colors.primary.copy(alpha = 0.14f), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Code, null, tint = colors.primary, modifier = Modifier.size(24.dp))
                    }
                    Text(
                        text = "Live Preview tersedia untuk Reanimate/Remotion, HTML, SVG, Mermaid, dan Markdown.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.mutedForeground,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StudioInteractiveSurface(
                            onClick = { onSelectTab(1) },
                            shape = RoundedCornerShape(12.dp),
                            color = colors.primary,
                            borderColor = colors.primary,
                            pressedScale = 0.96f,
                        ) {
                            Text(
                                text = "Buka Code Editor",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primaryForeground,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                        StudioInteractiveSurface(
                            onClick = { onSendToWorkspace(activeArtifact) },
                            shape = RoundedCornerShape(12.dp),
                            color = colors.emerald.copy(alpha = 0.15f),
                            borderColor = colors.emerald.copy(alpha = 0.45f),
                            pressedScale = 0.96f,
                        ) {
                            Text(
                                text = "Buka di IDE",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.emerald,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Preview controls bar: balanced 2-row layout (zero horizontal clipping)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardElevated)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StudioBalancedGrid(
                items = PreviewViewport.entries,
                columns = 3,
                horizontalSpacing = 6.dp,
                verticalSpacing = 6.dp,
            ) { vp ->
                val active = viewport == vp
                val pillBg by animateColorAsState(
                    targetValue = if (active) colors.primary.copy(alpha = 0.18f) else colors.secondary,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "vp_bg",
                )
                val pillBorder by animateColorAsState(
                    targetValue = if (active) colors.primary.copy(alpha = 0.6f) else colors.border,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "vp_border",
                )
                StudioInteractiveSurface(
                    onClick = { onViewportChange(vp) },
                    shape = RoundedCornerShape(9.dp),
                    color = pillBg,
                    borderColor = pillBorder,
                    pressedScale = 0.94f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("artifact_viewport_${vp.name.lowercase()}"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    ) {
                        val vpIcon = when (vp) {
                            PreviewViewport.FULL -> Icons.Filled.WebAsset
                            PreviewViewport.TABLET -> Icons.Filled.TabletAndroid
                            PreviewViewport.MOBILE -> Icons.Filled.PhoneAndroid
                        }
                        Icon(
                            vpIcon,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = if (active) colors.primary else colors.mutedForeground,
                        )
                        Text(
                            text = vp.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) colors.primary else colors.foreground,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val inspectBg by animateColorAsState(
                    targetValue = if (inspectorEnabled) colors.primary else colors.secondary,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "inspect_bg",
                )
                val inspectBorder by animateColorAsState(
                    targetValue = if (inspectorEnabled) colors.primary else colors.border,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "inspect_border",
                )
                StudioInteractiveSurface(
                    onClick = onToggleInspector,
                    shape = RoundedCornerShape(9.dp),
                    color = inspectBg,
                    borderColor = inspectBorder,
                    pressedScale = 0.94f,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("artifact_inspector_toggle"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    ) {
                        if (inspectorEnabled) {
                            PulsingStatusDot(color = colors.primaryForeground, size = 6.dp)
                        }
                        Icon(
                            Icons.Filled.AdsClick,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = if (inspectorEnabled) colors.primaryForeground else colors.foreground,
                        )
                        Text(
                            text = if (inspectorEnabled) "Inspect ON" else "Inspect",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (inspectorEnabled) colors.primaryForeground else colors.foreground,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                StudioInteractiveSurface(
                    onClick = onToggleDarkPreview,
                    shape = RoundedCornerShape(9.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    pressedScale = 0.94f,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("artifact_preview_theme_toggle"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    ) {
                        AnimatedContent(
                            targetState = isDarkPreview,
                            transitionSpec = {
                                (fadeIn(tween(130)) + scaleIn(initialScale = 0.8f))
                                    .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.8f))
                            },
                            label = "dark_toggle_icon",
                        ) { dark ->
                            Icon(
                                if (dark) Icons.Filled.DarkMode else Icons.Filled.LightMode,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = if (dark) colors.primary else colors.amber,
                            )
                        }
                        Text(
                            text = if (isDarkPreview) "Dark" else "Light",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.foreground,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                StudioInteractiveSurface(
                    onClick = onReload,
                    shape = RoundedCornerShape(9.dp),
                    color = colors.secondary,
                    borderColor = colors.border,
                    pressedScale = 0.94f,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("artifact_preview_reload"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(14.dp), tint = colors.foreground)
                        Text(
                            text = "Reload",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.foreground,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                if (consoleLogs.isNotEmpty()) {
                    val errTint = if (errorLogCount > 0) colors.destructive else colors.emerald
                    StudioInteractiveSurface(
                        onClick = { onSelectTab(3) },
                        shape = RoundedCornerShape(9.dp),
                        color = errTint.copy(alpha = 0.14f),
                        borderColor = errTint.copy(alpha = 0.45f),
                        pressedScale = 0.94f,
                        modifier = Modifier.testTag("artifact_preview_console_jump"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Filled.Terminal, null, modifier = Modifier.size(13.dp), tint = errTint)
                            Text(
                                text = "${consoleLogs.size}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                color = errTint,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(visible = runtimeError != null) {
            Surface(
                color = colors.destructive.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.destructive.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                shape = RoundedCornerShape(14.dp),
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
                            text = runtimeError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.foreground,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        StudioInteractiveSurface(
                            onClick = {
                                val err = runtimeError.orEmpty()
                                onFixWithAi(err, activeArtifact.title)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = colors.primary,
                            borderColor = colors.primary,
                            pressedScale = 0.95f,
                            modifier = Modifier.testTag("artifact_fix_with_ai_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(Icons.Filled.AutoFixHigh, null, modifier = Modifier.size(14.dp), tint = colors.primaryForeground)
                                Text(
                                    text = "Fix with AI",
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

        val previewHtml = remember(activeArtifact.content, activeArtifact.kind, isDarkPreview, reloadNonce) {
            ArtifactEngine.buildPreviewHtml(activeArtifact, isDarkPreview)
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.background)
                .padding(if (viewport == PreviewViewport.FULL) 0.dp else 12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            val containerWidthDp = maxWidth.value
            val latestViewport by rememberUpdatedState(viewport)
            val latestContainerWidthDp by rememberUpdatedState(containerWidthDp)
            val latestInspectorEnabled by rememberUpdatedState(inspectorEnabled)
            var localWebView by remember { mutableStateOf<WebView?>(null) }
            LaunchedEffect(viewport, containerWidthDp, localWebView) {
                val wv = localWebView ?: return@LaunchedEffect
                val ideVp = if (viewport == PreviewViewport.TABLET) IdeViewport.TABLET else IdeViewport.FULL
                wv.evaluateJavascript(buildViewportScaleJs(ideVp, containerWidthDp), null)
            }
            val targetWidth = when (viewport) {
                PreviewViewport.FULL -> maxWidth
                PreviewViewport.TABLET -> minOf(maxWidth, 768.dp)
                PreviewViewport.MOBILE -> minOf(maxWidth, 360.dp)
            }
            val animatedWidth by animateDpAsState(
                targetValue = targetWidth,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "artifact_vp_width",
            )
            val frameShape = if (viewport == PreviewViewport.FULL) RoundedCornerShape(0.dp) else RoundedCornerShape(22.dp)

            Surface(
                shape = frameShape,
                color = colors.card,
                border = if (viewport == PreviewViewport.FULL) null else BorderStroke(1.5.dp, colors.border),
                shadowElevation = if (viewport == PreviewViewport.FULL) 0.dp else 12.dp,
                modifier = Modifier
                    .width(animatedWidth)
                    .fillMaxHeight()
                    .clip(frameShape),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (viewport != PreviewViewport.FULL) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.cardElevated)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .background(colors.border, CircleShape),
                                )
                                Text(
                                    text = viewport.badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = colors.mutedForeground,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .width(34.dp)
                                    .height(4.dp)
                                    .background(colors.border, CircleShape),
                            )
                            Text(
                                text = if (isDarkPreview) "DARK" else "LIGHT",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.sp,
                                color = colors.mutedForeground,
                            )
                        }
                        HorizontalDivider(color = colors.border)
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
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        val reqUri = request?.url ?: return true
                                        if (reqUri.toString() == "about:blank") return false
                                        val scheme = reqUri.scheme?.lowercase().orEmpty()
                                        val host = reqUri.host?.lowercase().orEmpty()
                                        return !(scheme == "https" && host == "adamstudio.local")
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        mainHandler.post {
                                            val ideVp = if (latestViewport == PreviewViewport.TABLET) IdeViewport.TABLET else IdeViewport.FULL
                                            val vpJs = buildViewportScaleJs(ideVp, latestContainerWidthDp)
                                            val flag = if (latestInspectorEnabled) "true" else "false"
                                            view?.evaluateJavascript(
                                                "window.__setAdamInspector && window.__setAdamInspector($flag);\n$vpJs",
                                                null,
                                            )
                                        }
                                    }

                                    override fun onRenderProcessGone(
                                        view: WebView?,
                                        detail: RenderProcessGoneDetail?,
                                    ): Boolean {
                                        val crashed = detail?.didCrash() == true
                                        val msg = if (crashed) {
                                            "WebView render process crashed; preview safely isolated."
                                        } else {
                                            "WebView render process killed by system (memory); tap reload to restore."
                                        }
                                        mainHandler.post {
                                            onRuntimeErrorChange(msg)
                                            if (consoleLogs.size >= 200) consoleLogs.removeAt(0)
                                            consoleLogs.add(ArtifactConsoleEntry(StudioFormatUtils.generateId(), "error", msg))
                                        }
                                        runCatching { view?.destroy() }
                                        return true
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
                                            dispatchArtifactBridgeMessage(
                                                raw = raw,
                                                mainHandler = mainHandler,
                                                onConsole = { lvl, msg ->
                                                    if (consoleLogs.size >= 200) consoleLogs.removeAt(0)
                                                    consoleLogs.add(ArtifactConsoleEntry(StudioFormatUtils.generateId(), lvl, msg))
                                                },
                                                onError = { err ->
                                                    onRuntimeErrorChange(err)
                                                    if (consoleLogs.size >= 200) consoleLogs.removeAt(0)
                                                    consoleLogs.add(ArtifactConsoleEntry(StudioFormatUtils.generateId(), "error", err))
                                                },
                                                onElementSelected = { vt ->
                                                    onDisableInspector()
                                                    onAttachVisualTarget(vt)
                                                },
                                            )
                                        }
                                    }
                                }
                                tag = previewHtml
                                loadDataWithBaseURL("https://adamstudio.local/", previewHtml, "text/html", "UTF-8", null)
                                localWebView = this
                                onWebViewReady(this)
                            }
                        },
                        update = { wv ->
                            if (localWebView !== wv) localWebView = wv
                            onWebViewReady(wv)
                            if (wv.tag != previewHtml) {
                                wv.tag = previewHtml
                                wv.loadDataWithBaseURL("https://adamstudio.local/", previewHtml, "text/html", "UTF-8", null)
                            }
                        },
                    )
                }
            }
        }
    }
}
