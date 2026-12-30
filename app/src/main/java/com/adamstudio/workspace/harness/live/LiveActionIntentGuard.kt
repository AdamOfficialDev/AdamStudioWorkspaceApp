package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.service.IndexedScreenNode

/**
 * Universal, app-agnostic intent boundary guard for the Live Agent Harness.
 *
 * Enforces two hard runtime guarantees across EVERY Android app without per-app hardcoding:
 * 1. **No unsolicited bulk / commit / destructive actions:** Blocks taps on bulk CTAs
 *    (`"Update all"`, `"Download all"`, `"Install all"`, `"Delete all"`, `"Clear all"`,
 *    `"Cancel all"`, `"Perbarui semua"`, etc.) and high-impact commit/destructive buttons
 *    (`"Buy"`, `"Pay"`, `"Checkout"`, `"Uninstall"`, `"Delete"`, `"Force stop"`, `"Log out"`,
 *    `"Send"`, `"Post"`, `"Publish"`, etc.) unless the user's actual utterance/goal explicitly
 *    requested that action (and, for bulk buttons, explicitly requested bulk scope like
 *    `"all"` / `"semua"`).
 * 2. **No wrong-target misclicks when a clearly superior A11y node exists:** Catches
 *    coordinate guesses (`tap_screen`) or single-item clicks (`"Cancel"`/`"X"`) that land on
 *    the wrong labeled node while a far better matching node is visible on the same screen
 *    (e.g. `"Manage your Google Account"` vs `"Manage apps and device"`, or single-row `"X"`
 *    vs `"Cancel all"`).
 */
internal object LiveActionIntentGuard {

    data class GuardDecision(
        val blocked: Boolean,
        val reason: String = "",
        val category: String = "",
        val matchedLabel: String = "",
        val wrongTargetBlocked: Boolean = false,
        val suggestedNodeIndex: Int? = null,
        val suggestedLabel: String = "",
    ) {
        companion object {
            val ALLOW = GuardDecision(blocked = false)
        }
    }

    private data class ActionRule(
        val category: String,
        val labelTerms: Set<String>,
        val userAllowTerms: Set<String>,
        val requiresBulkScope: Boolean = false,
        val blockEvenWithoutNavVerb: Boolean = true,
    )

    private val BULK_SCOPE_TERMS = setOf(
        "all", "semua", "semuanya", "seluruh", "seluruhnya", "massal", "everything", "all items",
    )

    private val NAVIGATION_ONLY_LEAD_WORDS = setOf(
        "buka", "masuk", "lihat", "cek", "tampilkan", "periksa", "intip", "baca", "cari",
        "open", "go", "enter", "view", "show", "check", "see", "browse", "inspect", "find",
        "navigate", "pindah", "ke", "klik", "ketuk", "tap", "pencet", "tekan",
    )

    private val COMMAND_NOISE_WORDS = setOf(
        "tolong", "coba", "dong", "ya", "yuk", "sih", "deh", "aja", "saja", "dulu", "sekarang",
        "gua", "gw", "aku", "saya", "kamu", "lu", "lo", "bro", "bos", "sir", "pak",
        "buka", "bukain", "masuk", "masukin", "lihat", "cek", "tampilkan", "klik", "ketuk",
        "tap", "tekan", "pencet", "pilih", "pergi", "pindah", "ke", "di", "dalam", "halaman",
        "menu", "bagian", "tab", "tombol", "ikon", "icon", "nya", "itu", "ini", "yang", "dan",
        "atau", "terus", "lalu", "kemudian", "please", "open", "enter", "go", "to", "into",
        "click", "press", "select", "show", "view", "check", "the", "a", "an", "in", "on", "of",
        "page", "screen", "section", "button",
    )

