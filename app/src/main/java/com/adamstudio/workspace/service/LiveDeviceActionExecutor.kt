package com.adamstudio.workspace.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

data class LaunchableAppInfo(
    val label: String,
    val packageName: String,
)

data class LiveActionExecutionResult(
    val summaryLabel: String,
    val responseJson: JSONObject,
)

/**
 * Executes Gemini Live device-control tool calls safely on Android.
 *
 * Implements an automatic **Observe → Act → Observe-After** loop: after any mutating
 * action succeeds, it waits briefly for animations to settle, requests an immediate
 * MediaProjection frame, and attaches a compact `screenAfter` Accessibility snapshot
 * directly into the tool response when Accessibility is active.
 */
open class LiveDeviceActionExecutor(
    private val context: Context?,
    private val settleDelayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
    private val onRequestImmediateFrame: () -> Unit = { LiveScreenShareBridge.requestImmediateFrame() },
    private val screenSnapshotProvider: ((Int) -> JSONObject?)? = null,
) {
    private val orchestrator = LiveHarnessOrchestrator(
        runtime = LiveHarnessRuntime(
            context = context,
            accessibilityProvider = { LiveDeviceControlBridge.activeService },
            settleDelayFn = settleDelayFn,
            requestImmediateFrame = onRequestImmediateFrame,
            snapshotProvider = screenSnapshotProvider,
            foregroundPackageProvider = { LiveDeviceControlBridge.activeService?.getCurrentForegroundPackage().orEmpty() },
            launcherPackagesProvider = { queryLauncherPackages(context) },
        ),
        openAppHandler = ::handleOpenApp,
        listAppsHandler = ::handleListApps,
        openUrlHandler = ::handleOpenUrl,
    )

    open suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
        return orchestrator.executeStep(name, argsJson).result
    }

    private fun handleOpenApp(appNameRaw: String): LiveActionExecutionResult {
        val query = appNameRaw.trim()
        if (query.isEmpty()) {
            return LiveActionExecutionResult(
                summaryLabel = "Nama aplikasi kosong",
                responseJson = JSONObject().put("ok", false).put("error", "Parameter app_name wajib diisi."),
            )
        }
        val ctx = context ?: return LiveActionExecutionResult(
            summaryLabel = "Konteks kosong",
            responseJson = JSONObject().put("ok", false).put("error", "Context Android tidak tersedia."),
        )

        val installed = queryLaunchableApps(ctx)
        val match = findBestAppMatch(query, installed)
            ?: return LiveActionExecutionResult(
                summaryLabel = "$query tidak ditemukan",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Aplikasi '$query' tidak ditemukan di HP ini.")
                    .put("suggestions", JSONArray().apply {
                        installed.take(12).forEach { put(it.label) }
                    }),
            )

        val launchIntent = ctx.packageManager.getLaunchIntentForPackage(match.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return LiveActionExecutionResult(
            summaryLabel = "Gagal membuka ${match.label}",
            responseJson = JSONObject().put("ok", false).put("error", "Intent peluncuran untuk ${match.label} tidak tersedia."),
        )

        val launchResult = LiveBalGuard.launchActivitySafely(ctx, launchIntent, match.label)

        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Membuka ${match.label}" else "Gagal membuka ${match.label}",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("appName", match.label)
                .put("packageName", match.packageName)
                .apply {
                    if (launchResult.viaAccessibility) put("viaAccessibility", true)
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (!launchResult.ok) put("error", launchResult.error.ifBlank { "Sistem menolak membuka ${match.label}." })
                },
        )
    }

    private fun handleListApps(queryRaw: String): LiveActionExecutionResult {
        val ctx = context ?: return LiveActionExecutionResult(
            summaryLabel = "Daftar app gagal",
            responseJson = JSONObject().put("ok", false).put("error", "Context Android tidak tersedia."),
        )
        val query = queryRaw.trim().lowercase()
        val all = queryLaunchableApps(ctx)
        val filtered = if (query.isEmpty()) {
            all
        } else {
            all.filter { it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query) }
        }
        val arr = JSONArray()
        filtered.take(50).forEach { app ->
            arr.put(JSONObject().put("name", app.label).put("package", app.packageName))
        }
        return LiveActionExecutionResult(
            summaryLabel = "${filtered.size} aplikasi",
            responseJson = JSONObject()
                .put("ok", true)
                .put("count", filtered.size)
                .put("apps", arr),
        )
    }

    private fun handleOpenUrl(rawUrl: String): LiveActionExecutionResult {
        val clean = rawUrl.trim()
        if (!isSafeHttpUrl(clean)) {
            return LiveActionExecutionResult(
                summaryLabel = "URL tidak valid",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Hanya URL http:// atau https:// yang diizinkan."),
            )
        }
        val ctx = context ?: return LiveActionExecutionResult(
            summaryLabel = "Konteks kosong",
            responseJson = JSONObject().put("ok", false).put("error", "Context Android tidak tersedia."),
        )
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(clean)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchResult = LiveBalGuard.launchActivitySafely(ctx, intent, "URL")

        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Membuka link" else "Gagal membuka link",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("url", clean)
                .apply {
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (!launchResult.ok) put("error", launchResult.error.ifBlank { "Tidak ada browser yang bisa membuka URL ini." })
                },
        )
    }

    private fun queryLaunchableApps(ctx: Context): List<LaunchableAppInfo> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return resolved
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: pkg
                LaunchableAppInfo(label = label, packageName = pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private fun queryLauncherPackages(ctx: Context?): Set<String> {
        val safeCtx = ctx ?: return emptySet()
        val pm = safeCtx.packageManager ?: return emptySet()
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(homeIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(homeIntent, 0)
            }
        }.getOrNull().orEmpty()
        return resolved.mapNotNull { it.activityInfo?.packageName?.takeIf { p -> p.isNotBlank() } }.toSet()
    }

    companion object {
        const val POST_ACTION_MAX_ELEMENTS = 65

        const val TOOL_OBSERVE_SCREEN = "observe_screen"
        const val TOOL_GET_SCREEN_ELEMENTS = "get_screen_elements"
        const val TOOL_TAP_NODE = "tap_node"
        const val TOOL_TAP_ELEMENT = "tap_element"
        const val TOOL_TAP_SCREEN = "tap_screen"
        const val TOOL_LONG_PRESS = "long_press"
        const val TOOL_DOUBLE_TAP = "double_tap"
        const val TOOL_SWIPE_SCROLL = "swipe_scroll"
        const val TOOL_DRAG_SWIPE = "drag_swipe"
        const val TOOL_TYPE_TEXT = "type_text"
        const val TOOL_PRESS_KEY = "press_key"
        const val TOOL_GLOBAL_ACTION = "global_action"
        const val TOOL_WAIT_MS = "wait_ms"
        const val TOOL_OPEN_APP = "open_app"
        const val TOOL_LIST_APPS = "list_apps"
        const val TOOL_OPEN_URL = "open_url"
        const val TOOL_OPEN_SETTINGS = "open_settings"
        const val TOOL_SHARE_TEXT = "share_text"
        const val TOOL_DIAL_NUMBER = "dial_number"
        const val TOOL_SET_ALARM = "set_alarm"
        const val TOOL_SET_TIMER = "set_timer"
        const val TOOL_GET_DEVICE_STATE = "get_device_state"
        const val TOOL_MEDIA_CONTROL = "media_control"
        const val TOOL_ADJUST_VOLUME = "adjust_volume"
        const val TOOL_SET_FLASHLIGHT = "set_flashlight"
        const val TOOL_CLIPBOARD_ACTION = "clipboard_action"

        val ALL_CANONICAL_TOOLS: Set<String> = LiveToolRegistry.ALL_CANONICAL_NAMES

        fun settleDelayForAction(toolName: String): Long = LiveToolRegistry.settleDelayFor(toolName)

        fun normalizedToPixel(xNorm: Double, yNorm: Double, screenW: Int, screenH: Int): Pair<Int, Int> {
            return LiveGeometryGuard.normalizedToPixel(xNorm, yNorm, screenW, screenH)
        }

        private val APP_ALIASES: Map<String, List<String>> = mapOf(
            "wa" to listOf("whatsapp"),
            "whats app" to listOf("whatsapp"),
            "ig" to listOf("instagram"),
            "insta" to listOf("instagram"),
            "yt" to listOf("youtube"),
            "you tube" to listOf("youtube"),
            "tt" to listOf("tiktok"),
            "tik tok" to listOf("tiktok"),
            "fb" to listOf("facebook"),
            "tg" to listOf("telegram"),
            "tele" to listOf("telegram"),
            "gm" to listOf("gmail"),
            "pengaturan" to listOf("settings", "pengaturan", "setelan"),
            "setelan" to listOf("settings", "pengaturan", "setelan"),
            "setting" to listOf("settings", "pengaturan"),
            "kamera" to listOf("camera", "kamera"),
            "galeri" to listOf("gallery", "galeri", "photos", "foto"),
            "foto" to listOf("photos", "gallery", "galeri", "foto"),
            "peta" to listOf("maps", "google maps", "peta"),
            "telepon" to listOf("phone", "telepon"),
            "pesan" to listOf("messages", "pesan"),
            "kalkulator" to listOf("calculator", "kalkulator"),
            "jam" to listOf("clock", "jam"),
            "kalender" to listOf("calendar", "kalender"),
            "playstore" to listOf("play store", "google play"),
            "tokped" to listOf("tokopedia"),
        )

        fun findBestAppMatch(query: String, apps: List<LaunchableAppInfo>): LaunchableAppInfo? {
            val q = query.trim().lowercase()
            if (q.isEmpty() || apps.isEmpty()) return null
            val candidates = buildList {
                add(q)
                APP_ALIASES[q]?.forEach { add(it) }
            }.distinct()

            for (cand in candidates) {
                val candCompact = cand.replace(Regex("""[\s\-_.]"""), "")
                apps.firstOrNull { it.label.equals(cand, ignoreCase = true) }?.let { return it }
                apps.firstOrNull { it.packageName.equals(cand, ignoreCase = true) }?.let { return it }
                apps.firstOrNull {
                    it.label.lowercase().replace(Regex("""[\s\-_.]"""), "") == candCompact
                }?.let { return it }
            }
            for (cand in candidates) {
                apps.firstOrNull { it.label.lowercase().startsWith(cand) }?.let { return it }
            }
            for (cand in candidates) {
                apps.firstOrNull { it.label.lowercase().contains(cand) }?.let { return it }
                apps.firstOrNull { it.packageName.lowercase().contains(cand) }?.let { return it }
            }
            return null
        }

        fun isSafeHttpUrl(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            val lower = trimmed.lowercase()
            return lower.startsWith("https://") || lower.startsWith("http://")
        }
    }
}
