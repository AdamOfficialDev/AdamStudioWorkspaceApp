package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlService
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Deterministic, zero-cloud, on-device fast-path router for Gemini Live voice commands.
 *
 * Intercepts unambiguous single-step Indonesian/English device commands as soon as interim
 * or final speech transcription arrives so actions dispatch locally in < 50-100 ms across
 * all Android apps instead of waiting for cloud LLM round-trips, settle delays, or
 * sub-agent planning loops.
 */
object LiveFastCommandRouter {

    const val DEFAULT_STANDBY_MAX_AGE_MS = 10_000L
    const val DEFAULT_DEDUP_WINDOW_MS = 6_500L

    data class FastPathMatch(
        val toolName: String,
        val argsJson: String,
        val summaryLabel: String,
        val targetKey: String,
        val directStandbyNode: IndexedScreenNode? = null,
    )

    private val PUNCT_CLEAN_REGEX = Regex("""[^\p{L}\p{N}\s]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val FILLER_PREFIX_REGEX = Regex(
        """^(?:tolong|coba|please|hey|hai|halo|oke|ok|ya|yuk|bisa|langsung|cepat|cepet|sekarang|jarvis|adam)\s+""",
    )
    private val FILLER_SUFFIX_REGEX = Regex(
        """\s+(?:dong|ya|yah|sih|deh|lah|nih|aja|saja|sekarang|cepat|cepet|bos|bro|plis|please|now|quickly|fast)$""",
    )

    private val COMPOUND_MARKERS = listOf(
        " lalu ",
        " terus ",
        " kemudian ",
        " habis itu ",
        " setelah itu ",
        " dan ",
        " sambil ",
        " then ",
        " and ",
        " after that ",
        "cari ",
        "search ",
        "carikan ",
        "set alarm",
        "pasang alarm",
        "buat alarm",
        "setel alarm",
        "kirim pesan",
        "kirim chat",
        "balas pesan",
        "balas ",
        "tulis pesan",
        "ketik ",
        "send message",
        "reply to",
        "buat catatan",
        "tambah catatan",
        "bikin status",
        "upload ",
        "posting ",
        "post ",
        "beli ",
        "bayar ",
        "transfer ",
        "order ",
        "pesan ",
    )

    private val EXPLICIT_SYSTEM_SETTINGS_PHRASES = listOf(
        "pengaturan hp",
        "pengaturan android",
        "pengaturan sistem",
        "setelan hp",
        "setelan android",
        "setelan sistem",
        "setting hp",
        "setting android",
        "settings hp",
        "settings android",
        "android settings",
        "system settings",
        "phone settings",
        "device settings",
    )

    private val IN_APP_SETTINGS_KEYWORDS = listOf(
        "setelan",
        "pengaturan",
        "settings",
        "setting",
        "settingan",
        "video settings",
        "pengaturan video",
        "player settings",
    )

    private val UNRELATED_SETTINGS_LABELS = setOf(
        "pause",
        "play",
        "cast",
        "connect to a device",
        "select a device",
        "captions",
        "subtitles",
        "autoplay",
        "share",
        "like",
        "dislike",
        "subscribe",
    )

    private val OVERFLOW_MENU_QUERIES = listOf(
        "opsi lainnya",
        "more options",
        "open navigation drawer",
        "navigation drawer",
        "lainnya",
        "more",
        "menu",
        "profil",
        "profile",
        "akun",
        "account",
        "saya",
    )

    private val INTERMEDIATE_MENU_OPENER_TERMS = listOf(
        "opsi lainnya",
        "more options",
        "open navigation drawer",
        "navigation drawer",
        "drawer",
        "lainnya",
        "more",
        "menu",
        "profil",
        "profile",
        "akun",
        "account",
        "saya",
    )

    fun isCompoundUtterance(rawTranscript: String): Boolean {
        val normalized = normalizeUtterance(rawTranscript)
        if (normalized.isEmpty()) return false
        val padded = " $normalized "
        return COMPOUND_MARKERS.any { padded.contains(it) }
    }

    fun isIntermediateMenuOpenerLabel(label: String): Boolean {
        val norm = normalizeTargetKey(label)
        if (norm.isEmpty()) return false
        if (
            listOf("settings", "setting", "pengaturan", "setelan", "quality", "kualitas", "resolusi", "resolution").any { kw ->
                norm == kw || LiveElementMatcher.containsWholePhrase(norm, kw)
            }
        ) {
            return false
        }
        return INTERMEDIATE_MENU_OPENER_TERMS.any { term ->
            norm == term || LiveElementMatcher.containsWholePhrase(norm, term)
        }
    }

    private val SAVE_VIDEO_ALIASES = listOf(
        "simpan",
        "simpan gambar",
        "simpan foto",
        "simpan pin",
        "save",
        "save image",
        "save photo",
        "save pin",
        "bookmark",
        "favorit",
        "favorite",
        "add to favorites",
        "tambahkan ke favorit",
        "download",
        "unduh",
    )

    private val LIKE_ALIASES = listOf(
        "suka",
        "like",
        "love",
    )

    private val COMMENT_ALIASES = listOf(
        "komentar",
        "comment",
        "comments",
        "baca komentar",
    )

    private val SHARE_ALIASES = listOf(
        "bagikan",
        "share",
    )

    private val EXPLICIT_TAP_PREFIXES = listOf(
        "klik ",
        "ketuk ",
        "tap ",
        "pencet ",
        "tekan ",
        "click ",
        "press ",
    )

    private val VISUAL_MEDIA_TARGET_TERMS = setOf(
        "gambar", "foto", "image", "photo", "picture", "pic", "chart", "grafik",
        "screenshot", "tangkapan layar", "stiker", "sticker", "gif", "lampiran",
        "attachment", "thumbnail", "media", "video",
    )

    private val OPEN_APP_PREFIXES = listOf(
        "buka aplikasi ",
        "bukakan aplikasi ",
        "buka app ",
        "open app ",
        "open ",
        "buka ",
        "bukain ",
        "jalankan ",
        "launch ",
    )

    fun normalizeUtterance(raw: String): String {
        var text = raw.trim().lowercase()
        if (text.isEmpty()) return ""
        text = PUNCT_CLEAN_REGEX.replace(text, " ")
        text = MULTI_SPACE_REGEX.replace(text, " ").trim()
        // Strip up to 3 conversational filler prefixes/suffixes ("tolong coba buka tiktok cepat").
        repeat(3) {
            val next = FILLER_PREFIX_REGEX.replaceFirst(text, "").trim()
            if (next == text) return@repeat
            text = next
        }
        repeat(3) {
            val next = FILLER_SUFFIX_REGEX.replaceFirst(text, "").trim()
            if (next == text) return@repeat
            text = next
        }
        return text
    }

    /**
     * Attempts to resolve a single unambiguous local fast-path action from user speech.
     *
     * Returns `null` when:
     * - foreground package is sensitive (banking/wallet/password manager),
     * - utterance is a question or multi-step/compound request,
     * - utterance does not match a high-confidence single-step command.
     */
    fun match(
        rawTranscript: String,
        standbySnapshot: LiveDeviceControlService.StandbyScreenSnapshot?,
        foregroundPackageOverride: String = "",
        nowMs: Long = System.currentTimeMillis(),
        maxSnapshotAgeMs: Long = DEFAULT_STANDBY_MAX_AGE_MS,
        isInterim: Boolean = false,
        appExistsCheck: ((String) -> Boolean)? = null,
        exactAppExistsCheck: ((String) -> Boolean)? = null,
    ): FastPathMatch? {
        val rawTrimmed = rawTranscript.trim()
        if (rawTrimmed.length < 2) return null

        val activePkg = foregroundPackageOverride.ifBlank { standbySnapshot?.packageName.orEmpty() }
        if (activePkg.isNotBlank() && LivePrivacyGuard.isSensitivePackage(activePkg)) {
            return null
        }

        if (LiveInteractionModePolicy.isExplicitQuestionOrSpeechRequest(rawTrimmed)) {
            return null
        }

        val normalized = normalizeUtterance(rawTrimmed)
        if (normalized.isEmpty()) return null

        // Block compound/multi-step utterances so Gemini Live handles full plans cleanly.
        val padded = " $normalized "
        if (COMPOUND_MARKERS.any { padded.contains(it) }) {
            return null
        }

        val freshNodes = if (
            standbySnapshot != null &&
            !LivePrivacyGuard.isSensitivePackage(standbySnapshot.packageName) &&
            nowMs - standbySnapshot.capturedAtMs <= maxSnapshotAgeMs
        ) {
            standbySnapshot.nodes
        } else {
            emptyList()
        }

        // 1) OS Navigation & Close App
        matchNavigation(normalized)?.let { return it }

        // 2) System toggles (DND, Silent, Vibrate, Normal, Flashlight, Volume, Media)
        matchSystemControl(normalized)?.let { return it }

        // 3) Scroll / Swipe / Next-Previous video
        matchScroll(normalized, isInterim = isInterim)?.let { return it }

        // 4) Quick in-app video/feed actions (TikTok, Reels, YouTube, etc.)
        matchQuickFeedAction(normalized, freshNodes)?.let { return it }

        // 5) Explicit system Android settings vs in-app settings ("buka setelan" / "klik pengaturan" inside WhatsApp/Telegram/YouTube)
        matchSettingsCommand(normalized, activePkg, freshNodes, isInterim = isInterim, appExistsCheck = appExistsCheck)?.let { return it }

        // 6) Explicit visible button tap ("klik <label>", "ketuk <label>", "tap <label>", "pencet <label>")
        matchExplicitTap(normalized, freshNodes, isInterim = isInterim)?.let { return it }

        // 7) Open app ("buka <app>", "buka aplikasi <app>", "open <app>")
        matchOpenApp(
            normalized,
            freshNodes,
            isInterim = isInterim,
            appExistsCheck = appExistsCheck,
            exactAppExistsCheck = exactAppExistsCheck,
        )?.let { return it }

        return null
    }

    private fun matchNavigation(n: String): FastPathMatch? {
        if (LiveBackActionBudget.isPureBackCommand(n)) {
            if (LiveBackActionBudget.parseRequestedBackCount(n) > 1) {
                return null
            }
            return FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_GLOBAL_ACTION,
                argsJson = JSONObject().put("action", "back").toString(),
                summaryLabel = "Kembali",
                targetKey = "back",
            )
        }
        return when (n) {
            "home", "beranda", "ke home", "ke beranda", "layar utama", "go home" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_GLOBAL_ACTION,
                argsJson = JSONObject().put("action", "home").toString(),
                summaryLabel = "Beranda",
                targetKey = "home",
            )
        "recents", "recent", "recent apps", "aplikasi terakhir", "daftar aplikasi" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_GLOBAL_ACTION,
                argsJson = JSONObject().put("action", "recents").toString(),
                summaryLabel = "Recents",
                targetKey = "recents",
            )
        "tutup aplikasi", "tutup app", "close app", "keluar aplikasi", "exit app", "tutup ini", "close this app" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_GLOBAL_ACTION,
                argsJson = JSONObject().put("action", "close_app").toString(),
                summaryLabel = "Tutup aplikasi",
                targetKey = "close_app",
            )
        "hapus semua", "tutup semua aplikasi", "clear recents", "clear all apps", "close all apps" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_GLOBAL_ACTION,
                argsJson = JSONObject().put("action", "clear_recents").toString(),
                summaryLabel = "Tutup semua aplikasi",
                targetKey = "clear_recents",
            )
        else -> null
        }
    }

    private fun matchSystemControl(n: String): FastPathMatch? = when (n) {
        "aktifkan dnd", "aktifkan mode dnd", "nyalakan dnd", "nyalakan mode dnd", "mode dnd", "dnd", "dnd on", "aktifkan jangan ganggu", "aktifkan mode jangan ganggu", "jangan ganggu", "mode jangan ganggu", "aktifin dnd", "do not disturb", "do not disturb on" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_SET_RINGER_MODE,
                argsJson = JSONObject().put("mode", "dnd").toString(),
                summaryLabel = "Mode Jangan Ganggu",
                targetKey = "dnd",
            )
        "matikan dnd", "matikan mode dnd", "nonaktifkan dnd", "nonaktifkan mode dnd", "dnd off", "matikan jangan ganggu", "mode normal", "aktifkan mode normal", "normal mode", "bunyi normal", "dering normal" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_SET_RINGER_MODE,
                argsJson = JSONObject().put("mode", "normal").toString(),
                summaryLabel = "Mode Normal",
                targetKey = "normal",
            )
        "mode senyap", "aktifkan mode senyap", "senyap", "silent", "silent mode", "mode hening", "hening", "mute hp", "bisukan hp" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_SET_RINGER_MODE,
                argsJson = JSONObject().put("mode", "silent").toString(),
                summaryLabel = "Mode Senyap",
                targetKey = "silent",
            )
        "mode getar", "aktifkan mode getar", "getar", "vibrate", "vibrate mode" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_SET_RINGER_MODE,
                argsJson = JSONObject().put("mode", "vibrate").toString(),
                summaryLabel = "Mode Getar",
                targetKey = "vibrate",
            )
        "nyalakan senter", "hidupkan senter", "buka senter", "senter on", "senter", "flashlight on", "turn on flashlight", "lampu senter nyala", "aktifin senter" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_SET_FLASHLIGHT,
                argsJson = JSONObject().put("enabled", true).toString(),
                summaryLabel = "Senter ON",
                targetKey = "on",
            )
        "matikan senter", "senter off", "tutup senter", "flashlight off", "turn off flashlight", "matiin senter" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_SET_FLASHLIGHT,
                argsJson = JSONObject().put("enabled", false).toString(),
                summaryLabel = "Senter OFF",
                targetKey = "off",
            )
        "volume naik", "naikkan volume", "besarkan volume", "volume up", "keraskan suara", "kerasin suara", "besar in volume" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_ADJUST_VOLUME,
                argsJson = JSONObject().put("action", "up").toString(),
                summaryLabel = "Volume +",
                targetKey = "up",
            )
        "volume turun", "turunkan volume", "kecilkan volume", "volume down", "pelankan suara", "kecilin suara", "kecil in volume" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_ADJUST_VOLUME,
                argsJson = JSONObject().put("action", "down").toString(),
                summaryLabel = "Volume -",
                targetKey = "down",
            )
        "mute", "bisukan", "mute volume", "senyapkan suara", "diamkan suara" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_ADJUST_VOLUME,
                argsJson = JSONObject().put("action", "mute").toString(),
                summaryLabel = "Volume Mute",
                targetKey = "mute",
            )
        "unmute", "suarakan", "nyalakan suara", "buka mute" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_ADJUST_VOLUME,
                argsJson = JSONObject().put("action", "unmute").toString(),
                summaryLabel = "Volume Unmute",
                targetKey = "unmute",
            )
        "pause", "jeda", "stop musik", "stop lagu", "pause video", "jeda video", "berhenti" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_MEDIA_CONTROL,
                argsJson = JSONObject().put("action", "pause").toString(),
                summaryLabel = "Media Pause",
                targetKey = "pause",
            )
        "play", "putar", "lanjutkan video", "lanjutkan lagu", "play video", "play musik" ->
            FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_MEDIA_CONTROL,
                argsJson = JSONObject().put("action", "play").toString(),
                summaryLabel = "Media Play",
                targetKey = "play",
            )
        else -> null
    }

    private fun matchScroll(n: String, isInterim: Boolean = false): FastPathMatch? {
        val tokens = n.split(" ").filter { it.isNotBlank() }
        val smallModifiers = setOf("sedikit", "dikit", "sikit", "tipis", "pelan", "halus", "slightly", "little", "bit")
        val largeModifiers = setOf("banyak", "jauh", "banget", "penuh", "full", "far", "lot")
        val fillerTokens = setOf("aja", "saja", "dong", "ya", "deh", "sih", "coba", "tolong", "a", "please")
        val hasSmall = tokens.any { it in smallModifiers }
        val hasLarge = tokens.any { it in largeModifiers }
        val amount = when {
            hasSmall -> "small"
            hasLarge -> "large"
            else -> "medium"
        }
        val corePhrase = tokens
            .filterNot { it in smallModifiers || it in largeModifiers || it in fillerTokens }
            .joinToString(" ")
            .trim()
        if (isInterim && (corePhrase == "scroll" || corePhrase == "gulir")) {
            return null
        }
        val summarySuffix = when (amount) {
            "small" -> " (sedikit)"
            "large" -> " (jauh)"
            else -> ""
        }
        return when (corePhrase) {
            "scroll", "scroll bawah", "scroll ke bawah", "scroll down", "scroll lagi", "gulir", "gulir bawah", "gulir ke bawah",
            "swipe up", "geser ke atas", "geser atas", "lanjut", "next", "next video", "video selanjutnya", "video berikutnya", "berikutnya", "selanjutnya" ->
                FastPathMatch(
                    toolName = LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL,
                    argsJson = JSONObject().put("direction", "down").put("amount", amount).toString(),
                    summaryLabel = "Scroll bawah$summarySuffix",
                    targetKey = "down",
                )
            "scroll atas", "scroll ke atas", "scroll up", "gulir atas", "gulir ke atas",
            "swipe down", "geser ke bawah", "geser bawah", "video sebelumnya", "sebelumnya", "prev video", "previous video" ->
                FastPathMatch(
                    toolName = LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL,
                    argsJson = JSONObject().put("direction", "up").put("amount", amount).toString(),
                    summaryLabel = "Scroll atas$summarySuffix",
                    targetKey = "up",
                )
            "geser kiri", "geser ke kiri", "scroll kiri", "scroll ke kiri", "swipe left", "scroll left" ->
                FastPathMatch(
                    toolName = LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL,
                    argsJson = JSONObject().put("direction", "left").put("amount", amount).toString(),
                    summaryLabel = "Geser kiri$summarySuffix",
                    targetKey = "left",
                )
            "geser kanan", "geser ke kanan", "scroll kanan", "scroll ke kanan", "swipe right", "scroll right" ->
                FastPathMatch(
                    toolName = LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL,
                    argsJson = JSONObject().put("direction", "right").put("amount", amount).toString(),
                    summaryLabel = "Geser kanan$summarySuffix",
                    targetKey = "right",
                )
            else -> null
        }
    }

    private fun matchQuickFeedAction(
        n: String,
        nodes: List<IndexedScreenNode>,
    ): FastPathMatch? {
        if (nodes.isEmpty()) return null
        val cleaned = n
            .removePrefix("klik ")
            .removePrefix("ketuk ")
            .removePrefix("tap ")
            .removePrefix("pencet ")
            .removePrefix("tekan ")
            .removePrefix("tombol ")
            .removeSuffix(" ini")
            .removeSuffix(" itu")
            .trim()
        val (queries, label) = when (cleaned) {
            "simpan", "simpan video", "simpan gambar", "simpan foto", "simpan pin",
            "save", "save video", "save image", "save photo", "save pin",
            "bookmark", "favorit", "favoritkan", "save post", "download gambar", "unduh gambar" ->
                SAVE_VIDEO_ALIASES to "Simpan"
            "like", "suka", "like video", "suka video", "pencet like", "kasih like", "tekan like" ->
                LIKE_ALIASES to "Suka"
            "komentar", "buka komentar", "comment", "comments", "komen", "buka komen" ->
                COMMENT_ALIASES to "Komentar"
            "share", "bagikan", "share video", "bagikan video" ->
                SHARE_ALIASES to "Bagikan"
            else -> return null
        }
        val matched = findBestActionableNode(nodes, queries) ?: return null
        val matchedLabel = matched.bestLabel.ifBlank { label }
        return FastPathMatch(
            toolName = LiveDeviceActionExecutor.TOOL_TAP_ELEMENT,
            argsJson = JSONObject().put("text", matchedLabel).toString(),
            summaryLabel = matchedLabel,
            targetKey = normalizeTargetKey(matchedLabel),
            directStandbyNode = matched,
        )
    }

    private fun matchSettingsCommand(
        n: String,
        activePkg: String,
        nodes: List<IndexedScreenNode>,
        isInterim: Boolean = false,
        appExistsCheck: ((String) -> Boolean)?,
    ): FastPathMatch? {
        val isExplicitSystem = EXPLICIT_SYSTEM_SETTINGS_PHRASES.any { n == it || n == "buka $it" || n == "open $it" }
        if (isExplicitSystem) {
            return FastPathMatch(
                toolName = LiveDeviceActionExecutor.TOOL_OPEN_SETTINGS,
                argsJson = JSONObject().put("page", "settings").put("is_system_explicit", true).toString(),
                summaryLabel = "Pengaturan Android",
                targetKey = "settings",
            )
        }

        val stripped = n
            .removePrefix("buka ")
            .removePrefix("bukain ")
            .removePrefix("masuk ke ")
            .removePrefix("masuk ")
            .removePrefix("open ")
            .removePrefix("klik ")
            .removePrefix("ketuk ")
            .removePrefix("tap ")
            .removePrefix("pencet ")
            .removePrefix("tekan ")
            .removePrefix("click ")
            .trim()
        val isGenericSettingsPhrase = stripped in setOf(
            "setelan",
            "pengaturan",
            "setting",
            "settingan",
            "settings",
            "menu setting",
            "menu settingan",
            "menu setelan",
            "menu pengaturan",
            "halaman setting",
            "halaman settingan",
            "halaman setelan",
            "halaman pengaturan",
            "setelan aplikasi",
            "pengaturan aplikasi",
            "app settings",
            "account settings",
            "pengaturan akun",
            "gerigi",
            "gear",
            "icon gerigi",
            "ikon gerigi",
            "tombol gerigi",
            "icon pengaturan",
            "ikon pengaturan",
            "pengaturan video",
            "video settings",
        )
        if (!isGenericSettingsPhrase) return null

        // If inside a third-party app (e.g., WhatsApp, Telegram, TikTok, YouTube), stay IN-APP!
        val isInThirdPartyApp = activePkg.isNotBlank() &&
            !activePkg.equals("com.android.settings", ignoreCase = true) &&
            !activePkg.contains("launcher", ignoreCase = true)
        if (isInThirdPartyApp && nodes.isNotEmpty()) {
            val safeNodes = nodes.filterNot { node ->
                val norm = normalizeTargetKey(node.bestLabel)
                norm in UNRELATED_SETTINGS_LABELS
            }
            val directSettingsNode = if (isInterim) {
                IN_APP_SETTINGS_KEYWORDS.firstNotNullOfOrNull { kw -> findExactActionableNode(safeNodes, kw) }
            } else {
                findBestActionableNode(safeNodes, IN_APP_SETTINGS_KEYWORDS)
            }
            if (directSettingsNode != null) {
                val label = directSettingsNode.bestLabel.ifBlank { "Setelan" }
                return FastPathMatch(
                    toolName = LiveDeviceActionExecutor.TOOL_TAP_ELEMENT,
                    argsJson = JSONObject().put("text", label).toString(),
                    summaryLabel = label,
                    targetKey = normalizeTargetKey(label),
                    directStandbyNode = directSettingsNode,
                )
            }
            // Do NOT blindly tap overflow menus on interim transcripts (avoid premature misclicks while user is still speaking).
            if (!isInterim) {
                val overflowNode = findBestActionableNode(safeNodes, OVERFLOW_MENU_QUERIES)
                if (overflowNode != null) {
                    val label = overflowNode.bestLabel.ifBlank { "Opsi lainnya" }
                    return FastPathMatch(
                        toolName = LiveDeviceActionExecutor.TOOL_TAP_ELEMENT,
                        argsJson = JSONObject().put("text", label).toString(),
                        summaryLabel = label,
                        targetKey = normalizeTargetKey(label),
                        directStandbyNode = overflowNode,
                    )
                }
            }
        }

        // Only fall back to opening system Settings when NOT in a third-party app with nodes,
        // or when user explicitly targets Android Settings.
        if (!isInThirdPartyApp) {
            val allowOpen = appExistsCheck?.invoke("settings") ?: true
            if (allowOpen) {
                return FastPathMatch(
                    toolName = LiveDeviceActionExecutor.TOOL_OPEN_SETTINGS,
                    argsJson = JSONObject().put("page", "settings").put("is_system_explicit", true).toString(),
                    summaryLabel = "Pengaturan",
                    targetKey = "settings",
                )
            }
        }
        return null
    }

    private fun matchExplicitTap(
        n: String,
        nodes: List<IndexedScreenNode>,
        isInterim: Boolean,
    ): FastPathMatch? {
        if (nodes.isEmpty()) return null
        val prefix = EXPLICIT_TAP_PREFIXES.firstOrNull { n.startsWith(it) } ?: return null
        val targetQuery = n.removePrefix(prefix).trim()
        if (targetQuery.length < 2) return null
        val asksForVisualMedia = VISUAL_MEDIA_TARGET_TERMS.any { term ->
            LiveElementMatcher.containsWholePhrase(targetQuery, term)
        }
        val matched = if (isInterim || asksForVisualMedia) {
            // For interim transcripts OR visual/media references ("klik gambar dari Pak Sadewa"),
            // allow ONLY exact button/label matches so fuzzy scoring never hijacks a chat bubble
            // or top-bar header like "Discuss".
            findExactActionableNode(nodes, targetQuery)
        } else {
            val candidate = LiveWatchRuleEngine.findMatchingNode(
                rawQuery = targetQuery,
                nodes = nodes,
                requireActionable = true,
            )
            // Extra safety: never let a fuzzy match jump onto a top-bar header unless the query
            // shares a meaningful word with the header's own label.
            if (candidate != null && isTopHeaderMismatch(candidate, targetQuery)) null else candidate
        } ?: return null
        val label = matched.bestLabel.ifBlank { targetQuery }
        return FastPathMatch(
            toolName = LiveDeviceActionExecutor.TOOL_TAP_ELEMENT,
            argsJson = JSONObject().put("text", label).toString(),
            summaryLabel = label,
            targetKey = normalizeTargetKey(label),
            directStandbyNode = matched,
        )
    }

    private fun isTopHeaderMismatch(node: IndexedScreenNode, query: String): Boolean {
        val screenH = node.observedScreenH
        val inTopBar = node.zone == LiveGeometryGuard.ZONE_TOP_BAR ||
            (screenH > 0 && node.rect.bottom <= (screenH * 0.16f).toInt())
        if (!inTopBar) return false
        val normLabel = LiveElementMatcher.normalizeDynamicText(node.bestLabel)
        val normQuery = LiveElementMatcher.normalizeDynamicText(query)
        val queryTokens = normQuery.split(' ').filter { it.length >= 3 }
        if (queryTokens.isEmpty()) return false
        return queryTokens.none { LiveElementMatcher.containsWholePhrase(normLabel, it) }
    }

    private fun matchOpenApp(
        n: String,
        nodes: List<IndexedScreenNode>,
        isInterim: Boolean,
        appExistsCheck: ((String) -> Boolean)?,
        exactAppExistsCheck: ((String) -> Boolean)?,
    ): FastPathMatch? {
        val prefix = OPEN_APP_PREFIXES.firstOrNull { n.startsWith(it) } ?: return null
        val rawTarget = n.removePrefix(prefix).trim()
        if (rawTarget.length < 2 || rawTarget.length > 36) return null
        // Avoid hijacking "buka setelan di whatsapp" or URLs or file paths.
        if (rawTarget.contains(" di ") || rawTarget.contains(" in ") || rawTarget.contains("http") || rawTarget.contains(".")) {
            return null
        }
        // Avoid hijacking generic system phrases already handled above.
        if (rawTarget in setOf("setelan", "pengaturan", "setting", "settingan", "settings", "komentar", "comment", "profil", "profile", "menu")) {
            return null
        }
        val explicitAppPhrase = prefix.contains("aplikasi") || prefix.contains("app")
        // If not explicitly saying "buka aplikasi X", prefer an exact visible in-app node when one matches (e.g. "buka chat", "buka keranjang").
        if (!explicitAppPhrase && nodes.isNotEmpty()) {
            val inAppNode = findExactActionableNode(nodes, rawTarget)
            val appMatches = (exactAppExistsCheck ?: appExistsCheck)?.invoke(rawTarget) ?: false
            if (inAppNode != null && !appMatches) {
                val label = inAppNode.bestLabel.ifBlank { rawTarget }
                return FastPathMatch(
                    toolName = LiveDeviceActionExecutor.TOOL_TAP_ELEMENT,
                    argsJson = JSONObject().put("text", label).toString(),
                    summaryLabel = label,
                    targetKey = normalizeTargetKey(label),
                    directStandbyNode = inAppNode,
                )
            }
        }
        val canOpenApp = if (isInterim && exactAppExistsCheck != null) {
            exactAppExistsCheck(rawTarget)
        } else {
            appExistsCheck?.invoke(rawTarget) ?: !isInterim
        }
        if (!canOpenApp) return null
        return FastPathMatch(
            toolName = LiveDeviceActionExecutor.TOOL_OPEN_APP,
            argsJson = JSONObject().put("app_name", rawTarget).toString(),
            summaryLabel = "Membuka $rawTarget",
            targetKey = normalizeTargetKey(rawTarget),
        )
    }

    private fun findExactActionableNode(
        nodes: List<IndexedScreenNode>,
        query: String,
    ): IndexedScreenNode? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return nodes.firstOrNull { node ->
            val actionable = node.enabled && (node.clickable || node.checkable)
            if (!actionable) return@firstOrNull false
            val text = node.text.trim().lowercase()
            val desc = node.desc.trim().lowercase()
            text == q || desc == q
        }
    }

    private fun findBestActionableNode(
        nodes: List<IndexedScreenNode>,
        aliases: List<String>,
    ): IndexedScreenNode? {
        for (alias in aliases) {
            val q = alias.trim().lowercase()
            if (q.isEmpty()) continue
            nodes.firstOrNull { node ->
                if (!node.enabled || !(node.clickable || node.checkable)) return@firstOrNull false
                val t = node.text.trim().lowercase()
                val d = node.desc.trim().lowercase()
                t == q || d == q
            }?.let { return it }
        }
        // Prefer deterministic substring matches (e.g., TikTok "Tambahkan atau hapus dari Favorit")
        // before fuzzy scoring so "save" can never accidentally match "Suka video".
        for (alias in aliases) {
            val q = alias.trim().lowercase()
            if (q.length < 4) continue
            nodes.firstOrNull { node ->
                if (!node.enabled || !(node.clickable || node.checkable)) return@firstOrNull false
                val t = node.text.trim().lowercase()
                val d = node.desc.trim().lowercase()
                t.contains(q) || d.contains(q)
            }?.let { return it }
        }
        for (alias in aliases) {
            val q = alias.trim().lowercase()
            if (q.length < 3) continue
            LiveWatchRuleEngine.findMatchingNode(
                rawQuery = q,
                nodes = nodes,
                requireActionable = true,
            )?.let { return it }
        }
        return null
    }

    fun normalizeTargetKey(raw: String): String {
        return raw.trim().lowercase().replace(PUNCT_CLEAN_REGEX, " ").replace(MULTI_SPACE_REGEX, " ").trim()
    }

    fun extractDedupTargetKey(canonicalTool: String, argsJson: JSONObject): String = when (canonicalTool) {
        LiveDeviceActionExecutor.TOOL_OPEN_APP -> normalizeTargetKey(argsJson.optString("app_name"))
        LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL -> normalizeTargetKey(argsJson.optString("direction"))
        "scroll_until_found" -> normalizeTargetKey(argsJson.optString("direction", "down"))
        LiveDeviceActionExecutor.TOOL_GLOBAL_ACTION -> normalizeTargetKey(argsJson.optString("action"))
        LiveDeviceActionExecutor.TOOL_SET_RINGER_MODE -> normalizeTargetKey(argsJson.optString("mode"))
        LiveDeviceActionExecutor.TOOL_SET_FLASHLIGHT -> if (argsJson.optBoolean("enabled", true)) "on" else "off"
        LiveDeviceActionExecutor.TOOL_ADJUST_VOLUME -> normalizeTargetKey(argsJson.optString("action"))
        LiveDeviceActionExecutor.TOOL_MEDIA_CONTROL -> normalizeTargetKey(argsJson.optString("action"))
        LiveDeviceActionExecutor.TOOL_OPEN_SETTINGS -> normalizeTargetKey(argsJson.optString("page", "settings"))
        LiveDeviceActionExecutor.TOOL_TAP_ELEMENT -> normalizeTargetKey(argsJson.optString("text"))
        else -> ""
    }

    private fun inferDragScrollDirection(argsJson: JSONObject): String {
        val sx = if (argsJson.has("start_px")) argsJson.optDouble("start_px", Double.NaN) else argsJson.optDouble("start_x", Double.NaN)
        val sy = if (argsJson.has("start_py")) argsJson.optDouble("start_py", Double.NaN) else argsJson.optDouble("start_y", Double.NaN)
        val ex = if (argsJson.has("end_px")) argsJson.optDouble("end_px", Double.NaN) else argsJson.optDouble("end_x", Double.NaN)
        val ey = if (argsJson.has("end_py")) argsJson.optDouble("end_py", Double.NaN) else argsJson.optDouble("end_y", Double.NaN)
        if (sx.isNaN() || sy.isNaN() || ex.isNaN() || ey.isNaN()) return ""
        val dx = ex - sx
        val dy = ey - sy
        if (kotlin.math.abs(dx) < 10.0 && kotlin.math.abs(dy) < 10.0) return ""
        return if (kotlin.math.abs(dx) >= kotlin.math.abs(dy)) {
            if (dx < 0) "left" else "right"
        } else {
            if (dy < 0) "down" else "up"
        }
    }

    /**
     * Thread-safe deduplicator preventing double-execution when Gemini Live emits a delayed
     * cloud `ToolCall` matching a local fast-path action that just ran.
     */
    class FastPathDeduplicator(
        private val windowMs: Long = DEFAULT_DEDUP_WINDOW_MS,
    ) {
        private data class Entry(
            val executedAtMs: Long,
            val targetKey: String,
            val utteranceKey: String = "",
        )

        private val recentByTool = ConcurrentHashMap<String, Entry>()

        fun recordExecution(
            canonicalTool: String,
            targetKey: String,
            nowMs: Long = System.currentTimeMillis(),
            utterance: String = "",
        ) {
            if (canonicalTool.isBlank()) return
            recentByTool[canonicalTool] = Entry(
                executedAtMs = nowMs,
                targetKey = normalizeTargetKey(targetKey),
                utteranceKey = normalizeUtterance(utterance),
            )
        }

        fun shouldDeduplicate(
            canonicalTool: String,
            argsJson: JSONObject,
            nowMs: Long = System.currentTimeMillis(),
            activeUtterance: String = "",
        ): Boolean {
            // 1) Direct same-tool check.
            val entry = recentByTool[canonicalTool]
            if (entry != null) {
                if (nowMs - entry.executedAtMs > windowMs) {
                    recentByTool.remove(canonicalTool, entry)
                } else {
                    val incomingKey = extractDedupTargetKey(canonicalTool, argsJson)
                    val matched = when {
                        entry.targetKey.isEmpty() || incomingKey.isEmpty() ->
                            entry.targetKey == incomingKey
                        entry.targetKey == incomingKey -> true
                        canonicalTool == LiveDeviceActionExecutor.TOOL_OPEN_APP ->
                            entry.targetKey.contains(incomingKey) || incomingKey.contains(entry.targetKey) ||
                                areAppAliasesEquivalent(entry.targetKey, incomingKey)
                        canonicalTool == LiveDeviceActionExecutor.TOOL_TAP_ELEMENT -> {
                            val shorter = minOf(entry.targetKey.length, incomingKey.length)
                            shorter >= 4 && (
                                LiveElementMatcher.containsWholePhrase(entry.targetKey, incomingKey) ||
                                    LiveElementMatcher.containsWholePhrase(incomingKey, entry.targetKey)
                                )
                        }
                        else -> false
                    }
                    if (matched) return true
                }
            }

            // 2) Cross-tool scroll dedup: delayed cloud `scroll_until_found` or `drag_swipe` matching a recent fast-path `swipe_scroll`.
            if (canonicalTool == "scroll_until_found" || canonicalTool == LiveDeviceActionExecutor.TOOL_DRAG_SWIPE) {
                val scrollEntry = recentByTool[LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL]
                if (scrollEntry != null) {
                    if (nowMs - scrollEntry.executedAtMs > windowMs) {
                        recentByTool.remove(LiveDeviceActionExecutor.TOOL_SWIPE_SCROLL, scrollEntry)
                    } else {
                        val incomingDir = if (canonicalTool == "scroll_until_found") {
                            normalizeTargetKey(argsJson.optString("direction", "down"))
                        } else {
                            inferDragScrollDirection(argsJson)
                        }
                        if (incomingDir.isNotEmpty() && incomingDir == scrollEntry.targetKey) {
                            return true
                        }
                    }
                }
            }

            // 3) Cross-tool tap dedup: delayed cloud `tap_node` / `tap_screen` / `double_tap` / `long_press`
            //    for the exact same non-compound utterance after fast-path already tapped the target.
            if (canonicalTool in setOf("tap_node", "tap_screen", "double_tap", "long_press", LiveDeviceActionExecutor.TOOL_TAP_ELEMENT)) {
                val tapEntry = recentByTool[LiveDeviceActionExecutor.TOOL_TAP_ELEMENT]
                if (tapEntry != null) {
                    if (nowMs - tapEntry.executedAtMs > windowMs) {
                        recentByTool.remove(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, tapEntry)
                    } else {
                        val normActive = normalizeUtterance(activeUtterance)
                        val sameOrNoNewUtterance = tapEntry.utteranceKey.isNotEmpty() &&
                            !isCompoundUtterance(tapEntry.utteranceKey) &&
                            (normActive.isEmpty() || normActive == tapEntry.utteranceKey)
                        if (sameOrNoNewUtterance && !isIntermediateMenuOpenerLabel(tapEntry.targetKey)) {
                            return true
                        }
                    }
                }
            }

            return false
        }

        fun clearTool(canonicalTool: String) {
            if (canonicalTool.isNotBlank()) {
                recentByTool.remove(canonicalTool)
            }
        }

        fun clear() {
            recentByTool.clear()
        }

        private fun areAppAliasesEquivalent(a: String, b: String): Boolean {
            val groups = listOf(
                setOf("wa", "whatsapp", "whats app"),
                setOf("tt", "tiktok", "tik tok"),
                setOf("ig", "instagram", "insta"),
                setOf("yt", "youtube", "you tube"),
                setOf("fb", "facebook"),
                setOf("tg", "telegram", "tele"),
                setOf("gm", "gmail"),
                setOf("pengaturan", "setelan", "setting", "settingan", "settings"),
                setOf("peta", "maps", "google maps"),
                setOf("kamera", "camera"),
                setOf("galeri", "gallery", "photos", "foto"),
                setOf("tokped", "tokopedia"),
                setOf("playstore", "play store", "google play"),
            )
            return groups.any { g -> a in g && b in g }
        }
    }
}