    private val BULK_ACTION_RULES = listOf(
        ActionRule(
            category = "bulk_update",
            labelTerms = setOf("update", "perbarui", "upgrade", "mutakhirkan"),
            userAllowTerms = setOf("update", "perbarui", "upgrade", "mutakhirkan"),
            requiresBulkScope = true,
        ),
        ActionRule(
            category = "bulk_install",
            labelTerms = setOf("install", "instal", "pasang"),
            userAllowTerms = setOf("install", "instal", "pasang"),
            requiresBulkScope = true,
        ),
        ActionRule(
            category = "bulk_download",
            labelTerms = setOf("download", "unduh"),
            userAllowTerms = setOf("download", "unduh"),
            requiresBulkScope = true,
        ),
        ActionRule(
            category = "bulk_delete",
            labelTerms = setOf("delete", "hapus", "remove", "clear", "bersihkan", "dismiss", "tutup", "close"),
            userAllowTerms = setOf("delete", "hapus", "remove", "clear", "bersihkan", "dismiss", "tutup", "close", "buang"),
            requiresBulkScope = true,
        ),
        ActionRule(
            category = "bulk_cancel",
            labelTerms = setOf("cancel", "batal", "batalkan", "stop", "hentikan"),
            userAllowTerms = setOf("cancel", "batal", "batalkan", "stop", "hentikan"),
            requiresBulkScope = true,
        ),
        ActionRule(
            category = "bulk_modify",
            labelTerms = setOf(
                "allow", "izinkan", "accept", "terima", "setuju", "reject", "tolak", "deny",
                "archive", "arsipkan", "block", "blokir", "mute", "bisukan", "unfollow",
                "unsubscribe", "retry", "sync", "sinkronkan", "reset", "enable", "aktifkan",
                "disable", "nonaktifkan", "turn on", "turn off", "nyalakan", "matikan",
                "mark", "tandai", "read", "send", "kirim", "buy", "beli", "pay", "bayar",
                "order", "pesan", "claim", "klaim", "follow", "ikuti",
            ),
            userAllowTerms = setOf(
                "allow", "izinkan", "accept", "terima", "setuju", "reject", "tolak", "deny",
                "archive", "arsipkan", "block", "blokir", "mute", "bisukan", "unfollow",
                "unsubscribe", "retry", "coba ulang", "sync", "sinkronkan", "reset",
                "enable", "aktifkan", "disable", "nonaktifkan", "turn on", "turn off",
                "nyalakan", "matikan", "mark", "tandai", "read", "baca", "send", "kirim",
                "buy", "beli", "pay", "bayar", "order", "pesan", "claim", "klaim",
                "follow", "ikuti",
            ),
            requiresBulkScope = true,
        ),
    )

    private val HIGH_IMPACT_SINGLE_RULES = listOf(
        ActionRule(
            category = "purchase_payment",
            labelTerms = setOf(
                "buy now", "beli sekarang", "pay now", "bayar sekarang", "checkout",
                "place order", "buat pesanan", "complete purchase", "bayar", "beli",
                "pay", "purchase", "subscribe", "berlangganan", "upgrade now", "transfer",
            ),
            userAllowTerms = setOf(
                "buy", "beli", "pay", "bayar", "checkout", "order", "pesan", "pesanan",
                "purchase", "subscribe", "berlangganan", "langganan", "upgrade", "transfer", "bayarin",
            ),
        ),
        ActionRule(
            category = "destructive_action",
            labelTerms = setOf(
                "uninstall", "copot pemasangan", "copot", "factory reset", "reset pabrik",
                "clear data", "hapus data", "clear storage", "hapus penyimpanan",
                "force stop", "paksa berhenti", "hentikan paksa",
                "delete account", "hapus akun", "deactivate", "nonaktifkan akun",
                "log out", "logout", "sign out", "keluar akun", "keluar dari",
                "revoke", "cabut izin", "unsubscribe", "berhenti berlangganan",
                "delete", "hapus", "remove", "reset", "clear cache", "hapus cache",
            ),
            userAllowTerms = setOf(
                "uninstall", "copot", "reset", "clear", "hapus", "delete", "remove",
                "buang", "bersihkan", "force stop", "paksa berhenti", "hentikan paksa",
                "deactivate", "nonaktifkan", "logout", "log out", "sign out", "keluar",
                "revoke", "cabut", "unsubscribe", "berhenti berlangganan", "berhenti langganan",
            ),
        ),
        ActionRule(
            category = "outbound_commit",
            labelTerms = setOf(
                "send", "kirim", "post", "posting", "publish", "publikasikan",
                "unggah", "upload", "submit", "ajukan", "send now", "kirim sekarang",
            ),
            userAllowTerms = setOf(
                "send", "kirim", "kirimkan", "post", "posting", "publish", "publikasikan",
                "unggah", "upload", "submit", "ajukan", "share", "bagikan", "balas", "reply",
                "buat status", "update status", "tulis status", "komentar", "komen", "comment",
            ),
        ),
    )

    private val SINGLE_CANCEL_LABELS = setOf(
        "cancel", "batal", "batalkan", "close", "tutup", "dismiss", "silang", "stop", "hentikan", "x",
    )

    private val NAVIGATION_UPDATE_CONTEXT_WORDS = setOf(
        "available", "tersedia", "pending", "tertunda", "status", "history", "riwayat",
        "details", "detail", "info", "list", "daftar", "changelog", "activity log",
        "notes", "catatan", "manage", "kelola",
    )

