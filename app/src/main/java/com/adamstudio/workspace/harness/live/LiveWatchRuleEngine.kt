package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class LiveWatchRuleType {
    AUTO_SKIP_ADS,
    TAP_ON_APPEAR,
    NOTIFY_ON_APPEAR,
}

data class LiveWatchRule(
    val id: String = UUID.randomUUID().toString().take(8),
    val type: LiveWatchRuleType,
    val query: String = "",
    val targetPackage: String = "",
    val oneShot: Boolean = false,
    val cooldownMs: Long = DEFAULT_RULE_COOLDOWN_MS,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastTriggeredAtMs: Long = 0L,
    val triggerCount: Int = 0,
    val lastFailedAtMs: Long = 0L,
    val failureBackoffMs: Long = DEFAULT_FAILURE_BACKOFF_MS,
) {
    companion object {
        val DEFAULT_RULE_COOLDOWN_MS: Long
            get() = LiveConfigRegistry.tuning.watchRuleDefaultCooldownMs
        const val DEFAULT_FAILURE_BACKOFF_MS: Long = 1_500L
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("type", type.name.lowercase())
        .put("query", query)
        .put("targetPackage", targetPackage)
        .put("oneShot", oneShot)
        .put("triggerCount", triggerCount)
}

data class LiveWatchMatch(
    val rule: LiveWatchRule,
    val matchedNode: IndexedScreenNode,
    val matchedLabel: String,
    val shouldTap: Boolean,
)

/**
 * Thread-safe, pure-logic engine for persistent autonomous background screen watching during
 * Gemini Live sessions (e.g. continuous YouTube/TikTok ad-skipping, popup dismissal, or
 * keyword appearance alerts).
 */
class LiveWatchRuleEngine(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val rules = ConcurrentHashMap<String, LiveWatchRule>()

    @Volatile
    var onRulesChanged: (() -> Unit)? = null

    fun addOrUpdateRule(
        type: LiveWatchRuleType,
        query: String = "",
        targetPackage: String = "",
        oneShot: Boolean = false,
        cooldownMs: Long = LiveWatchRule.DEFAULT_RULE_COOLDOWN_MS,
    ): LiveWatchRule {
        val cleanQuery = query.trim()
        val cleanPkg = targetPackage.trim().lowercase()

        // Deduplicate identical active rules so repeated voice requests update cleanly instead of stacking.
        val existing = rules.values.firstOrNull { r ->
            r.type == type &&
                r.query.equals(cleanQuery, ignoreCase = true) &&
                r.targetPackage.equals(cleanPkg, ignoreCase = true)
        }
        val minCooldown = LiveConfigRegistry.tuning.watchRuleMinCooldownMs
        val maxCooldown = LiveConfigRegistry.tuning.watchRuleMaxCooldownMs
        if (existing != null) {
            val updated = existing.copy(
                oneShot = oneShot,
                cooldownMs = cooldownMs.coerceIn(minCooldown, maxCooldown),
            )
            rules[updated.id] = updated
            onRulesChanged?.invoke()
            return updated
        }

        val created = LiveWatchRule(
            type = type,
            query = cleanQuery,
            targetPackage = cleanPkg,
            oneShot = oneShot,
            cooldownMs = cooldownMs.coerceIn(minCooldown, maxCooldown),
            createdAtMs = clockMs(),
        )
        rules[created.id] = created
        onRulesChanged?.invoke()
        return created
    }

    fun removeRule(ruleId: String): Boolean {
        val removed = rules.remove(ruleId.trim()) != null
        if (removed) onRulesChanged?.invoke()
        return removed
    }

    fun clearAll(): Int {
        val count = rules.size
        rules.clear()
        if (count > 0) onRulesChanged?.invoke()
        return count
    }

    fun activeRules(): List<LiveWatchRule> = rules.values.sortedBy { it.createdAtMs }

    fun activeSummaryLabel(): String {
        val current = activeRules()
        if (current.isEmpty()) return ""
        if (current.size == 1) {
            val r = current.first()
            return when (r.type) {
                LiveWatchRuleType.AUTO_SKIP_ADS -> "Auto-Skip Iklan"
                LiveWatchRuleType.TAP_ON_APPEAR -> "Auto-Tap: ${r.query.take(18)}"
                LiveWatchRuleType.NOTIFY_ON_APPEAR -> "Pantau: ${r.query.take(18)}"
            }
        }
        return "${current.size} Pantauan Aktif"
    }

    fun toRulesJsonArray(): JSONArray = JSONArray().apply {
        activeRules().forEach { put(it.toJson()) }
    }

    /**
     * Evaluates the latest screen nodes against all active rules, respecting package filters,
     * privacy-sensitive apps, and per-rule cooldowns.
     */
    fun evaluate(
        foregroundPackage: String,
        nodes: List<IndexedScreenNode>,
    ): LiveWatchMatch? {
        if (nodes.isEmpty() || rules.isEmpty()) return null
        val fgLower = foregroundPackage.trim().lowercase()
        if (LivePrivacyGuard.isSensitivePackage(fgLower)) return null

        val now = clockMs()
        for (rule in activeRules()) {
            if (rule.targetPackage.isNotEmpty() && !fgLower.contains(rule.targetPackage)) {
                continue
            }
            if (rule.lastTriggeredAtMs > 0L && (now - rule.lastTriggeredAtMs) < rule.cooldownMs) {
                continue
            }
            if (rule.lastFailedAtMs > 0L && (now - rule.lastFailedAtMs) < rule.failureBackoffMs) {
                continue
            }

            val candidate = when (rule.type) {
                LiveWatchRuleType.AUTO_SKIP_ADS -> findActionableSkipAdNode(nodes)
                LiveWatchRuleType.TAP_ON_APPEAR -> findMatchingNode(rule.query, nodes, requireActionable = true)
                LiveWatchRuleType.NOTIFY_ON_APPEAR -> findMatchingNode(rule.query, nodes, requireActionable = false)
            } ?: continue

            val label = candidate.bestLabel.ifBlank { rule.query.ifBlank { "Skip Ad" } }
            return LiveWatchMatch(
                rule = rule,
                matchedNode = candidate,
                matchedLabel = label,
                shouldTap = rule.type != LiveWatchRuleType.NOTIFY_ON_APPEAR,
            )
        }
        return null
    }

    fun markTriggered(ruleId: String) {
        val existing = rules[ruleId] ?: return
        if (existing.oneShot) {
            rules.remove(ruleId)
            onRulesChanged?.invoke()
        } else {
            rules[ruleId] = existing.copy(
                lastTriggeredAtMs = clockMs(),
                triggerCount = existing.triggerCount + 1,
                lastFailedAtMs = 0L,
            )
        }
    }

    /**
     * Records a temporary backoff after a matched rule's tap fails so subsequent active rules
     * are evaluated on the next pass instead of starving behind the failing rule.
     */
    fun markFailed(ruleId: String) {
        val existing = rules[ruleId] ?: return
        rules[ruleId] = existing.copy(lastFailedAtMs = clockMs())
    }

    companion object {
        private val AD_COUNTDOWN_REGEX: Regex
            get() = Regex(LiveConfigRegistry.lexiconConfig.adCountdownPattern, RegexOption.IGNORE_CASE)

        private val TRAILING_BUTTON_DECOR_REGEX = Regex("""[\s>›»▸▶→|•]+$""")

        private val AD_SKIP_VIEW_ID_TOKENS: List<String>
            get() = LiveConfigRegistry.appCatalogConfig.adSkipViewIdTokens

        private val AD_SKIP_EXACT_LABELS: Set<String>
            get() = LiveConfigRegistry.lexiconConfig.adSkipExactLabels.toSet()

        private val AD_SKIP_PHRASES: List<String>
            get() = LiveConfigRegistry.lexiconConfig.adSkipPhrases

        private val SKIP_AD_NEGATION_REGEX: Regex
            get() = Regex(LiveConfigRegistry.lexiconConfig.skipAdNegationPattern, RegexOption.IGNORE_CASE)

        private val SKIP_AD_WORD_REGEX: Regex
            get() = Regex(LiveConfigRegistry.lexiconConfig.skipAdWordPattern, RegexOption.IGNORE_CASE)
        private val SKIP_VERB_REGEX: Regex
            get() = Regex(LiveConfigRegistry.lexiconConfig.skipVerbPattern, RegexOption.IGNORE_CASE)

        /**
         * Returns true when a tool query refers to skipping/dismissing an ad.
         */
        fun isSkipAdQuery(rawQuery: String): Boolean {
            val q = rawQuery.trim()
            if (q.isEmpty()) return false
            val lower = q.lowercase()
            return lower.contains("skip") ||
                lower.contains("lewati") ||
                lower.contains("iklan") ||
                lower.contains("close ad")
        }

        /**
         * Conservative check for direct voice utterances asking to skip ads automatically,
         * ignoring negated requests ("jangan skip iklan", "stop auto skip").
         */
        fun shouldAutoInstallSkipAdsRule(rawTranscript: String): Boolean {
            val clean = rawTranscript.trim()
            if (clean.length < 6) return false
            if (SKIP_AD_NEGATION_REGEX.containsMatchIn(clean)) return false
            return SKIP_AD_WORD_REGEX.containsMatchIn(clean) && SKIP_VERB_REGEX.containsMatchIn(clean)
        }

        /**
         * Finds a genuinely actionable Skip Ad button on screen while rejecting countdown labels
         * (`"Skip in 4"`, `"Lewati iklan dalam 3 detik"`, `"Ad 1 of 2"`) or full-screen video containers.
         */
        fun findActionableSkipAdNode(nodes: List<IndexedScreenNode>): IndexedScreenNode? {
            return nodes
                .asSequence()
                .filter { it.enabled }
                .filterNot { node ->
                    LiveGeometryGuard.isFullScreenContainer(
                        node.rect,
                        node.observedScreenW.coerceAtLeast(360),
                        node.observedScreenH.coerceAtLeast(640),
                    )
                }
                .mapNotNull { node ->
                    val score = scoreSkipAdNode(node)
                    if (score > 0) node to score else null
                }
                .maxWithOrNull(
                    compareBy<Pair<IndexedScreenNode, Int>> { it.second }
                        .thenBy { it.first.clickable }
                        .thenBy { -(it.first.rect.width().toLong() * it.first.rect.height().toLong()) },
                )
                ?.first
        }

        internal fun scoreSkipAdNode(node: IndexedScreenNode): Int {
            if (!node.enabled) return 0
            val lText = node.text.trim().lowercase().replace(TRAILING_BUTTON_DECOR_REGEX, "").trim()
            val lDesc = node.desc.trim().lowercase().replace(TRAILING_BUTTON_DECOR_REGEX, "").trim()
            val lId = node.viewId.substringAfter(":id/", node.viewId.substringAfterLast('/')).trim().lowercase()
            val combined = "$lText $lDesc".trim()

            // Reject countdown text before countdown ends.
            if (AD_COUNTDOWN_REGEX.containsMatchIn(combined)) return 0

            val idMatched = AD_SKIP_VIEW_ID_TOKENS.any { token -> lId.contains(token) }
            val exactLabel = lText in AD_SKIP_EXACT_LABELS || lDesc in AD_SKIP_EXACT_LABELS
            val phraseLabel = AD_SKIP_PHRASES.any { combined.contains(it) }

            if (!idMatched && !exactLabel && !phraseLabel) return 0

            // Must either be clickable itself, have a recognized skip-ad viewId, or carry a concise button label
            // (modern YouTube often nests a non-clickable TextView label inside a clickable container).
            val looksLikeButton = node.clickable ||
                idMatched ||
                (exactLabel && combined.length <= 48) ||
                (phraseLabel && combined.length <= 36)
            if (!looksLikeButton) return 0

            var score = 0
            if (exactLabel) score += 120
            else if (phraseLabel) score += 95
            if (idMatched) score += 60
            if (node.clickable) score += 25
            return score
        }

        fun findMatchingNode(
            rawQuery: String,
            nodes: List<IndexedScreenNode>,
            requireActionable: Boolean,
        ): IndexedScreenNode? {
            val clean = rawQuery.trim()
            if (clean.isEmpty()) return null
            val qLower = clean.lowercase()
            val tokens = qLower.split(Regex("""\s+""")).filter { it.length >= 2 }

            return nodes
                .asSequence()
                .filter { !requireActionable || it.enabled }
                .filterNot { node ->
                    LiveGeometryGuard.isFullScreenContainer(
                        node.rect,
                        node.observedScreenW.coerceAtLeast(360),
                        node.observedScreenH.coerceAtLeast(640),
                    )
                }
                .mapNotNull { node ->
                    val base = LiveElementMatcher.scoreCandidate(
                        query = clean,
                        text = node.text,
                        desc = node.desc,
                        hint = node.hint,
                        viewId = node.viewId,
                        clickable = node.clickable,
                        editable = node.editable,
                        rect = node.rect,
                        screenW = node.observedScreenW.coerceAtLeast(360),
                        screenH = node.observedScreenH.coerceAtLeast(640),
                    )
                    val commentFallback = if (!requireActionable) {
                        val hay = "${node.text} ${node.desc} ${node.hint}".lowercase()
                        when {
                            hay.contains(qLower) -> 75
                            tokens.isNotEmpty() && tokens.all { hay.contains(it) } -> 65
                            else -> 0
                        }
                    } else {
                        0
                    }
                    val total = maxOf(base, commentFallback)
                    if (total >= 60) node to total else null
                }
                .maxWithOrNull(
                    compareBy<Pair<IndexedScreenNode, Int>> { it.second }
                        .thenBy { it.first.clickable }
                        .thenBy { -(it.first.rect.width().toLong() * it.first.rect.height().toLong()) },
                )
                ?.first
        }
    }
}
