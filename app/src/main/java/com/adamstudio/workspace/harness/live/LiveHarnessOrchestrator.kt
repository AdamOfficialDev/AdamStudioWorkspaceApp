package com.adamstudio.workspace.harness.live

import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDeviceSystemTools
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Modular execution engine for the Gemini Live Agent Harness.
 *
 * Responsibilities:
 * - Dispatches every tool call registered in [LiveToolRegistry] to the owning Android handler.
 * - Executes **auto-re-observe recovery** once when a UI tap misses due to live video updates
 *   (e.g. TikTok/Reels playing while comment counts tick or Accessibility refreshes), strictly
 *   staying within the same foreground app package.
 * - Runs snappy post-action settle delays, triggers an immediate MediaProjection frame, and
 *   injects a compact `screenAfter` snapshot into every mutating tool response.
 */
class LiveHarnessOrchestrator(
    private val runtime: LiveHarnessRuntime,
    private val openAppHandler: (String) -> LiveActionExecutionResult,
    private val listAppsHandler: (String) -> LiveActionExecutionResult,
    private val openUrlHandler: (String) -> LiveActionExecutionResult,
) {
    suspend fun executeStep(name: String, argsJson: String): LiveHarnessStepOutcome {
        val args = runCatching {
            if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
        }.getOrDefault(JSONObject())

        val descriptor = LiveToolRegistry.resolve(name)
            ?: return LiveHarnessStepOutcome(
                result = LiveActionExecutionResult(
                    summaryLabel = "Tool tidak dikenal",
                    responseJson = JSONObject().put("ok", false).put("error", "Tool '$name' tidak didukung."),
                ),
            )

        val canonical = descriptor.name
        var retried = false
        var recoveryNote: String? = null

        var result = when (canonical) {
            "observe_screen" -> withAccessibility("Membaca layar…") { svc ->
                svc.dumpScreenElements(args.optInt("max_elements", LiveDeviceControlService.DEFAULT_MAX_ELEMENTS).coerceIn(10, 120))
            }
            "tap_node" -> {
                if (!args.has("index") || args.isNull("index")) {
                    LiveActionExecutionResult(
                        summaryLabel = "Tap node gagal",
                        responseJson = JSONObject().put("ok", false).put("error", "Parameter index wajib diisi."),
                    )
                } else {
                    val idx = args.optInt("index", -1)
                    val attempt = executeTapNodeWithRecovery(idx)
                    retried = attempt.retried
                    recoveryNote = attempt.recoveryNote
                    attempt.result
                }
            }
            "tap_element" -> {
                val query = args.optString("text")
                val attempt = executeTapElementWithRecovery(query)
                retried = attempt.retried
                recoveryNote = attempt.recoveryNote
                attempt.result
            }
            "tap_screen" -> {
                val x = args.optDouble("x", Double.NaN)
                val y = args.optDouble("y", Double.NaN)
                if (x.isNaN() || y.isNaN()) {
                    LiveActionExecutionResult(
                        summaryLabel = "Tap gagal",
                        responseJson = JSONObject().put("ok", false).put("error", "Koordinat x dan y wajib diisi (0–1000)."),
                    )
                } else {
                    withAccessibility("Tap (${x.roundToInt()}, ${y.roundToInt()})") { svc ->
                        svc.tapNormalized(x, y)
                    }
                }
            }
            "long_press" -> {
                val durationMs = args.optLong("duration_ms", 700L)
                val idx = if (args.has("index") && !args.isNull("index")) args.optInt("index") else null
                val text = args.optString("text").takeIf { it.isNotBlank() }
                val x = args.optDouble("x", Double.NaN)
                val y = args.optDouble("y", Double.NaN)
                when {
                    idx != null -> withAccessibility("Tahan #$idx") { svc ->
                        svc.longPressElement(index = idx, durationMs = durationMs)
                    }
                    text != null -> withAccessibility("Tahan \"$text\"") { svc ->
                        svc.longPressElement(query = text, durationMs = durationMs)
                    }
                    !x.isNaN() && !y.isNaN() -> withAccessibility("Tahan (${x.roundToInt()}, ${y.roundToInt()})") { svc ->
                        svc.longPressNormalized(x, y, durationMs)
                    }
                    else -> LiveActionExecutionResult(
                        summaryLabel = "Tahan gagal",
                        responseJson = JSONObject().put("ok", false).put("error", "Isi index, text, atau koordinat x/y."),
                    )
                }
            }
            "double_tap" -> {
                val x = args.optDouble("x", Double.NaN)
                val y = args.optDouble("y", Double.NaN)
                if (x.isNaN() || y.isNaN()) {
                    LiveActionExecutionResult(
                        summaryLabel = "Double tap gagal",
                        responseJson = JSONObject().put("ok", false).put("error", "Koordinat x dan y wajib diisi (0–1000)."),
                    )
                } else {
                    withAccessibility("Ketuk 2× (${x.roundToInt()}, ${y.roundToInt()})") { svc ->
                        svc.doubleTapNormalized(x, y)
                    }
                }
            }
            "swipe_scroll" -> {
                val dir = args.optString("direction", "down")
                val amount = args.optString("amount", "medium")
                withAccessibility("Scroll $dir") { svc ->
                    svc.swipeDirection(dir, amount)
                }
            }
            "drag_swipe" -> {
                val sx = args.optDouble("start_x", Double.NaN)
                val sy = args.optDouble("start_y", Double.NaN)
                val ex = args.optDouble("end_x", Double.NaN)
                val ey = args.optDouble("end_y", Double.NaN)
                val dur = args.optLong("duration_ms", 350L)
                if (sx.isNaN() || sy.isNaN() || ex.isNaN() || ey.isNaN()) {
                    LiveActionExecutionResult(
                        summaryLabel = "Geser gagal",
                        responseJson = JSONObject().put("ok", false).put("error", "start_x, start_y, end_x, dan end_y wajib diisi (0–1000)."),
                    )
                } else {
                    withAccessibility("Geser layar") { svc ->
                        svc.dragGesture(sx, sy, ex, ey, dur)
                    }
                }
            }
            "type_text" -> {
                val text = args.optString("text")
                val clear = args.optBoolean("clear_existing", false)
                val enter = args.optBoolean("press_enter", false)
                val targetIndex = if (args.has("target_index") && !args.isNull("target_index")) {
                    args.optInt("target_index")
                } else {
                    null
                }
                withAccessibility("Mengetik \"${text.take(22)}\"") { svc ->
                    svc.typeTextIntoField(
                        text = text,
                        clearExisting = clear,
                        pressEnter = enter,
                        targetIndex = targetIndex,
                    )
                }
            }
            "press_key" -> {
                val key = args.optString("key")
                withAccessibility("Tombol $key") { svc ->
                    svc.pressKeyAction(key)
                }
            }
            "global_action" -> {
                val act = args.optString("action")
                withAccessibility("Aksi $act") { svc ->
                    svc.executeGlobalAction(act)
                }
            }
            "wait_ms" -> handleWaitMs(args.optLong("ms", 800L))
            "open_app" -> {
                val appName = args.optString("app_name")
                val explicitSystem = args.optBoolean("is_system_explicit", false)
                maybeBlockAmbiguousSettingsExit(
                    requestedTarget = appName,
                    isSettingsTool = false,
                    explicitSystem = explicitSystem,
                ) ?: openAppHandler(appName)
            }
            "list_apps" -> listAppsHandler(args.optString("query"))
            "open_url" -> openUrlHandler(args.optString("url"))
            "open_settings" -> {
                val page = args.optString("page", "main")
                val explicitSystem = args.optBoolean("is_system_explicit", false)
                maybeBlockAmbiguousSettingsExit(
                    requestedTarget = page,
                    isSettingsTool = true,
                    explicitSystem = explicitSystem,
                ) ?: LiveDeviceSystemTools.openSettings(runtime.context, page)
            }
            "share_text" -> LiveDeviceSystemTools.shareText(
                context = runtime.context,
                text = args.optString("text"),
                title = args.optString("title", "Bagikan"),
            )
            "dial_number" -> LiveDeviceSystemTools.dialNumber(runtime.context, args.optString("phone_number"))
            "set_alarm" -> LiveDeviceSystemTools.setAlarm(
                context = runtime.context,
                hour = args.optInt("hour", -1),
                minute = args.optInt("minute", -1),
                label = args.optString("label"),
            )
            "set_timer" -> LiveDeviceSystemTools.setTimer(
                context = runtime.context,
                seconds = args.optInt("seconds", -1),
                label = args.optString("label"),
            )
            "get_device_state" -> LiveDeviceSystemTools.getDeviceState(runtime.context)
            "media_control" -> LiveDeviceSystemTools.mediaControl(runtime.context, args.optString("action"))
            "adjust_volume" -> LiveDeviceSystemTools.adjustVolume(
                context = runtime.context,
                streamRaw = args.optString("stream", "media"),
                actionRaw = args.optString("action"),
                percent = if (args.has("percent") && !args.isNull("percent")) args.optInt("percent") else null,
            )
            "set_flashlight" -> LiveDeviceSystemTools.setFlashlight(runtime.context, args.optBoolean("enabled", true))
            "clipboard_action" -> LiveDeviceSystemTools.clipboardAction(
                context = runtime.context,
                actionRaw = args.optString("action"),
                text = args.optString("text"),
            )
            else -> LiveActionExecutionResult(
                summaryLabel = "Tool tidak dikenal",
                responseJson = JSONObject().put("ok", false).put("error", "Tool '$name' tidak didukung."),
            )
        }

        if (retried && recoveryNote != null) {
            result.responseJson.put("harnessRecovered", true)
            result.responseJson.put("recoveryNote", recoveryNote)
        }

        val settleMs = descriptor.settleDelayMs
        if (settleMs > 0L && result.responseJson.optBoolean("ok", false)) {
            runtime.settleDelayFn(settleMs)
            runtime.requestImmediateFrame()
            val snapshot = runtime.snapshotProvider?.invoke(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS)
                ?: runtime.accessibilityProvider()?.let { svc ->
                    runCatching { svc.dumpScreenElements(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS) }.getOrNull()
                }
            if (snapshot != null && snapshot.optBoolean("ok", false)) {
                result.responseJson.put("screenAfter", compactSnapshot(snapshot))
            }
        }

        return LiveHarnessStepOutcome(
            result = result,
            retried = retried,
            recoveryNote = recoveryNote,
        )
    }

    private suspend fun executeTapNodeWithRecovery(index: Int): LiveHarnessStepOutcome {
        val svc = runtime.accessibilityProvider()
            ?: return LiveHarnessStepOutcome(accessibilityMissingResult())

        val prevSnapshot = svc.getSnapshotNode(index)
        val firstRes = runCatching { svc.tapNodeByIndex(index) }.getOrElse { err ->
            JSONObject().put("ok", false).put("error", err.message ?: "Gagal mengetuk elemen.")
        }
        if (firstRes.optBoolean("ok", false)) {
            return LiveHarnessStepOutcome(
                result = LiveActionExecutionResult(summaryLabel = "Tap elemen #$index", responseJson = firstRes),
            )
        }

        // Only attempt semantic auto-recovery if we know the element's label AND the app did NOT switch away.
        val labelToFind = prevSnapshot?.bestLabel.orEmpty()
        val switchedApp = firstRes.optString("error").contains("Layar sudah berubah", ignoreCase = true)
        if (labelToFind.isNotBlank() && !switchedApp) {
            runtime.settleDelayFn(160L)
            val freshDump = runCatching { svc.dumpScreenElements(LiveDeviceControlService.DEFAULT_MAX_ELEMENTS) }.getOrNull()
            if (freshDump != null && freshDump.optBoolean("ok", false)) {
                val freshNodes = svc.getSnapshotNodes()
                val samePackage = prevSnapshot?.packageName.isNullOrBlank() ||
                    freshDump.optString("package").equals(prevSnapshot?.packageName, ignoreCase = true)
                if (samePackage) {
                    val recoveredIdx = LiveElementMatcher.findBestRecoveryNodeIndex(
                        targetQuery = labelToFind,
                        nodes = freshNodes,
                        preferredViewId = prevSnapshot?.viewId.orEmpty(),
                    )
                    if (recoveredIdx != null) {
                        val retryRes = runCatching { svc.tapNodeByIndex(recoveredIdx) }.getOrElse { err ->
                            JSONObject().put("ok", false).put("error", err.message ?: "Retry tap gagal.")
                        }
                        if (retryRes.optBoolean("ok", false)) {
                            return LiveHarnessStepOutcome(
                                result = LiveActionExecutionResult(
                                    summaryLabel = "Tap \"$labelToFind\"",
                                    responseJson = retryRes,
                                ),
                                retried = true,
                                recoveryNote = "reobserved_index_$recoveredIdx",
                            )
                        }
                    }
                }
            }
        }

        return LiveHarnessStepOutcome(
            result = LiveActionExecutionResult(summaryLabel = "Tap #$index gagal", responseJson = firstRes),
        )
    }

    private suspend fun executeTapElementWithRecovery(query: String): LiveHarnessStepOutcome {
        val svc = runtime.accessibilityProvider()
            ?: return LiveHarnessStepOutcome(accessibilityMissingResult())

        val firstRes = runCatching { svc.tapElementByText(query) }.getOrElse { err ->
            JSONObject().put("ok", false).put("error", err.message ?: "Gagal mengetuk elemen.")
        }
        if (firstRes.optBoolean("ok", false)) {
            val matched = firstRes.optString("matched").ifBlank { query }
            return LiveHarnessStepOutcome(
                result = LiveActionExecutionResult(summaryLabel = "Tap \"$matched\"", responseJson = firstRes),
            )
        }

        // Playing videos / animations often momentarily hide or rebuild controls; retry once after brief settle.
        if (query.trim().isNotEmpty()) {
            runtime.settleDelayFn(180L)
            val retryRes = runCatching { svc.tapElementByText(query) }.getOrElse { err ->
                JSONObject().put("ok", false).put("error", err.message ?: "Retry tap elemen gagal.")
            }
            if (retryRes.optBoolean("ok", false)) {
                val matched = retryRes.optString("matched").ifBlank { query }
                return LiveHarnessStepOutcome(
                    result = LiveActionExecutionResult(summaryLabel = "Tap \"$matched\"", responseJson = retryRes),
                    retried = true,
                    recoveryNote = "retry_semantic_after_refresh",
                )
            }
            return LiveHarnessStepOutcome(
                result = LiveActionExecutionResult(summaryLabel = "Tap \"$query\" gagal", responseJson = retryRes),
            )
        }

        return LiveHarnessStepOutcome(
            result = LiveActionExecutionResult(summaryLabel = "Tap \"$query\" gagal", responseJson = firstRes),
        )
    }

    private suspend fun handleWaitMs(rawMs: Long): LiveActionExecutionResult {
        val bounded = rawMs.coerceIn(100L, 3_000L)
        runtime.settleDelayFn(bounded)
        runtime.requestImmediateFrame()
        return LiveActionExecutionResult(
            summaryLabel = "Menunggu ${bounded}ms",
            responseJson = JSONObject().put("ok", true).put("waitedMs", bounded),
        )
    }

    private suspend fun withAccessibility(
        label: String,
        block: suspend (LiveDeviceControlService) -> JSONObject,
    ): LiveActionExecutionResult {
        val svc = runtime.accessibilityProvider() ?: return accessibilityMissingResult()
        val res = runCatching { block(svc) }.getOrElse { err ->
            JSONObject().put("ok", false).put("error", err.message ?: "Gagal menjalankan aksi perangkat.")
        }
        return LiveActionExecutionResult(summaryLabel = label, responseJson = res)
    }

    private fun accessibilityMissingResult(): LiveActionExecutionResult = LiveActionExecutionResult(
        summaryLabel = "Butuh izin Aksesibilitas",
        responseJson = JSONObject()
            .put("ok", false)
            .put(
                "error",
                "Layanan Aksesibilitas 'Adam Studio · Kontrol Live' belum diaktifkan. " +
                    "Beri tahu pengguna untuk mengaktifkannya di Pengaturan Aksesibilitas atau tombol Kontrol Perangkat.",
            ),
    )

    private fun maybeBlockAmbiguousSettingsExit(
        requestedTarget: String,
        isSettingsTool: Boolean,
        explicitSystem: Boolean,
    ): LiveActionExecutionResult? {
        if (explicitSystem) return null
        val ambiguous = if (isSettingsTool) {
            isAmbiguousSettingsPage(requestedTarget)
        } else {
            isAmbiguousSettingsAppName(requestedTarget)
        }
        if (!ambiguous) return null

        val fgPkg = runtime.foregroundPackageProvider?.invoke()?.trim().orEmpty()
            .ifBlank { runtime.accessibilityProvider()?.getCurrentForegroundPackage().orEmpty() }
        val ownPkg = runtime.context?.packageName.orEmpty()
        val launchers = runtime.launcherPackagesProvider?.invoke().orEmpty()
        if (!isThirdPartyForegroundApp(fgPkg, ownPkg, launchers)) return null

        val json = JSONObject()
            .put("ok", false)
            .put("blockedByContext", true)
            .put("foregroundPackage", fgPkg)
            .put("error", buildInAppSettingsGuidance(fgPkg))

        val snapshot = runtime.snapshotProvider?.invoke(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS)
            ?: runtime.accessibilityProvider()?.let { svc ->
                runCatching { svc.dumpScreenElements(LiveDeviceActionExecutor.POST_ACTION_MAX_ELEMENTS) }.getOrNull()
            }
        if (snapshot != null && snapshot.optBoolean("ok", false)) {
            json.put("screenAfter", compactSnapshot(snapshot))
        }

        return LiveActionExecutionResult(
            summaryLabel = "Tetap di aplikasi aktif (Settings in-app)",
            responseJson = json,
        )
    }

    companion object {
        private val AMBIGUOUS_SETTINGS_NAMES = setOf(
            "setting",
            "settings",
            "pengaturan",
            "setelan",
        )
        private val AMBIGUOUS_SETTINGS_PAGES = setOf(
            "",
            "main",
            "setting",
            "settings",
            "pengaturan",
            "setelan",
            "umum",
            "general",
        )
        private val SYSTEM_SETTINGS_PACKAGES = setOf(
            "com.android.settings",
            "com.samsung.android.settings",
            "com.miui.securitycenter",
            "com.coloros.settings",
            "com.oplus.wirelesssettings",
        )

        fun isAmbiguousSettingsAppName(raw: String): Boolean {
            return raw.trim().lowercase() in AMBIGUOUS_SETTINGS_NAMES
        }

        fun isAmbiguousSettingsPage(raw: String): Boolean {
            return raw.trim().lowercase() in AMBIGUOUS_SETTINGS_PAGES
        }

        fun isThirdPartyForegroundApp(
            foregroundPkg: String,
            ownPkg: String,
            launcherPkgs: Set<String> = emptySet(),
        ): Boolean {
            val pkg = foregroundPkg.trim().lowercase()
            if (pkg.isEmpty()) return false
            if (ownPkg.isNotBlank() && pkg == ownPkg.trim().lowercase()) return false
            if (pkg in SYSTEM_SETTINGS_PACKAGES) return false
            if (pkg.startsWith("com.android.systemui")) return false
            if (launcherPkgs.any { it.trim().equals(pkg, ignoreCase = true) }) return false
            if (launcherPkgs.isEmpty() && pkg.contains("launcher")) return false
            return true
        }

        private fun buildInAppSettingsGuidance(foregroundPkg: String): String {
            val lower = foregroundPkg.lowercase()
            val routeHint = when {
                lower.contains("musically") || lower.contains("tiktok") || lower.contains("trill") ->
                    "Di TikTok: ketuk tab Profil/Profile -> tombol Menu (☰) di kanan atas -> Settings and privacy / Pengaturan dan privasi."
                lower.contains("whatsapp") ->
                    "Di WhatsApp: ketuk Opsi lainnya/More options (⋮) di kanan atas -> Setelan / Settings."
                lower.contains("instagram") ->
                    "Di Instagram: ketuk Profil/Profile -> tombol Menu (☰) di kanan atas -> Settings and activity / Pengaturan."
                lower.contains("youtube") ->
                    "Di YouTube: ketuk tab Anda/You/Profil -> ikon roda gigi Settings / Setelan di kanan atas."
                else ->
                    "Cari menu Profil / Opsi lainnya (⋮ atau ☰) lalu ketuk Settings / Pengaturan / Setelan di dalam aplikasi."
            }
            return "Pengguna sedang berada di dalam aplikasi aktif '$foregroundPkg'. " +
                "Saat pengguna bilang 'buka setting/pengaturan' di dalam aplikasi, maksudnya pengaturan DI DALAM aplikasi tersebut — JANGAN keluar ke Pengaturan Android. " +
                "$routeHint Gunakan observe_screen / tap_node / tap_element (baca screenAfter di bawah) sekarang. " +
                "Panggil open_settings(page='main', is_system_explicit=true) HANYA jika pengguna secara eksplisit meminta Pengaturan HP/Android."
        }

        fun compactSnapshot(full: JSONObject): JSONObject {
            return JSONObject().apply {
                put("package", full.optString("package"))
                put("keyboardOpen", full.optBoolean("keyboardOpen", false))
                put("coordinateSpace", full.optString("coordinateSpace", "real_display_0_1000"))
                put("elementCount", full.optInt("elementCount", 0))
                full.optJSONArray("titles")?.let { put("titles", it) }
                full.optJSONArray("elements")?.let { put("elements", it) }
            }
        }
    }
}