    private val EXPLICIT_ACTION_LEAD_WORDS = setOf(
        "log", "logout", "sign", "delete", "hapus", "clear", "bersihkan", "remove", "buang",
        "reset", "uninstall", "copot", "force", "paksa", "revoke", "cabut", "deactivate",
        "nonaktifkan", "unsubscribe", "buy", "beli", "pay", "bayar", "checkout", "transfer",
        "send", "kirim", "post", "posting", "publish", "publikasikan", "upload", "unggah", "submit", "ajukan",
    )

    private val VISUAL_MEDIA_TERMS = setOf(
        "gambar", "foto", "image", "photo", "picture", "pic", "chart", "grafik",
        "screenshot", "tangkapan layar", "stiker", "sticker", "gif", "lampiran",
        "attachment", "thumbnail", "media",
    )

    private val HEADER_INTENT_TERMS = setOf(
        "profil", "profile", "header", "judul", "title", "grup", "group", "info",
        "kembali", "back", "tutup", "close", "opsi", "menu", "cari", "search",
        "avatar", "telepon", "call",
    )

    private val SETTINGS_INTENT_TERMS = setOf(
        "pengaturan", "setelan", "setting", "settings", "gerigi", "gear",
    )

    private val QUALITY_INTENT_TERMS = setOf(
        "kualitas", "quality", "resolusi", "resolution",
    )

    private val UNRELATED_MEDIA_CONTROL_TERMS = setOf(
        "pause", "jeda", "play", "putar", "cast", "connect to a device", "select a device",
        "captions", "subtitles", "cc", "autoplay", "share", "bagikan", "like", "suka",
        "dislike", "subscribe", "watch", "visit site",
    )

    private fun hasAnyMediaPhrase(normalizedText: String, terms: Set<String>): Boolean {
        if (normalizedText.isEmpty()) return false
        if (hasAnyPhrase(normalizedText, terms)) return true
        val tokens = normalizedText.split(' ').filter { it.isNotEmpty() }
        return tokens.any { tok ->
            val stem = when {
                tok.endsWith("nya") && tok.length > 5 -> tok.removeSuffix("nya")
                tok.endsWith("s") && tok.length > 4 -> tok.dropLast(1)
                else -> tok
            }
            stem in terms
        }
    }

    internal fun isVisualMediaTapIntent(normIntent: String): Boolean {
        if (normIntent.isEmpty()) return false
        if (!hasAnyMediaPhrase(normIntent, VISUAL_MEDIA_TERMS)) return false
        if (hasAnyPhrase(normIntent, HEADER_INTENT_TERMS)) return false
        return true
    }

    private fun hasAnyPhrase(normalizedText: String, terms: Set<String>): Boolean {
        if (normalizedText.isEmpty()) return false
        return terms.any { term ->
            LiveElementMatcher.containsWholePhrase(normalizedText, term)
        }
    }

    private fun isNavigationOnlyUtterance(normIntent: String): Boolean {
        if (normIntent.isEmpty()) return false
        val tokens = normIntent.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return false
        return tokens.first() in NAVIGATION_ONLY_LEAD_WORDS ||
            normIntent.contains("masuk ke ") ||
            normIntent.contains("buka ") ||
            normIntent.contains("lihat ") ||
            normIntent.contains("cek ") ||
            normIntent.contains("open ") ||
            normIntent.contains("go to ")
    }

    private val COMPLAINT_OR_META_PATTERNS = listOf(
        "dua kali ngeklik", "ngeklik dua kali", "ngapain dua kali", "lu dua kali", "kamu dua kali",
        "kenapa dua kali", "kok dua kali", "tadi dua kali", "malah dua kali",
        "ngeklik terus", "klik terus", "setiap gerak", "ketuk terus", "mati lagi", "malah mati",
        "salah klik", "kok ke sini", "bukan itu", "jangan ngeklik", "jangan klik", "jangan gerak",
        "jangan double tap", "jangan double click",
    )

    private val COMPLAINT_CUE_TOKENS = setOf(
        "kenapa", "kok", "kan", "ngapain", "malah", "tadi", "jangan", "bukan", "salah",
    )

    private val EXPLICIT_IMPERATIVE_ACTION_WORDS = setOf(
        "buka", "bukain", "masuk", "klik", "ketuk", "tap", "double", "pencet", "tekan", "aktifkan",
        "aktifin", "nyalakan", "matikan", "nonaktifkan", "scroll", "geser", "kembali", "back",
        "open", "go", "click", "press", "enable", "disable", "turn", "toggle", "ulangi", "ulang", "retry",
    )

