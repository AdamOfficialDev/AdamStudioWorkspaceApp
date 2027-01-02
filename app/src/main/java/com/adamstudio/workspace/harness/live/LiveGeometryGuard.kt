package com.adamstudio.workspace.harness.live

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure geometric verification & anti-misclick guardrails for the Live Agent Harness.
 *
 * Centralizes real-display coordinate rounding, per-pixel portrait/landscape calibration,
 * container scroll-axis detection (vertical vs horizontal), snapshot staleness checks,
 * swipe spans, and full-screen wrapper filtering so capture, Accessibility bounds, and
 * touch injection stay aligned to 1px accuracy.
 */
object LiveGeometryGuard {

    private val NON_ALNUM_REGEX = Regex("""[\s\-_.]""")

    const val SCROLL_AXIS_VERTICAL = "vertical"
    const val SCROLL_AXIS_HORIZONTAL = "horizontal"
    const val SCROLL_AXIS_BOTH = "both"

    const val ZONE_OMNIBOX = "omnibox"
    const val ZONE_BROWSER_CHROME = "browser_chrome"
    const val ZONE_WEBVIEW_CONTENT = "webview_content"
    const val ZONE_MENU_POPUP = "menu_popup"
    const val ZONE_DIALOG = "dialog"
    const val ZONE_TOP_BAR = "top_bar"
    const val ZONE_BOTTOM_BAR = "bottom_bar"
    const val ZONE_CONTENT = "content"

    const val DEFAULT_SNAP_RADIUS_DP = 12f
    const val DEFAULT_TIE_GAP_DP = 2f
    const val DEFAULT_DENSE_NEIGHBOR_GAP_DP = 11f

    fun dpToPx(dp: Float, densityDpi: Int): Int {
        val safeDpi = densityDpi.coerceAtLeast(120)
        return (dp * (safeDpi / 160f)).roundToInt().coerceAtLeast(1)
    }

    fun isSystemStatusBarPackage(packageName: String): Boolean {
        val lower = packageName.trim().lowercase()
        val configured = LiveConfigRegistry.appCatalogConfig.systemStatusBarPackages
        return configured.any { lower.equals(it, ignoreCase = true) } || lower.endsWith(".systemui")
    }

    fun isInsideStatusBarStrip(rect: Rect, statusBarHeightPx: Int): Boolean {
        if (statusBarHeightPx <= 0) return false
        return rect.bottom <= statusBarHeightPx + 4
    }

    fun isModalOrDrawerContainer(
        className: String,
        viewId: String = "",
        roleHint: String = "",
        paneTitle: String = "",
        hasHeadingOrMenuSignals: Boolean = false,
    ): Boolean {
        val c = className.trim().lowercase()
        val v = viewId.trim().lowercase()
        val r = roleHint.trim().lowercase()
        val p = paneTitle.trim().lowercase()
        if (r.contains("dialog") || r.contains("alertdialog") || r == "menu" || r.contains("drawer") || r.contains("navigation drawer")) return true
        if (c.contains("dialog") || c.contains("popupwindow") || c.contains("drawerlayout") || c.contains("bottomsheet")) return true
        val tokenMatch = LiveConfigRegistry.appCatalogConfig.modalDrawerViewIdTokens
        if (tokenMatch.any { it.isNotBlank() && (v.contains(it) || p.contains(it)) }) return true
        return hasHeadingOrMenuSignals && (v.contains("menu") || v.contains("nav"))
    }

    /**
     * Structural interaction scope separating the browser/host shell from the active content viewport
     * and foreground overlays so duplicate controls (`Share`, overflow menu, back arrow) resolve
     * automatically without hardcoding per-button text lists.
     */
    enum class UiScope(val wireName: String) {
        AUTO("auto"),
        CONTENT("content"),
        CHROME("chrome"),
        OVERLAY("overlay"),
        ANY("any"),
    }

    fun parseUiScope(raw: String?): UiScope = when (raw?.trim()?.lowercase()) {
        "content", "web", "webview", "page", "in_page", "inpage", "isi", "halaman" -> UiScope.CONTENT
        "chrome", "browser", "toolbar", "omnibox", "shell", "bar_browser" -> UiScope.CHROME
        "overlay", "popup", "dialog", "menu", "sheet", "modal" -> UiScope.OVERLAY
        "any", "all", "semua" -> UiScope.ANY
        else -> UiScope.AUTO
    }

    private val BROWSER_HOST_SHELL_TERMS: Set<String>
        get() = LiveConfigRegistry.lexiconConfig.browserHostShellTerms.toSet()

    /** Returns true when user/model intent explicitly targets the host browser shell rather than web content. */
    fun isBrowserHostShellIntent(normIntent: String): Boolean {
        val clean = normIntent.trim().lowercase()
        if (clean.isEmpty()) return false
        return BROWSER_HOST_SHELL_TERMS.any { term ->
            LiveElementMatcher.containsWholePhrase(clean, term)
        }
    }

    /**
     * Content-First automatic scope policy:
     * - Respects explicit [requestedScope] (`content`, `chrome`, `overlay`, `any`).
     * - Otherwise, when a browser shell AND web content coexist on screen, defaults strictly to
     *   [UiScope.CONTENT] unless the intent explicitly refers to the host browser shell.
     */
    fun resolveEffectiveScope(
        requestedScope: UiScope = UiScope.AUTO,
        userIntent: String = "",
        hasBrowserChrome: Boolean,
        hasWebContent: Boolean,
        hasActiveOverlay: Boolean = false,
    ): UiScope {
        if (requestedScope != UiScope.AUTO) return requestedScope
        val normIntent = LiveElementMatcher.normalizeDynamicText(userIntent)
        if (isBrowserHostShellIntent(normIntent)) return UiScope.CHROME
        if (hasActiveOverlay) return UiScope.OVERLAY
        if (hasBrowserChrome && hasWebContent) return UiScope.CONTENT
        return UiScope.ANY
    }

    /** Returns true when a node zone belongs to browser chrome or the URL/address omnibox. */
    fun isBrowserChromeOrOmniboxZone(zone: String): Boolean {
        val clean = zone.trim().lowercase()
        return clean == ZONE_OMNIBOX || clean == ZONE_BROWSER_CHROME
    }

    /** Returns true when a node belongs structurally to a web content viewport. */
    fun isWebContentNode(zone: String, inWebView: Boolean): Boolean {
        return inWebView || zone.trim().lowercase() == ZONE_WEBVIEW_CONTENT
    }

