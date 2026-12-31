package com.adamstudio.workspace.harness.live

import android.graphics.Rect
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.service.IndexedScreenNode

/**
 * Bilingual semantic element matcher for the Live Agent Harness.
 *
 * Solves real-world mobile app failures such as:
 * - TikTok / YouTube / Instagram live counters ticking every second inside `contentDescription`
 *   (e.g. `"Read or add comments. 1,234 comments"` -> `"Read or add comments. 1,235 comments"`).
 * - Indonesian voice queries targeting English app labels or `viewIdResourceName`
 *   (e.g. `"komentar"` matching `"Comment"` / `"comment_btn"` / `"Read or add comments"`).
 * - Giant full-screen video player wrappers shadowing smaller real buttons inside them.
 */
object LiveElementMatcher {

    private val DYNAMIC_COUNT_REGEX = Regex("""\b\d+(?:[.,]\d+)*\s*(?:rb|jt|k|m|b)?\b""", RegexOption.IGNORE_CASE)
    private val PUNCT_CLEAN_REGEX = Regex("""[^\p{L}\p{N}\s]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val SYNONYM_GROUPS: List<Set<String>>
        get() = LiveConfigRegistry.lexiconConfig.synonymGroups.map { it.toSet() }

    private val UNREQUESTED_MODIFIER_PENALTIES: List<Pair<Set<String>, Int>>
        get() = LiveConfigRegistry.lexiconConfig.unrequestedModifierPenalties.map { it.terms.toSet() to it.penalty }

    private val BULK_SCOPE_WORDS: Set<String>
        get() = LiveConfigRegistry.lexiconConfig.bulkScopeWords.toSet()

    private val QUERY_STOPWORDS: Set<String>
        get() = LiveConfigRegistry.lexiconConfig.queryStopwords.toSet()

    private fun extractSignificantWords(normalizedText: String): Set<String> {
        if (normalizedText.isBlank()) return emptySet()
        return normalizedText.split(' ')
            .filter { it.length >= 2 && it !in QUERY_STOPWORDS }
            .toSet()
    }

    /**
     * Strips live numbers, counts (`1.2K`, `345`, `1,234`), and punctuation so changing
     * TikTok/YouTube counters never invalidate an element's identity.
     */
    fun normalizeDynamicText(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.lowercase()
            .replace(DYNAMIC_COUNT_REGEX, " ")
            .replace(PUNCT_CLEAN_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    /**
     * Whole-word / whole-phrase containment check on already normalized lowercase text.
     * Prevents catastrophic substring bugs such as `"comment"` matching `"me"` (Profile)
     * or `"read or add comments"` matching `"add"` (Create `+`).
     */
    internal fun containsWholePhrase(normalizedHaystack: String, normalizedNeedle: String): Boolean {
        if (normalizedHaystack.isEmpty() || normalizedNeedle.isEmpty()) return false
        if (normalizedHaystack == normalizedNeedle) return true
        return " $normalizedHaystack ".contains(" $normalizedNeedle ")
    }

    /**
     * Whole-word match that also tolerates a simple English plural `'s'` suffix
     * (e.g. `"update"` <-> `"updates"`, `"app"` <-> `"apps"`, `"setting"` <-> `"settings"`)
     * without loosening short words or allowing substring false positives.
     */
    private fun containsWholeWordFlex(normalizedHaystack: String, word: String): Boolean {
        if (word.isEmpty() || normalizedHaystack.isEmpty()) return false
        if (containsWholePhrase(normalizedHaystack, word)) return true
        if (word.length >= 3 && !word.endsWith('s')) {
            if (containsWholePhrase(normalizedHaystack, "${word}s")) return true
        }
        if (word.length >= 4 && word.endsWith('s')) {
            if (containsWholePhrase(normalizedHaystack, word.dropLast(1))) return true
        }
        return false
    }

    private fun normalizeIdWords(rawViewId: String): String {
        val shortId = rawViewId.substringAfter(":id/", rawViewId.substringAfterLast('/')).trim().lowercase()
        return shortId.replace('_', ' ').replace('-', ' ').replace(MULTI_SPACE_REGEX, " ").trim()
    }

    /**
     * Expands a query into bilingual synonyms using **two-pass whole-word matching**:
     * 1. Exact term match or multi-word phrase match (prevents `"read or add comments"` from
     *    also expanding single words like `"add"` into the `create/tambah` group).
     * 2. Single-word whole-token match only if pass 1 found no group.
     */
    fun expandQueryTerms(rawQuery: String): Set<String> {
        val clean = normalizeDynamicText(rawQuery)
        val rawLower = rawQuery.trim().lowercase()
        val rawNormalizedId = rawLower.replace('_', ' ').replace('-', ' ').replace(MULTI_SPACE_REGEX, " ").trim()
        val terms = linkedSetOf<String>()
        if (rawLower.isNotEmpty()) terms.add(rawLower)
        if (clean.isNotEmpty()) terms.add(clean)

        val exactOrPhraseGroups = SYNONYM_GROUPS.filter { group ->
            group.any { g ->
                val ng = g.replace('_', ' ').replace('-', ' ').replace(MULTI_SPACE_REGEX, " ").trim()
                rawLower == g ||
                    (clean.isNotEmpty() && clean == ng) ||
                    (ng.contains(' ') && (containsWholePhrase(clean, ng) || containsWholePhrase(rawNormalizedId, ng)))
            }
        }

        if (exactOrPhraseGroups.isNotEmpty()) {
            exactOrPhraseGroups.forEach { terms.addAll(it) }
            return terms
        }

        val singleWordGroups = SYNONYM_GROUPS.filter { group ->
            group.any { g ->
                val ng = g.replace('_', ' ').replace('-', ' ').replace(MULTI_SPACE_REGEX, " ").trim()
                ng.length >= 2 && (containsWholePhrase(clean, ng) || containsWholePhrase(rawNormalizedId, ng))
            }
        }
        singleWordGroups.forEach { terms.addAll(it) }
        return terms
    }

    /**
     * Verifies whether a live Accessibility node still represents the previously indexed
     * snapshot — resilient to ticking comment/like/view counters on playing videos while
     * rejecting contradictory labels that happen to share an obfuscated `viewId`.
     */
    fun matchesSnapshotIdentity(
        snapshot: IndexedScreenNode,
        liveText: String,
        liveDesc: String,
        liveViewId: String,
        liveHint: String = "",
    ): Boolean {
        val snapText = snapshot.text.trim()
        val snapDesc = snapshot.desc.trim()
        val snapHint = snapshot.hint.trim()
        val curText = liveText.trim()
        val curDesc = liveDesc.trim()
        val curHint = liveHint.trim()

        val normSnapText = normalizeDynamicText(snapText)
        val normCurText = normalizeDynamicText(curText)
        val normSnapDesc = normalizeDynamicText(snapDesc)
        val normCurDesc = normalizeDynamicText(curDesc)
        val normSnapHint = normalizeDynamicText(snapHint)
        val normCurHint = normalizeDynamicText(curHint)

        val exactTextMatch = snapText.isNotEmpty() && curText.equals(snapText, ignoreCase = true)
        val exactDescMatch = snapDesc.isNotEmpty() && curDesc.equals(snapDesc, ignoreCase = true)
        val exactHintMatch = snapHint.isNotEmpty() && curHint.equals(snapHint, ignoreCase = true)
        val dynamicTextMatch = normSnapText.length >= 3 && normSnapText == normCurText
        val dynamicDescMatch = normSnapDesc.length >= 3 && normSnapDesc == normCurDesc
        val dynamicHintMatch = normSnapHint.length >= 3 && normSnapHint == normCurHint
        val phraseDescMatch = normSnapDesc.length >= 4 && containsWholePhrase(normCurDesc, normSnapDesc)
        val phraseTextMatch = normSnapText.length >= 4 && containsWholePhrase(normCurText, normSnapText)
        val semanticMatch = exactTextMatch || exactDescMatch || exactHintMatch ||
            dynamicTextMatch || dynamicDescMatch || dynamicHintMatch ||
            phraseDescMatch || phraseTextMatch

        if (semanticMatch) return true

        val snapViewId = snapshot.viewId.trim()
        val cleanLiveId = liveViewId.substringAfter(":id/", liveViewId.substringAfterLast('/')).trim()
        if (snapViewId.isNotEmpty() && cleanLiveId.equals(snapViewId, ignoreCase = true)) {
            val snapHasWords = normSnapText.length >= 2 || normSnapDesc.length >= 2 || normSnapHint.length >= 2
            val liveHasWords = normCurText.length >= 2 || normCurDesc.length >= 2 || normCurHint.length >= 2
            // Reject contradictory semantic labels sharing an obfuscated TikTok/RecyclerView viewId.
            return !(snapHasWords && liveHasWords)
        }

        return false
    }

    /**
     * Scores a candidate node against a user/model query using exact match, dynamic-counter
     * normalized match, whole-word bilingual synonyms, `viewIdResourceName`, unrequested
     * high-impact modifier penalties (e.g. `"Incognito"`/`"Samaran"` when user asked `"new tab"`),
     * optional browser/zone awareness, conciseness, and clickability/size weighting.
     * Returns `0` if unrelated.
     */
    fun scoreCandidate(
        query: String,
        text: String,
        desc: String,
        hint: String,
        viewId: String,
        clickable: Boolean,
        editable: Boolean,
        rect: Rect?,
        screenW: Int,
        screenH: Int,
        zone: String = "",
        inWebView: Boolean = false,
        avoidBrowserChrome: Boolean = false,
        preferWebContent: Boolean = false,
        preferBrowserChrome: Boolean = false,
    ): Int {
        val rawQ = query.trim().lowercase()
        if (rawQ.isEmpty()) return 0

        val normQ = normalizeDynamicText(rawQ)
        val expanded = expandQueryTerms(rawQ)

        val lText = text.trim().lowercase()
        val lDesc = desc.trim().lowercase()
        val lHint = hint.trim().lowercase()
        val lId = viewId.substringAfter(":id/", viewId.substringAfterLast('/')).trim().lowercase()

        val nText = normalizeDynamicText(lText)
        val nDesc = normalizeDynamicText(lDesc)
        val nHint = normalizeDynamicText(lHint)
        val nId = normalizeIdWords(viewId)

        var baseScore = when {
            lText == rawQ || lDesc == rawQ -> 120
            normQ.isNotEmpty() && (nText == normQ || nDesc == normQ) -> 112
            lHint == rawQ || (normQ.isNotEmpty() && nHint == normQ) -> 98
            lId.isNotEmpty() && (lId == rawQ || nId == normQ) -> 96
            lText.startsWith(rawQ) || lDesc.startsWith(rawQ) -> 90
            normQ.length >= 3 && (nText.startsWith(normQ) || nDesc.startsWith(normQ)) -> 86
            normQ.length >= 2 && (containsWholePhrase(nText, normQ) || containsWholePhrase(nDesc, normQ)) -> 78
            lText.contains(rawQ) && rawQ.length >= 4 -> 72
            lDesc.contains(rawQ) && rawQ.length >= 4 -> 72
            normQ.length >= 2 && containsWholePhrase(nHint, normQ) -> 60
            lId.isNotEmpty() && (lId == rawQ.replace(' ', '_') || containsWholePhrase(nId, normQ.ifBlank { rawQ })) -> 66
            else -> 0
        }

        // Bilingual synonym fallback with strict whole-word/phrase matching (critical for ID queries on EN apps).
        if (baseScore == 0 && expanded.size > 1) {
            for (term in expanded) {
                val nTerm = normalizeDynamicText(term.replace('_', ' ').replace('-', ' '))
                val idTerm = term.trim().lowercase()
                val nIdTerm = idTerm.replace('_', ' ').replace('-', ' ').replace(MULTI_SPACE_REGEX, " ").trim()
                if (nTerm.length < 2 && idTerm.length < 2) continue

                val termScore = when {
                    lText == idTerm || lDesc == idTerm -> 96
                    nTerm.isNotEmpty() && (nText == nTerm || nDesc == nTerm) -> 92
                    lId.isNotEmpty() && (lId == idTerm || nId == nIdTerm || (nIdTerm.length >= 3 && containsWholePhrase(nId, nIdTerm))) -> 84
                    nTerm.contains(' ') && (containsWholePhrase(nText, nTerm) || containsWholePhrase(nDesc, nTerm)) -> 88
                    nTerm.length >= 2 && (containsWholePhrase(nText, nTerm) || containsWholePhrase(nDesc, nTerm)) -> 76
                    nTerm.length >= 2 && containsWholePhrase(nHint, nTerm) -> 56
                    else -> 0
                }
                if (termScore > baseScore) baseScore = termScore
            }
        }

        // Multi-word token-order-independent fallback (e.g. "tab baru" vs "baru buka tab" / "update available" vs "updates available").
        val queryWords = extractSignificantWords(normQ)
        val combinedNormLabel = listOf(nText, nDesc, nHint, nId).filter { it.isNotEmpty() }.joinToString(" ")
        if (baseScore == 0 && queryWords.size >= 2 && combinedNormLabel.isNotEmpty()) {
            val matchedCount = queryWords.count { w ->
                containsWholeWordFlex(combinedNormLabel, w)
            }
            if (matchedCount == queryWords.size) {
                baseScore = 82
            }
        }

        if (baseScore == 0) return 0

        // Penalize unrequested high-impact modifiers so neutral intent ("New tab") ALWAYS beats ("New Incognito tab")
        // and non-bulk intent ("Update available") NEVER loses to ("Update all").
        val requestedNormCombined = (listOf(normQ) + expanded.map { normalizeDynamicText(it.replace('_', ' ')) })
            .joinToString(" ")
        val candidateWords = extractSignificantWords(combinedNormLabel)
        var modifierPenalty = 0
        for ((groupWords, penalty) in UNREQUESTED_MODIFIER_PENALTIES) {
            val userAskedModifier = groupWords.any { mod ->
                containsWholePhrase(requestedNormCombined, mod)
            }
            if (!userAskedModifier) {
                val candHasModifier = groupWords.any { mod ->
                    if (mod.contains(' ')) containsWholePhrase(combinedNormLabel, mod)
                    else mod in candidateWords
                }
                if (candHasModifier) {
                    modifierPenalty = maxOf(modifierPenalty, penalty)
                }
            }
        }

        // Reverse bulk-scope guard: when the user explicitly asks for bulk ("cancel semua" / "clear all"),
        // strongly penalize single-item buttons ("Cancel" / "Close" / "X") that lack a bulk word.
        val userAskedBulk = BULK_SCOPE_WORDS.any { containsWholePhrase(requestedNormCombined, it) }
        val candHasBulk = BULK_SCOPE_WORDS.any { it in candidateWords }
        if (userAskedBulk && !candHasBulk) {
            modifierPenalty = maxOf(modifierPenalty, 58)
        }

        // Bonus for full word-completeness + exact brevity on multi-word queries.
        var precisionBonus = 0
        if (queryWords.size >= 2) {
            val exactLabelWords = extractSignificantWords(if (nText.isNotEmpty()) nText else nDesc)
            if (exactLabelWords.isNotEmpty() && queryWords.all { qw -> containsWholeWordFlex(exactLabelWords.joinToString(" "), qw) }) {
                precisionBonus += 12
                if (exactLabelWords.size == queryWords.size) {
                    precisionBonus += 8
                }
            }
        }

        // Structural zone awareness (browser chrome vs web content, open popup/dialog preference).
        var zoneAdjustment = 0
        if (preferBrowserChrome) {
            if (zone == LiveGeometryGuard.ZONE_OMNIBOX || zone == LiveGeometryGuard.ZONE_BROWSER_CHROME) {
                zoneAdjustment += 28
            } else if (zone == LiveGeometryGuard.ZONE_WEBVIEW_CONTENT || inWebView) {
                zoneAdjustment -= 45
            }
        } else {
            if (avoidBrowserChrome && (zone == LiveGeometryGuard.ZONE_OMNIBOX || zone == LiveGeometryGuard.ZONE_BROWSER_CHROME)) {
                zoneAdjustment -= 85
            }
            if (preferWebContent && (zone == LiveGeometryGuard.ZONE_WEBVIEW_CONTENT || inWebView)) {
                zoneAdjustment += 22
            }
        }
        if (zone == LiveGeometryGuard.ZONE_MENU_POPUP || zone == LiveGeometryGuard.ZONE_DIALOG) {
            zoneAdjustment += 8
        }

        // Down-rank long sentences (e.g., video captions saying "jangan lupa komen guys!")
        // compared to concise UI button labels ("Comment", "Read or add comments. 1,234 comments").
        val matchedConciseLabel = (nDesc.isNotEmpty() && nDesc.split(' ').size <= 6) ||
            (nText.isNotEmpty() && nText.split(' ').size <= 5)
        val longCaptionPenalty = if (!matchedConciseLabel && baseScore < 110 && nText.split(' ').size >= 7 && nDesc.isEmpty()) 20 else 0

        val interactBoost = (if (clickable) 14 else 0) + (if (editable) 8 else 0)
        val areaPenalty = if (rect != null && LiveGeometryGuard.isFullScreenContainer(rect, screenW, screenH)) 60 else 0
        return (baseScore + interactBoost + precisionBonus + zoneAdjustment - longCaptionPenalty - areaPenalty - modifierPenalty).coerceAtLeast(1)
    }

    /**
     * Picks the best refreshed snapshot index matching a previously vanished element label
     * (used during Live Agent Harness auto-re-observe recovery while videos play/animate).
     * Excludes full-screen video player wrappers so recovery never taps the video surface.
     */
    fun findBestRecoveryNodeIndex(
        targetQuery: String,
        nodes: List<IndexedScreenNode>,
        preferredViewId: String = "",
        avoidBrowserChrome: Boolean = false,
        preferBrowserChrome: Boolean = false,
    ): Int? {
        if (targetQuery.isBlank() || nodes.isEmpty()) return null
        val cleanPrefId = preferredViewId.substringAfter(":id/", preferredViewId.substringAfterLast('/')).trim()
        return nodes
            .filterNot { node ->
                LiveGeometryGuard.isFullScreenContainer(
                    node.rect,
                    node.observedScreenW.coerceAtLeast(360),
                    node.observedScreenH.coerceAtLeast(640),
                )
            }
            .map { node ->
                val base = scoreCandidate(
                    query = targetQuery,
                    text = node.text,
                    desc = node.desc,
                    hint = node.hint,
                    viewId = node.viewId,
                    clickable = node.clickable,
                    editable = node.editable,
                    rect = node.rect,
                    screenW = node.observedScreenW.coerceAtLeast(360),
                    screenH = node.observedScreenH.coerceAtLeast(640),
                    zone = node.zone,
                    inWebView = node.inWebView,
                    avoidBrowserChrome = avoidBrowserChrome && !preferBrowserChrome,
                    preferWebContent = avoidBrowserChrome && !preferBrowserChrome,
                    preferBrowserChrome = preferBrowserChrome,
                )
                val idBonus = if (base >= 55 && cleanPrefId.isNotEmpty() && node.viewId.equals(cleanPrefId, ignoreCase = true)) 12 else 0
                node to (base + idBonus)
            }
            .filter { it.second >= 60 }
            .maxWithOrNull(
                compareBy<Pair<IndexedScreenNode, Int>> { it.second }
                    .thenBy { it.first.clickable }
                    .thenBy { -(it.first.rect.width().toLong() * it.first.rect.height().toLong()) },
            )
            ?.first
            ?.index
    }
}