    internal fun isComplaintOrMetaFeedbackUtterance(normIntent: String): Boolean {
        if (normIntent.isEmpty()) return false
        val tokens = normIntent.split(' ').filter { it.isNotEmpty() }
        val mentionsNegatedAction = normIntent.contains("jangan klik") ||
            normIntent.contains("jangan ngeklik") ||
            normIntent.contains("jangan gerak") ||
            normIntent.contains("jangan double tap") ||
            normIntent.contains("jangan double click")
        if (mentionsNegatedAction) return true
        val hasComplaintPhrase = COMPLAINT_OR_META_PATTERNS.any { normIntent.contains(it) }
        val hasComplainedDoubleTap = (
            normIntent.contains("double tap") ||
                normIntent.contains("double click") ||
                normIntent.contains("klik dua kali") ||
                normIntent.contains("ketuk dua kali")
            ) && tokens.any { it in COMPLAINT_CUE_TOKENS }
        if (!hasComplaintPhrase && !hasComplainedDoubleTap) return false
        // Allow genuine imperative commands that happen to mention a phrase (e.g. "buka setting bukan itu", "ulangi klik read receipt").
        val startsWithImperative = tokens.firstOrNull() in EXPLICIT_IMPERATIVE_ACTION_WORDS
        val hasRetryVerb = tokens.any { it in setOf("ulangi", "ulang", "retry", "perbaiki", "betulkan") }
        if (hasRetryVerb) return false
        return !startsWithImperative || hasComplainedDoubleTap
    }

    private val EXPLICIT_DOUBLE_TAP_MARKERS = listOf(
        "double tap", "double click", "ketuk dua kali", "klik dua kali", "tap dua kali",
        "pencet dua kali", "tekan dua kali", "ketuk 2 kali", "klik 2 kali", "tap 2 kali",
        "2x", "2 kali", "perbesar", "zoom in", "zoom",
    )

    internal fun hasExplicitDoubleTapIntent(userIntent: String): Boolean {
        val norm = LiveElementMatcher.normalizeDynamicText(userIntent)
        if (norm.isEmpty()) return false
        if (isComplaintOrMetaFeedbackUtterance(norm)) return false
        return EXPLICIT_DOUBLE_TAP_MARKERS.any { LiveElementMatcher.containsWholePhrase(norm, it) }
    }