    /** Returns true when a node belongs structurally to an active popup/dialog/sheet overlay. */
    fun isOverlayZone(zone: String): Boolean {
        val clean = zone.trim().lowercase()
        return clean == ZONE_MENU_POPUP || clean == ZONE_DIALOG
    }

    /**
     * Checks whether a raw pixel point inside a visual/media tap request is suspiciously
     * compatible with normalized 0..1000 coordinates sent by mistake into px/py
     * (e.g., y=449 on a 2400px tall screen lands in the 18.7% search bar while 44.9% is mid-feed).
     */
    fun isLikelyNormalizedCoordPassedAsPixel(
        px: Int,
        py: Int,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        if (screenW <= 1050 && screenH <= 1050) return false
        return px in 0..1000 && py in 0..1000 && (screenH >= 1400 && py < (screenH * 0.25f).toInt())
    }

    /**
     * Detects ambiguous coordinates that fall inside `0..1000` when the active frame dimension
     * is close to 1024 px (so `frame_pixel` and `normalized` values overlap nearly 1:1) without
     * an explicit `coord_space` parameter.
     */
    fun isAmbiguousFramePixelRange(
        x: Double,
        y: Double,
        frameW: Int,
        frameH: Int,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        if (x !in 0.0..1000.0 || y !in 0.0..1000.0) return false
        if (frameW == screenW && frameH == screenH) return false
        val frameLooksNearThousand = (frameW in 900..1080 && frameW != screenW) ||
            (frameH in 900..1080 && frameH != screenH)
        val screenIsLarger = screenW > 1080 || screenH > 1080
        return frameLooksNearThousand && screenIsLarger
    }

    /**
     * Computes deterministic descending Z-order sort score for accessibility windows, combining
     * active/focused flags, window type, and real Android [windowLayer] (`AccessibilityWindowInfo.layer`).
     * Passive system bars stay below interactive app windows even when their OS overlay layer is higher.
     */
    fun computeWindowSortScore(
        isActive: Boolean,
        isFocused: Boolean,
        typeScore: Int,
        windowLayer: Int,
    ): Long {
        val activeBoost = if (isActive) 1_000_000L else 0L
        val focusBoost = if (isFocused) 500_000L else 0L
        val clampedLayer = windowLayer.coerceIn(0, 9_999).toLong()
        return activeBoost + focusBoost + (typeScore.toLong() * 10_000L) + clampedLayer
    }

    data class ZOrderLayerBox(
        val rect: Rect,
        val domOrder: Int,
        val inDialogOrDrawer: Boolean,
        val blocksClicks: Boolean,
        val windowPriority: Int = 0,
        /** True only for a multi-window popup/dialog root backdrop box so it occludes lower windows without self-occluding its own children. */
        val isWindowBackdrop: Boolean = false,
    )

    /**
     * Checks whether `(px, py)` on a node is physically covered by a higher-layer overlay/drawer/dialog
     * or higher-priority window. Prevents clicking hidden background tabs/buttons underneath an open
     * modal or WebView drawer (e.g., clicking a hidden tab behind a slide-over menu).
     */
    fun isPointOccludedByHigherLayer(
        px: Int,
        py: Int,
        candidateDomOrder: Int,
        candidateInDialog: Boolean,
        candidateWindowPriority: Int,
        layers: List<ZOrderLayerBox>,
    ): Boolean {
        if (layers.isEmpty()) return false
        for (layer in layers) {
            if (!layer.blocksClicks) continue
            if (!layer.rect.contains(px, py)) continue
            if (layer.windowPriority > candidateWindowPriority) return true
            if (layer.windowPriority == candidateWindowPriority) {
                if (layer.isWindowBackdrop) continue
                if (layer.inDialogOrDrawer && !candidateInDialog) return true
                if (layer.inDialogOrDrawer == candidateInDialog && layer.domOrder > candidateDomOrder) return true
            }
        }
        return false
    }

    /**
     * Picks the safest unoccluded point inside [rect]: tries exact center first, then an interior
     * 3x3 grid (`25% / 50% / 75%`) so taps avoid overlapping sticky bars, snackbars, or cutouts.
     * Returns `null` if every candidate point inside [rect] is covered by an occluder.
     */
    fun pickSafeVisiblePointInRect(
        rect: Rect,
        screenW: Int,
        screenH: Int,
        occluders: List<Rect>,
        minTopY: Int = 0,
    ): Pair<Int, Int>? {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val left = rect.left.coerceIn(0, w - 1)
        val right = rect.right.coerceIn(left + 1, w)
        val top = rect.top.coerceIn(0, h - 1)
        val bottom = rect.bottom.coerceIn(top + 1, h)
        val rw = (right - left).coerceAtLeast(1)
        val rh = (bottom - top).coerceAtLeast(1)

        fun isClear(px: Int, py: Int): Boolean {
            if (py < minTopY) return false
            return occluders.none { it.contains(px, py) }
        }

        val cx = ((left + right) / 2).coerceIn(0, w - 1)
        val cy = ((top + bottom) / 2).coerceIn(0, h - 1)
        if (isClear(cx, cy)) return cx to cy

        val fracs = floatArrayOf(0.5f, 0.28f, 0.72f)
        for (fy in fracs) {
            for (fx in fracs) {
                val px = (left + rw * fx).roundToInt().coerceIn(0, w - 1)
                val py = (top + rh * fy).roundToInt().coerceIn(0, h - 1)
                if (isClear(px, py)) return px to py
            }
        }
        return null
    }

    private val OMNIBOX_ID_TOKENS = listOf(
        "url_bar", "location_bar", "omnibox", "address_bar", "toolbar_url",
        "url_field", "uri_bar", "mozac_browser_toolbar_url", "search_box_text",
        "browser_address", "url_edit", "omnibox_text",
    )
    private val OMNIBOX_HINT_PHRASES = listOf(
        "search or type url", "search or type web", "telusuri atau ketik alamat",
        "cari atau ketik alamat", "search or enter address", "type a url",
        "enter url", "enter web address", "search or enter web",
        "masukkan url", "ketik alamat web",
    )
    private val BROWSER_CHROME_ID_TOKENS = listOf(
        "tab_switcher", "toolbar_buttons", "menu_button", "home_button",
        "location_bar_status", "url_action_container", "browser_toolbar",
        "omnibox_results", "toolbar_container", "toolbar_shadow",
        "mozac_browser_toolbar", "tab_count", "new_tab_button",
    )
    private val DOMAIN_LIKE_REGEX = Regex("""^(?:https?://)?(?:[a-z0-9-]+\.)+[a-z]{2,}(?:/[^\s]*)?$""", RegexOption.IGNORE_CASE)

