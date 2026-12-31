package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import kotlin.math.abs

/**
 * App-agnostic, real-time navigation trail & root-screen memory for the Live Agent Harness.
 *
 * Continuously learns each foreground app's screen hierarchy from Accessibility snapshots
 * (zero hardcoded app names or package IDs):
 * - Detects structural root cues (primary bottom navigation tabs / absence of back-up arrow).
 * - Tracks navigation depth per package with cycle-aware pop on back navigation.
 * - Locates in-app root shortcut tabs matching user goals (e.g., Home / Beranda / Chats / FYP).
 * - Detects universal exit-confirmation dialogs so multi-step back never exits the active app.
 */
class LiveNavigationMemory(
    private val maxDepthPerPackage: Int = 12,
    private val maxTrackedPackages: Int = 16,
) {
    data class ScreenEntry(
        val packageName: String,
        val screenHash: Long,
        val looksLikeRoot: Boolean,
        val hasBottomNav: Boolean,
        val hasUpArrow: Boolean,
        val primaryTabLabels: List<String>,
        val topTitle: String,
        val observedAtMs: Long,
    )

    data class OriginAppRecord(
        val packageName: String,
        val toPackageName: String,
        val reason: String,
        val recordedAtMs: Long,
    )

    private val lock = Any()
    private val stacksByPackage = LinkedHashMap<String, MutableList<ScreenEntry>>()
    private val rootSignatureByPackage = HashMap<String, Long>()
    private var lastOriginApp: OriginAppRecord? = null
    @Volatile
    private var lastObservedPackage: String = ""

    fun recordScreen(
        packageName: String,
        nodes: List<IndexedScreenNode>,
        nowMs: Long = System.currentTimeMillis(),
    ): ScreenEntry? {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return null
        if (LivePrivacyGuard.isSensitivePackage(pkg)) {
            clearPackage(pkg)
            return null
        }
        val entry = analyzeScreen(pkg, nodes, nowMs)
        synchronized(lock) {
            val stack = stacksByPackage.getOrPut(pkg) { mutableListOf() }
            // Keep LRU package bound clean.
            if (stacksByPackage.size > maxTrackedPackages) {
                val oldestKey = stacksByPackage.keys.firstOrNull { it != pkg }
                if (oldestKey != null) {
                    stacksByPackage.remove(oldestKey)
                    rootSignatureByPackage.remove(oldestKey)
                }
            }
            // Refresh LRU order.
            stacksByPackage.remove(pkg)
            stacksByPackage[pkg] = stack
            lastObservedPackage = pkg

            if (entry.looksLikeRoot) {
                rootSignatureByPackage[pkg] = entry.screenHash
            }

            if (stack.isEmpty()) {
                stack.add(entry)
                return entry
            }

            val top = stack.last()
            if (top.screenHash == entry.screenHash) {
                stack[stack.lastIndex] = entry
                return entry
            }

            // Cycle-aware pop: if we returned to an earlier screen in the stack, unwind to it.
            val existingIdx = stack.indexOfLast { it.screenHash == entry.screenHash }
            if (existingIdx >= 0) {
                while (stack.size > existingIdx + 1) {
                    stack.removeAt(stack.lastIndex)
                }
                stack[stack.lastIndex] = entry
                return entry
            }

            // Switching directly to another primary root tab collapses sub-screen depth back to 0.
            if (entry.looksLikeRoot && stack.first().looksLikeRoot) {
                stack.clear()
                stack.add(entry)
                return entry
            }

            if (stack.size >= maxDepthPerPackage) {
                // Keep index 0 (root anchor) intact when bounding depth.
                if (stack.size > 1) stack.removeAt(1)
            }
            stack.add(entry)
        }
        return entry
    }

    fun currentDepth(packageName: String): Int = synchronized(lock) {
        val stack = stacksByPackage[packageName.trim()] ?: return@synchronized -1
        if (stack.isEmpty()) -1 else (stack.size - 1).coerceAtLeast(0)
    }

    fun hasSeenRoot(packageName: String): Boolean = synchronized(lock) {
        val pkg = packageName.trim()
        rootSignatureByPackage.containsKey(pkg) ||
            (stacksByPackage[pkg]?.firstOrNull()?.looksLikeRoot == true)
    }

    fun isAtLikelyRoot(
        packageName: String,
        nodes: List<IndexedScreenNode>,
    ): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || nodes.isEmpty()) return false
        val analyzed = analyzeScreen(pkg, nodes, 0L)
        if (analyzed.looksLikeRoot) return true
        if (analyzed.hasUpArrow) return false
        val recordedRoot = synchronized(lock) { rootSignatureByPackage[pkg] }
        return recordedRoot != null && recordedRoot == analyzed.screenHash
    }

    fun latestEntry(packageName: String): ScreenEntry? = synchronized(lock) {
        stacksByPackage[packageName.trim()]?.lastOrNull()
    }

    fun recordAppTransition(
        fromPackage: String,
        toPackage: String = "",
        reason: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ) = synchronized(lock) {
        val from = fromPackage.trim()
        val to = toPackage.trim()
        if (from.isEmpty() || LivePrivacyGuard.isSensitivePackage(from)) return@synchronized
        if (to.isNotEmpty() && from.equals(to, ignoreCase = true)) return@synchronized
        lastOriginApp = OriginAppRecord(
            packageName = from,
            toPackageName = to,
            reason = reason.trim().take(80),
            recordedAtMs = nowMs,
        )
    }

    fun lastOriginAppBeforeJump(
        maxAgeMs: Long = DEFAULT_ORIGIN_APP_TTL_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): OriginAppRecord? = synchronized(lock) {
        val rec = lastOriginApp ?: return@synchronized null
        if (rec.recordedAtMs > 0L && (nowMs - rec.recordedAtMs) > maxAgeMs) {
            lastOriginApp = null
            return@synchronized null
        }
        rec
    }

    fun clearOriginApp() = synchronized(lock) {
        lastOriginApp = null
    }

    fun buildContextSummary(packageName: String = lastObservedPackage): String = synchronized(lock) {
        val pkg = packageName.trim().ifBlank { lastObservedPackage }
        if (pkg.isEmpty()) return ""
        val stack = stacksByPackage[pkg] ?: return@synchronized ""
        val top = stack.lastOrNull() ?: return@synchronized ""
        val depth = (stack.size - 1).coerceAtLeast(0)
        val tabs = top.primaryTabLabels.take(5).joinToString(",")
        val origin = lastOriginApp?.takeIf {
            !it.packageName.equals(pkg, ignoreCase = true)
        }
        buildString {
            append("pkg=$pkg depth=$depth atRoot=${top.looksLikeRoot}")
            if (top.topTitle.isNotBlank()) append(" title=\"${top.topTitle.take(40)}\"")
            if (tabs.isNotEmpty()) append(" rootTabs=[$tabs]")
            if (origin != null) append(" originApp=${origin.packageName}")
        }
    }

    fun clearPackage(packageName: String) = synchronized(lock) {
        val pkg = packageName.trim()
        stacksByPackage.remove(pkg)
        rootSignatureByPackage.remove(pkg)
        if (lastObservedPackage == pkg) lastObservedPackage = ""
        if (lastOriginApp?.packageName.equals(pkg, ignoreCase = true)) {
            lastOriginApp = null
        }
    }

    fun reset() = synchronized(lock) {
        stacksByPackage.clear()
        rootSignatureByPackage.clear()
        lastOriginApp = null
        lastObservedPackage = ""
    }

    companion object {
        const val DEFAULT_ORIGIN_APP_TTL_MS = 120_000L
        private val UP_ARROW_LABELS = setOf(
            "navigate up", "navigasi ke atas", "kembali", "back", "arrow back", "go back",
            "up", "previous", "mundur", "btn back", "iv back", "toolbar back",
        )
        private val EXIT_DIALOG_PHRASES = listOf(
            "keluar dari aplikasi", "keluar aplikasi", "yakin ingin keluar", "mau keluar",
            "tekan kembali lagi untuk keluar", "press back again to exit", "exit app",
            "exit the app", "quit app", "are you sure you want to exit",
            "do you want to exit", "tap back again to exit", "leave app",
        )
        private val GENERIC_ROOT_TAB_SYNONYMS = listOf(
            "home", "beranda", "utama", "for you", "fyp", "feed", "chat", "chats",
            "obrolan", "inbox", "pesan", "discover", "timeline",
        )
        private val VOLATILE_NUMBER_REGEX = Regex("""\b\d+(?:[.,:]\d+)*\s*[kKmMbB]?\b""")
        private val MULTI_SPACE_REGEX = Regex("""\s+""")

        private val ICON_NAV_ID_HINTS = listOf(
            "tab", "nav", "bottom", "home", "feed", "chat", "profile", "account", "menu", "inbox",
        )
        private val EXIT_DIALOG_CANCEL_TERMS = setOf("batal", "cancel", "tidak", "no", "stay", "tetap", "keep")
        private val EXIT_DIALOG_CONFIRM_TERMS = setOf("keluar", "exit", "quit", "leave", "ya", "yes", "ok", "oke", "tutup")
        private val MODAL_WINDOW_TYPE_HINTS = listOf("dialog", "alert", "popup", "modal")

        /**
         * Pure structural screen classifier usable both in continuous monitoring and
         * inside closed-loop navigation verification.
         */
        fun analyzeScreen(
            packageName: String,
            nodes: List<IndexedScreenNode>,
            nowMs: Long = 0L,
        ): ScreenEntry {
            val defaultW = LiveConfigRegistry.tuning.defaultDisplayWidthPx.coerceAtLeast(320)
            val defaultH = LiveConfigRegistry.tuning.defaultDisplayHeightPx.coerceAtLeast(480)
            val screenH = nodes.firstOrNull { it.observedScreenH > 0 }?.observedScreenH ?: defaultH
            val screenW = nodes.firstOrNull { it.observedScreenW > 0 }?.observedScreenW ?: defaultW
            val hasUpArrow = nodes.any { node -> isTopLeftUpArrowNode(node, screenW, screenH) }
            val bottomTabNodes = findPrimaryBottomNavNodes(nodes, screenH)
            val topTabNodes = findPrimaryTopTabNodes(nodes, screenH)
            val hasBottomNav = bottomTabNodes.size >= 3
            val hasPrimaryTabs = hasBottomNav || topTabNodes.size >= 3
            val tabLabels = (if (hasBottomNav) bottomTabNodes else topTabNodes)
                .mapNotNull { it.bestLabel.trim().takeIf { lbl -> lbl.isNotEmpty() && lbl.length <= 24 } }
                .distinct()
            val topTitle = nodes.firstOrNull { node ->
                val inTop = node.yNorm in 20..145 && node.xNorm in 80..850
                val lbl = node.bestLabel.trim()
                inTop && lbl.length in 2..48 && !node.editable && !isTopLeftUpArrowNode(node, screenW, screenH)
            }?.bestLabel?.trim().orEmpty()

            // A screen looks like an app root when it shows primary app tabs/bottom bar AND no sub-page back-up arrow.
            val looksLikeRoot = hasPrimaryTabs && !hasUpArrow
            val screenHash = computeStructuralHash(packageName, tabLabels, topTitle, hasBottomNav, hasUpArrow, nodes)
            return ScreenEntry(
                packageName = packageName,
                screenHash = screenHash,
                looksLikeRoot = looksLikeRoot,
                hasBottomNav = hasBottomNav,
                hasUpArrow = hasUpArrow,
                primaryTabLabels = tabLabels,
                topTitle = topTitle,
                observedAtMs = nowMs,
            )
        }

        /**
         * Universal exit-confirmation dialog detector across all Android apps.
         * Guards against false positives inside chat messages, articles, or comments by requiring
         * either a dialog/modal window type, a compact modal node tree, or a cancel+confirm action pair
         * alongside short non-prose exit prompt text.
         */
        fun isExitConfirmDialog(nodes: List<IndexedScreenNode>): Boolean {
            if (nodes.isEmpty()) return false
            val sampled = nodes.take(40)
            val shortPromptMatches = sampled.any { n ->
                val textNorm = n.text.trim().lowercase()
                val descNorm = n.desc.trim().lowercase()
                val hasShortTextMatch = textNorm.length in 6..90 && EXIT_DIALOG_PHRASES.any { textNorm.contains(it) }
                val hasShortDescMatch = descNorm.length in 6..90 && EXIT_DIALOG_PHRASES.any { descNorm.contains(it) }
                hasShortTextMatch || hasShortDescMatch
            }
            if (!shortPromptMatches) return false

            val isToastBackAgainPrompt = sampled.any { n ->
                val low = n.bestLabel.trim().lowercase()
                low.length in 10..90 && (
                    low.contains("tekan kembali lagi untuk keluar") ||
                        low.contains("press back again to exit") ||
                        low.contains("tap back again to exit")
                    )
            }
            val hasModalWindowType = sampled.any { n ->
                val wt = n.windowType.lowercase()
                MODAL_WINDOW_TYPE_HINTS.any { wt.contains(it) }
            }
            val clickableShortLabels = sampled
                .filter { it.clickable || it.checkable }
                .map { LiveElementMatcher.normalizeDynamicText(it.bestLabel) }
                .filter { it.isNotEmpty() && it.length <= 24 }
            val hasCancelBtn = clickableShortLabels.any { lbl ->
                lbl in EXIT_DIALOG_CANCEL_TERMS || lbl.split(' ').any { it in EXIT_DIALOG_CANCEL_TERMS }
            }
            val hasConfirmBtn = clickableShortLabels.any { lbl ->
                lbl in EXIT_DIALOG_CONFIRM_TERMS || lbl.split(' ').any { it in EXIT_DIALOG_CONFIRM_TERMS }
            }
            val isCompactTree = nodes.size <= 16 && sampled.none { it.text.length > 110 }
            val hasLongProseFeed = sampled.count { it.text.length > 90 } >= 2
            val isChatOrListRowLike = hasLongProseFeed && !hasModalWindowType && !(hasCancelBtn && hasConfirmBtn)
            if (isChatOrListRowLike) return false

            return hasModalWindowType ||
                (hasCancelBtn && hasConfirmBtn) ||
                isCompactTree ||
                (isToastBackAgainPrompt && nodes.size <= 24)
        }

        /**
         * Finds an immediately tappable in-app root tab/shortcut button (strictly inside the
         * bottom navigation bar or primary top tab strip, never arbitrary content rows).
         */
        fun findRootShortcutNode(
            nodes: List<IndexedScreenNode>,
            targetHint: String = "",
        ): IndexedScreenNode? {
            if (nodes.isEmpty()) return null
            val defaultH = LiveConfigRegistry.tuning.defaultDisplayHeightPx.coerceAtLeast(480)
            val screenH = nodes.firstOrNull { it.observedScreenH > 0 }?.observedScreenH ?: defaultH
            val navCandidates = (findPrimaryBottomNavNodes(nodes, screenH) + findPrimaryTopTabNodes(nodes, screenH))
                .distinctBy { it.index }
            if (navCandidates.isEmpty()) return null

            val cleanHint = targetHint.trim().lowercase()
            if (cleanHint.isNotEmpty() && cleanHint !in setOf("awal", "utama", "root", "main", "depan")) {
                val hintTerms = LiveElementMatcher.expandQueryTerms(cleanHint)
                navCandidates.firstOrNull { node ->
                    val lbl = node.bestLabel.trim().lowercase()
                    lbl.isNotEmpty() && (
                        lbl == cleanHint ||
                            LiveElementMatcher.containsWholePhrase(lbl, cleanHint) ||
                            hintTerms.any { term -> term.isNotBlank() && LiveElementMatcher.containsWholePhrase(lbl, term) }
                        )
                }?.let { return it }
            }

            // Match well-known universal root tab labels inside the primary nav bar.
            for (syn in GENERIC_ROOT_TAB_SYNONYMS) {
                navCandidates.firstOrNull { node ->
                    val lbl = node.bestLabel.trim().lowercase()
                    lbl.isNotEmpty() && (lbl == syn || LiveElementMatcher.containsWholePhrase(lbl, syn))
                }?.let { return it }
            }

            // Fallback: leftmost tab in a confirmed bottom nav bar (>=3 items) when generic root is requested.
            val bottomNav = findPrimaryBottomNavNodes(nodes, screenH)
            return if (bottomNav.size >= 3) bottomNav.minByOrNull { it.xNorm } else null
        }

        private val NON_BACK_TOP_LEFT_ID_HINTS = listOf(
            "menu", "drawer", "hamburger", "avatar", "profile", "account", "search",
            "logo", "setting", "notif", "bell", "share", "more", "overflow", "tab", "nav", "bottom",
        )

        private fun isTopLeftUpArrowNode(node: IndexedScreenNode, screenW: Int, screenH: Int): Boolean {
            if (!node.enabled || !node.clickable || node.checkable) return false
            val inTopLeft = (node.xNorm in 0..210 && node.yNorm in 0..160) ||
                (screenW > 0 && screenH > 0 && node.px <= (screenW * 0.22f).toInt() && node.py <= (screenH * 0.16f).toInt())
            if (!inTopLeft) return false
            val labelNorm = LiveElementMatcher.normalizeDynamicText(node.bestLabel)
            val idNorm = node.viewId.substringAfter(":id/", node.viewId.substringAfterLast('/')).lowercase()
            if (labelNorm in UP_ARROW_LABELS) return true
            if (labelNorm.contains("navigate up") || labelNorm.contains("navigasi ke atas") || labelNorm.contains("go back")) {
                return true
            }
            if (idNorm.contains("btn_back") || idNorm.contains("back_btn") ||
                idNorm.contains("toolbar_back") || idNorm.contains("navigate_up") ||
                idNorm == "back"
            ) {
                return true
            }
            // Catch unlabeled top-left ImageButton/ImageView back icons on sub-pages that still show bottom tabs.
            val isUnlabeled = node.text.isBlank() && node.desc.isBlank() && node.hint.isBlank()
            val clsLower = node.className.lowercase()
            val isIconWidget = clsLower.contains("imagebutton") || clsLower.contains("imageview")
            val isTopLeftCorner = (node.xNorm in 0..165 && node.yNorm in 15..150)
            val isCompact = node.rect.width() <= 0 || node.rect.height() <= 0 ||
                (screenW > 0 && screenH > 0 &&
                    node.rect.width() <= (screenW * 0.18f).toInt() &&
                    node.rect.height() <= (screenH * 0.10f).toInt())
            val idLooksNonBack = NON_BACK_TOP_LEFT_ID_HINTS.any { idNorm.contains(it) }
            return isUnlabeled && isIconWidget && isTopLeftCorner && isCompact && !idLooksNonBack
        }

        private fun findPrimaryBottomNavNodes(
            nodes: List<IndexedScreenNode>,
            screenH: Int,
        ): List<IndexedScreenNode> {
            return nodes.filter { node ->
                if (!node.enabled || !(node.clickable || node.checkable)) return@filter false
                val inBottomStrip = node.zone == LiveGeometryGuard.ZONE_BOTTOM_BAR ||
                    node.yNorm >= 830 ||
                    (screenH > 0 && node.rect.top >= (screenH * 0.80f).toInt() && node.rect.height() < (screenH * 0.16f).toInt())
                val semanticLabel = listOf(node.text, node.desc, node.hint).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                val idTail = node.viewId.substringAfterLast('/').substringAfterLast(':').lowercase()
                val hasIconNavId = semanticLabel.isEmpty() && ICON_NAV_ID_HINTS.any { idTail.contains(it) }
                val concise = (semanticLabel.isNotEmpty() && semanticLabel.length <= 28) || hasIconNavId
                val notFullWidth = node.rect.width() <= 0 || node.observedScreenW <= 0 ||
                    node.rect.width() < (node.observedScreenW * 0.42f).toInt()
                inBottomStrip && concise && notFullWidth
            }
        }

        private fun findPrimaryTopTabNodes(
            nodes: List<IndexedScreenNode>,
            screenH: Int,
        ): List<IndexedScreenNode> {
            val candidates = nodes.filter { node ->
                if (!node.enabled || !(node.clickable || node.checkable) || node.editable) return@filter false
                val inTopTabStrip = node.yNorm in 90..220 ||
                    (screenH > 0 && node.rect.top in (screenH * 0.08f).toInt()..(screenH * 0.22f).toInt() &&
                        node.rect.height() < (screenH * 0.10f).toInt())
                val lbl = node.bestLabel.trim()
                val concise = lbl.isNotEmpty() && lbl.length <= 20 && !lbl.contains("search", ignoreCase = true) && !lbl.contains("cari", ignoreCase = true)
                inTopTabStrip && concise
            }
            if (candidates.size < 3) return emptyList()
            // Keep horizontally aligned strip (within 40 normalized Y units of the median Y).
            val sortedY = candidates.map { it.yNorm }.sorted()
            val medianY = sortedY[sortedY.size / 2]
            return candidates.filter { abs(it.yNorm - medianY) <= 45 }.sortedBy { it.xNorm }
        }

        private fun computeStructuralHash(
            pkg: String,
            tabLabels: List<String>,
            topTitle: String,
            hasBottomNav: Boolean,
            hasUpArrow: Boolean,
            nodes: List<IndexedScreenNode>,
        ): Long {
            var hash = -3750763034362895579L // FNV-1a 64-bit
            val prime = 1099511628211L
            fun mix(text: String) {
                val cleaned = VOLATILE_NUMBER_REGEX.replace(text.lowercase(), "#")
                    .replace(MULTI_SPACE_REGEX, " ")
                    .trim()
                for (c in cleaned) {
                    hash = (hash xor c.code.toLong()) * prime
                }
                hash = (hash xor 0xFFL) * prime
            }
            mix(pkg)
            mix(if (hasBottomNav) "B1" else "B0")
            mix(if (hasUpArrow) "U1" else "U0")
            mix(topTitle)
            nodes.firstOrNull()?.windowType?.takeIf { it.isNotBlank() }?.let { mix("WT:$it") }
            tabLabels.take(6).forEach { mix(it) }
            // Sample up to 24 evenly distributed nodes across the whole screen (not just top 12)
            // so bottom sheets, dialogs, and sub-pages sharing a header never collide.
            val maxSamples = 24
            val stride = if (nodes.size > maxSamples) (nodes.size / maxSamples).coerceAtLeast(1) else 1
            var sampled = 0
            var idx = 0
            while (idx < nodes.size && sampled < maxSamples) {
                val node = nodes[idx]
                val idTail = node.viewId.substringAfterLast('/').substringAfterLast(':')
                val lbl = node.bestLabel.trim()
                if (lbl.isNotEmpty() && lbl.length <= 40) {
                    mix(lbl)
                    sampled++
                } else if (idTail.isNotEmpty() && node.clickable) {
                    mix(idTail)
                    sampled++
                }
                idx += stride
            }
            return hash
        }
    }
}
