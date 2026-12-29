package com.adamstudio.workspace.harness.live

import android.graphics.Rect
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

    private val SYNONYM_GROUPS: List<Set<String>> = listOf(
        setOf(
            "komentar",
            "komen",
            "comment",
            "comments",
            "comment_btn",
            "comment_layout",
            "comment_icon",
            "balasan",
            "reply",
            "tulis komentar",
            "tambahkan komentar",
            "baca atau tambahkan komentar",
            "read or add comments",
            "add comment",
            "write a comment",
        ),
        setOf("suka", "like", "likes", "love", "favorit", "heart", "digg", "like_btn"),
        setOf("bagikan", "share", "kirim", "send", "share_btn", "forward", "teruskan"),
        setOf("cari", "search", "telusuri", "find", "explore", "pencarian", "search_btn", "search_bar", "search_box"),
        setOf("beranda", "home", "utama", "for you", "fyp", "feed"),
        setOf("profil", "profile", "akun", "account", "saya", "me", "my profile"),
        setOf("kembali", "back", "navigate up", "mundur", "btn_back"),
        setOf("tutup", "close", "dismiss", "cancel", "batal", "silang"),
        setOf("ikuti", "follow", "subscribe", "langganan", "following", "mengikuti"),
        setOf("simpan", "save", "bookmark", "favorite", "collect", "favoritkan"),
        setOf("pesan", "chat", "dm", "inbox", "kotak masuk", "messages", "direct"),
        setOf("putar", "play", "jeda", "pause", "resume", "lanjutkan"),
        setOf("berikutnya", "next", "lanjut", "selanjutnya", "skip", "lewati"),
        setOf("sebelumnya", "previous", "prev"),
        setOf("notifikasi", "notification", "notifications", "notif", "activity", "aktivitas"),
        setOf(
            "setting",
            "settings",
            "pengaturan",
            "setelan",
            "settings and privacy",
            "pengaturan dan privasi",
            "account settings",
            "pengaturan akun",
            "privacy",
            "privasi",
            "setting_btn",
            "settings_btn",
            "settings_icon",
        ),
        setOf("menu", "opsi", "options", "more", "lainnya", "opsi lainnya", "more options", "menu_btn", "more_btn"),
        setOf("video", "reels", "shorts", "watch", "tonton"),
        setOf("tambah", "add", "create", "buat", "plus", "new", "baru"),
        setOf("kamera", "camera", "foto", "photo", "ambil foto"),
        setOf("kirim pesan", "kirim komentar", "post comment"),
        // --- Android OS, System Dialogs, Recents & Settings Synonyms ---
        setOf("izinkan", "allow", "setuju", "agree", "ok", "oke", "ya", "yes", "konfirmasi", "confirm", "lanjutkan", "continue", "terapkan", "apply", "selesai", "done"),
        setOf("saat aplikasi digunakan", "while using the app", "ketika aplikasi digunakan", "only this time", "hanya kali ini"),
        setOf("tolak", "deny", "jangan izinkan", "don't allow", "dont allow", "tidak"),
        setOf("hapus semua", "clear all", "tutup semua", "close all", "bersihkan semua", "dismiss all", "clear_all", "dismiss_all"),
        setOf("paksa berhenti", "force stop", "hentikan paksa", "force_stop"),
        setOf("info aplikasi", "app info", "tentang aplikasi", "detail aplikasi"),
        setOf("hapus cache", "clear cache", "bersihkan cache"),
        setOf("copot pemasangan", "uninstall", "hapus aplikasi"),
        setOf("mode gelap", "dark theme", "dark mode", "tema gelap", "tampilan gelap"),
        setOf("tampilan", "display", "layar & kecerahan", "display & brightness"),
        setOf("kecerahan adaptif", "adaptive brightness", "kecerahan otomatis", "auto brightness"),
        setOf("jaringan & internet", "network & internet", "jaringan", "koneksi"),
        setOf("perangkat terhubung", "connected devices", "bluetooth"),
        setOf("suara & getaran", "sound & vibration", "suara", "sound"),
        setOf("baterai", "battery", "daya", "penghemat baterai", "battery saver"),
        setOf("penyimpanan", "storage", "memori"),
        setOf("keamanan", "security", "privasi", "privacy", "keamanan & privasi", "security & privacy"),
        setOf("lokasi", "location", "gps"),
        setOf("aksesibilitas", "accessibility"),
        setOf("aplikasi", "apps", "kelola aplikasi", "manage apps"),
        setOf("tentang ponsel", "about phone", "tentang perangkat", "about device"),
        setOf("navigasi ke atas", "navigate up"),
        // --- Universal Messaging, Status/Updates, Composer & Alarm Synonyms ---
        setOf("pembaruan", "updates", "status", "status saya", "my status", "stories", "cerita"),
        setOf("buat status", "create status", "tambah status", "add status", "tulis status", "type a status", "ketik status", "status teks", "text status"),
        setOf("ketik pesan", "type a message", "tulis pesan", "write a message", "pesan baru", "new message", "keterangan", "caption", "tambah keterangan", "add a caption"),
        setOf("kirim status", "posting", "post", "unggah", "upload", "publikasikan", "publish", "send_btn", "send_button", "fab_send", "btn_send"),
        setOf("alarm", "set alarm", "tambah alarm", "add alarm", "alarm baru", "new alarm", "jam", "hour", "menit", "minute"),
        setOf("ubah", "edit", "pensil", "pencil", "compose", "tulis"),
    )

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
     * normalized match, whole-word bilingual synonyms, `viewIdResourceName`, conciseness,
     * and clickability/size weighting. Returns `0` if unrelated.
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

        if (baseScore == 0) return 0

        // Down-rank long sentences (e.g., TikTok video captions saying "jangan lupa komen guys!")
        // compared to concise UI button labels ("Comment", "Read or add comments. 1,234 comments").
        val matchedConciseLabel = (nDesc.isNotEmpty() && nDesc.split(' ').size <= 6) ||
            (nText.isNotEmpty() && nText.split(' ').size <= 5)
        val longCaptionPenalty = if (!matchedConciseLabel && baseScore < 110 && nText.split(' ').size >= 7 && nDesc.isEmpty()) 20 else 0

        val interactBoost = (if (clickable) 14 else 0) + (if (editable) 8 else 0)
        val areaPenalty = if (rect != null && LiveGeometryGuard.isFullScreenContainer(rect, screenW, screenH)) 60 else 0
        return (baseScore + interactBoost - longCaptionPenalty - areaPenalty).coerceAtLeast(1)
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
