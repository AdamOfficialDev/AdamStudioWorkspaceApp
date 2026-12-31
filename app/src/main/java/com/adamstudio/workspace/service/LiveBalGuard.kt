package com.adamstudio.workspace.service

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.adamstudio.workspace.data.local.LiveConfigRegistry

internal data class BalLaunchResult(
    val ok: Boolean,
    val blockedByBal: Boolean = false,
    val viaAccessibility: Boolean = false,
    val error: String = "",
)

/**
 * Honest Background Activity Launch (BAL) guard for Android 10–16.
 * Prefers [AccessibilityService.startActivity] when Adam Studio is in the background,
 * and reports `blockedByBal = true` instead of claiming success when no launch path is permitted.
 */
internal object LiveBalGuard {

    @Volatile
    internal var isAppInForegroundOverride: (() -> Boolean)? = null

    @Volatile
    internal var canDrawOverlaysOverride: ((Context) -> Boolean)? = null

    @Volatile
    internal var accessibilityServiceOverride: (() -> android.accessibilityservice.AccessibilityService?)? = null

    fun launchActivitySafely(context: Context, intent: Intent, targetLabel: String): BalLaunchResult {
        val safeIntent = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val inForeground = isAppInForeground(context)
        val canOverlay = canDrawOverlays(context)
        val a11yService = accessibilityServiceOverride?.invoke() ?: LiveDeviceControlBridge.activeService

        if (!inForeground && !canOverlay && a11yService == null) {
            return BalLaunchResult(
                ok = false,
                blockedByBal = true,
                error = "Android memblokir pembukaan $targetLabel dari latar belakang. Aktifkan izin Overlay atau Layanan Aksesibilitas, atau kembali ke aplikasi ${LiveConfigRegistry.appName}.",
            )
        }

        if (!inForeground && a11yService != null) {
            val a11yOk = runCatching {
                a11yService.startActivity(safeIntent)
                true
            }.getOrDefault(false)
            if (a11yOk) {
                return BalLaunchResult(ok = true, viaAccessibility = true)
            }
        }

        val ctxOk = runCatching {
            context.startActivity(safeIntent)
            true
        }.getOrDefault(false)

        return if (ctxOk) {
            BalLaunchResult(ok = true)
        } else {
            BalLaunchResult(
                ok = false,
                blockedByBal = !inForeground,
                error = "Sistem menolak membuka $targetLabel.",
            )
        }
    }

    private fun isAppInForeground(context: Context): Boolean {
        isAppInForegroundOverride?.let { return it() }
        val info = ActivityManager.RunningAppProcessInfo()
        return runCatching {
            ActivityManager.getMyMemoryState(info)
            info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }.getOrDefault(false)
    }

    private fun canDrawOverlays(context: Context): Boolean {
        canDrawOverlaysOverride?.let { return it(context) }
        return runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    }
}
