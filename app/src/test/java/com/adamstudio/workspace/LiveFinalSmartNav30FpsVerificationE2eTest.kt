package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveBackActionBudget
import com.adamstudio.workspace.harness.live.LiveBackActionBudget.BackIntentMode
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveNavigationMemory
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveFinalSmartNav30FpsVerificationE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = false)
        LiveDeviceControlBridge.fallbackAppContext = null
    }

    // -------------------------------------------------------------------------
    // 1. Real-Time 30 FPS Cadence, Network Throttle & Continuous Watcher Memory
    // -------------------------------------------------------------------------

    @Test
    fun frameEncoderAndProtocol_allow30FpsCadenceAndCapUnderDegradedNetwork() {
        // Speech onset throttle lowered well below old 450ms choke.
        assertTrue(
            "speechOnsetVideoThrottleMs must stay <= 120ms for snappy sync",
            LiveConfigRegistry.networkConfig.speechOnsetVideoThrottleMs in 1L..120L,
        )

        // 30 FPS cadence (~33ms) allows changed frames every 34ms and blocks jitter inside 15ms.
        assertFalse(
            LiveScreenFrameEncoder.shouldSendFrame(
                nowMs = 1_015L,
                lastSentMs = 1_000L,
                minIntervalMs = 33L,
                keepaliveMs = 700L,
                forced = false,
                signatureChanged = true,
            ),
        )
        assertTrue(
            LiveScreenFrameEncoder.shouldSendFrame(
                nowMs = 1_034L,
                lastSentMs = 1_000L,
                minIntervalMs = 33L,
                keepaliveMs = 700L,
                forced = false,
                signatureChanged = true,
            ),
        )

        val good30 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(30, 768, LiveNetworkQuality.GOOD)
        val degraded30 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(30, 768, LiveNetworkQuality.DEGRADED)
        val poor30 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(30, 768, LiveNetworkQuality.POOR)
        assertTrue("GOOD 30fps bitrate must exceed DEGRADED", good30.maxBitrateBps > degraded30.maxBitrateBps)
        assertTrue("DEGRADED 30fps bitrate must exceed POOR", degraded30.maxBitrateBps > poor30.maxBitrateBps)
    }

    @Test
    fun coordinatorE2E_continuousWatcherRecordsNonSensitiveScreensAndClearsSensitiveApps() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(AppSettings(apiKey = "AIzaTestKey", liveAutoOverlay = false, liveCursorEnabled = true))
        val client = RecordingLiveClient()
        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})

        val appPkg = "com.example.media"
        val rootNodes = rootBottomNavNodes(appPkg, listOf("Beranda", "Cari", "Pustaka", "Profil"))
        val detailNodes = subPageNodes(appPkg, "Setelan", upLabel = "Navigate up")
        val svc = FakeFinalA11yService(currentPkg = appPkg, currentNodes = rootNodes)
        LiveDeviceControlBridge.setService(svc)
        val coordinator = buildCoordinator(app, scope, settings, client, executor)

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // Watcher continuously learns root BEFORE user ever speaks.
            LiveDeviceControlBridge.onAccessibilityScreenPulse?.invoke()
            awaitTrue { executor.navigationMemory.currentDepth(appPkg) == 0 }
            assertTrue(executor.navigationMemory.hasSeenRoot(appPkg))

            // User navigates into sub-page -> watcher updates depth to 1 automatically.
            svc.currentNodes = detailNodes
            LiveDeviceControlBridge.onAccessibilityScreenPulse?.invoke()
            awaitTrue { executor.navigationMemory.currentDepth(appPkg) == 1 }

            // Entering sensitive banking app clears/ignores navigation memory immediately.
            val bankPkg = "com.bca.mobile"
            executor.navigationMemory.recordScreen(bankPkg, rootNodes)
            svc.currentPkg = bankPkg
            svc.currentNodes = rootBottomNavNodes(bankPkg, listOf("Transfer", "Saldo", "Kartu", "Info"))
            LiveDeviceControlBridge.onAccessibilityScreenPulse?.invoke()
            awaitTrue { executor.navigationMemory.currentDepth(bankPkg) == -1 }
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
        assertEquals("Stopping Live session must reset navigation memory", -1, executor.navigationMemory.currentDepth(appPkg))
    }

    // -------------------------------------------------------------------------
    // 2. Real-World Video & Multi-App Scenarios (TikTok-like, WhatsApp-like, Shortcut, Launcher)
    // -------------------------------------------------------------------------

    @Test
    fun subAgentE2E_tiktokSearchResultsAndWhatsAppPrivacyReturnToExactRootWithoutHardcoding() = runTest {
        // Scenario A: Video repro — TikTok search results (has top tabs + back arrow, NOT root)
        val ttPkg = "com.zhiliaoapp.musically"
        val ttSearchResults = listOf(
            makeNode(0, desc = "Back", viewId = "$ttPkg:id/btn_back", rect = Rect(16, 100, 130, 210), pkg = ttPkg),
            makeNode(1, text = "Kacha Urus", rect = Rect(160, 110, 760, 200), pkg = ttPkg, clickable = false),
            makeNode(2, text = "Top", rect = Rect(60, 250, 210, 330), pkg = ttPkg),
            makeNode(3, text = "Users", rect = Rect(230, 250, 390, 330), pkg = ttPkg),
            makeNode(4, text = "Videos", rect = Rect(410, 250, 580, 330), pkg = ttPkg),
            makeNode(5, text = "LIVE", rect = Rect(600, 250, 750, 330), pkg = ttPkg),
        )
        val ttSearchInput = subPageNodes(ttPkg, "Search", upLabel = "Navigate up")
        val ttHomeRoot = rootBottomNavNodes(ttPkg, listOf("Beranda", "Teman", "Kotak Masuk", "Profil"))

        assertEquals(BackIntentMode.RETURN_TO_APP_ROOT, LiveBackActionBudget.parseBackIntent("kembali ke halaman awal TikTok").mode)
        assertFalse(
            "Search results with back-up arrow must NOT be misclassified as app root",
            LiveNavigationMemory.analyzeScreen(ttPkg, ttSearchResults).looksLikeRoot,
        )

        val ttBacks = AtomicInteger(0)
        val ttSvc = FakeFinalA11yService(
            currentPkg = ttPkg,
            currentNodes = ttSearchResults,
            onGlobalBack = {
                if (ttBacks.incrementAndGet() == 1) ttSearchInput else ttHomeRoot
            },
        )
        val ttRes = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "kembali ke halaman awal TikTok",
            maxStepsRaw = 8,
            startAppRaw = "",
            runtime = LiveHarnessRuntime(
                context = null,
                accessibilityProvider = { ttSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                foregroundPackageProvider = { ttSvc.currentPkg },
                navigationMemory = LiveNavigationMemory(),
                uiPlanner = { prompt ->
                    val nav = prompt.lines().firstOrNull { it.startsWith("NAV_STATE:") }.orEmpty()
                    if (nav.contains("atLikelyRoot=true")) {
                        Result.success("""{"done":true,"verification":"Beranda dan bottom bar utama terlihat","summary":"Sudah di halaman awal"}""")
                    } else {
                        Result.success("""{"done":false,"tool":"global_action","args":{"action":"back"}}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { _, args ->
                LiveActionExecutionResult("back", ttSvc.executeGlobalAction(JSONObject(args).optString("action")))
            },
        )
        assertTrue(ttRes.responseJson.optBoolean("ok", false))
        assertEquals("TikTok search results -> search input -> home root requires exactly 2 backs", 2, ttBacks.get())

        // Scenario B: WhatsApp Privacy -> Settings -> Chats root
        val waPkg = "com.whatsapp"
        val waPrivacy = subPageNodes(waPkg, "Privacy", upLabel = "Navigate up")
        val waSettings = subPageNodes(waPkg, "Settings", upLabel = "Navigate up")
        val waChatsRoot = rootBottomNavNodes(waPkg, listOf("Chats", "Updates", "Communities", "Calls"))
        assertEquals(BackIntentMode.RETURN_TO_APP_ROOT, LiveBackActionBudget.parseBackIntent("balik ke halaman chat WhatsApp").mode)

        val waBacks = AtomicInteger(0)
        val waSvc = FakeFinalA11yService(
            currentPkg = waPkg,
            currentNodes = waPrivacy,
            onGlobalBack = {
                if (waBacks.incrementAndGet() == 1) waSettings else waChatsRoot
            },
        )
        val waNavStates = mutableListOf<String>()
        val waRes = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "balik ke halaman chat WhatsApp",
            maxStepsRaw = 8,
            startAppRaw = "",
            runtime = LiveHarnessRuntime(
                context = null,
                accessibilityProvider = { waSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                foregroundPackageProvider = { waSvc.currentPkg },
                navigationMemory = LiveNavigationMemory(),
                uiPlanner = { prompt ->
                    val nav = prompt.lines().firstOrNull { it.startsWith("NAV_STATE:") }.orEmpty()
                    waNavStates += nav
                    if (nav.contains("atLikelyRoot=true")) {
                        Result.success("""{"done":true,"verification":"Tab Chats terlihat di halaman utama","summary":"Sudah di halaman chat"}""")
                    } else {
                        Result.success("""{"done":false,"tool":"global_action","args":{"action":"back"}}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { _, args ->
                LiveActionExecutionResult("back", waSvc.executeGlobalAction(JSONObject(args).optString("action")))
            },
        )
        assertTrue(waRes.responseJson.optBoolean("ok", false))
        assertEquals(2, waBacks.get())
        assertTrue(waNavStates.last().contains("rootShortcut=index:0 label:\"Chats\""))
    }

    @Test
    fun subAgentE2E_rootShortcutTappedDirectlyAndLauncherSwitchAbortsSafely() = runTest {
        // 1) Visible primary root tab shortcut ("Beranda") lets planner jump straight home with 0 back presses.
        val pkg = "com.example.video"
        val nodes = rootBottomNavNodes(pkg, listOf("Beranda", "Jelajah", "Kotak Masuk", "Profil"))
        val backCalls = AtomicInteger(0)
        val tappedIndex = AtomicInteger(-1)
        val svc = FakeFinalA11yService(
            currentPkg = pkg,
            currentNodes = nodes,
            onTapNode = { idx ->
                tappedIndex.set(idx)
                JSONObject().put("ok", true).put("matched", nodes[idx].bestLabel)
            },
        )
        var step = 0
        val res = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "kembali ke halaman awal aplikasi",
            maxStepsRaw = 6,
            startAppRaw = "",
            runtime = LiveHarnessRuntime(
                context = null,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                foregroundPackageProvider = { svc.currentPkg },
                navigationMemory = LiveNavigationMemory(),
                uiPlanner = { prompt ->
                    val nav = prompt.lines().firstOrNull { it.startsWith("NAV_STATE:") }.orEmpty()
                    assertTrue("NAV_STATE must expose Beranda shortcut: $nav", nav.contains("rootShortcut=index:0 label:\"Beranda\""))
                    step += 1
                    if (step == 1) {
                        Result.success("""{"done":false,"tool":"tap_node","args":{"index":0}}""")
                    } else {
                        Result.success("""{"done":true,"verification":"Beranda aktif di halaman awal","summary":"Selesai"}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { tool, args ->
                if (tool == "global_action") {
                    backCalls.incrementAndGet()
                    LiveActionExecutionResult("back", svc.executeGlobalAction("back"))
                } else {
                    LiveActionExecutionResult("tap", svc.tapNodeByIndex(JSONObject(args).optInt("index")))
                }
            },
        )
        assertTrue(res.responseJson.optBoolean("ok", false))
        assertEquals(0, backCalls.get())
        assertEquals(0, tappedIndex.get())

        // 2) Switching out to launcher during RETURN_TO_APP_ROOT aborts immediately without pressing back again.
        val launcherBackCalls = AtomicInteger(0)
        val switchSvc = FakeFinalA11yService(
            currentPkg = pkg,
            currentNodes = subPageNodes(pkg, "Detail", upLabel = "Back"),
            onGlobalBack = {
                launcherBackCalls.incrementAndGet()
                it.currentPkg = "com.google.android.apps.nexuslauncher"
                listOf(makeNode(0, text = "Pixel Launcher", rect = Rect(100, 100, 500, 200), pkg = it.currentPkg))
            },
        )
        val launcherRes = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "kembali ke halaman awal aplikasi",
            maxStepsRaw = 6,
            startAppRaw = "",
            runtime = LiveHarnessRuntime(
                context = null,
                accessibilityProvider = { switchSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                foregroundPackageProvider = { switchSvc.currentPkg },
                launcherPackagesProvider = { setOf("com.google.android.apps.nexuslauncher") },
                navigationMemory = LiveNavigationMemory(),
                uiPlanner = { Result.success("""{"done":false,"tool":"global_action","args":{"action":"back"}}""") },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            executeStepFn = { _, _ -> LiveActionExecutionResult("back", switchSvc.executeGlobalAction("back")) },
        )
        assertFalse(launcherRes.responseJson.optBoolean("ok", true))
        assertTrue(launcherRes.responseJson.optBoolean("abortedByUserAppSwitch", false))
        assertEquals(1, launcherBackCalls.get())
    }

    // -------------------------------------------------------------------------
    // 3. No-Extra-Clicks, Coordinate Proximity & Failed-Retry Safety E2E
    // -------------------------------------------------------------------------

    @Test
    fun orchestratorE2E_tapScreenProximityAndFailedTapRetryBehaveAccurately() = runTest {
        val pkg = "com.example.app"
        val nodes = listOf(
            makeNode(0, text = "Account", rect = Rect(100, 300, 400, 420), pkg = pkg),
            makeNode(1, text = "Privacy", rect = Rect(100, 900, 400, 1020), pkg = pkg),
            makeNode(2, text = "Account", rect = Rect(100, 1200, 400, 1320), pkg = pkg),
        )
        val tapAttempts = AtomicInteger(0)
        var remainingElementFailures = 2
        val svc = FakeFinalA11yService(
            currentPkg = pkg,
            currentNodes = nodes,
            onTapNode = { idx ->
                tapAttempts.incrementAndGet()
                JSONObject().put("ok", true).put("matched", nodes[idx].bestLabel)
            },
            onTapElement = { query ->
                tapAttempts.incrementAndGet()
                if (remainingElementFailures > 0) {
                    remainingElementFailures -= 1
                    JSONObject().put("ok", false).put("error", "Temporary miss")
                } else {
                    JSONObject().put("ok", true).put("matched", query)
                }
            },
            onTapAt = { _, _ ->
                tapAttempts.incrementAndGet()
                JSONObject().put("ok", true)
            },
        )
        var utterance = "klik akun"
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = null,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { utterance },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // 1) First tap_screen succeeds; rapid duplicate within 48px is blocked; far coordinate (>48px) is NOT blocked by proximity.
        val s1 = orch.executeStepFast("tap_screen", """{"px":250,"py":360,"coord_space":"pixel"}""").result.responseJson
        assertTrue(s1.optBoolean("ok", false))
        val s2 = orch.executeStepFast("tap_screen", """{"px":270,"py":375,"coord_space":"pixel"}""").result.responseJson
        assertFalse(s2.optBoolean("ok", true))
        assertTrue(s2.optBoolean("duplicateTapBlocked", false))
        val sFar = orch.executeStepFast("tap_screen", """{"px":250,"py":1260,"coord_space":"pixel"}""").result.responseJson
        assertFalse(sFar.optBoolean("duplicateTapBlocked", false))
        assertTrue(sFar.optBoolean("ok", false))

        // 2) Persistent failure (both initial + auto-recovery miss) returns ok=false and does NOT poison tap guard.
        utterance = "buka privasi"
        val eFail = orch.executeStepFast("tap_element", """{"text":"Privacy"}""").result.responseJson
        assertFalse(eFail.optBoolean("ok", true))
        val eRetryOk = orch.executeStepFast("tap_element", """{"text":"Privacy"}""").result.responseJson
        assertTrue(eRetryOk.optBoolean("ok", false))
        val eDupBlocked = orch.executeStepFast("tap_element", """{"text":"Privacy"}""").result.responseJson
        assertFalse(eDupBlocked.optBoolean("ok", true))
        assertTrue(eDupBlocked.optBoolean("duplicateTapBlocked", false))

        // 3) Transient 1-miss auto-recovery succeeds (retried=true) AND records tap so rapid duplicate is blocked.
        utterance = "pilih akun"
        remainingElementFailures = 1
        val eAutoRecover = orch.executeStepFast("tap_element", """{"text":"Account"}""")
        assertTrue(eAutoRecover.result.responseJson.optBoolean("ok", false))
        assertTrue(eAutoRecover.retried)
        val eAfterRecoverDup = orch.executeStepFast("tap_element", """{"text":"Account"}""").result.responseJson
        assertFalse(eAfterRecoverDup.optBoolean("ok", true))
        assertTrue(eAfterRecoverDup.optBoolean("duplicateTapBlocked", false))
    }

    @Test
    fun coordinatorE2E_singleTargetOpenStopsExtraClicksAndUnlocksForRootShortcutOrNewCommand() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(AppSettings(apiKey = "AIzaTestKey", liveModelId = "gemini-live-1", liveAutoOverlay = false, liveCursorEnabled = true))
        val client = RecordingLiveClient()
        val pkg = "com.example.settings"
        val initialNodes = listOf(
            makeNode(0, text = "Settings", rect = Rect(100, 260, 900, 380), pkg = pkg),
            makeNode(1, text = "Last seen and online", rect = Rect(100, 520, 900, 640), pkg = pkg),
            makeNode(2, text = "Beranda", rect = Rect(10, 2180, 260, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        )
        val settingsSubNodes = listOf(
            makeNode(0, text = "Settings Header", rect = Rect(100, 120, 900, 240), pkg = pkg, clickable = false),
            makeNode(1, text = "Last seen and online", rect = Rect(100, 520, 900, 640), pkg = pkg),
            makeNode(2, text = "Beranda", rect = Rect(10, 2180, 260, 2360), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        )
        val tappedLabels = CopyOnWriteArrayList<String>()
        lateinit var svc: FakeFinalA11yService
        svc = FakeFinalA11yService(
            currentPkg = pkg,
            currentNodes = initialNodes,
            onTapNode = { idx ->
                val lbl = svc.currentNodes[idx].bestLabel
                tappedLabels += lbl
                if (lbl == "Settings") {
                    svc.currentNodes = settingsSubNodes
                }
                JSONObject().put("ok", true).put("matched", lbl)
            },
        )
        LiveDeviceControlBridge.setService(svc)
        val coordinator = buildCoordinator(app, scope, settings, client)

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // User orders strictly "buka setting" -> first tap opens Settings (UI transitions), extra tap on unrelated row is stopped.
            assertTrue(coordinator.sendLiveText("buka setting"))
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("c1", "tap_node", """{"index":0}""")))
            awaitTrue { client.toolResponses.any { it.first == "c1" } }
            assertTrue(client.toolResponses.first { it.first == "c1" }.third.optBoolean("ok", false))

            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("c2", "tap_node", """{"index":1}""")))
            awaitTrue { client.toolResponses.any { it.first == "c2" } }
            assertTrue(client.toolResponses.first { it.first == "c2" }.third.optBoolean("stoppedAfterSingleStep", false))
            assertEquals(listOf("Settings"), tappedLabels.toList())

            // Switching to root-return utterance cleanly unlocks tapping the primary root shortcut tab.
            assertTrue(coordinator.sendLiveText("kembali ke halaman awal aplikasi"))
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("c3", "tap_node", """{"index":2}""")))
            awaitTrue { client.toolResponses.any { it.first == "c3" } }
            assertTrue(client.toolResponses.first { it.first == "c3" }.third.optBoolean("ok", false))
            assertEquals(listOf("Settings", "Beranda"), tappedLabels.toList())
        } finally {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    @Test
    fun promptTemplateContract_encodesSmart3ModeBackHonestyAndCursorRestRules() {
        val harnessTemplate = LivePromptCatalog.buildSystemInstruction(
            personaStyle = LivePersonaStyle.STANDARD,
        )
        assertTrue(harnessTemplate.contains("SMART 3-MODE `back` NAVIGATION"))
        assertTrue(harnessTemplate.contains("RETURN_TO_APP_ROOT") || harnessTemplate.contains("kembali ke halaman awal"))
        assertTrue(harnessTemplate.contains("backBudgetExhausted=true"))
        assertTrue(harnessTemplate.contains("leave the cursor resting at the last clicked coordinate"))
        assertTrue(harnessTemplate.contains("double_tap"))
        assertTrue(harnessTemplate.contains("kamu bisa tap sendiri"))
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun rootBottomNavNodes(pkg: String, tabs: List<String>): List<IndexedScreenNode> {
        val step = 1080 / tabs.size.coerceAtLeast(1)
        return tabs.mapIndexed { idx, label ->
            makeNode(
                index = idx,
                text = label,
                rect = Rect(idx * step + 10, 2180, (idx + 1) * step - 10, 2360),
                pkg = pkg,
                zone = LiveGeometryGuard.ZONE_BOTTOM_BAR,
            )
        }
    }

    private fun subPageNodes(pkg: String, title: String, upLabel: String): List<IndexedScreenNode> = listOf(
        makeNode(0, desc = upLabel, viewId = "$pkg:id/btn_back", rect = Rect(16, 100, 140, 220), pkg = pkg),
        makeNode(1, text = title, rect = Rect(180, 110, 760, 210), pkg = pkg, clickable = false),
        makeNode(2, text = "Row item $title", rect = Rect(60, 340, 1000, 480), pkg = pkg),
    )

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        viewId: String = "",
        rect: Rect,
        pkg: String,
        zone: String = LiveGeometryGuard.ZONE_CONTENT,
        clickable: Boolean = true,
    ): IndexedScreenNode = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        viewId = viewId,
        className = "android.widget.Button",
        packageName = pkg,
        windowType = "app",
        rect = rect,
        xNorm = ((rect.centerX() / 1080f) * 1000).toInt(),
        yNorm = ((rect.centerY() / 2400f) * 1000).toInt(),
        observedScreenW = 1080,
        observedScreenH = 2400,
        clickable = clickable,
        longClickable = false,
        editable = false,
        scrollable = false,
        enabled = true,
        px = rect.centerX(),
        py = rect.centerY(),
        zone = zone,
        inWebView = false,
    )

    private fun buildCoordinator(
        app: Application,
        scope: CoroutineScope,
        settings: MutableStateFlow<AppSettings>,
        client: RecordingLiveClient,
        executor: LiveDeviceActionExecutor = LiveDeviceActionExecutor(context = app, settleDelayFn = {}),
    ): LiveSessionCoordinator = LiveSessionCoordinator(
        host = FakeHost(app, scope, settings),
        keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
        liveClient = client,
        audioEngine = NoOpAudioEngine(app),
        overlayController = NoOpOverlay(app),
        actionExecutor = executor,
        navigateToHome = {},
        startServiceVoiceOnly = {},
        startServiceScreenShare = { _, _, _ -> },
        stopServiceProjectionOnly = {},
        stopServiceAll = {},
    )

    private fun awaitTrue(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class FakeFinalA11yService(
        var currentPkg: String,
        var currentNodes: List<IndexedScreenNode>,
        val onGlobalBack: (FakeFinalA11yService) -> List<IndexedScreenNode> = { it.currentNodes },
        val onTapNode: (Int) -> JSONObject = { idx ->
            JSONObject().put("ok", true).put("matched", currentNodes.firstOrNull { it.index == idx }?.bestLabel.orEmpty())
        },
        val onTapElement: (String) -> JSONObject = { q ->
            JSONObject().put("ok", true).put("matched", q)
        },
        val onTapAt: (Int, Int) -> JSONObject = { x, y ->
            JSONObject().put("ok", true).put("px", x).put("py", y)
        },
    ) : LiveDeviceControlService() {

        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)

        override fun getCurrentForegroundPackage(): String = currentPkg
        override fun getSnapshotNode(index: Int): IndexedScreenNode? = currentNodes.firstOrNull { it.index == index }
        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes
        override fun collectWatcherSnapshot(maxElements: Int): Pair<String, List<IndexedScreenNode>> = currentPkg to currentNodes
        override suspend fun tapNodeByIndex(index: Int): JSONObject = onTapNode(index)
        override suspend fun tapElementByText(query: String, scope: String, userIntent: String): JSONObject = onTapElement(query)

        override fun peekBestMatchingNodeInfo(query: String, scope: String, userIntent: String): MatchedNodePeek? {
            val match = currentNodes.firstOrNull { it.bestLabel.equals(query, ignoreCase = true) } ?: return null
            return MatchedNodePeek(
                label = match.bestLabel,
                zone = match.zone,
                inWebView = match.inWebView,
                rect = Rect(match.rect),
                screenW = 1080,
                screenH = 2400,
            )
        }

        override fun peekTapTarget(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
        ): TapTargetPeek {
            val tx = (px ?: 0.0).toInt()
            val ty = (py ?: 0.0).toInt()
            val hit = currentNodes.firstOrNull { it.rect.contains(tx, ty) }
            return TapTargetPeek(
                resolved = true,
                px = tx,
                py = ty,
                hitLabel = hit?.bestLabel.orEmpty(),
                coordSpaceUsed = "pixel",
                screenW = 1080,
                screenH = 2400,
                zone = hit?.zone.orEmpty(),
                inWebView = hit?.inWebView == true,
            )
        }

        override suspend fun tapAt(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
            durationMs: Long,
        ): JSONObject = onTapAt((px ?: x ?: 0.0).toInt(), (py ?: y ?: 0.0).toInt())

        override fun dumpScreenElements(maxElements: Int): JSONObject {
            val arr = JSONArray()
            currentNodes.forEach { n ->
                arr.put(
                    JSONObject()
                        .put("index", n.index)
                        .put("text", n.text)
                        .put("desc", n.desc)
                        .put("zone", n.zone)
                        .put("clickable", n.clickable)
                        .put("px", n.px)
                        .put("py", n.py),
                )
            }
            return JSONObject()
                .put("ok", true)
                .put("package", currentPkg)
                .put("screenWidthPx", 1080)
                .put("screenHeightPx", 2400)
                .put("elementCount", currentNodes.size)
                .put("elements", arr)
        }

        override fun executeGlobalAction(action: String): JSONObject {
            if (action.equals("back", ignoreCase = true)) {
                currentNodes = onGlobalBack(this)
                return JSONObject().put("ok", true).put("action", "back")
            }
            return JSONObject().put("ok", true).put("action", action)
        }
    }

    private class RecordingLiveClient : GeminiLiveClient(OkHttpClient()) {
        @Volatile
        var lastCallbacks: GeminiLiveCallbacks? = null
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        private var connected = false

        override val isConnected: Boolean get() = connected

        override fun connect(
            geminiBaseUrl: String,
            apiKey: String,
            config: LiveSessionConfig,
            callbacks: GeminiLiveCallbacks,
        ) {
            lastCallbacks = callbacks
            connected = true
        }

        override fun disconnect() {
            connected = false
            lastCallbacks = null
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected
        override fun sendTextMessage(text: String): Boolean = connected
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses += Triple(id, name, JSONObject(responseObj.toString()))
            return true
        }
    }

    private class NoOpAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun currentRouteLabel(): String = "Speaker"
        override fun start(
            onMicChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit,
            onSpeakingChanged: (Boolean) -> Unit,
        ): Boolean = true

        override fun stop() {}
        override fun interruptPlayback() {}
    }

    private class NoOpOverlay(app: Application) : LiveOverlayController(app) {
        override fun canDrawOverlays(): Boolean = false
        override fun showOrUpdate(state: LiveSessionUiState) {}
        override fun hide() {}
    }

    private class FakeHost(
        override val application: Application,
        override val scope: CoroutineScope,
        override val settings: MutableStateFlow<AppSettings>,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val repository: StudioRepository get() = error("unused")
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks = ConcurrentHashMap<String, Mutex>()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow("gemini-3.8-flash")
        override fun currentSessionKey(): String = "new"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(
            convId: String,
            fallback: Conversation?,
            transform: (Conversation) -> Conversation,
        ): Conversation? = null

        override fun mutateComposerStateFor(
            sessionKey: String,
            transform: (SessionComposerState) -> SessionComposerState,
        ): SessionComposerState = transform(SessionComposerState())

        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { settings.value = next }
        override fun cancelRecording() {}
    }
}
