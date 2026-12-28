package com.adamstudio.workspace.harness.live

import org.json.JSONObject

/**
 * Guards sensitive apps, password fields, and high-risk tool actions during Gemini Live sessions.
 */
object LivePrivacyGuard {

    const val MASKED_PASSWORD_TEXT = "[HIDDEN_PASSWORD]"

    private val SENSITIVE_PACKAGE_TOKENS = listOf(
        // Indonesian banking & e-wallets
        "bca",
        "mandiri",
        "livin",
        "brimo",
        "bri.mobile",
        "bni",
        "wondr",
        "bsi",
        "cimb",
        "octo",
        "jenius",
        "jago",
        "seabank",
        "blu.bca",
        "permata",
        "danamon",
        "maybank",
        "bankmega",
        "gopay",
        "ovo.id",
        "id.dana",
        "shopeepay",
        "linkaja",
        "isaku",
        "bibit",
        "stockbit",
        "ajaib",
        "pluang",
        "indodax",
        "tokocrypto",
        // Global banking & payment
        "paypal",
        "venmo",
        "cashapp",
        "revolut",
        "wise",
        "coinbase",
        "binance",
        "wallet",
        // Password managers & authenticators
        "1password",
        "agilebits",
        "bitwarden",
        "keepass",
        "lastpass",
        "dashlane",
        "protonpass",
        "nordpass",
        "authenticator",
        "authy",
        "duo.mobile",
        // System security / permission / installer prompts
        "packageinstaller",
        "permissioncontroller",
        "biometric",
    )

    private val MUTATING_UI_TOOLS = setOf(
        "tap_node",
        "tap_element",
        "tap_screen",
        "long_press",
        "double_tap",
        "type_text",
        "press_key",
        "drag_swipe",
        "swipe_scroll",
    )

    fun isSensitivePackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return false
        return SENSITIVE_PACKAGE_TOKENS.any { token -> pkg.contains(token) }
    }

    fun requiresUserApproval(
        canonicalTool: String,
        args: JSONObject,
        foregroundPackage: String,
        confirmSensitiveActions: Boolean = true,
    ): Boolean {
        val tool = canonicalTool.trim().lowercase()
        // Sensitive financial/password/system-installer apps are ALWAYS gated for UI mutations.
        if (tool in MUTATING_UI_TOOLS && isSensitivePackage(foregroundPackage)) {
            return true
        }
        if (tool == "global_action") {
            val action = args.optString("action").trim().lowercase()
            // Always allow safe navigation out of sensitive apps.
            return action !in setOf("back", "home", "recents", "") && isSensitivePackage(foregroundPackage)
        }
        if (!confirmSensitiveActions) {
            return false
        }
        if (tool == "clipboard_action") {
            val action = args.optString("action").trim().lowercase()
            return action == "read" || action == "get"
        }
        if (tool == "reply_notification") {
            return true
        }
        return false
    }

    fun approvalReason(
        canonicalTool: String,
        args: JSONObject,
        foregroundPackage: String,
    ): String {
        val tool = canonicalTool.trim().lowercase()
        return when {
            tool == "clipboard_action" ->
                "AI ingin membaca isi clipboard perangkat kamu."
            tool == "reply_notification" ->
                "AI ingin mengirim balasan cepat langsung ke notifikasi (${args.optString("message").take(40)})."
            isSensitivePackage(foregroundPackage) ->
                "Aksi '$tool' akan dijalankan di aplikasi sensitif ($foregroundPackage)."
            else ->
                "Aksi '$tool' memerlukan persetujuan kamu sebelum dijalankan."
        }
    }

    fun approvalSummary(
        canonicalTool: String,
        args: JSONObject,
        foregroundPackage: String,
    ): String {
        val tool = canonicalTool.trim().lowercase()
        return when (tool) {
            "clipboard_action" -> "Baca clipboard"
            "reply_notification" -> "Balas notifikasi (${args.optString("message").length} karakter)"
            "type_text" -> "Ketik teks (${args.optString("text").length} karakter)"
            "tap_node" -> "Ketuk elemen #${args.optInt("index", -1)}"
            "tap_element" -> "Ketuk \"${args.optString("text").take(32)}\""
            "press_key" -> "Tekan tombol ${args.optString("key")}"
            else -> if (foregroundPackage.isNotBlank()) {
                "$tool di ${foregroundPackage.substringAfterLast('.')}"
            } else {
                tool
            }
        }
    }
}