    /**
     * Checks whether tapping a UI element labeled [targetLabel] is explicitly authorized by
     * [userIntent]. When [userIntent] is blank (e.g., direct low-level unit test or routine with
     * no voice transcript), returns [GuardDecision.ALLOW].
     */
    fun evaluateTapIntent(
        targetLabel: String,
        userIntent: String,
    ): GuardDecision {
        val cleanLabel = targetLabel.trim()
        val cleanIntent = userIntent.trim()
        if (cleanLabel.isEmpty() || cleanIntent.isEmpty()) return GuardDecision.ALLOW

        val normLabel = LiveElementMatcher.normalizeDynamicText(cleanLabel)
        val normIntent = LiveElementMatcher.normalizeDynamicText(cleanIntent)
        if (normLabel.isEmpty() || normIntent.isEmpty()) return GuardDecision.ALLOW

        // 0) Pure complaint / meta-feedback guard (e.g. "kan lu dua kali ngekliknya",
        //    "lu ngapain dua kali sih", "ngeklik terus setiap gerak") must NEVER trigger stray taps.
        if (isComplaintOrMetaFeedbackUtterance(normIntent)) {
            return GuardDecision(
                blocked = true,
                category = "complaint_no_unsolicited_tap",
                matchedLabel = cleanLabel,
                reason = "BLOCKED_BY_INTENT_GUARD: Pengguna sedang mengoreksi/mengeluh (\"$cleanIntent\") dan tidak meminta mengetuk \"$cleanLabel\". BERHENTI di posisi kursor saat ini dan jawab singkat dengan jujur tanpa mengetuk layar.",
            )
        }

        val intentHasBulkScope = hasAnyPhrase(normIntent, BULK_SCOPE_TERMS)
        val labelHasBulkScope = hasAnyPhrase(normLabel, BULK_SCOPE_TERMS)

        // 1) BULK ACTION CTA GUARD (e.g. "Update all", "Download all", "Delete all", "Cancel all").
        //    Strictly requires the user to explicitly request BOTH the action verb AND bulk scope
        //    ("all" / "semua"), so "lu klik update available" ALWAYS blocks "Update all".
        if (labelHasBulkScope) {
            for (rule in BULK_ACTION_RULES) {
                if (hasAnyPhrase(normLabel, rule.labelTerms)) {
                    val hasVerb = hasAnyPhrase(normIntent, rule.userAllowTerms)
                    if (!hasVerb || !intentHasBulkScope) {
                        return GuardDecision(
                            blocked = true,
                            category = rule.category,
                            matchedLabel = cleanLabel,
                            reason = "BLOCKED_BY_INTENT_GUARD: Tombol aksi massal \"$cleanLabel\" diblokir karena pengguna tidak memerintahkan aksi ini secara eksplisit (perintah pengguna: \"$cleanIntent\"). Jika halaman tujuan sudah terbuka, BERHENTI sekarang juga (done=true) dan jangan klik tombol tambahan apa pun.",
                        )
                    }
                    return GuardDecision.ALLOW
                }
            }
        }

        // 2) Do NOT block passive navigation rows such as "Updates available (68)",
        //    "Available updates", or "Purchase history" — while NEVER exempting explicit
        //    action buttons such as "Log out", "Delete list", or "Clear history".
        val labelWords = normLabel.split(' ').filter { it.isNotEmpty() }
        val startsWithActionVerb = labelWords.firstOrNull() in EXPLICIT_ACTION_LEAD_WORDS
        val isNavigationRow = hasAnyPhrase(normLabel, NAVIGATION_UPDATE_CONTEXT_WORDS)
        if (isNavigationRow && !labelHasBulkScope && !startsWithActionVerb) {
            return GuardDecision.ALLOW
        }

        // 3) HIGH-IMPACT SINGLE COMMIT / DESTRUCTIVE / OUTBOUND CTA GUARD.
        val isConciseButton = labelWords.size <= 5
        if (isConciseButton) {
            for (rule in HIGH_IMPACT_SINGLE_RULES) {
                val matchesLabel = hasAnyPhrase(normLabel, rule.labelTerms)
                if (!matchesLabel) continue
                // Skip if the word only appears inside a long non-CTA status/info text.
                val userAuthorized = hasAnyPhrase(normIntent, rule.userAllowTerms)
                if (!userAuthorized && (rule.blockEvenWithoutNavVerb || isNavigationOnlyUtterance(normIntent))) {
                    return GuardDecision(
                        blocked = true,
                        category = rule.category,
                        matchedLabel = cleanLabel,
                        reason = "BLOCKED_BY_INTENT_GUARD: Tombol \"$cleanLabel\" (${rule.category}) diblokir karena pengguna tidak memerintahkan aksi tersebut (perintah pengguna: \"$cleanIntent\"). BERHENTI di layar saat ini dan tunggu perintah eksplisit pengguna.",
                    )
                }
            }
        }

        return GuardDecision.ALLOW
    }