    fun isWebViewContainerClass(className: String): Boolean {
        val lower = className.trim().lowercase()
        return lower.contains("webview") ||
            lower.contains("geckoview") ||
            lower.contains("chromium") ||
            lower.contains("webkit") ||
            lower.contains("xwalk") ||
            lower.contains("blink") ||
            lower.contains("contentview")
    }

    fun isBrowserOmniboxNode(
        viewId: String,
        hint: String,
        text: String,
        desc: String,
        rect: Rect?,
        screenH: Int,
        isUriInput: Boolean = false,
    ): Boolean {
        val lowerId = viewId.lowercase()
        if (OMNIBOX_ID_TOKENS.any { lowerId.contains(it) }) {
            // Ensure search_box_text on a regular search app isn't misclassified unless in top/bottom toolbar strip.
            if (lowerId.contains("search_box_text") && rect != null && screenH > 0) {
                val inToolbarStrip = rect.bottom <= (screenH * 0.22f) || rect.top >= (screenH * 0.80f)
                if (!inToolbarStrip) return false
            }
            return true
        }
        val lowerHint = hint.lowercase()
        val lowerText = text.lowercase()
        val lowerDesc = desc.lowercase()
        if (OMNIBOX_HINT_PHRASES.any { lowerHint.contains(it) || lowerText.contains(it) || lowerDesc.contains(it) }) {
            return true
        }
        if (isUriInput && rect != null && screenH > 0) {
            val inToolbarStrip = rect.bottom <= (screenH * 0.22f) || rect.top >= (screenH * 0.80f)
            if (inToolbarStrip) return true
        }
        return false
    }

    fun isBrowserChromeNode(
        viewId: String,
        rect: Rect?,
        screenH: Int,
        hasOmniboxInWindow: Boolean,
        inWebView: Boolean,
        omniboxRect: Rect? = null,
    ): Boolean {
        if (inWebView) return false
        val lowerId = viewId.lowercase()
        if (BROWSER_CHROME_ID_TOKENS.any { lowerId.contains(it) }) return true
        if (hasOmniboxInWindow && rect != null && screenH > 0) {
            if (omniboxRect != null && omniboxRect.height() > 0) {
                val bandMargin = maxOf(24, (omniboxRect.height() * 0.6f).roundToInt())
                val sharesOmniboxBand = rect.bottom >= (omniboxRect.top - bandMargin) &&
                    rect.top <= (omniboxRect.bottom + bandMargin)
                if (sharesOmniboxBand) return true
                // Also catch bottom browser toolbar when omnibox is at top (or top strip when omnibox is at bottom).
                val omniboxIsAtTop = omniboxRect.centerY() < (screenH / 2)
                if (omniboxIsAtTop && rect.top >= (screenH * 0.88f)) return true
                if (!omniboxIsAtTop && rect.bottom <= (screenH * 0.14f)) return true
                return false
            }
            val inTopToolbar = rect.bottom <= (screenH * 0.14f)
            val inBottomToolbar = rect.top >= (screenH * 0.88f)
            if (inTopToolbar || inBottomToolbar) return true
        }
        return false
    }

    fun extractHostFromOmniboxText(rawText: String): String {
        val clean = rawText.trim()
        if (clean.isEmpty() || clean.contains(' ')) return ""
        val lower = clean.lowercase()
        if (OMNIBOX_HINT_PHRASES.any { lower.contains(it) }) return ""
        if (!DOMAIN_LIKE_REGEX.matches(clean)) return ""
        return clean
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .lowercase()
    }

    enum class CoordSpace(val wireName: String) {
        NORMALIZED("normalized"),
        PIXEL("pixel"),
        FRAME_PIXEL("frame_pixel"),
    }

    data class ResolvedPixelPoint(
        val px: Int,
        val py: Int,
        val xNorm: Int,
        val yNorm: Int,
        val coordSpace: CoordSpace,
        val frameOrientationMismatch: Boolean = false,
        val frameDimensionsMissing: Boolean = false,
    )

    data class ClickableCandidate(
        val rect: Rect,
        val label: String = "",
        val zone: String = "",
        val inWebView: Boolean = false,
    )

    data class SnapResult(
        val px: Int,
        val py: Int,
        val snapped: Boolean,
        val dx: Int,
        val dy: Int,
        val label: String = "",
        val targetRect: Rect? = null,
        val zone: String = "",
        val inWebView: Boolean = false,
    )

    fun isFrameOrientationMismatched(
        frameW: Int,
        frameH: Int,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        if (frameW <= 0 || frameH <= 0 || screenW <= 0 || screenH <= 0) return false
        if (frameW == frameH || screenW == screenH) return false
        return (frameW > frameH) != (screenW > screenH)
    }

    fun parseCoordSpace(raw: String?): CoordSpace? {
        return when (raw?.trim()?.lowercase()) {
            "pixel", "px", "display_pixel", "screen_pixel" -> CoordSpace.PIXEL
            "frame_pixel", "image_pixel", "screenshot_pixel" -> CoordSpace.FRAME_PIXEL
            "normalized", "norm", "0_1000", "real_display_0_1000" -> CoordSpace.NORMALIZED
            else -> null
        }
    }

