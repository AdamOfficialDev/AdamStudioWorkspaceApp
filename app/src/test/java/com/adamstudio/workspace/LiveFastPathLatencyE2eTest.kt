package com.adamstudio.workspace

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Rect
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcQualityStats
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveFastPathLatencyE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.setService(null)
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
    }

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        pkg: String = "com.zhiliaoapp.musically",
        clickable: Boolean = true,
        enabled: Boolean = true,
        rect: Rect = Rect(900, 1200, 1040, 1340),
    ): IndexedScreenNode = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        viewId = "",
        className = "android.widget.Button",
        packageName = pkg,
        windowType = "application",
        rect = rect,
        xNorm = 900,
        yNorm = 520,
        observedScreenW = 1080,
        observedScreenH = 2400,
        clickable = clickable,
        longClickable = false,
        editable = false,
        scrollable = false,
        enabled = enabled,
    )

    private fun registerLaunchableApp(packageName: String, label: String) {
        val pm = shadowOf(app.packageManager)
        val info = ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                this.packageName = packageName
                name = "$packageName.MainActivity"
                nonLocalizedLabel = label
                applicationInfo = ApplicationInfo().apply {
                    this.packageName = packageName
                    nonLocalizedLabel = label
                }
            }
        }
        pm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            info,
        )
        pm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName),
            info,
        )
    }

    private fun awaitCondition(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    // -------------------------------------------------------------------------
    // 1. LiveFastCommandRouter — Core Intents across all apps
    // -------------------------------------------------------------------------

    @Test
    fun router_matches_scroll_and_swipe_variants_immediately() {
        val downCases = listOf(
            "scroll",
            "Scroll bawah",
            "tolong scroll ke bawah cepat",
            "scroll lagi dong",
            "gulir ke bawah",
            "next video",
            "video selanjutnya",
        )
        for (phrase in downCases) {
            val match = LiveFastCommandRouter.match(phrase, standbySnapshot = null)
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("swipe_scroll", match?.toolName)
            assertEquals("down", JSONObject(match!!.argsJson).getString("direction"))
        }

        val upMatch = LiveFastCommandRouter.match("scroll ke atas dong", standbySnapshot = null)
        assertEquals("up", JSONObject(upMatch!!.argsJson).getString("direction"))

        val leftMatch = LiveFastCommandRouter.match("geser kiri", standbySnapshot = null)
        assertEquals("left", JSONObject(leftMatch!!.argsJson).getString("direction"))

        val rightMatch = LiveFastCommandRouter.match("geser kanan", standbySnapshot = null)
        assertEquals("right", JSONObject(rightMatch!!.argsJson).getString("direction"))
    }

    @Test
    fun router_matches_tiktok_quick_actions_using_fresh_standby_snapshot() {
        val now = 10_000L
        val saveNode = makeNode(1, desc = "Tambahkan atau hapus dari Favorit", pkg = "com.zhiliaoapp.musically")
        val likeNode = makeNode(2, desc = "Suka video", pkg = "com.zhiliaoapp.musically")
        val commentNode = makeNode(3, desc = "Baca komentar", pkg = "com.zhiliaoapp.musically")
        val shareNode = makeNode(4, desc = "Bagikan video", pkg = "com.zhiliaoapp.musically")
        val snapshot = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "com.zhiliaoapp.musically",
            nodes = listOf(saveNode, likeNode, commentNode, shareNode),
            capturedAtMs = now - 500L,
        )

        val saveMatch = LiveFastCommandRouter.match("simpan video ini", snapshot, nowMs = now)
        assertEquals("tap_element", saveMatch?.toolName)
        assertEquals(saveNode, saveMatch?.directStandbyNode)

        val likeMatch = LiveFastCommandRouter.match("like video", snapshot, nowMs = now)
        assertEquals(likeNode, likeMatch?.directStandbyNode)

        val commentMatch = LiveFastCommandRouter.match("buka komentar", snapshot, nowMs = now)
        assertEquals(commentNode, commentMatch?.directStandbyNode)

        val shareMatch = LiveFastCommandRouter.match("bagikan video", snapshot, nowMs = now)
        assertEquals(shareNode, shareMatch?.directStandbyNode)

        // Stale snapshot (> 10s) must NOT trigger blind tap.
        val staleMatch = LiveFastCommandRouter.match("simpan video ini", snapshot, nowMs = now + 20_000L)
        assertNull(staleMatch)
    }

    @Test
    fun router_whatsapp_in_app_settings_stays_inside_whatsapp() {
        val now = 20_000L
        // Case A: Overflow menu visible on WhatsApp home -> tap "Opsi lainnya", never system Settings.
        val overflowNode = makeNode(1, desc = "Opsi lainnya", pkg = "com.whatsapp")
        val homeSnapshot = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "com.whatsapp",
            nodes = listOf(overflowNode),
            capturedAtMs = now - 200L,
        )
        val fromHome = LiveFastCommandRouter.match("buka setelan", homeSnapshot, nowMs = now)
        assertNotNull(fromHome)
        assertEquals("tap_element", fromHome?.toolName)
        assertEquals(overflowNode, fromHome?.directStandbyNode)

        // Case B: Menu popup open showing "Setelan" -> tap "Setelan" directly.
        val setelanNode = makeNode(2, text = "Setelan", pkg = "com.whatsapp")
        val menuSnapshot = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "com.whatsapp",
            nodes = listOf(setelanNode),
            capturedAtMs = now - 100L,
        )
        val fromMenu = LiveFastCommandRouter.match("buka setelan", menuSnapshot, nowMs = now)
        assertEquals("tap_element", fromMenu?.toolName)
        assertEquals(setelanNode, fromMenu?.directStandbyNode)

        // Case C: Explicit Android system settings overrides in-app context.
        val sysSettings = LiveFastCommandRouter.match("buka pengaturan hp", menuSnapshot, nowMs = now)
        assertEquals("open_settings", sysSettings?.toolName)
        assertTrue(JSONObject(sysSettings!!.argsJson).getBoolean("is_system_explicit"))
    }

    @Test
    fun router_matches_navigation_system_controls_and_open_app_safely() {
        val navBack = LiveFastCommandRouter.match("kembali", null)
        assertEquals("global_action", navBack?.toolName)
        assertEquals("back", JSONObject(navBack!!.argsJson).getString("action"))

        val closeApp = LiveFastCommandRouter.match("tutup aplikasi", null)
        assertEquals("close_app", JSONObject(closeApp!!.argsJson).getString("action"))

        val dndOn = LiveFastCommandRouter.match("aktifkan mode dnd", null)
        assertEquals("set_ringer_mode", dndOn?.toolName)
        assertEquals("dnd", JSONObject(dndOn!!.argsJson).getString("mode"))

        val flashOn = LiveFastCommandRouter.match("nyalakan senter", null)
        assertEquals("set_flashlight", flashOn?.toolName)
        assertTrue(JSONObject(flashOn!!.argsJson).getBoolean("enabled"))

        val volUp = LiveFastCommandRouter.match("naikkan volume", null)
        assertEquals("adjust_volume", volUp?.toolName)
        assertEquals("up", JSONObject(volUp!!.argsJson).getString("action"))

        val pauseMedia = LiveFastCommandRouter.match("pause video", null)
        assertEquals("media_control", pauseMedia?.toolName)
        assertEquals("pause", JSONObject(pauseMedia!!.argsJson).getString("action"))

        // Interim safety: partial word "buka ti" blocked when exactAppExistsCheck rejects it.
        val partialInterim = LiveFastCommandRouter.match(
            rawTranscript = "buka ti",
            standbySnapshot = null,
            isInterim = true,
            appExistsCheck = { it == "ti" || it == "tiktok" },
            exactAppExistsCheck = { it == "tiktok" },
        )
        assertNull(partialInterim)

        val exactInterim = LiveFastCommandRouter.match(
            rawTranscript = "buka TikTok cepat",
            standbySnapshot = null,
            isInterim = true,
            appExistsCheck = { it == "tiktok" },
            exactAppExistsCheck = { it == "tiktok" },
        )
        assertEquals("open_app", exactInterim?.toolName)
        assertEquals("tiktok", JSONObject(exactInterim!!.argsJson).getString("app_name"))
    }

    @Test
    fun router_blocks_sensitive_apps_questions_and_compound_commands() {
        val now = 30_000L
        val bankSnapshot = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "com.bca.mobile",
            nodes = listOf(makeNode(1, text = "Simpan", pkg = "com.bca.mobile")),
            capturedAtMs = now,
        )
        assertNull(LiveFastCommandRouter.match("scroll", bankSnapshot, nowMs = now))
        assertNull(LiveFastCommandRouter.match("klik simpan", bankSnapshot, nowMs = now))

        // Questions must NOT trigger fast-path execution.
        assertNull(LiveFastCommandRouter.match("apa isi layar ini?", null))
        assertNull(LiveFastCommandRouter.match("gimana cara buka setelan?", null))

        // Compound / multi-step utterances must go to Gemini Live cleanly.
        assertNull(LiveFastCommandRouter.match("buka whatsapp lalu kirim pesan", null))
        assertNull(LiveFastCommandRouter.match("buka tiktok dan like", null))
        assertNull(LiveFastCommandRouter.match("cari resep nasi goreng", null))
        assertNull(LiveFastCommandRouter.match("set alarm jam 7 pagi", null))

        // Interim explicit tap blocks partial prefixes but allows exact match.
        val normalSnap = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "com.example.app",
            nodes = listOf(makeNode(1, text = "Lanjutkan", pkg = "com.example.app")),
            capturedAtMs = now,
        )
        assertNull(LiveFastCommandRouter.match("klik Lanjut", normalSnap, nowMs = now, isInterim = true))
        assertNotNull(LiveFastCommandRouter.match("klik Lanjutkan", normalSnap, nowMs = now, isInterim = true))
    }

    // -------------------------------------------------------------------------
    // 2. FastPathDeduplicator
    // -------------------------------------------------------------------------

    @Test
    fun deduplicator_suppresses_matching_and_alias_calls_within_window_only() {
        val dedup = LiveFastCommandRouter.FastPathDeduplicator(windowMs = 2_500L)
        dedup.recordExecution("open_app", "wa", nowMs = 1_000L)

        // Cloud sends full name "WhatsApp" within window -> deduplicated!
        assertTrue(dedup.shouldDeduplicate("open_app", JSONObject().put("app_name", "WhatsApp"), nowMs = 2_200L))
        // Different app -> NOT deduplicated!
        assertFalse(dedup.shouldDeduplicate("open_app", JSONObject().put("app_name", "TikTok"), nowMs = 2_200L))
        // After window expires -> NOT deduplicated!
        assertFalse(dedup.shouldDeduplicate("open_app", JSONObject().put("app_name", "WhatsApp"), nowMs = 4_000L))

        // clearTool removes only that tool.
        dedup.recordExecution("swipe_scroll", "down", nowMs = 5_000L)
        dedup.recordExecution("open_app", "tt", nowMs = 5_000L)
        dedup.clearTool("swipe_scroll")
        assertFalse(dedup.shouldDeduplicate("swipe_scroll", JSONObject().put("direction", "down"), nowMs = 5_100L))
        assertTrue(dedup.shouldDeduplicate("open_app", JSONObject().put("app_name", "TikTok"), nowMs = 5_100L))
    }

    // -------------------------------------------------------------------------
    // 3. LiveDeviceActionExecutor — RAM Cache & Non-Blocking executeFast()
    // -------------------------------------------------------------------------

    @Test
    fun executor_executeFast_open_app_dispatches_without_polling_and_caches_apps() = runBlocking {
        registerLaunchableApp("com.zhiliaoapp.musically", "TikTok")
        val settleCalls = AtomicInteger(0)
        val executor = LiveDeviceActionExecutor(
            context = app,
            settleDelayFn = { settleCalls.incrementAndGet() },
            onRequestImmediateFrame = {},
        )

        // Prewarm cache and verify lookup resolves from RAM.
        executor.prewarmAppCache()
        assertEquals("com.zhiliaoapp.musically", executor.resolveExactLaunchableAppFromCache("tt")?.packageName)
        assertNull(executor.resolveExactLaunchableAppFromCache("ti"))

        val startedNs = System.nanoTime()
        val result = executor.executeFast("open_app", JSONObject().put("app_name", "TikTok").toString())
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L

        assertTrue("Expected ok=true, got ${result.responseJson}", result.responseJson.optBoolean("ok", false))
        assertTrue(result.responseJson.optBoolean("fastPath", false))
        assertEquals("com.zhiliaoapp.musically", result.responseJson.optString("packageName"))
        assertEquals("Zero polling/settle delay expected on executeFast", 0, settleCalls.get())
        assertTrue("Expected < 100ms dispatch, was ${elapsedMs}ms", elapsedMs < 100L)

        // Cache invalidation picks up newly installed app cleanly.
        registerLaunchableApp("com.whatsapp", "WhatsApp")
        assertNull("Still serving warm cache before invalidation", executor.resolveExactLaunchableAppFromCache("wa"))
        executor.invalidateAppCache()
        assertEquals("com.whatsapp", executor.resolveExactLaunchableAppFromCache("wa")?.packageName)
    }

    // -------------------------------------------------------------------------
    // 4. LiveSessionCoordinator E2E — Interim Fast-Path, Dedup & NO Auto-Switch
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_fires_fast_path_on_interim_deduplicates_cloud_call_and_never_auto_switches_webrtc() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyFastPathTest123456",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveDeviceControlEnabled = true,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
            val fastExecCalls = CopyOnWriteArrayList<Pair<String, String>>()
            val standardExecCalls = CopyOnWriteArrayList<Pair<String, String>>()

            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override fun prewarmAppCache(force: Boolean) {}
                override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult {
                    fastExecCalls.add(name to argsJson)
                    return LiveActionExecutionResult(
                        summaryLabel = "Scroll bawah",
                        responseJson = JSONObject().put("ok", true).put("fastPath", true),
                    )
                }
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    standardExecCalls.add(name to argsJson)
                    return LiveActionExecutionResult(
                        summaryLabel = "STD $name",
                        responseJson = JSONObject().put("ok", true),
                    )
                }
            }

            val coordinator = LiveSessionCoordinator(
                host = FakeHost(app, scope, settingsFlow),
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = FakeAudioEngine(app),
                webRtcClient = fakeRtc,
                overlayController = NoOpOverlay(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 1 }
            val cb = fakeRtc.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // A. Bare interim "scroll" waits for direction so "scroll" + "ke kanan" never fires "down" prematurely.
            cb.onInputTranscription("scroll", finished = false)
            Thread.sleep(60L)
            assertEquals("Bare interim 'scroll' must wait for direction", 0, fastExecCalls.size)

            // B. Directional interim chunk " bawah" triggers local executeFast immediately.
            cb.onInputTranscription(" bawah", finished = false)
            awaitCondition {
                fastExecCalls.size == 1 && coordinator.uiState.value.lastDeviceAction.contains("ms)")
            }
            assertEquals("swipe_scroll", fastExecCalls[0].first)
            assertTrue(coordinator.uiState.value.lastDeviceAction.contains("ms)"))

            // C. Final transcript confirmation in the SAME bubble does NOT double-scroll.
            cb.onInputTranscription("scroll bawah", finished = true)
            Thread.sleep(50L)
            assertEquals(1, fastExecCalls.size)

            // C. Delayed cloud ToolCall for the same scroll is deduplicated without re-executing.
            cb.onToolCalls(
                listOf(
                    LiveToolCall(
                        id = "cloud-scroll-1",
                        name = "swipe_scroll",
                        argsJson = JSONObject().put("direction", "down").put("amount", "medium").toString(),
                    ),
                ),
            )
            awaitCondition { fakeRtc.toolResponses.isNotEmpty() }
            assertEquals(0, standardExecCalls.size)
            assertTrue(fakeRtc.toolResponses.last().third.optBoolean("deduplicatedByFastPath", false))

            // D. Poor WebRTC packet loss / jitter must NEVER auto-switch to WebSocket!
            cb.onWebRtcQuality(
                LiveWebRtcQualityStats(
                    quality = LiveNetworkQuality.POOR,
                    packetsLost = 95,
                    jitterMs = 35,
                    jitterBufferDelayMs = 220,
                    concealedSamples = 5000L,
                    acceleratedSamples = 1200L,
                ),
            )
            assertEquals(LiveTransportMode.WEBRTC, coordinator.uiState.value.activeTransportMode)
            assertEquals(LiveNetworkQuality.POOR, coordinator.uiState.value.webRtcQuality)
            assertEquals(95, coordinator.uiState.value.webRtcPacketsLost)
            assertEquals("WebSocket MUST never be auto-connected", 0, fakeWs.connectCount)

            coordinator.stopLiveSession()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun coordinator_allows_repeat_scroll_after_turn_complete_and_resets_dedup_on_stop() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyFastPathRepeat123456",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveDeviceControlEnabled = true,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
            val fastCalls = CopyOnWriteArrayList<String>()

            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override fun prewarmAppCache(force: Boolean) {}
                override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult {
                    fastCalls.add(name)
                    return LiveActionExecutionResult(
                        summaryLabel = "Scroll bawah",
                        responseJson = JSONObject().put("ok", true).put("fastPath", true),
                    )
                }
            }

            val coordinator = LiveSessionCoordinator(
                host = FakeHost(app, scope, settingsFlow),
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = FakeAudioEngine(app),
                webRtcClient = fakeRtc,
                overlayController = NoOpOverlay(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 1 }
            val cb = fakeRtc.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            cb.onInputTranscription("scroll", finished = true)
            awaitCondition { fastCalls.size == 1 }

            // Turn finishes -> trailing duplicate "scroll" within 2.8s cooldown is suppressed
            // (prevents single utterance from firing 2-3x).
            cb.onTurnComplete()
            Thread.sleep(1_250L)
            cb.onInputTranscription("scroll", finished = true)
            Thread.sleep(80L)
            assertEquals("Duplicate scroll within cooldown must NOT re-fire", 1, fastCalls.size)

            // After 2.8s cooldown elapses, an intentional repeat "scroll" executes cleanly.
            Thread.sleep(1_700L)
            cb.onInputTranscription("scroll", finished = true)
            awaitCondition { fastCalls.size == 2 && coordinator.uiState.value.deviceActionsExecuted == 2 }
            assertEquals(2, coordinator.uiState.value.deviceActionsExecuted)

            // Stop session clears dedup state cleanly.
            coordinator.stopLiveSession()
            assertEquals(LiveConnectionState.IDLE, coordinator.uiState.value.connectionState)
            assertEquals(0, coordinator.uiState.value.deviceActionsExecuted)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun coordinator_blocks_fast_path_in_sensitive_app_and_clears_dedup_on_failure() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyFastPathGuard123456",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveDeviceControlEnabled = true,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
            val fastCalls = CopyOnWriteArrayList<String>()
            val standardCalls = CopyOnWriteArrayList<String>()
            var failNextFast = true

            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override fun prewarmAppCache(force: Boolean) {}
                override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult {
                    fastCalls.add(name)
                    return if (failNextFast) {
                        LiveActionExecutionResult(
                            summaryLabel = "Gagal scroll",
                            responseJson = JSONObject().put("ok", false).put("error", "gesture failed"),
                        )
                    } else {
                        LiveActionExecutionResult(
                            summaryLabel = "Scroll bawah",
                            responseJson = JSONObject().put("ok", true).put("fastPath", true),
                        )
                    }
                }
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    standardCalls.add(name)
                    return LiveActionExecutionResult(
                        summaryLabel = "Cloud retry OK",
                        responseJson = JSONObject().put("ok", true),
                    )
                }
            }

            val coordinator = LiveSessionCoordinator(
                host = FakeHost(app, scope, settingsFlow),
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = FakeAudioEngine(app),
                webRtcClient = fakeRtc,
                overlayController = NoOpOverlay(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 1 }
            val cb = fakeRtc.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // A. Fast-path fails -> dedup entry MUST be rolled back so cloud ToolCall can retry cleanly.
            cb.onInputTranscription("scroll bawah", finished = true)
            awaitCondition { fastCalls.size == 1 }
            Thread.sleep(40L)
            cb.onToolCalls(
                listOf(
                    LiveToolCall(
                        id = "retry-scroll-1",
                        name = "swipe_scroll",
                        argsJson = JSONObject().put("direction", "down").put("amount", "medium").toString(),
                    ),
                ),
            )
            awaitCondition { fakeRtc.toolResponses.isNotEmpty() }
            assertEquals("Cloud retry must NOT be suppressed after local fast-path failure", 1, standardCalls.size)
            assertFalse(fakeRtc.toolResponses.last().third.optBoolean("deduplicatedByFastPath", false))

            // B. Sensitive banking app blocks fast-path execution completely.
            failNextFast = false
            val fakeBankService = object : LiveDeviceControlService() {
                override fun getCurrentForegroundPackage(): String = "com.bca.mobile"
            }
            LiveDeviceControlBridge.setService(fakeBankService)
            cb.onTurnComplete()
            cb.onInputTranscription("scroll atas", finished = true)
            Thread.sleep(60L)
            assertEquals("Sensitive app must block local fast-path", 1, fastCalls.size)

            coordinator.stopLiveSession()
        } finally {
            LiveDeviceControlBridge.setService(null)
            scope.cancel()
        }
    }

    @Test
    fun coordinator_merges_split_interim_open_app_chunks_and_deduplicates_alias_cloud_call() {
        registerLaunchableApp("com.whatsapp", "WhatsApp")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    apiKey = "AIzaKeyFastPathOpenApp123456",
                    liveTransportMode = LiveTransportMode.WEBRTC,
                    liveDeviceControlEnabled = true,
                ),
            )
            val fakeWs = FakeLiveTransport(ownsAudioPipeline = false, supportsTextInput = true, supportsRawVideoTrack = false)
            val fakeRtc = FakeLiveTransport(ownsAudioPipeline = true, supportsTextInput = false, supportsRawVideoTrack = true)
            val fastApps = CopyOnWriteArrayList<String>()
            val standardCalls = CopyOnWriteArrayList<String>()

            val fakeExecutor = object : LiveDeviceActionExecutor(app) {
                override suspend fun executeFast(name: String, argsJson: String): LiveActionExecutionResult {
                    fastApps.add("$name:${JSONObject(argsJson).optString("app_name")}")
                    return LiveActionExecutionResult(
                        summaryLabel = "Membuka WhatsApp",
                        responseJson = JSONObject()
                            .put("ok", true)
                            .put("verified", true)
                            .put("taskState", "COMPLETED")
                            .put("fastPath", true)
                            .put("packageName", "com.whatsapp"),
                    )
                }
                override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
                    standardCalls.add(name)
                    return LiveActionExecutionResult("STD $name", JSONObject().put("ok", true))
                }
            }
            fakeExecutor.prewarmAppCache()

            val coordinator = LiveSessionCoordinator(
                host = FakeHost(app, scope, settingsFlow),
                keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
                liveClient = fakeWs,
                audioEngine = FakeAudioEngine(app),
                webRtcClient = fakeRtc,
                overlayController = NoOpOverlay(app),
                actionExecutor = fakeExecutor,
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            coordinator.startLiveSession()
            awaitCondition { fakeRtc.connectCount == 1 }
            val cb = fakeRtc.callbacks.last()
            cb.onSetupComplete()
            awaitCondition { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // Incremental speech chunks: "buka " (no trigger) -> "wa" (triggers immediately via exact alias cache!).
            cb.onInputTranscription("buka ", finished = false)
            Thread.sleep(30L)
            assertEquals(0, fastApps.size)

            cb.onInputTranscription("wa", finished = false)
            awaitCondition { fastApps.size == 1 && coordinator.uiState.value.foregroundPackage == "com.whatsapp" }
            assertEquals("open_app:wa", fastApps[0])

            // Final cloud ToolCall sending canonical "WhatsApp" is deduplicated cleanly.
            cb.onToolCalls(
                listOf(
                    LiveToolCall(
                        id = "cloud-open-wa",
                        name = "open_app",
                        argsJson = JSONObject().put("app_name", "WhatsApp").toString(),
                    ),
                ),
            )
            awaitCondition { fakeRtc.toolResponses.isNotEmpty() }
            assertEquals(0, standardCalls.size)
            assertTrue(fakeRtc.toolResponses.last().third.optBoolean("deduplicatedByFastPath", false))

            coordinator.stopLiveSession()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun executor_executeFast_bypasses_settle_delays_for_non_open_app_tools_too() = runBlocking {
        val fastSettleCount = AtomicInteger(0)
        val fastExecutor = LiveDeviceActionExecutor(
            context = app,
            settleDelayFn = { fastSettleCount.incrementAndGet() },
            onRequestImmediateFrame = {},
        )
        val startedNs = System.nanoTime()
        val fastRes = fastExecutor.executeFast(
            "set_ringer_mode",
            JSONObject().put("mode", "vibrate").toString(),
        )
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        assertEquals(0, fastSettleCount.get())
        assertTrue("Expected fast non-open_app dispatch < 100ms, got ${elapsedMs}ms", elapsedMs < 100L)
        assertFalse(fastRes.responseJson.has("screenAfter"))
    }

    // -------------------------------------------------------------------------
    // Lightweight test doubles
    // -------------------------------------------------------------------------

    private class FakeHost(
        override val application: Application,
        override val scope: CoroutineScope,
        private val settingsFlow: MutableStateFlow<AppSettings>,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: StudioRepository = StudioRepository(StudioDatabase.getInstance(application).conversationDao(), application.filesDir)
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
        override val settings: StateFlow<AppSettings> = settingsFlow.asStateFlow()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)

        override fun currentSessionKey(): String = "live_fast_test"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState = transform(SessionComposerState())
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { settingsFlow.value = next }
        override fun cancelRecording() {}
    }

    private class NoOpOverlay(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }

    private class FakeAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean = true
        override fun stop() {}
        override fun currentRouteLabel(): String = "Speaker"
    }

    private class FakeLiveTransport(
        override val ownsAudioPipeline: Boolean,
        override val supportsTextInput: Boolean,
        override val supportsRawVideoTrack: Boolean,
    ) : GeminiLiveClient(OkHttpClient()) {
        @Volatile var connectCount: Int = 0
        val callbacks = CopyOnWriteArrayList<GeminiLiveCallbacks>()
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        private var connectedFlag = false

        override val isConnected: Boolean
            get() = connectedFlag

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            connectCount += 1
            this.callbacks.add(callbacks)
            connectedFlag = true
        }
        override fun disconnect() {
            connectedFlag = false
        }
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }
        override fun currentRouteLabel(): String = "WebRTC"
    }
}
