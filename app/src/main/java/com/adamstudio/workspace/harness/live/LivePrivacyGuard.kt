package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.data.local.LiveConfigRegistry
import org.json.JSONObject

/**
 * Hybrid privacy policy guard backed by `resources/live/privacy_policy.json` (runtime-overridable
 * via [LiveConfigRegistry]):
 * 1. Explicit user `allowlistPackages` always win.
 * 2. Explicit user `denylistPackages` are always gated.
 * 3. Curated `exactSensitivePackages` (banking, e-wallet, password managers, authenticators, system installers).
 * 4. Dot-segment token match from `packageSegmentTokens` (safer than bare substring matching).
 */
object LivePrivacyGuard {

    val MASKED_PASSWORD_TEXT: String
        get() = LiveConfigRegistry.privacyConfig.maskedPasswordText

    fun isSensitivePackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty()) return false
        val policy = LiveConfigRegistry.privacyConfig

        if (policy.allowlistPackages.any { pkg.equals(it.trim(), ignoreCase = true) }) {
            return false
        }
        if (policy.denylistPackages.any { pkg.equals(it.trim(), ignoreCase = true) }) {
            return true
        }
        if (policy.exactSensitivePackages.any { pkg.equals(it.trim(), ignoreCase = true) }) {
            return true
        }
        return policy.packageSegmentTokens.any { token ->
            val cleanToken = token.trim().lowercase()
            cleanToken.isNotEmpty() && matchesDotSegmentToken(pkg, cleanToken)
        }
    }

    internal fun matchesDotSegmentToken(packageName: String, token: String): Boolean {
        if (packageName == token) return true
        if (packageName.startsWith("$token.")) return true
        if (packageName.endsWith(".$token")) return true
        return packageName.contains(".$token.")
    }

    fun requiresUserApproval(
        canonicalTool: String,
        args: JSONObject,
        foregroundPackage: String,
        confirmSensitiveActions: Boolean = true,
    ): Boolean {
        val tool = canonicalTool.trim().lowercase()
        val policy = LiveConfigRegistry.privacyConfig
        val mutatingTools = policy.mutatingUiTools.map { it.lowercase() }.toSet()
        // Sensitive financial/password/system-installer apps are ALWAYS gated for UI mutations.
        if (tool in mutatingTools && isSensitivePackage(foregroundPackage)) {
            return true
        }
        if (tool == LiveToolNames.GLOBAL_ACTION) {
            val action = args.optString("action").trim().lowercase()
            val safeActions = policy.safeGlobalActionsInSensitiveApps.map { it.lowercase() }.toSet()
            return action !in safeActions && isSensitivePackage(foregroundPackage)
        }
        if (!confirmSensitiveActions) {
            return false
        }
        if (tool == LiveToolNames.CLIPBOARD_ACTION) {
            val action = args.optString("action").trim().lowercase()
            val readActions = policy.clipboardReadActions.map { it.lowercase() }.toSet()
            return action in readActions
        }
        if (tool == LiveToolNames.REPLY_NOTIFICATION) {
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
            tool == LiveToolNames.CLIPBOARD_ACTION ->
                "AI ingin membaca isi clipboard perangkat kamu."
            tool == LiveToolNames.REPLY_NOTIFICATION ->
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
            LiveToolNames.CLIPBOARD_ACTION -> "Baca clipboard"
            LiveToolNames.REPLY_NOTIFICATION -> "Balas notifikasi (${args.optString("message").length} karakter)"
            LiveToolNames.TYPE_TEXT -> "Ketik teks (${args.optString("text").length} karakter)"
            LiveToolNames.TAP_NODE -> "Ketuk elemen #${args.optInt("index", -1)}"
            LiveToolNames.TAP_ELEMENT -> "Ketuk \"${args.optString("text").take(32)}\""
            LiveToolNames.PRESS_KEY -> "Tekan tombol ${args.optString("key")}"
            else -> if (foregroundPackage.isNotBlank()) {
                "$tool di ${foregroundPackage.substringAfterLast('.')}"
            } else {
                tool
            }
        }
    }
}