    fun pixelToNormalizedRounded(px: Int, py: Int, screenW: Int, screenH: Int): Pair<Int, Int> {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val xNorm = Math.round((px.coerceIn(0, w).toDouble() / w.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        val yNorm = Math.round((py.coerceIn(0, h).toDouble() / h.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
        return xNorm to yNorm
    }

    fun normalizedToPixel(xNorm: Double, yNorm: Double, screenW: Int, screenH: Int): Pair<Int, Int> {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val clampedX = xNorm.coerceIn(0.0, 1000.0)
        val clampedY = yNorm.coerceIn(0.0, 1000.0)
        val px = Math.round((clampedX / 1000.0) * w).toInt().coerceIn(0, w - 1)
        val py = Math.round((clampedY / 1000.0) * h).toInt().coerceIn(0, h - 1)
        return px to py
    }

    /**
     * Resolves an input coordinate pair to exact physical display pixels `(px, py)` calibrated for
     * active [screenW] x [screenH] (supporting both Portrait & Landscape) and optional screenshot/stream
     * [frameW] x [frameH].
     *
     * Priority:
     * 1. Explicit [px]/[py] always resolve 1:1 in physical display pixel space (`PIXEL`).
     * 2. Explicit [coordSpaceRaw] (`"pixel"`, `"frame_pixel"`, `"normalized"`).
     * 3. Auto mode when [coordSpaceRaw] is blank/`"auto"`: if either [x] or [y] exceeds `1000.0`,
     *    both values are treated as raw physical display pixels so per-pixel coordinates on e.g.
     *    `1080x2400` or `2400x1080` never get crushed to edge `1000`.
     */
    fun resolvePointToPixel(
        x: Double? = null,
        y: Double? = null,
        px: Double? = null,
        py: Double? = null,
        coordSpaceRaw: String? = null,
        screenW: Int,
        screenH: Int,
        frameW: Int = 0,
        frameH: Int = 0,
    ): ResolvedPixelPoint? {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)

        val explicitSpace = parseCoordSpace(coordSpaceRaw)

        if (px != null && !px.isNaN() && py != null && !py.isNaN()) {
            if (explicitSpace == CoordSpace.NORMALIZED) {
                val (nxPx, nyPx) = normalizedToPixel(px, py, w, h)
                val (nx, ny) = pixelToNormalizedRounded(nxPx, nyPx, w, h)
                return ResolvedPixelPoint(
                    px = nxPx,
                    py = nyPx,
                    xNorm = nx,
                    yNorm = ny,
                    coordSpace = CoordSpace.NORMALIZED,
                )
            }
            if (explicitSpace == CoordSpace.FRAME_PIXEL) {
                if (frameW > 0 && frameH > 0) {
                    val orientationMismatch = isFrameOrientationMismatched(frameW, frameH, w, h)
                    val scaledX = ((px / frameW.toDouble()) * w.toDouble()).roundToInt().coerceIn(0, w - 1)
                    val scaledY = ((py / frameH.toDouble()) * h.toDouble()).roundToInt().coerceIn(0, h - 1)
                    val (nx, ny) = pixelToNormalizedRounded(scaledX, scaledY, w, h)
                    return ResolvedPixelPoint(
                        px = scaledX,
                        py = scaledY,
                        xNorm = nx,
                        yNorm = ny,
                        coordSpace = CoordSpace.FRAME_PIXEL,
                        frameOrientationMismatch = orientationMismatch,
                    )
                }
                val safePx = px.roundToInt().coerceIn(0, w - 1)
                val safePy = py.roundToInt().coerceIn(0, h - 1)
                val (nx, ny) = pixelToNormalizedRounded(safePx, safePy, w, h)
                return ResolvedPixelPoint(
                    px = safePx,
                    py = safePy,
                    xNorm = nx,
                    yNorm = ny,
                    coordSpace = CoordSpace.FRAME_PIXEL,
                    frameDimensionsMissing = true,
                )
            }
            val safePx = px.roundToInt().coerceIn(0, w - 1)
            val safePy = py.roundToInt().coerceIn(0, h - 1)
            val (nx, ny) = pixelToNormalizedRounded(safePx, safePy, w, h)
            return ResolvedPixelPoint(safePx, safePy, nx, ny, CoordSpace.PIXEL)
        }

        if (x == null || x.isNaN() || y == null || y.isNaN()) return null
        val effectiveSpace = explicitSpace ?: if (x > 1000.0 || y > 1000.0) {
            CoordSpace.PIXEL
        } else {
            CoordSpace.NORMALIZED
        }

        var orientationMismatch = false
        var frameDimensionsMissing = false
        val (resolvedPx, resolvedPy, actualSpace) = when (effectiveSpace) {
            CoordSpace.PIXEL -> Triple(
                x.roundToInt().coerceIn(0, w - 1),
                y.roundToInt().coerceIn(0, h - 1),
                CoordSpace.PIXEL,
            )
            CoordSpace.FRAME_PIXEL -> {
                if (frameW > 0 && frameH > 0) {
                    orientationMismatch = isFrameOrientationMismatched(frameW, frameH, w, h)
                    val scaledX = ((x / frameW.toDouble()) * w.toDouble()).roundToInt().coerceIn(0, w - 1)
                    val scaledY = ((y / frameH.toDouble()) * h.toDouble()).roundToInt().coerceIn(0, h - 1)
                    Triple(scaledX, scaledY, CoordSpace.FRAME_PIXEL)
                } else {
                    frameDimensionsMissing = true
                    Triple(
                        x.roundToInt().coerceIn(0, w - 1),
                        y.roundToInt().coerceIn(0, h - 1),
                        CoordSpace.FRAME_PIXEL,
                    )
                }
            }
            CoordSpace.NORMALIZED -> {
                val (nxPx, nyPx) = normalizedToPixel(x, y, w, h)
                Triple(nxPx, nyPx, CoordSpace.NORMALIZED)
            }
        }
        val (nx, ny) = pixelToNormalizedRounded(resolvedPx, resolvedPy, w, h)
        return ResolvedPixelPoint(
            px = resolvedPx,
            py = resolvedPy,
            xNorm = nx,
            yNorm = ny,
            coordSpace = actualSpace,
            frameOrientationMismatch = orientationMismatch,
            frameDimensionsMissing = frameDimensionsMissing,
        )
    }

    /**
     * Scales an annotation width/height pair from [coordSpace] into physical display pixels.
     */
    fun resolveSizeToPixel(
        width: Double,
        height: Double,
        coordSpace: CoordSpace,
        screenW: Int,
        screenH: Int,
        frameW: Int = 0,
        frameH: Int = 0,
    ): Pair<Float, Float> {
        val safeW = width.coerceAtLeast(1.0)
        val safeH = height.coerceAtLeast(1.0)
        val sw = screenW.coerceAtLeast(1).toDouble()
        val sh = screenH.coerceAtLeast(1).toDouble()
        return when (coordSpace) {
            CoordSpace.NORMALIZED -> {
                ((safeW / 1000.0) * sw).toFloat() to ((safeH / 1000.0) * sh).toFloat()
            }
            CoordSpace.FRAME_PIXEL -> {
                if (frameW > 0 && frameH > 0) {
                    ((safeW / frameW.toDouble()) * sw).toFloat() to ((safeH / frameH.toDouble()) * sh).toFloat()
                } else {
                    safeW.toFloat() to safeH.toFloat()
                }
            }
            CoordSpace.PIXEL -> safeW.toFloat() to safeH.toFloat()
        }
    }

    /**
     * Safe snap-to-element for visual taps (`NORMALIZED`, `FRAME_PIXEL`, raw `PIXEL`):
     * - If `(px, py)` is already inside a compact clickable element, keep exact coords (do not yank).
     * - If `(px, py)` lands just outside (<= [maxSnapRadiusPx]) a SINGLE unambiguous compact
     *   clickable element (excluding full-screen containers and ambiguous ties), snap to its center.
     */
    fun snapPointToNearbyClickable(
        px: Int,
        py: Int,
        candidates: List<ClickableCandidate>,
        screenW: Int,
        screenH: Int,
        maxSnapRadiusPx: Int = 32,
        densityDpi: Int = 0,
    ): SnapResult {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val safePx = px.coerceIn(0, w - 1)
        val safePy = py.coerceIn(0, h - 1)
        val totalArea = w.toLong() * h.toLong()
        val maxCompactArea = (totalArea * 40L) / 100L
        val effectiveMaxSnap = if (densityDpi > 0) dpToPx(DEFAULT_SNAP_RADIUS_DP, densityDpi) else maxSnapRadiusPx
        val tieGapPx = if (densityDpi > 0) dpToPx(DEFAULT_TIE_GAP_DP, densityDpi).toDouble() else 4.0
        val denseGapPx = if (densityDpi > 0) dpToPx(DEFAULT_DENSE_NEIGHBOR_GAP_DP, densityDpi).toDouble() else 28.0
        val maxRadius = effectiveMaxSnap.coerceAtLeast(0).toDouble()

        val compact = candidates.filter { cand ->
            val r = cand.rect
            val area = r.width().toLong() * r.height().toLong()
            r.width() > 0 && r.height() > 0 &&
                !isFullScreenContainer(r, w, h) &&
                area <= maxCompactArea
        }
        if (compact.isEmpty()) {
            return SnapResult(safePx, safePy, snapped = false, dx = 0, dy = 0)
        }

        // Already inside a compact clickable element: preserve exact pixel coordinates, only attach hit label.
        val containing = compact
            .filter { it.rect.contains(safePx, safePy) }
            .minByOrNull { it.rect.width().toLong() * it.rect.height().toLong() }
        if (containing != null) {
            return SnapResult(
                px = safePx,
                py = safePy,
                snapped = false,
                dx = 0,
                dy = 0,
                label = containing.label,
                targetRect = Rect(containing.rect),
                zone = containing.zone,
                inWebView = containing.inWebView,
            )
        }

        if (maxRadius <= 0.0) {
            return SnapResult(safePx, safePy, snapped = false, dx = 0, dy = 0)
        }

        val scored = compact.mapNotNull { cand ->
            val r = cand.rect
            val distX = when {
                safePx < r.left -> r.left - safePx
                safePx > r.right -> safePx - r.right
                else -> 0
            }
            val distY = when {
                safePy < r.top -> r.top - safePy
                safePy > r.bottom -> safePy - r.bottom
                else -> 0
            }
            val edgeDist = kotlin.math.hypot(distX.toDouble(), distY.toDouble())
            if (edgeDist > maxRadius) null else cand to edgeDist
        }.sortedBy { it.second }

        if (scored.isEmpty()) {
            return SnapResult(safePx, safePy, snapped = false, dx = 0, dy = 0)
        }
        val (best, bestDist) = scored[0]
        // Ambiguous tie guard: never guess when two distinct compact buttons are nearly equidistant.
        if (scored.size >= 2 && scored[1].second - bestDist <= tieGapPx) {
            return SnapResult(safePx, safePy, snapped = false, dx = 0, dy = 0)
        }
        // Dense-list/popup guard: measure proximity to ALL neighboring compact elements (even ones outside maxRadius
        // of the tap point) so tapping slightly outside a packed menu row never gets yanked into the row.
        val r1 = best.rect
        val nearestNeighborGap = compact
            .asSequence()
            .filter { it !== best && it.rect != r1 }
            .map { other ->
                val r2 = other.rect
                val vGap = maxOf(0, maxOf(r1.top - r2.bottom, r2.top - r1.bottom))
                val hGap = maxOf(0, maxOf(r1.left - r2.right, r2.left - r1.right))
                kotlin.math.hypot(hGap.toDouble(), vGap.toDouble())
            }
            .minOrNull()
        if (nearestNeighborGap != null && nearestNeighborGap <= denseGapPx) {
            val denseNeighborCap = (nearestNeighborGap * 0.45).coerceAtLeast(4.0)
            if (bestDist > denseNeighborCap) {
                return SnapResult(safePx, safePy, snapped = false, dx = 0, dy = 0)
            }
        }
        val targetX = best.rect.centerX().coerceIn(0, w - 1)
        val targetY = best.rect.centerY().coerceIn(0, h - 1)
        return SnapResult(
            px = targetX,
            py = targetY,
            snapped = true,
            dx = targetX - safePx,
            dy = targetY - safePy,
            label = best.label,
            targetRect = Rect(best.rect),
            zone = best.zone,
            inWebView = best.inWebView,
        )
    }

    /**
     * Detects the native Android scroll axis (`"horizontal"`, `"vertical"`, or `"both"`) of a
     * scrollable container by inspecting its [AccessibilityNodeInfo] scroll actions first, then
     * class semantics (`HorizontalScrollView`, `ViewPager2`, `NumberPicker`, etc.), then bounds aspect ratio.
     */
    fun detectScrollAxis(
        actionIds: Collection<Int>,
        className: String,
        rect: Rect,
        screenH: Int = 0,
    ): String {
        val scrollLeftId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
        val scrollRightId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
        val scrollUpId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
        val scrollDownId = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id

        val hasHorizontalActions = scrollLeftId in actionIds || scrollRightId in actionIds
        val hasVerticalActions = scrollUpId in actionIds || scrollDownId in actionIds
        if (hasHorizontalActions && hasVerticalActions) return SCROLL_AXIS_BOTH
        if (hasHorizontalActions) return SCROLL_AXIS_HORIZONTAL
        if (hasVerticalActions) return SCROLL_AXIS_VERTICAL

        val lowerClass = className.trim().lowercase()
        val isHorizontalClass = lowerClass.contains("horizontalscrollview") ||
            lowerClass.contains("viewpager") ||
            lowerClass.contains("tablayout") ||
            lowerClass.contains("carousel") ||
            lowerClass.contains("workspace") ||
            lowerClass.contains("pagedview")
        val isVerticalClass = lowerClass.contains("nestedscrollview") ||
            lowerClass.contains("listview") ||
            lowerClass.contains("numberpicker") ||
            lowerClass.contains("wheel")
        if (isHorizontalClass && !isVerticalClass) return SCROLL_AXIS_HORIZONTAL
        if (isVerticalClass && !isHorizontalClass) return SCROLL_AXIS_VERTICAL

        val w = rect.width().coerceAtLeast(0)
        val h = rect.height().coerceAtLeast(0)
        if (w > 0 && h > 0) {
            val isShortHorizontalStrip = screenH > 0 && h < (screenH * 0.34f) && w > (h * 1.15f)
            if (w >= h * 1.45f || isShortHorizontalStrip) {
                return SCROLL_AXIS_HORIZONTAL
            }
        }
        return SCROLL_AXIS_VERTICAL
    }

    /**
     * Prevents thin bottom dock / hotseat / nav strips (e.g. Android home-screen app dock)
     * from hijacking generic horizontal page swipes (`left` / `right`) and pulling the cursor
     * down to the bottom edge before dragging.
     */
    fun isThinBottomEdgeStrip(
        rect: Rect,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        if (screenW <= 0 || screenH <= 0) return false
        val h = rect.height().coerceAtLeast(0)
        val w = rect.width().coerceAtLeast(0)
        if (h <= 0 || w <= 0) return false
        val isShortStrip = h < (screenH * 0.22f)
        val anchoredNearBottom = rect.top >= (screenH * 0.72f) || rect.bottom >= (screenH * 0.90f)
        return isShortStrip && anchoredNearBottom
    }

    fun axisMatchesDirection(axis: String?, direction: String): Boolean {
        val cleanDir = direction.trim().lowercase()
        val horizontal = cleanDir == "left" || cleanDir == "right"
        val vertical = cleanDir == "up" || cleanDir == "down"
        if (!horizontal && !vertical) return false
        return when (axis?.trim()?.lowercase()) {
            SCROLL_AXIS_BOTH -> true
            SCROLL_AXIS_HORIZONTAL -> horizontal
            SCROLL_AXIS_VERTICAL -> vertical
            else -> true
        }
    }

    /**
     * Scores a scrollable container candidate for [direction] while filtering out thin bottom-edge
     * strips (e.g., Home Screen app dock / hotseat) during horizontal page swipes so `left`/`right`
     * never jumps down into the dock. Returns `null` when the candidate should be skipped.
     */
    fun scoreScrollableCandidateForDirection(
        direction: String,
        axis: String?,
        rect: Rect,
        screenW: Int,
        screenH: Int,
    ): Long? {
        val cleanDir = direction.trim().lowercase()
        val horizontal = cleanDir == "left" || cleanDir == "right"
        if (horizontal && isThinBottomEdgeStrip(rect, screenW, screenH)) {
            return null
        }
        val area = rect.width().coerceAtLeast(0).toLong() * rect.height().coerceAtLeast(0).toLong()
        val axisMatches = axisMatchesDirection(axis, cleanDir)
        val aspectFit = if (horizontal) {
            rect.width() >= rect.height() * 0.75f
        } else {
            rect.height() >= rect.width() * 0.55f
        }
        val fullScreenWeight = screenW.coerceAtLeast(1).toLong() * screenH.coerceAtLeast(1).toLong()
        val largeViewportBoost = if (area >= (fullScreenWeight * 45L) / 100L) fullScreenWeight * 2L else 0L
        return area +
            (if (axisMatches) fullScreenWeight * 4L else 0L) +
            (if (aspectFit) fullScreenWeight else 0L) +
            largeViewportBoost
    }

    fun isSnapshotStale(
        snapshot: IndexedScreenNode,
        currentPrimaryPackage: String,
        currentScreenW: Int,
        currentScreenH: Int,
    ): Boolean {
        if (snapshot.observedScreenW > 0 && snapshot.observedScreenH > 0) {
            if (snapshot.observedScreenW != currentScreenW || snapshot.observedScreenH != currentScreenH) {
                return true
            }
        }
        if (snapshot.windowType == "app" &&
            snapshot.packageName.isNotBlank() &&
            currentPrimaryPackage.isNotBlank() &&
            !snapshot.packageName.equals(currentPrimaryPackage, ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    /**
     * Returns true when a node spans almost the entire viewport (e.g. a video player
     * surface or root FrameLayout), which should be penalized vs actual action buttons.
     */
    fun isFullScreenContainer(rect: Rect, screenW: Int, screenH: Int): Boolean {
        val totalArea = screenW.toLong().coerceAtLeast(1L) * screenH.toLong().coerceAtLeast(1L)
        val nodeArea = rect.width().toLong().coerceAtLeast(0L) * rect.height().toLong().coerceAtLeast(0L)
        return nodeArea >= (totalArea * 65L) / 100L
    }

    /**
     * Guards ancestor `ACTION_CLICK` / `ACTION_LONG_CLICK` traversal so clicking a non-clickable
     * button label/icon (e.g., TikTok comment button or Settings item label) never climbs into
     * a full-screen video player container or an outer scrollable `RecyclerView`/`ScrollView`.
     */
    fun shouldClimbToParentForClick(
        parentRect: Rect,
        screenW: Int,
        screenH: Int,
        parentScrollable: Boolean = false,
    ): Boolean {
        if (parentScrollable) return false
        return parentRect.width() > 0 && parentRect.height() > 0 &&
            !isFullScreenContainer(parentRect, screenW, screenH)
    }

    fun isWithinTolerance(ax: Int, ay: Int, bx: Int, by: Int, maxManhattanPx: Int): Boolean {
        return abs(ax - bx) + abs(ay - by) <= maxManhattanPx
    }

    fun compactKey(raw: String): String = raw.trim().lowercase().replace(NON_ALNUM_REGEX, "")

    data class ScrollGestureTiming(
        val moveDurationMs: Long,
        val endHoldMs: Long,
    ) {
        val totalDurationMs: Long get() = moveDurationMs + endHoldMs
    }

    enum class ScrollContainerKind {
        LIST,
        WHEEL_PICKER,
        CAROUSEL,
        VERTICAL_PAGER,
    }

    data class AdaptiveScrollProfile(
        val containerKind: ScrollContainerKind,
        val timing: ScrollGestureTiming,
        val travelFraction: Float,
        val useSingleStroke: Boolean,
    )

    fun isWheelPickerContainer(
        className: String,
        viewId: String = "",
        rect: Rect? = null,
        screenW: Int = 0,
        screenH: Int = 0,
    ): Boolean {
        val lowerClass = className.trim().lowercase()
        val lowerId = viewId.trim().lowercase()
        val semanticWheel = lowerClass.contains("numberpicker") ||
            lowerClass.contains("wheel") ||
            lowerClass.contains("timepicker") ||
            lowerClass.contains("datepicker") ||
            lowerClass.contains("picker") ||
            lowerId.contains("numberpicker") ||
            lowerId.contains("wheel") ||
            lowerId.contains("hour_picker") ||
            lowerId.contains("minute_picker") ||
            lowerId.contains("ampm") ||
            lowerId.contains("time_picker") ||
            lowerId.contains("date_picker")
        if (semanticWheel) return true

        // Narrow tall column inside a dialog/clock screen behaves like a vertical wheel roller.
        if (rect != null && screenW > 0 && screenH > 0) {
            val wFrac = rect.width().toFloat() / screenW.toFloat()
            val hFrac = rect.height().toFloat() / screenH.toFloat()
            if (wFrac in 0.08f..0.34f && hFrac in 0.10f..0.46f && rect.height() >= rect.width() * 1.15f) {
                return true
            }
        }
        return false
    }

    /**
     * Universal structural detector for full-screen vertical pager / snap feeds across ANY app
     * (short-video feeds, full-page story decks, vertical card pagers, etc.) with ZERO hardcoded
     * package names. Relies solely on scroll axis, viewport coverage, and single-dominant-item
     * or pager semantics.
     */
    fun isVerticalPagerContainer(
        className: String,
        viewId: String = "",
        rect: Rect?,
        screenW: Int,
        screenH: Int,
        scrollAxis: String = "",
        hasDominantChild: Boolean = false,
        collectionRowCount: Int = -1,
        inWebView: Boolean = false,
    ): Boolean {
        if (scrollAxis == SCROLL_AXIS_HORIZONTAL) return false
        if (rect == null || screenW <= 0 || screenH <= 0) return false
        val wFrac = rect.width().toFloat() / screenW.toFloat()
        val hFrac = rect.height().toFloat() / screenH.toFloat()
        val spansViewport = wFrac >= 0.72f && hFrac >= 0.62f
        if (!spansViewport) return false

        val lowerClass = className.trim().lowercase()
        val lowerId = viewId.trim().lowercase()
        val semanticPager = lowerClass.contains("viewpager") ||
            lowerClass.contains("verticalpager") ||
            lowerClass.contains("pager2") ||
            lowerId.contains("viewpager") ||
            lowerId.contains("vertical_pager") ||
            lowerId.contains("reel_pager") ||
            lowerId.contains("short_pager") ||
            lowerId.contains("video_pager") ||
            lowerId.contains("story_pager") ||
            lowerId.contains("feed_pager")
        if (semanticPager) return true

        // Browser/WebView containers wrap an entire webpage inside a single giant child view,
        // so structural single-dominant-child must NOT turn web feeds into fast pager flicks.
        if (inWebView || isWebViewContainerClass(className)) return false

        // Pure structural check: full-viewport vertical scroller holding a single dominant page/card.
        if (hasDominantChild) return true
        if (collectionRowCount in 1..2 && hFrac >= 0.70f) return true
        return false
    }

    /**
     * Human-adaptive scroll profile tuned per container physics:
     * - `VERTICAL_PAGER`: crisp full-screen flick with zero end-hold (`endHoldMs = 0L`) and generous
     *   vertical travel (`0.56f..0.88f`) so snap-based vertical feeds advance cleanly to the next
     *   item across ANY app without bouncing back.
     * - `WHEEL_PICKER`: zero end-hold (`endHoldMs = 0L`) so snap-to-item rollers keep real
     *   velocity past the row detent instead of bouncing back; single continuous stroke with
     *   stronger travel fraction and auto-escalation on stagnation.
     * - `CAROUSEL`: crisp horizontal flick with zero end-hold.
     * - `LIST`: gentle precision on attempt 0; escalates to smoother momentum on stagnant retries.
     */
    fun computeAdaptiveScrollProfile(
        amount: String,
        containerKind: ScrollContainerKind,
        escalationLevel: Int = 0,
    ): AdaptiveScrollProfile {
        val cleanAmt = amount.trim().lowercase()
        val esc = escalationLevel.coerceIn(0, 3)
        return when (containerKind) {
            ScrollContainerKind.VERTICAL_PAGER -> {
                val baseFrac = when (cleanAmt) {
                    "small" -> 0.56f
                    "large" -> 0.78f
                    else -> 0.68f
                }
                val travel = (baseFrac + esc * 0.08f).coerceIn(0.52f, 0.88f)
                val duration = when (cleanAmt) {
                    "small" -> (210L - esc * 20L).coerceAtLeast(135L)
                    "large" -> (150L - esc * 15L).coerceAtLeast(125L)
                    else -> (175L - esc * 20L).coerceAtLeast(130L)
                }
                AdaptiveScrollProfile(
                    containerKind = ScrollContainerKind.VERTICAL_PAGER,
                    timing = ScrollGestureTiming(moveDurationMs = duration, endHoldMs = 0L),
                    travelFraction = travel,
                    useSingleStroke = true,
                )
            }
            ScrollContainerKind.WHEEL_PICKER -> {
                val baseFrac = when (cleanAmt) {
                    "small" -> 0.44f
                    "large" -> 0.78f
                    else -> 0.62f
                }
                val travel = (baseFrac + esc * 0.10f).coerceIn(0.40f, 0.88f)
                val duration = when (cleanAmt) {
                    "small" -> (260L - esc * 25L).coerceAtLeast(180L)
                    "large" -> (310L - esc * 25L).coerceAtLeast(210L)
                    else -> (280L - esc * 25L).coerceAtLeast(190L)
                }
                AdaptiveScrollProfile(
                    containerKind = ScrollContainerKind.WHEEL_PICKER,
                    timing = ScrollGestureTiming(moveDurationMs = duration, endHoldMs = 0L),
                    travelFraction = travel,
                    useSingleStroke = true,
                )
            }
            ScrollContainerKind.CAROUSEL -> {
                val baseFrac = when (cleanAmt) {
                    "small" -> 0.48f
                    "large" -> 0.80f
                    else -> 0.64f
                }
                val travel = (baseFrac + esc * 0.08f).coerceIn(0.42f, 0.88f)
                val duration = when (cleanAmt) {
                    "small" -> (250L - esc * 20L).coerceAtLeast(175L)
                    "large" -> (320L - esc * 25L).coerceAtLeast(210L)
                    else -> (280L - esc * 20L).coerceAtLeast(190L)
                }
                AdaptiveScrollProfile(
                    containerKind = ScrollContainerKind.CAROUSEL,
                    timing = ScrollGestureTiming(moveDurationMs = duration, endHoldMs = 0L),
                    travelFraction = travel,
                    useSingleStroke = true,
                )
            }
            ScrollContainerKind.LIST -> {
                if (esc == 0) {
                    val timing = computeScrollGestureTiming(cleanAmt)
                    val frac = when (cleanAmt) {
                        "small" -> 0.18f
                        "large" -> 0.64f
                        else -> 0.42f
                    }
                    AdaptiveScrollProfile(
                        containerKind = ScrollContainerKind.LIST,
                        timing = timing,
                        travelFraction = frac,
                        useSingleStroke = false,
                    )
                } else {
                    // Escalated retry drops the velocity-killing hold so stubborn/snap lists actually move.
                    val baseFrac = when (cleanAmt) {
                        "small" -> 0.42f
                        "large" -> 0.78f
                        else -> 0.58f
                    }
                    val travel = (baseFrac + (esc - 1) * 0.14f).coerceIn(0.38f, 0.86f)
                    val duration = (340L - (esc - 1) * 45L).coerceAtLeast(210L)
                    AdaptiveScrollProfile(
                        containerKind = ScrollContainerKind.LIST,
                        timing = ScrollGestureTiming(moveDurationMs = duration, endHoldMs = 0L),
                        travelFraction = travel,
                        useSingleStroke = true,
                    )
                }
            }
        }
    }

    /**
     * Human-paced steady drag + brief end-hold before finger release so Android's
     * `VelocityTracker` drops near `0 px/s` on `ACTION_UP`, eliminating RecyclerView
     * fling overshoots while keeping transitions responsive.
     */
    fun computeScrollGestureTiming(amount: String): ScrollGestureTiming {
        return when (amount.trim().lowercase()) {
            "small" -> ScrollGestureTiming(moveDurationMs = 520L, endHoldMs = 110L)
            "large" -> ScrollGestureTiming(moveDurationMs = 820L, endHoldMs = 140L)
            else -> ScrollGestureTiming(moveDurationMs = 680L, endHoldMs = 130L)
        }
    }

    fun computeSwipeCoords(
        direction: String,
        amount: String,
        screenW: Int,
        screenH: Int,
    ): FloatArray? {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        return computeSwipeCoordsInBounds(
            direction = direction,
            amount = amount,
            containerRect = Rect(0, 0, w, h),
            screenW = w,
            screenH = h,
        )
    }

    /**
     * Computes human-measured swipe coordinates anchored safely inside [containerRect]
     * (with header/footer inset padding) so bottom sheets, side panels, dialogs, and compact
     * wheel pickers scroll smoothly without overshooting or failing touch-slop snap thresholds.
     */
    fun computeSwipeCoordsInBounds(
        direction: String,
        amount: String,
        containerRect: Rect,
        screenW: Int,
        screenH: Int,
        compactWheelMode: Boolean = false,
        fractionOverride: Float? = null,
    ): FloatArray? {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val cleanAmt = amount.trim().lowercase()

        val rawLeft = containerRect.left.coerceIn(0, w - 1)
        val rawTop = containerRect.top.coerceIn(0, h - 1)
        val rawRight = containerRect.right.coerceIn(rawLeft + 1, w)
        val rawBottom = containerRect.bottom.coerceIn(rawTop + 1, h)
        val cw = (rawRight - rawLeft).coerceAtLeast(1)
        val ch = (rawBottom - rawTop).coerceAtLeast(1)

        // Compact wheel pickers need minimal edge padding so a vertical flick actually crosses item detents.
        val edgePadX = if (compactWheelMode) {
            (cw * 0.06f).toInt().coerceIn(2, 16)
        } else {
            minOf(maxOf((w * 0.04f).toInt(), (cw * 0.08f).toInt()), (cw * 0.20f).toInt().coerceAtLeast(2))
        }
        val edgePadY = if (compactWheelMode) {
            (ch * 0.05f).toInt().coerceIn(2, 18)
        } else {
            minOf(maxOf((h * 0.05f).toInt(), (ch * 0.10f).toInt()), (ch * 0.20f).toInt().coerceAtLeast(2))
        }
        val safeLeft = (rawLeft + edgePadX).coerceIn(1, w - 2)
        val safeRight = (rawRight - edgePadX).coerceIn(safeLeft + 1, w - 1)
        val safeTop = (rawTop + edgePadY).coerceIn(1, h - 2)
        val safeBottom = (rawBottom - edgePadY).coerceIn(safeTop + 1, h - 1)

        val rawSafeW = (safeRight - safeLeft).toFloat().coerceAtLeast(1f)
        val rawSafeH = (safeBottom - safeTop).toFloat().coerceAtLeast(1f)
        val midX = safeLeft + rawSafeW * 0.5f
        val midY = safeTop + rawSafeH * 0.5f
        val safeW = rawSafeW.coerceAtLeast(40f)
        val safeH = rawSafeH.coerceAtLeast(80f)

        val defaultVFraction = if (compactWheelMode) {
            when (cleanAmt) {
                "small" -> 0.44f
                "large" -> 0.78f
                else -> 0.62f
            }
        } else {
            when (cleanAmt) {
                "small" -> 0.22f
                "large" -> 0.60f
                else -> 0.38f
            }
        }
        val defaultHFraction = if (compactWheelMode) {
            when (cleanAmt) {
                "small" -> 0.46f
                "large" -> 0.78f
                else -> 0.62f
            }
        } else {
            when (cleanAmt) {
                "small" -> 0.28f
                "large" -> 0.70f
                else -> 0.50f
            }
        }
        val vFraction = (fractionOverride ?: defaultVFraction).coerceIn(0.18f, 0.90f)
        val hFraction = (fractionOverride ?: defaultHFraction).coerceIn(0.20f, 0.90f)
        val minHalfPx = if (compactWheelMode) 48f else 24f
        val vHalf = (safeH * vFraction * 0.5f).coerceAtLeast(minHalfPx)
        val hHalf = (safeW * hFraction * 0.5f).coerceAtLeast(minHalfPx)

        val yLow = (midY + vHalf).coerceIn(safeTop.toFloat(), safeBottom.toFloat())
        val yHigh = (midY - vHalf).coerceIn(safeTop.toFloat(), safeBottom.toFloat())
        val xRight = (midX + hHalf).coerceIn(safeLeft.toFloat(), safeRight.toFloat())
        val xLeft = (midX - hHalf).coerceIn(safeLeft.toFloat(), safeRight.toFloat())

        return when (direction.trim().lowercase()) {
            "down" -> floatArrayOf(midX, yLow, midX, yHigh)
            "up" -> floatArrayOf(midX, yHigh, midX, yLow)
            "left" -> floatArrayOf(xRight, midY, xLeft, midY)
            "right" -> floatArrayOf(xLeft, midY, xRight, midY)
            else -> null
        }
    }
}