    /**
     * Checks whether a `tap_screen` coordinate hit or single-item cancel click contradicts the
     * user's explicit command when a dramatically better-matching clickable node exists on screen.
     */
    fun evaluateTargetAccuracy(
        hitLabel: String,
        userIntent: String,
        screenNodes: List<IndexedScreenNode>,
        isCoordinateTap: Boolean,
        hitIndex: Int? = null,
        tapPy: Int? = null,
        screenH: Int = 0,
    ): GuardDecision {
        val cleanIntent = userIntent.trim()
        val cleanHit = hitLabel.trim()
        if (cleanIntent.isEmpty()) return GuardDecision.ALLOW

        val normIntent = LiveElementMatcher.normalizeDynamicText(cleanIntent)
        if (normIntent.isEmpty()) return GuardDecision.ALLOW

        if (isComplaintOrMetaFeedbackUtterance(normIntent)) {
            return GuardDecision(
                blocked = true,
                category = "complaint_no_unsolicited_tap",
                matchedLabel = cleanHit.ifBlank { "layar" },
                wrongTargetBlocked = true,
                reason = "BLOCKED_BY_INTENT_GUARD: Pengguna sedang mengoreksi/mengeluh (\"$cleanIntent\") dan tidak meminta mengetuk layar. BERHENTI dan biarkan kursor diam di posisi terakhir.",
            )
        }

        // 0) Media-vs-TopBar/Header guard for raw coordinate taps:
        //    When the user explicitly asks to tap an image/photo/chart/media item (and did NOT ask
        //    for group info/header/profile), refuse coordinate taps that land inside the top bar
        //    header strip (e.g. tapping Telegram "Discuss" header at y ~ 12% twice!).
        val compoundMarkers = listOf(" terus ", " lalu ", " kemudian ", " habis itu ", " setelah itu ", " then ", " and then ")
        val isCompound = compoundMarkers.any { " $normIntent ".contains(it) }
        val explicitBrowserBarIntent = hasAnyPhrase(
            normIntent,
            setOf("url", "address", "alamat web", "omnibox", "link", "situs baru", "bar browser", "address bar"),
        )
        val hasBrowserChromeOnScreen = screenNodes.any {
            LiveGeometryGuard.isBrowserChromeOrOmniboxZone(it.zone)
        }
        val normHitForMedia = LiveElementMatcher.normalizeDynamicText(cleanHit)
        val hitNode = if (cleanHit.isNotEmpty()) {
            screenNodes.firstOrNull { node ->
                val lbl = LiveElementMatcher.normalizeDynamicText(node.bestLabel)
                lbl.isNotEmpty() && lbl == normHitForMedia
            }
        } else null
        val hitZoneIsBrowserBar = hitNode != null && LiveGeometryGuard.isBrowserChromeOrOmniboxZone(hitNode.zone)

        if (isCoordinateTap && !isCompound && isVisualMediaTapIntent(normIntent)) {
            val effectiveScreenH = screenH.takeIf { it > 0 }
                ?: screenNodes.firstOrNull { it.observedScreenH > 0 }?.observedScreenH
                ?: 0
            val hitMentionsMedia = normHitForMedia.isNotEmpty() && hasAnyPhrase(normHitForMedia, VISUAL_MEDIA_TERMS)
            // In browsers (Chrome + site header/search bar stacked underneath), top controls reach ~22% of viewport height.
            val topHeaderRatio = if (hasBrowserChromeOnScreen) 0.22f else 0.16f
            val inTopHeaderStrip = (tapPy != null && effectiveScreenH > 0 && tapPy <= (effectiveScreenH * topHeaderRatio).toInt()) ||
                hitNode?.zone == LiveGeometryGuard.ZONE_TOP_BAR ||
                hitZoneIsBrowserBar ||
                (hitNode != null && effectiveScreenH > 0 && hitNode.rect.bottom > 0 && hitNode.rect.bottom <= (effectiveScreenH * topHeaderRatio).toInt())
            if ((inTopHeaderStrip || hitZoneIsBrowserBar) && !hitMentionsMedia && !explicitBrowserBarIntent) {
                val displayHit = cleanHit.ifBlank { if (hitZoneIsBrowserBar) "address bar browser" else "area header atas" }
                return GuardDecision(
                    blocked = true,
                    category = "media_target_header_mismatch",
                    matchedLabel = displayHit,
                    wrongTargetBlocked = true,
                    reason = "WRONG_TARGET_BLOCKED: Pengguna meminta mengetuk gambar/media (\"$cleanIntent\"), bukan header/address bar/kolom pencarian \"$displayHit\". Gunakan koordinat normalized x/y (0..1000) atau observe_screen ulang dan arahkan tap_screen tepat ke area konten gambar — jangan klaim gambar sudah diklik.",
                )
            }
        }

        // 0b) Protect against accidental taps on the browser omnibox when user asks for in-page actions (Simpan/Save/Like/Share/etc.).
        val asksInPageAction = hasAnyPhrase(
            normIntent,
            setOf("simpan", "save", "download", "unduh", "like", "suka", "share", "bagikan", "bookmark", "favorit", "komentar", "comment", "pin"),
        )
        if (!isCompound && !explicitBrowserBarIntent && asksInPageAction && hitZoneIsBrowserBar && hitNode.zone == LiveGeometryGuard.ZONE_OMNIBOX) {
            return GuardDecision(
                blocked = true,
                category = "inpage_action_omnibox_mismatch",
                matchedLabel = cleanHit.ifBlank { "address bar browser" },
                wrongTargetBlocked = true,
                reason = "WRONG_TARGET_BLOCKED: Pengguna meminta aksi dalam halaman (\"$cleanIntent\"), bukan mengetuk address bar browser \"$cleanHit\". Periksa elemen WebView / frame terbaru untuk menemukan tombol tersebut.",
            )
        }

        if (cleanHit.isEmpty() || screenNodes.isEmpty()) return GuardDecision.ALLOW
        val normHit = LiveElementMatcher.normalizeDynamicText(cleanHit)
        if (normHit.isEmpty()) return GuardDecision.ALLOW

        val intentHasBulkScope = hasAnyPhrase(normIntent, BULK_SCOPE_TERMS)
        val hitHasBulkScope = hasAnyPhrase(normHit, BULK_SCOPE_TERMS)

        // A) Bulk-cancel vs single-row "X" / "Cancel" guard (works for BOTH tap_node AND tap_screen!).
        //    Example: user yelled "Cancel semua!" while a "Cancel all" button AND individual row "X"
        //    buttons are visible -> refuse tapping an individual row "X" and point straight to "Cancel all".
        val intentWantsBulkCancel = intentHasBulkScope &&
            hasAnyPhrase(normIntent, setOf("cancel", "batal", "batalkan", "stop", "hentikan"))
        val hitLooksSingleCancel = !hitHasBulkScope && (
            normHit in SINGLE_CANCEL_LABELS ||
                cleanHit.equals("x", ignoreCase = true) ||
                cleanHit.equals("×", ignoreCase = true) ||
                cleanHit.equals("✕", ignoreCase = true)
            )
        if (intentWantsBulkCancel && hitLooksSingleCancel) {
            val bulkCancelNode = screenNodes
                .filter { node ->
                    val nLabel = LiveElementMatcher.normalizeDynamicText(node.bestLabel)
                    nLabel.isNotEmpty() &&
                        hasAnyPhrase(nLabel, BULK_SCOPE_TERMS) &&
                        hasAnyPhrase(nLabel, setOf("cancel", "batal", "batalkan", "stop", "hentikan")) &&
                        node.index != hitIndex
                }
                .maxByOrNull { node -> (if (node.clickable) 2 else 0) + (if (node.enabled) 1 else 0) }
            if (bulkCancelNode != null) {
                return GuardDecision(
                    blocked = true,
                    category = "bulk_vs_single_mismatch",
                    matchedLabel = cleanHit,
                    wrongTargetBlocked = true,
                    suggestedNodeIndex = bulkCancelNode.index,
                    suggestedLabel = bulkCancelNode.bestLabel,
                    reason = "WRONG_TARGET_BLOCKED: Pengguna meminta membatalkan SEMUA, tetapi target \"$cleanHit\" hanya tombol per-item. Gunakan tap_node(index=${bulkCancelNode.index}) untuk \"${bulkCancelNode.bestLabel}\".",
                )
            }
        }

        // A2) Explicit Settings / Gear / Quality wrong-control guard (applies to BOTH tap_node/tap_element AND tap_screen!).
        //     Prevents tapping Pause / Cast / Ad buttons when the user specifically asked for Settings/Gerigi or Quality.
        if (!isCompound) {
            val asksForSettings = hasAnyPhrase(normIntent, SETTINGS_INTENT_TERMS)
            val asksForQuality = hasAnyPhrase(normIntent, QUALITY_INTENT_TERMS)
            val hitIsUnrelatedMediaControl = hasAnyPhrase(normHit, UNRELATED_MEDIA_CONTROL_TERMS)
            if ((asksForSettings || asksForQuality) && hitIsUnrelatedMediaControl) {
                val targetTerms = if (asksForSettings) SETTINGS_INTENT_TERMS else QUALITY_INTENT_TERMS
                val userAlsoMentionedHit = hasAnyPhrase(normIntent, setOf(normHit))
                if (!userAlsoMentionedHit) {
                    val betterNode = screenNodes
                        .filter { node ->
                            node.index != hitIndex &&
                                node.enabled &&
                                node.bestLabel.isNotBlank() &&
                                !LiveGeometryGuard.isFullScreenContainer(
                                    node.rect,
                                    node.observedScreenW.coerceAtLeast(360),
                                    node.observedScreenH.coerceAtLeast(640),
                                ) &&
                                hasAnyPhrase(LiveElementMatcher.normalizeDynamicText(node.bestLabel), targetTerms)
                        }
                        .maxByOrNull { node -> (if (node.clickable) 2 else 0) + (if (node.zone == LiveGeometryGuard.ZONE_MENU_POPUP) 1 else 0) }
                    return GuardDecision(
                        blocked = true,
                        category = if (asksForSettings) "settings_target_mismatch" else "quality_target_mismatch",
                        matchedLabel = cleanHit,
                        wrongTargetBlocked = true,
                        suggestedNodeIndex = betterNode?.index,
                        suggestedLabel = betterNode?.bestLabel.orEmpty(),
                        reason = if (betterNode != null) {
                            "WRONG_TARGET_BLOCKED: Pengguna meminta \"${if (asksForSettings) "Pengaturan/Gerigi" else "Kualitas"}\", bukan \"$cleanHit\". Gunakan tap_node(index=${betterNode.index}) untuk \"${betterNode.bestLabel}\"."
                        } else {
                            "WRONG_TARGET_BLOCKED: Pengguna meminta \"${if (asksForSettings) "Pengaturan/Gerigi" else "Kualitas"}\", bukan kontrol media \"$cleanHit\". Panggil observe_screen ulang dan cari tombol yang benar."
                        },
                    )
                }
            }
        }

        // B) Wrong-target cross-check ONLY for raw coordinate taps (`tap_screen`), catching guesses
        //    like tapping "Manage your Google Account" (560,720) when the user asked "masuk ke manage app"
        //    and "Manage apps and device" is right there in the Accessibility tree.
        if (!isCoordinateTap) return GuardDecision.ALLOW

        // Skip multi-clause / compound commands where the tap may legitimately target step 1
        // (e.g. "buka profil terus masuk manage app" -> tapping profile avatar first is valid!).
        if (isCompound) return GuardDecision.ALLOW

        val targetPhrase = extractFocusedTargetPhrase(normIntent)
        if (targetPhrase.length < 3) return GuardDecision.ALLOW
        val targetWords = targetPhrase.split(' ').filter { it.length >= 2 }.toSet()
        if (targetWords.isEmpty()) return GuardDecision.ALLOW

        val hitScore = LiveElementMatcher.scoreCandidate(
            query = targetPhrase,
            text = cleanHit,
            desc = "",
            hint = "",
            viewId = "",
            clickable = true,
            editable = false,
            rect = null,
            screenW = 1080,
            screenH = 2400,
        )

        val bestCandidate = screenNodes
            .filter { node ->
                val lbl = node.bestLabel
                lbl.isNotBlank() &&
                    !LiveGeometryGuard.isFullScreenContainer(
                        node.rect,
                        node.observedScreenW.coerceAtLeast(360),
                        node.observedScreenH.coerceAtLeast(640),
                    ) &&
                    !LiveElementMatcher.normalizeDynamicText(lbl).equals(normHit, ignoreCase = false)
            }
            .map { node ->
                val score = LiveElementMatcher.scoreCandidate(
                    query = targetPhrase,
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
                )
                node to score
            }
            .maxByOrNull { it.second }
            ?: return GuardDecision.ALLOW

        val (bestNode, bestScore) = bestCandidate
        // Only intervene when the hit node is a weak/partial/zero match AND another visible node is
        // an unmistakably strong match (prevents false positives on legitimate intermediate clicks).
        val hitIsWeak = hitScore < 82
        val clearlySuperior = bestScore >= 92 && (bestScore - hitScore) >= 24
        if (hitIsWeak && clearlySuperior && bestNode.clickable) {
            // Confirm the better candidate genuinely overlaps the user's target keywords.
            val normBest = LiveElementMatcher.normalizeDynamicText(bestNode.bestLabel)
            val bestMatchesTarget = targetWords.any { w ->
                LiveElementMatcher.containsWholePhrase(normBest, w) ||
                    (w.length >= 3 && LiveElementMatcher.containsWholePhrase(normBest, "${w}s")) ||
                    (w.length >= 4 && w.endsWith("s") && LiveElementMatcher.containsWholePhrase(normBest, w.dropLast(1)))
            }
            if (bestMatchesTarget) {
                return GuardDecision(
                    blocked = true,
                    category = "wrong_target_coordinate",
                    matchedLabel = cleanHit,
                    wrongTargetBlocked = true,
                    suggestedNodeIndex = bestNode.index,
                    suggestedLabel = bestNode.bestLabel,
                    reason = "WRONG_TARGET_BLOCKED: Koordinat tap_screen mendarat di \"$cleanHit\", bukan target yang diminta pengguna (\"$targetPhrase\"). Gunakan tap_node(index=${bestNode.index}) untuk mengetuk \"${bestNode.bestLabel}\" secara tepat.",
                )
            }
        }

        return GuardDecision.ALLOW
    }

    /**
     * Strips conversational filler & lead navigation verbs (e.g. `"tolong masuk ke manage app"`
     * -> `"manage app"`) so semantic target comparison focuses strictly on the intended UI element.
     */
    internal fun extractFocusedTargetPhrase(normIntent: String): String {
        val tokens = normIntent.split(' ')
            .filter { it.length >= 2 && it !in COMMAND_NOISE_WORDS }
        if (tokens.isEmpty() || tokens.size > 6) return ""
        return tokens.joinToString(" ")
    }
}
