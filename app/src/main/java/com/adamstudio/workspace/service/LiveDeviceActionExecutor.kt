package com.adamstudio.workspace.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.adamstudio.workspace.data.local.JarvisMemoryStore
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LiveWorkspaceDelegate
import okhttp3.OkHttpClient
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveNavigationMemory
import com.adamstudio.workspace.harness.live.LiveToggleSnapshot
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.harness.live.LiveWatchRuleEngine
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
internal open class LiveDeviceActionExecutor(
    private val context: Context?,
    private val settleDelayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
    private val onRequestImmediateFrame: () -> Unit = { LiveScreenShareBridge.requestImmediateFrame() },
    private val screenSnapshotProvider: ((Int) -> JSONObject?)? = null,
    val watchRuleEngine: LiveWatchRuleEngine = LiveWatchRuleEngine(),
    val navigationMemory: LiveNavigationMemory = LiveNavigationMemory(),
    private val onWatchRulesChanged: () -> Unit = {},
    val memoryStore: JarvisMemoryStore? = null,
    private val onMemoryStoreChanged: () -> Unit = {},
    private val workspaceDelegateProvider: (() -> LiveWorkspaceDelegate?)? = null,
    private val harnessRuntimeProvider: (() -> HarnessRuntime?)? = null,
    private val settingsProvider: (() -> AppSettings)? = null,
    private val liveSettingsSnapshotProvider: (() -> LiveToggleSnapshot)? = null,
    private val uiPlanner: (suspend (String) -> Result<String>)? = null,
    private val uiPlannerWithImage: (suspend (prompt: String, frameJpeg: ByteArray?) -> Result<String>)? = null,
    private val latestFrameJpegProvider: (suspend () -> ByteArray?)? = null,
    private val retryHighResFrameProvider: (suspend (maxEdgePx: Int) -> ByteArray?)? = null,
    private val freshFrameProvider: (suspend (afterSeq: Long, timeoutMs: Long, maxEdgePx: Int, jpegQuality: Int) -> ByteArray?)? = null,
    private val frameSeqProvider: (() -> Long)? = null,
    private val frameChangeTokenProvider: (() -> Long)? = null,
    private val webResearchExecutor: (suspend (action: String, queryOrUrl: String, maxChars: Int, offsetChars: Int) -> AgentToolResult)? = null,
    private val httpClient: OkHttpClient? = null,
) {
    @Volatile
    var onUiMissionProgressListener: ((String) -> Unit)? = null

    @Volatile
    var activeUserUtterance: String = ""

    @Volatile
    private var cachedLaunchableApps: List<LaunchableAppInfo> = emptyList()

    @Volatile
    private var cachedLauncherPackages: Set<String> = emptySet()

    @Volatile
    private var appCacheUpdatedAtMs: Long = 0L

    @Volatile
    private var launcherCacheUpdatedAtMs: Long = 0L

    init {
        context?.let { ctx ->
            LiveDeviceControlBridge.fallbackAppContext =
                runCatching { ctx.applicationContext }.getOrNull() ?: ctx
        }
    }

    private val orchestrator = LiveHarnessOrchestrator(
        runtime = LiveHarnessRuntime(
            context = context,
            accessibilityProvider = { LiveDeviceControlBridge.activeService },
            settleDelayFn = settleDelayFn,
            requestImmediateFrame = onRequestImmediateFrame,
            snapshotProvider = screenSnapshotProvider,
            foregroundPackageProvider = { LiveDeviceControlBridge.activeService?.getCurrentForegroundPackage().orEmpty() },
            launcherPackagesProvider = { getLauncherPackagesCached(context) },
            watchRuleEngine = watchRuleEngine,
            onWatchRulesChanged = onWatchRulesChanged,
            memoryStore = memoryStore,
            onMemoryStoreChanged = onMemoryStoreChanged,
            workspaceDelegateProvider = workspaceDelegateProvider,
            harnessRuntimeProvider = harnessRuntimeProvider,
            settingsProvider = settingsProvider,
            liveSettingsSnapshotProvider = liveSettingsSnapshotProvider,
            uiPlanner = uiPlanner,
            uiPlannerWithImage = uiPlannerWithImage,
            latestFrameJpegProvider = latestFrameJpegProvider ?: {
                LiveScreenShareBridge.captureLatestFrameJpeg()
                    ?: kotlinx.coroutines.withTimeoutOrNull(1_100L) {
                        LiveDeviceControlBridge.activeService?.captureScreenshotJpeg(
                            maxEdgePx = com.adamstudio.workspace.data.model.LiveModelCatalog.DEFAULT_MAX_FRAME_EDGE_PX,
                            jpegQuality = 62,
                        )
                    }
            },
            retryHighResFrameProvider = retryHighResFrameProvider ?: { maxEdgePx ->
                kotlinx.coroutines.withTimeoutOrNull(1_300L) {
                    LiveDeviceControlBridge.activeService?.captureHighResRetryJpeg(maxEdgePx = maxEdgePx)
                } ?: LiveScreenShareBridge.captureLatestFrameJpeg()
            },
            freshFrameProvider = freshFrameProvider ?: if (latestFrameJpegProvider != null) {
                { _, _, _, _ -> latestFrameJpegProvider.invoke() }
            } else {
                { afterSeq, timeoutMs, maxEdgePx, jpegQuality ->
                    LiveScreenShareBridge.awaitFreshFrameJpeg(
                        afterSeq = afterSeq,
                        timeoutMs = timeoutMs,
                        maxEdgePx = maxEdgePx,
                        jpegQuality = jpegQuality,
                        requireFreshAfterSeq = afterSeq >= 0L,
                    ) ?: kotlinx.coroutines.withTimeoutOrNull(750L) {
                        LiveDeviceControlBridge.activeService?.captureScreenshotJpeg(
                            maxEdgePx = maxEdgePx,
                            jpegQuality = jpegQuality.coerceIn(60, 92),
                        )
                    } ?: LiveScreenShareBridge.captureSharpFrameJpeg(
                        maxEdgePx = maxEdgePx,
                        jpegQuality = jpegQuality,
                    )
                }
            },
            frameSeqProvider = frameSeqProvider ?: { LiveScreenShareBridge.telemetry.currentFrameSeq() },
            frameChangeTokenProvider = frameChangeTokenProvider ?: { LiveScreenShareBridge.currentFrameChangeToken() },
            onUiMissionProgress = { label -> onUiMissionProgressListener?.invoke(label) },
            webResearchExecutor = webResearchExecutor,
            activeUserUtteranceProvider = { activeUserUtterance },
            navigationMemory = navigationMemory,
            httpClient = httpClient,
        ),
        openAppHandler = ::handleOpenApp,
        listAppsHandler = ::handleListApps,
        openUrlHandler = { url -> handleOpenUrl(url, "") },
        openUrlWithBrowserHandler = ::handleOpenUrlWithBrowser,
    )

    open fun prewarmAppCache(force: Boolean = false) {
        val ctx = context ?: return
        val now = System.currentTimeMillis()
        if (force || cachedLaunchableApps.isEmpty() || now - appCacheUpdatedAtMs > APP_CACHE_TTL_MS) {
            runCatching { queryLaunchableApps(ctx) }.getOrNull()?.let { apps ->
                cachedLaunchableApps = apps
                appCacheUpdatedAtMs = now
            }
        }
        if (force || cachedLauncherPackages.isEmpty() || now - launcherCacheUpdatedAtMs > APP_CACHE_TTL_MS) {
            runCatching { queryLauncherPackages(ctx) }.getOrNull()?.let { pkgs ->
                cachedLauncherPackages = pkgs
                launcherCacheUpdatedAtMs = now
            }
        }
    }

    open fun invalidateAppCache() {
        cachedLaunchableApps = emptyList()
        cachedLauncherPackages = emptySet()
        appCacheUpdatedAtMs = 0L
        launcherCacheUpdatedAtMs = 0L
    }

    internal open fun resolveLaunchableAppFromCache(query: String): LaunchableAppInfo? {
        val clean = query.trim()
        if (clean.isEmpty()) return null
        val apps = getLaunchableAppsCached(context ?: return null)
        return findBestAppMatch(clean, apps)
    }

    internal open fun resolveExactLaunchableAppFromCache(query: String): LaunchableAppInfo? {
        val clean = query.trim()
        if (clean.isEmpty()) return null
        val apps = getLaunchableAppsCached(context ?: return null)
        return findExactOrAliasAppMatch(clean, apps)
    }

    /**
     * Resolves an unambiguous installed app match for interim voice commands such as
     * "buka game sudoku" -> "Sudoku Classic" when exactly one app matches all query tokens.
     */
    internal open fun resolveUniqueLaunchableAppFromCache(query: String): LaunchableAppInfo? {
        val clean = query.trim()
        if (clean.isEmpty()) return null
        val apps = getLaunchableAppsCached(context ?: return null)
        findExactOrAliasAppMatch(clean, apps)?.let { return it }
        if (clean.length < 4) return null
        val nonWord = Regex("""[^a-z0-9]+""")
        val tokens = clean.lowercase().split(nonWord).filter { it.length >= 3 && it !in setOf("game", "app", "apk", "aplikasi") }
        if (tokens.isEmpty()) return null
        val matches = apps.filter { app ->
            val labelLow = app.label.trim().lowercase()
            val labelTokens = labelLow.split(nonWord).filter { it.isNotEmpty() }.toSet()
            tokens.all { tok -> tok in labelTokens || labelLow.startsWith(tok) }
        }
        return if (matches.size == 1) matches.first() else null
    }

    /**
     * Verifies whether a recently launched app actually reached foreground without re-sending
     * the launch intent prematurely. Never fabricates `verified=true`.
     */
    internal open suspend fun verifyRecentAppLaunch(
        packageName: String,
        appLabel: String,
        maxAttempts: Int = 28,
    ): LiveActionExecutionResult {
        val cleanPkg = packageName.trim()
        val label = appLabel.ifBlank { cleanPkg }
        val svc = LiveDeviceControlBridge.activeService
        if (cleanPkg.isEmpty() || svc == null) {
            return LiveActionExecutionResult(
                summaryLabel = "Membuka $label",
                responseJson = JSONObject()
                    .put("ok", true)
                    .put("appName", label)
                    .put("packageName", cleanPkg)
                    .put("verified", false)
                    .put("verificationUnavailable", svc == null)
                    .put("taskState", "LAUNCH_SENT")
                    .put("note", "Intent buka $label sudah dikirim, tetapi status layar depan belum dapat diverifikasi."),
            )
        }
        var currentPkg = ""
        val attempts = maxAttempts.coerceAtLeast(1)
        for (i in 0 until attempts) {
            currentPkg = svc.getCurrentForegroundPackage().orEmpty()
            if (currentPkg.equals(cleanPkg, ignoreCase = true)) {
                return LiveActionExecutionResult(
                    summaryLabel = "$label terbuka",
                    responseJson = JSONObject()
                        .put("ok", true)
                        .put("appName", label)
                        .put("packageName", cleanPkg)
                        .put("verified", true)
                        .put("foregroundPackage", currentPkg)
                        .put("taskState", "COMPLETED"),
                )
            }
            if (i < attempts - 1) settleDelayFn(100L)
        }
        val ownPkg = context?.packageName.orEmpty()
        val launcherPkgs = getLauncherPackagesCached(context)
        val isLauncher = launcherPkgs.any { it.equals(currentPkg, ignoreCase = true) }
        val sameFamily = sharesPackageRoot(currentPkg, cleanPkg)
        val transitioned = currentPkg.isNotBlank() && !currentPkg.equals(ownPkg, ignoreCase = true) && !isLauncher
        return LiveActionExecutionResult(
            summaryLabel = if (sameFamily) "Membuka $label" else "$label belum terbuka",
            responseJson = JSONObject()
                .put("ok", sameFamily)
                .put("appName", label)
                .put("packageName", cleanPkg)
                .put("verified", false)
                .put("foregroundPackage", currentPkg)
                .put("taskState", if (sameFamily) "LAUNCH_SENT" else "FAILED")
                .apply {
                    if (transitioned && !sameFamily) put("transitionedToForeground", true)
                    if (!sameFamily) {
                        put("stuckOnPreviousPkg", true)
                        put(
                            "error",
                            "Intent buka $label ($cleanPkg) sudah dikirim, tetapi layar masih di ${currentPkg.ifBlank { "layar sebelumnya" }}. Belum terverifikasi terbuka.",
                        )
                    } else {
                        put(
                            "note",
                            "Aplikasi $label masih memuat layar awal ($currentPkg). Periksa screenAfter sebelum menyatakan sudah siap.",
                        )
                    }
                },
        )
    }

    open suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
        return orchestrator.executeStep(name, argsJson).result
    }

    /**
     * Ultra-low-latency execution path for local fast-path commands.
     * - `open_app` resolves from RAM cache and launches immediately with zero polling loop.
     * - Other tools bypass post-action settle delays and post-observe Accessibility dumps.
     */
    open suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult {
        val canonical = LiveToolRegistry.resolve(name)?.name ?: name.trim()
        if (canonical == TOOL_OPEN_APP) {
            val args = runCatching {
                if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
            }.getOrDefault(JSONObject())
            val appName = args.optString("app_name")
            val explicitSystem = args.optBoolean("is_system_explicit", false)
            orchestrator.maybeBlockAmbiguousSettingsExit(
                requestedTarget = appName,
                isSettingsTool = false,
                explicitSystem = explicitSystem,
            )?.let { return it }
            return handleOpenAppFast(appName)
        }
        return orchestrator.executeStepFast(name, argsJson).result
    }

    private fun handleOpenAppFast(appNameRaw: String): LiveActionExecutionResult {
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
        val installed = getLaunchableAppsCached(ctx)
        val match = findBestAppMatch(query, installed)
            ?: return LiveActionExecutionResult(
                summaryLabel = "$query tidak ditemukan",
                responseJson = JSONObject()
                    .put("ok", false)
                    .put("error", "Aplikasi '$query' tidak ditemukan di HP ini."),
            )

        val svc = LiveDeviceControlBridge.activeService
        val beforePkg = svc?.getCurrentForegroundPackage().orEmpty()
        if (svc != null && beforePkg.equals(match.packageName, ignoreCase = true)) {
            return LiveActionExecutionResult(
                summaryLabel = "${match.label} sudah terbuka",
                responseJson = JSONObject()
                    .put("ok", true)
                    .put("appName", match.label)
                    .put("packageName", match.packageName)
                    .put("verified", true)
                    .put("alreadyOpen", true)
                    .put("fastPath", true)
                    .put("foregroundPackage", beforePkg)
                    .put("taskState", "COMPLETED"),
            )
        }

        val launchIntent = ctx.packageManager.getLaunchIntentForPackage(match.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return LiveActionExecutionResult(
            summaryLabel = "Gagal membuka ${match.label}",
            responseJson = JSONObject().put("ok", false).put("error", "Intent peluncuran untuk ${match.label} tidak tersedia."),
        )

        val launchResult = LiveBalGuard.launchActivitySafely(ctx, launchIntent, match.label)
        if (launchResult.ok &&
            LiveHarnessOrchestrator.isThirdPartyForegroundApp(
                foregroundPkg = beforePkg,
                ownPkg = ctx.packageName,
            ) &&
            !beforePkg.equals(match.packageName, ignoreCase = true)
        ) {
            navigationMemory.recordAppTransition(
                fromPackage = beforePkg,
                toPackage = match.packageName,
                reason = "open_app_fast:$query",
            )
        }
        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Membuka ${match.label}" else "Gagal membuka ${match.label}",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("appName", match.label)
                .put("packageName", match.packageName)
                .put("fastPath", true)
                .put("verified", false)
                .put("taskState", if (launchResult.ok) "LAUNCH_SENT" else "FAILED")
                .apply {
                    if (launchResult.viaAccessibility) put("viaAccessibility", true)
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (!launchResult.ok) {
                        put("error", launchResult.error.ifBlank { "Sistem menolak membuka ${match.label}." })
                    }
                },
        )
    }

    private suspend fun handleOpenApp(appNameRaw: String): LiveActionExecutionResult {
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

        val installed = getLaunchableAppsCached(ctx)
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

        val svc = LiveDeviceControlBridge.activeService
        val beforePkg = svc?.getCurrentForegroundPackage().orEmpty()
        val ownPkg = ctx.packageName.orEmpty()

        // Already open in foreground: short-circuit immediately so we never re-launch or falsely report failure.
        if (svc != null && beforePkg.equals(match.packageName, ignoreCase = true)) {
            return LiveActionExecutionResult(
                summaryLabel = "${match.label} sudah terbuka",
                responseJson = JSONObject()
                    .put("ok", true)
                    .put("appName", match.label)
                    .put("packageName", match.packageName)
                    .put("verified", true)
                    .put("alreadyOpen", true)
                    .put("foregroundPackage", beforePkg)
                    .put("taskState", "COMPLETED"),
            )
        }

        val launchResult = LiveBalGuard.launchActivitySafely(ctx, launchIntent, match.label)

        var afterPkg = ""
        var verified = false
        var verificationUnavailable = false
        var stuckOnPreviousPkg = false
        var leftPreviousApp = false

        if (launchResult.ok) {
            if (svc == null) {
                verificationUnavailable = true
            } else {
                val launcherPkgs = getLauncherPackagesCached(ctx)
                val maxAttempts = 35 // up to ~3.5s adaptive polling for heavier games; exits immediately once app opens
                var trampolineGraceLeft = 4
                for (attempt in 0 until maxAttempts) {
                    afterPkg = svc.getCurrentForegroundPackage().orEmpty()
                    val reachedTarget = afterPkg.equals(match.packageName, ignoreCase = true)
                    if (reachedTarget) {
                        verified = true
                        leftPreviousApp = true
                        break
                    }
                    val isDifferentNonOwnApp = beforePkg.isNotBlank() &&
                        afterPkg.isNotBlank() &&
                        !afterPkg.equals(beforePkg, ignoreCase = true) &&
                        !afterPkg.equals(ownPkg, ignoreCase = true)
                    if (isDifferentNonOwnApp) {
                        val lowerAfter = afterPkg.lowercase()
                        val isLauncher = launcherPkgs.any { it.equals(afterPkg, ignoreCase = true) } ||
                            (launcherPkgs.isEmpty() && LiveConfigRegistry.appCatalogConfig.launcherPackageTokens.any { it.isNotBlank() && lowerAfter.contains(it, ignoreCase = true) })
                        val isSystemTransient = LiveConfigRegistry.appCatalogConfig.transientSystemPackages.any { tok ->
                            tok.isNotBlank() && (lowerAfter == tok.lowercase() || lowerAfter.contains(tok, ignoreCase = true))
                        }
                        if (!isLauncher) {
                            leftPreviousApp = true
                        }
                        if (!isSystemTransient && !isLauncher) {
                            // Allow brief grace for splash/trampoline/alias activities to settle onto target package.
                            val sameAppFamily = sharesPackageRoot(afterPkg, match.packageName)
                            if (!sameAppFamily && trampolineGraceLeft <= 0) {
                                break
                            }
                            if (trampolineGraceLeft <= 0) {
                                break
                            }
                            trampolineGraceLeft -= 1
                        }
                    }
                    if (attempt < maxAttempts - 1) {
                        settleDelayFn(100L)
                    }
                }
                if (afterPkg.isBlank()) {
                    afterPkg = svc.getCurrentForegroundPackage().orEmpty()
                }
                verified = afterPkg.equals(match.packageName, ignoreCase = true)
                val sameFamily = sharesPackageRoot(afterPkg, match.packageName)
                val stillSameOldPkg = !verified &&
                    !sameFamily &&
                    beforePkg.isNotBlank() &&
                    afterPkg.isNotBlank() &&
                    beforePkg.equals(afterPkg, ignoreCase = true) &&
                    !beforePkg.equals(match.packageName, ignoreCase = true)
                stuckOnPreviousPkg = stillSameOldPkg && !leftPreviousApp
            }
        }

        val finalOk = launchResult.ok && !stuckOnPreviousPkg
        val landedOnDifferentActivity = launchResult.ok && !verified && leftPreviousApp && afterPkg.isNotBlank()
        return LiveActionExecutionResult(
            summaryLabel = when {
                !launchResult.ok -> "Gagal membuka ${match.label}"
                stuckOnPreviousPkg -> "${match.label} belum terbuka"
                landedOnDifferentActivity -> "Membuka ${match.label}"
                else -> "Membuka ${match.label}"
            },
            responseJson = JSONObject()
                .put("ok", finalOk)
                .put("appName", match.label)
                .put("packageName", match.packageName)
                .put("verified", verified)
                .put("taskState", when {
                    finalOk && verified -> "COMPLETED"
                    finalOk -> "LAUNCH_SENT"
                    else -> "FAILED"
                })
                .apply {
                    if (afterPkg.isNotBlank()) put("foregroundPackage", afterPkg)
                    if (leftPreviousApp && !verified) put("transitionedToForeground", true)
                    if (verificationUnavailable) put("verificationUnavailable", true)
                    if (launchResult.viaAccessibility) put("viaAccessibility", true)
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (landedOnDifferentActivity) {
                        put(
                            "note",
                            "Aplikasi kemungkinan sedang memuat layar awal/izin/alias ($afterPkg) untuk ${match.label}. Periksa screenAfter sebelum mengklaim gagal.",
                        )
                    }
                    if (stuckOnPreviousPkg) {
                        put("stuckOnPreviousPkg", true)
                        put(
                            "error",
                            "Intent buka ${match.label} (${match.packageName}) dikirim, tetapi layar masih tetap di $afterPkg setelah menunggu ~3.5 detik.",
                        )
                    } else if (!launchResult.ok) {
                        put("error", launchResult.error.ifBlank { "Sistem menolak membuka ${match.label}." })
                    }
                },
        )
    }

    internal fun handleOpenUrlWithBrowser(rawUrl: String, targetBrowserRaw: String): LiveActionExecutionResult {
        return handleOpenUrl(rawUrl, targetBrowserRaw)
    }

    private fun handleListApps(queryRaw: String): LiveActionExecutionResult {
        val ctx = context ?: return LiveActionExecutionResult(
            summaryLabel = "Daftar app gagal",
            responseJson = JSONObject().put("ok", false).put("error", "Context Android tidak tersedia."),
        )
        val all = getLaunchableAppsCached(ctx)
        val filtered = filterAndRankApps(queryRaw, all)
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

    private fun handleOpenUrl(rawUrl: String, targetBrowserRaw: String = ""): LiveActionExecutionResult {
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
        val uri = Uri.parse(clean)
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val browserQuery = targetBrowserRaw.trim()
        var targetedPkg = ""
        if (browserQuery.isNotEmpty()) {
            val candidatePkg = if (browserQuery.equals("current", ignoreCase = true)) {
                LiveDeviceControlBridge.activeService?.getCurrentForegroundPackage().orEmpty()
            } else {
                findBestAppMatch(browserQuery, getLaunchableAppsCached(ctx))?.packageName.orEmpty()
            }
            if (candidatePkg.isNotBlank()) {
                val probe = Intent(Intent.ACTION_VIEW, uri).setPackage(candidatePkg)
                val resolved = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        ctx.packageManager.queryIntentActivities(probe, PackageManager.ResolveInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        ctx.packageManager.queryIntentActivities(probe, 0)
                    }
                }.getOrNull().orEmpty()
                if (resolved.isNotEmpty()) {
                    intent.setPackage(candidatePkg)
                    targetedPkg = candidatePkg
                }
            }
        }
        val launchResult = LiveBalGuard.launchActivitySafely(ctx, intent, "URL")

        return LiveActionExecutionResult(
            summaryLabel = if (launchResult.ok) "Membuka link" else "Gagal membuka link",
            responseJson = JSONObject()
                .put("ok", launchResult.ok)
                .put("url", clean)
                .apply {
                    if (targetedPkg.isNotBlank()) {
                        put("targetPackage", targetedPkg)
                        put("browserPackage", targetedPkg)
                    }
                    if (launchResult.blockedByBal) put("blockedByBal", true)
                    if (!launchResult.ok) put("error", launchResult.error.ifBlank { "Tidak ada browser yang bisa membuka URL ini." })
                },
        )
    }

    private fun sharesPackageRoot(pkgA: String, pkgB: String): Boolean {
        val partsA = pkgA.lowercase().split('.').filter { it.isNotBlank() }
        val partsB = pkgB.lowercase().split('.').filter { it.isNotBlank() }
        if (partsA.size < 2 || partsB.size < 2) return false
        return partsA[0] == partsB[0] && partsA[1] == partsB[1] &&
            (partsA.size < 3 || partsB.size < 3 || partsA[2] == partsB[2] || partsA[1].length >= 4)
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

    private fun getLaunchableAppsCached(ctx: Context): List<LaunchableAppInfo> {
        val now = System.currentTimeMillis()
        val cached = cachedLaunchableApps
        if (cached.isNotEmpty() && now - appCacheUpdatedAtMs <= APP_CACHE_TTL_MS) {
            return cached
        }
        val fresh = queryLaunchableApps(ctx)
        cachedLaunchableApps = fresh
        appCacheUpdatedAtMs = now
        return fresh
    }

    private fun getLauncherPackagesCached(ctx: Context?): Set<String> {
        if (ctx == null) return emptySet()
        val now = System.currentTimeMillis()
        val cached = cachedLauncherPackages
        if (cached.isNotEmpty() && now - launcherCacheUpdatedAtMs <= APP_CACHE_TTL_MS) {
            return cached
        }
        val fresh = queryLauncherPackages(ctx)
        cachedLauncherPackages = fresh
        launcherCacheUpdatedAtMs = now
        return fresh
    }

    companion object {
        const val POST_ACTION_MAX_ELEMENTS = 65
        const val APP_CACHE_TTL_MS = 60_000L

        const val TOOL_OBSERVE_SCREEN = "observe_screen"
        const val TOOL_GET_SCREEN_ELEMENTS = "get_screen_elements"
        const val TOOL_TAP_NODE = "tap_node"
        const val TOOL_TAP_ELEMENT = "tap_element"
        const val TOOL_TAP_SCREEN = "tap_screen"
        const val TOOL_LONG_PRESS = "long_press"
        const val TOOL_DOUBLE_TAP = "double_tap"
        const val TOOL_SWIPE_SCROLL = "swipe_scroll"
        const val TOOL_DRAG_SWIPE = "drag_swipe"
        const val TOOL_EXECUTE_ACTION_BATCH = "execute_action_batch"
        const val TOOL_DRAW_STROKES = "draw_strokes"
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
        const val TOOL_SCROLL_UNTIL_FOUND = "scroll_until_found"
        const val TOOL_WAIT_AND_TAP = "wait_and_tap"
        const val TOOL_WATCH_SCREEN_RULE = "watch_screen_rule"
        const val TOOL_LIST_WATCH_RULES = "list_watch_rules"
        const val TOOL_CLEAR_WATCH_RULES = "clear_watch_rules"
        const val TOOL_SET_RINGER_MODE = "set_ringer_mode"
        const val TOOL_SET_BRIGHTNESS = "set_brightness"
        const val TOOL_VIBRATE_PATTERN = "vibrate_pattern"
        const val TOOL_OPEN_QUICK_PANEL = "open_quick_panel"
        const val TOOL_EXTRACT_SCREEN_DIGEST = "extract_screen_digest"
        const val TOOL_SEARCH_IN_APP = "search_in_app"
        const val TOOL_GET_NOTIFICATIONS = "get_notifications"
        const val TOOL_REPLY_NOTIFICATION = "reply_notification"
        const val TOOL_DISMISS_NOTIFICATION = "dismiss_notification"
        const val TOOL_FIND_CONTACT = "find_contact"
        const val TOOL_GET_UPCOMING_EVENTS = "get_upcoming_events"
        const val TOOL_CREATE_CALENDAR_EVENT = "create_calendar_event"
        const val TOOL_GET_CURRENT_LOCATION = "get_current_location"
        const val TOOL_NAVIGATE_MAPS = "navigate_maps"
        const val TOOL_CAPTURE_CAMERA_LOOK = "capture_camera_look"
        const val TOOL_DELEGATE_UI_MISSION = "delegate_ui_mission"
        const val TOOL_DELEGATE_WEB_RESEARCH = "delegate_web_research"
        const val TOOL_DELEGATE_WORKSPACE_TASK = "delegate_workspace_task"
        const val TOOL_JARVIS_MEMORY = "jarvis_memory"
        const val TOOL_JARVIS_ROUTINE = "jarvis_routine"
        const val TOOL_HIGHLIGHT_SCREEN_AREA = "highlight_screen_area"

        val ALL_CANONICAL_TOOLS: Set<String> = LiveToolRegistry.ALL_CANONICAL_NAMES

        fun settleDelayForAction(toolName: String): Long = LiveToolRegistry.settleDelayFor(toolName)

        fun normalizedToPixel(xNorm: Double, yNorm: Double, screenW: Int, screenH: Int): Pair<Int, Int> {
            return LiveGeometryGuard.normalizedToPixel(xNorm, yNorm, screenW, screenH)
        }

        fun findExactOrAliasAppMatch(query: String, apps: List<LaunchableAppInfo>): LaunchableAppInfo? {
            val q = query.trim().lowercase()
            if (q.isEmpty() || apps.isEmpty()) return null
            val candidates = LiveConfigRegistry.appAliasCandidates(q)

            for (cand in candidates) {
                val candCompact = cand.replace(Regex("""[\s\-_.]"""), "")
                apps.firstOrNull { it.label.equals(cand, ignoreCase = true) }?.let { return it }
                apps.firstOrNull { it.packageName.equals(cand, ignoreCase = true) }?.let { return it }
                if (candCompact.isNotEmpty()) {
                    apps.firstOrNull {
                        it.label.lowercase().replace(Regex("""[\s\-_.]"""), "") == candCompact
                    }?.let { return it }
                }
            }
            return null
        }

        fun findBestAppMatch(query: String, apps: List<LaunchableAppInfo>): LaunchableAppInfo? {
            findExactOrAliasAppMatch(query, apps)?.let { return it }
            val q = query.trim().lowercase()
            if (q.isEmpty() || apps.isEmpty()) return null
            val candidates = LiveConfigRegistry.appAliasCandidates(q)
            val nonWordRegex = Regex("""[^a-z0-9]+""")

            fun tokenize(raw: String): List<String> =
                raw.lowercase().split(nonWordRegex).filter { it.isNotEmpty() }

            var bestApp: LaunchableAppInfo? = null
            var bestScore = Int.MIN_VALUE
            var bestLabelLen = Int.MAX_VALUE

            for (app in apps) {
                val labelLow = app.label.trim().lowercase()
                val pkgLow = app.packageName.trim().lowercase()
                val labelTokens = tokenize(labelLow)
                val labelTokenSet = labelTokens.toSet()
                var appBest = 0

                for (cand in candidates) {
                    val candClean = cand.trim().lowercase()
                    if (candClean.isEmpty()) continue
                    val candTokens = tokenize(candClean)
                    val score = when {
                        labelLow == candClean -> 1_000
                        pkgLow == candClean -> 950
                        candTokens.isNotEmpty() && candTokens.all { it in labelTokenSet } -> {
                            // Prefer matching ALL query words with minimal extra words (e.g., "google chrome" -> "Chrome" / "Google Chrome", not "Google").
                            val matchedCount = candTokens.size
                            val extraTokens = (labelTokens.size - matchedCount).coerceAtLeast(0)
                            val startsBoost = if (labelLow.startsWith(candClean)) 30 else 0
                            700 + matchedCount * 40 - extraTokens * 25 + startsBoost
                        }
                        labelLow.startsWith(candClean) -> {
                            // Penalize extra trailing words heavily so shorter exact prefix wins.
                            val extraChars = (labelLow.length - candClean.length).coerceAtLeast(0)
                            500 - extraChars.coerceAtMost(120)
                        }
                        candTokens.size >= 2 && candTokens.any { it.length >= 3 && it in labelTokenSet } -> {
                            // Partial multi-word token overlap (e.g., "Google Chrome" vs "Chrome" when alias didn't fire):
                            // prefer higher matched ratio and fewer extra tokens.
                            val matched = candTokens.count { it in labelTokenSet }
                            val extraTokens = (labelTokens.size - matched).coerceAtLeast(0)
                            val coveragePct = (matched * 100) / candTokens.size
                            320 + coveragePct + matched * 20 - extraTokens * 15
                        }
                        labelLow.contains(candClean) -> {
                            val extraChars = (labelLow.length - candClean.length).coerceAtLeast(0)
                            240 - extraChars.coerceAtMost(100)
                        }
                        pkgLow.contains(candClean) -> {
                            val extraChars = (pkgLow.length - candClean.length).coerceAtLeast(0)
                            160 - extraChars.coerceAtMost(80)
                        }
                        else -> 0
                    }
                    if (score > appBest) appBest = score
                }

                if (appBest > 0 && (appBest > bestScore || (appBest == bestScore && labelLow.length < bestLabelLen))) {
                    bestScore = appBest
                    bestApp = app
                    bestLabelLen = labelLow.length
                }
            }
            return bestApp
        }

        private val GENERIC_APP_CATEGORY_PREFIXES = listOf(
            "aplikasi game ",
            "aplikasi ",
            "game ",
            "app ",
            "apk ",
        )

        /**
         * Filters and ranks installed launchable apps using exact/alias, stripped-category,
         * substring, and multi-word token matching so natural queries like "game sudoku"
         * reliably find "Sudoku" instead of returning an empty list.
         */
        fun filterAndRankApps(queryRaw: String, apps: List<LaunchableAppInfo>): List<LaunchableAppInfo> {
            val query = queryRaw.trim().lowercase()
            if (query.isEmpty()) return apps
            if (apps.isEmpty()) return emptyList()

            val strippedQuery = GENERIC_APP_CATEGORY_PREFIXES
                .firstOrNull { query.startsWith(it) }
                ?.let { query.removePrefix(it).trim() }
                ?.takeIf { it.length >= 2 }
                ?: query

            val nonWordRegex = Regex("""[^a-z0-9]+""")
            val queryCandidates = buildSet {
                add(query)
                add(strippedQuery)
                addAll(LiveConfigRegistry.appAliasCandidates(query))
                if (strippedQuery != query) {
                    addAll(LiveConfigRegistry.appAliasCandidates(strippedQuery))
                }
            }.filter { it.isNotBlank() }

            val meaningfulTokens = strippedQuery
                .split(nonWordRegex)
                .filter { it.length >= 3 && it !in setOf("game", "app", "apk", "aplikasi") }

            val bestAliasMatch = findBestAppMatch(strippedQuery, apps)
                ?: findBestAppMatch(query, apps)

            val scored = mutableListOf<Pair<Int, LaunchableAppInfo>>()
            for (app in apps) {
                val labelLow = app.label.trim().lowercase()
                val pkgLow = app.packageName.trim().lowercase()
                val labelTokens = labelLow.split(nonWordRegex).filter { it.isNotEmpty() }.toSet()
                val score = when {
                    bestAliasMatch != null && app.packageName == bestAliasMatch.packageName -> 1_000
                    queryCandidates.any { labelLow == it } -> 900
                    queryCandidates.any { pkgLow == it } -> 850
                    queryCandidates.any { labelLow.startsWith(it) } -> 700
                    queryCandidates.any { labelLow.contains(it) } -> 600
                    meaningfulTokens.isNotEmpty() && meaningfulTokens.all { it in labelTokens || pkgLow.contains(it) } -> 520
                    meaningfulTokens.isNotEmpty() && meaningfulTokens.any { it in labelTokens || labelLow.contains(it) || pkgLow.contains(it) } -> 350
                    else -> 0
                }
                if (score > 0) {
                    scored.add(score to app)
                }
            }
            return scored
                .sortedWith(compareByDescending<Pair<Int, LaunchableAppInfo>> { it.first }.thenBy { it.second.label.lowercase() })
                .map { it.second }
        }

        fun isSafeHttpUrl(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return false
            val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "https" && scheme != "http") return false
            return !uri.host.isNullOrBlank()
        }
    }
}
