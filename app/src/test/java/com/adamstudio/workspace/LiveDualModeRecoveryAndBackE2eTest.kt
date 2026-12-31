package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveBackActionBudget
import com.adamstudio.workspace.harness.live.LiveBackActionBudget.BackIntentMode
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveNavigationMemory
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveBalGuard
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveScreenShareBridge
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
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end dual-mode verification suite proving back navigation, root detection,
 * correction unlocking, out-of-band directive delivery, and deterministic auto-recovery
 * + auto-replay work reliably across BOTH WebRTC (supportsTextInput=false) and WebSocket
 * (supportsTextInput=true) transports across arbitrary Android apps.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveDualModeRecoveryAndBackE2eTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        LiveDeviceControlBridge.fallbackAppContext = app
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.clearCoordinateDebugLog()
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveBalGuard.canDrawOverlaysOverride = { true }
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.clearCoordinateDebugLog()
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveBalGuard.canDrawOverlaysOverride = null
    }

    // -------------------------------------------------------------------------
    // 1. LiveBackActionBudget natural wording, negation, and force-unstuck
    // -------------------------------------------------------------------------

    @Test
    fun backBudget_parsesNegatedOsHome_trailingTerus_pulang_andForceUnstuckPhrases() {
        // Negated OS qualifier MUST still trigger RETURN_TO_APP_ROOT.
        val negated = LiveBackActionBudget.parseBackIntent("bukan ke home hp, kembali ke halaman awal aplikasi")
        assertEquals(BackIntentMode.RETURN_TO_APP_ROOT, negated.mode)
        assertTrue(negated.maxAllowed >= 2)

        // Unnegated OS launcher request stays SINGLE_STEP.
        assertEquals(BackIntentMode.SINGLE_STEP, LiveBackActionBudget.parseBackIntent("kembali ke beranda hp").mode)

        // Continuous root return wording ("terus ke halaman awal") stays RETURN_TO_APP_ROOT.
        assertEquals(BackIntentMode.RETURN_TO_APP_ROOT, LiveBackActionBudget.parseBackIntent("kembali terus ke halaman awal").mode)
        assertEquals(BackIntentMode.RETURN_TO_APP_ROOT, LiveBackActionBudget.parseBackIntent("pulang ke halaman awal aplikasi").mode)

        // Real second-action compound command stays SINGLE_STEP.
        assertEquals(BackIntentMode.SINGLE_STEP, LiveBackActionBudget.parseBackIntent("kembali lalu buka youtube").mode)

        // Force/unstuck complaint reopens a prematurely locked root-return budget.
        var now = 1_000L
        val budget = LiveBackActionBudget(defaultClock = { now })
        val cmd1 = budget.onUserUtterance("kembali ke halaman awal aplikasi", transcriptId = "u1", isFinal = true, nowMs = now)
        assertTrue(budget.tryConsume(now).allowed)
        budget.markRootReached(cmd1)
        assertFalse(budget.tryConsume(now).allowed)

        now += 1_500L
        budget.onUserUtterance("kok belum kembali ke halaman awal", transcriptId = "u2", isFinal = true, nowMs = now)
        assertTrue("Force/unstuck phrase must reopen RETURN_TO_APP_ROOT", budget.isRootReturnActive())
        assertTrue(budget.tryConsume(now).allowed)
    }

    // -------------------------------------------------------------------------
    // 2. Unlabeled top-left back icon prevents false-positive root lock
    // -------------------------------------------------------------------------

    @Test
    fun navigationMemory_unlabeledTopLeftBackIconBlocksFalseRoot_whileAvatarOrMenuAllowsRoot() {
        val pkg = "com.example.commerce"
        val bottomTabs = listOf(
            makeNode(1, "Home", rect = Rect(0, 2200, 270, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(2, "Explore", rect = Rect(270, 2200, 540, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(3, "Cart", rect = Rect(540, 2200, 810, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
            makeNode(4, "Profile", rect = Rect(810, 2200, 1080, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        )

        val unlabeledBackSubpage = bottomTabs + makeNode(
            index = 10,
            text = "",
            desc = "",
            viewId = "com.example.commerce:id/iv_top_left_action",
            className = "android.widget.ImageButton",
            rect = Rect(16, 80, 128, 192),
            pkg = pkg,
            zone = LiveGeometryGuard.ZONE_TOP_BAR,
        )
        val analyzedSub = LiveNavigationMemory.analyzeScreen(pkg, unlabeledBackSubpage)
        assertTrue("Compact unlabeled top-left ImageButton must count as up arrow", analyzedSub.hasUpArrow)
        assertFalse("Sub-page with unlabeled back icon must NOT be misclassified as app root", analyzedSub.looksLikeRoot)

        val rootWithAvatar = bottomTabs + makeNode(
            index = 11,
            text = "",
            desc = "",
            viewId = "com.example.commerce:id/toolbar_avatar",
            className = "android.widget.ImageView",
            rect = Rect(16, 80, 128, 192),
            pkg = pkg,
            zone = LiveGeometryGuard.ZONE_TOP_BAR,
        )
        val analyzedRoot = LiveNavigationMemory.analyzeScreen(pkg, rootWithAvatar)
        assertFalse("Avatar icon must not be mistaken for a back arrow", analyzedRoot.hasUpArrow)
        assertTrue("True root screen with bottom tabs + avatar must classify as root", analyzedRoot.looksLikeRoot)
    }

    // -------------------------------------------------------------------------
    // 3. Both modes: RETURN_TO_APP_ROOT never locks on unchanged screen & never silences exhaustion
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_bothModes_returnToAppRoot_ignoresUnchangedRootLock_andReportsExhaustionWithoutSilence() {
        listOf(LiveTransportMode.WEBRTC, LiveTransportMode.WEBSOCKET).forEach { mode ->
            val pkg = "com.example.shop"
            val subNodes = buildSubpageWithUnlabeledBack(pkg, "Sub Detail")
            val trueRootNodes = buildRootBottomNav(pkg)
            val backCount = AtomicInteger(0)

            val harness = createHarness(
                mode = mode,
                initialPkg = pkg,
                initialNodes = subNodes,
                onBack = {
                    val n = backCount.incrementAndGet()
                    // Back 1 leaves screen unchanged on subpage; Back 2 transitions to real root.
                    if (n == 1) subNodes else trueRootNodes
                },
            )
            try {
                harness.startLive()
                harness.speakFinal("kembali ke halaman awal aplikasi")

                // Back 1: stays on subpage -> must NOT falsely mark root reached.
                harness.sendCloudToolCall("b1", "global_action", """{"action":"back"}""")
                val r1 = harness.awaitToolResponse("b1")
                assertTrue("[$mode] Back 1 must succeed", r1.optBoolean("ok", false))
                assertFalse("[$mode] Unchanged subpage must NOT trigger reachedAppRoot", r1.optBoolean("reachedAppRoot", false))

                // Back 2: actually transitions to true root -> marks root reached.
                harness.sendCloudToolCall("b2", "global_action", """{"action":"back"}""")
                val r2 = harness.awaitToolResponse("b2")
                assertTrue("[$mode] Back 2 must succeed", r2.optBoolean("ok", false))
                assertTrue("[$mode] True root transition must set reachedAppRoot=true", r2.optBoolean("reachedAppRoot", false))

                // Back 3: rejected honestly AND NOT silenced (skipReply=false), blaming internal limit (NOT OS).
                harness.sendCloudToolCall("b3", "global_action", """{"action":"back"}""")
                val r3 = harness.awaitToolResponse("b3")
                assertFalse("[$mode] Back 3 must be rejected", r3.optBoolean("ok", true))
                assertTrue("[$mode] Back 3 must flag backBudgetExhausted", r3.optBoolean("backBudgetExhausted", false))
                assertFalse("[$mode] RETURN_TO_APP_ROOT rejection must NEVER silence reply", r3.optBoolean("skipReply", false))
                assertTrue(
                    "[$mode] Rejection must explain internal cap clearly: ${r3.optString("note")}",
                    r3.optString("note").contains("bukan batasan sistem Android", ignoreCase = true),
                )
            } finally {
                harness.close()
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. Both modes: force/unstuck phrase executes deterministic root return
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_bothModes_forceUnstuckPhrase_reopensAndReturnsDeterministicallyToRoot() {
        listOf(LiveTransportMode.WEBRTC, LiveTransportMode.WEBSOCKET).forEach { mode ->
            val pkg = "com.example.videoapp"
            val sub2 = buildSubpageWithUnlabeledBack(pkg, "Comments")
            val sub1 = buildSubpageWithUnlabeledBack(pkg, "Player")
            val root = buildRootBottomNav(pkg)
            val backs = AtomicInteger(0)

            val harness = createHarness(
                mode = mode,
                initialPkg = pkg,
                initialNodes = sub2,
                onBack = {
                    when (backs.incrementAndGet()) {
                        1 -> sub1
                        else -> root
                    }
                },
            )
            try {
                harness.startLive()
                harness.speakFinal("kok belum kembali ke halaman awal")
                awaitTrue("[$mode] Deterministic root return must step back to root") {
                    backs.get() >= 2 &&
                        harness.coordinator.uiState.value.transcripts.any {
                            it.text.contains("Kembali ke halaman awal aplikasi")
                        }
                }
            } finally {
                harness.close()
            }
        }
    }

    // -------------------------------------------------------------------------
    // 5. Both modes: correction returns to originApp AND auto-replays pending goal
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_bothModes_correctionAutoRecovery_returnsToOriginAndReplaysGoal_andDeliversDirective() {
        listOf(LiveTransportMode.WEBRTC, LiveTransportMode.WEBSOCKET).forEach { mode ->
            val originPkg = "com.example.messenger"
            val wrongSettingsPkg = "com.android.settings"
            val harness = createHarness(
                mode = mode,
                initialPkg = originPkg,
                initialNodes = buildRootBottomNav(originPkg),
            )
            try {
                harness.startLive()

                // 1) User issues real command inside originApp.
                harness.speakFinal("buka privacy")
                // 2) Agent mistakenly jumps to OS Settings.
                harness.sendCloudToolCall("s1", "open_settings", """{"section":"privacy"}""")
                harness.awaitToolResponse("s1")
                harness.service.currentPkg = wrongSettingsPkg

                // 3) User corrects ("salah, bukan di situ").
                harness.speakFinal("salah, bukan di situ")

                // Both WebRTC AND WebSocket MUST deterministically execute open_app(originPkg) AND replay delegate_ui_mission("buka privacy")!
                awaitTrue("[$mode] Auto-recovery must return to $originPkg and replay 'buka privacy'") {
                    val tools = harness.executor.recordedCalls.map { it.first }
                    tools.contains("open_app") && tools.contains("delegate_ui_mission")
                }
                val openCall = harness.executor.recordedCalls.first { it.first == "open_app" }
                val replayCall = harness.executor.recordedCalls.first { it.first == "delegate_ui_mission" }
                assertEquals("[$mode] open_app must target origin package", originPkg, JSONObject(openCall.second).optString("app_name"))
                assertEquals("[$mode] Auto-replay must reuse exact user goal", "buka privacy", JSONObject(replayCall.second).optString("goal"))
                assertEquals(
                    "[$mode] activeUserUtterance during replay must be the original goal, not the complaint",
                    "buka privacy",
                    harness.executor.lastUtteranceSeenDuringReplay,
                )

                // Directive delivery check per transport!
                if (mode == LiveTransportMode.WEBSOCKET) {
                    assertTrue(
                        "[WEBSOCKET] Direct sendTextMessage must carry [AUTO-RECOVERY]",
                        harness.wsClient.sentTextMessages.any { it.contains("[AUTO-RECOVERY]") && it.contains(originPkg) },
                    )
                } else {
                    // WebRTC sendTextMessage always returns false — directive MUST arrive via next sendToolResponse("systemDirective")!
                    assertTrue("[WEBRTC] sendTextMessage is genuinely unsupported", harness.rtcClient.sentTextMessages.isEmpty())
                    harness.sendCloudToolCall("follow1", "observe_screen", "{}")
                    val resp = harness.awaitToolResponse("follow1")
                    assertTrue(
                        "[WEBRTC] Queued [AUTO-RECOVERY] directive must be delivered in sendToolResponse.systemDirective, got: $resp",
                        resp.optString("systemDirective").contains("[AUTO-RECOVERY]") &&
                            resp.optString("systemDirective").contains(originPkg),
                    )
                }
            } finally {
                harness.close()
            }
        }
    }

    // -------------------------------------------------------------------------
    // 6. Correction unlocks stale single-step tap lock so retry click actually runs
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_bothModes_correctionUnlocksSingleStepTapLock_soRetryTapExecutes() {
        listOf(LiveTransportMode.WEBRTC, LiveTransportMode.WEBSOCKET).forEach { mode ->
            val pkg = "com.example.mail"
            val harness = createHarness(
                mode = mode,
                initialPkg = pkg,
                initialNodes = listOf(
                    makeNode(1, "Spam", rect = Rect(40, 300, 1000, 440), pkg = pkg),
                    makeNode(2, "Privacy", rect = Rect(40, 480, 1000, 620), pkg = pkg),
                ),
            )
            try {
                harness.startLive()
                harness.speakFinal("klik privacy")
                // First tap succeeds at OS level (wrong target #1 "Spam"), setting single-step lock.
                harness.sendCloudToolCall("t1", "tap_node", """{"index":1}""")
                assertTrue(harness.awaitToolResponse("t1").optBoolean("ok", false))

                // User corrects -> lock MUST clear and next tap_node(#2) MUST genuinely execute (never fake stoppedAfterSingleStep).
                harness.speakFinal("salah, bukan yang itu")
                harness.sendCloudToolCall("t2", "tap_node", """{"index":2}""")
                val r2 = harness.awaitToolResponse("t2")
                assertFalse("[$mode] Retry after correction must NOT be swallowed by stoppedAfterSingleStep", r2.optBoolean("stoppedAfterSingleStep", false))
                assertTrue(
                    "[$mode] Retry tap_node(2) must actually invoke executor",
                    harness.executor.recordedCalls.any { it.first == "tap_node" && JSONObject(it.second).optInt("index") == 2 },
                )
            } finally {
                harness.close()
            }
        }
    }

    // -------------------------------------------------------------------------
    // 7. WebRTC empty promise on root-return queues directive & runs deterministic return
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_webrtc_emptyPromiseOnRootReturn_queuesDirectiveAndRunsDeterministicReturn() {
        val pkg = "com.example.social"
        val sub = buildSubpageWithUnlabeledBack(pkg, "Post Detail")
        val root = buildRootBottomNav(pkg)
        val backCount = AtomicInteger(0)
        val harness = createHarness(
            mode = LiveTransportMode.WEBRTC,
            initialPkg = pkg,
            initialNodes = sub,
            onBack = {
                backCount.incrementAndGet()
                root
            },
        )
        try {
            harness.startLive()
            harness.speakFinal("kembali ke halaman awal aplikasi")
            harness.callbacks().onOutputTranscription("Oke sebentar saya kembali.", finished = true)
            harness.callbacks().onTurnComplete()

            awaitTrue("[WEBRTC] Empty promise on root return must execute deterministic back") {
                backCount.get() >= 1
            }
            // Verify queued [EXECUTION_REQUIRED] directive arrives on next tool response.
            harness.sendCloudToolCall("obs1", "observe_screen", "{}")
            val resp = harness.awaitToolResponse("obs1")
            assertTrue(
                "[WEBRTC] Queued [EXECUTION_REQUIRED] must be delivered in systemDirective, got: $resp",
                resp.optString("systemDirective").contains("[EXECUTION_REQUIRED]"),
            )
        } finally {
            harness.close()
        }
    }

    // -------------------------------------------------------------------------
    // 8. stopLiveSession wipes pending directives cleanly across session restart
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_stopLiveSession_wipesPendingDirectivesAndRecoveryStateCleanly() {
        val harness = createHarness(
            mode = LiveTransportMode.WEBRTC,
            initialPkg = "com.example.app1",
            initialNodes = buildRootBottomNav("com.example.app1"),
        )
        try {
            harness.startLive()
            assertTrue(harness.coordinator.sendOrQueueTransportDirective("[AUTO-RECOVERY] stale"))
            harness.coordinator.stopLiveSession()
            assertTrue(harness.coordinator.consumePendingTransportDirectives().isEmpty())
        } finally {
            harness.close()
        }
    }

    // -------------------------------------------------------------------------
    // Helpers & Real Test Doubles
    // -------------------------------------------------------------------------

    private fun awaitTrue(msg: String = "Condition timed out", timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15L)
        }
        assertTrue(msg, predicate())
    }

    private fun buildRootBottomNav(pkg: String): List<IndexedScreenNode> = listOf(
        makeNode(1, "Home", rect = Rect(0, 2200, 270, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        makeNode(2, "Search", rect = Rect(270, 2200, 540, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        makeNode(3, "Cart", rect = Rect(540, 2200, 810, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        makeNode(4, "Profile", rect = Rect(810, 2200, 1080, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        makeNode(5, "Feed Content", rect = Rect(40, 300, 1040, 900), pkg = pkg),
    )

    private fun buildSubpageWithUnlabeledBack(pkg: String, title: String): List<IndexedScreenNode> = listOf(
        makeNode(1, "Home", rect = Rect(0, 2200, 270, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        makeNode(2, "Search", rect = Rect(270, 2200, 540, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        makeNode(3, "Cart", rect = Rect(540, 2200, 810, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        makeNode(4, "Profile", rect = Rect(810, 2200, 1080, 2380), pkg = pkg, zone = LiveGeometryGuard.ZONE_BOTTOM_BAR),
        makeNode(
            index = 10,
            text = "",
            desc = "",
            viewId = "$pkg:id/header_left_icon",
            className = "android.widget.ImageButton",
            rect = Rect(16, 80, 128, 192),
            pkg = pkg,
            zone = LiveGeometryGuard.ZONE_TOP_BAR,
        ),
        makeNode(11, title, rect = Rect(180, 90, 900, 180), pkg = pkg, zone = LiveGeometryGuard.ZONE_TOP_BAR, clickable = false),
    )

    private fun makeNode(
        index: Int,
        text: String,
        desc: String = "",
        viewId: String = "",
        className: String = "android.widget.Button",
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
        className = className,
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

    private inner class TestHarness(
        val mode: LiveTransportMode,
        val scope: CoroutineScope,
        val wsClient: FakeWsClient,
        val rtcClient: FakeWebRtcTransport,
        val service: FakeA11yService,
        val executor: FakeActionExecutor,
        val coordinator: LiveSessionCoordinator,
    ) {
        fun callbacks(): GeminiLiveCallbacks =
            requireNotNull(if (mode == LiveTransportMode.WEBRTC) rtcClient.lastCallbacks else wsClient.lastCallbacks)

        fun toolResponses(): List<Triple<String, String, JSONObject>> =
            if (mode == LiveTransportMode.WEBRTC) rtcClient.toolResponses else wsClient.toolResponses

        fun startLive() {
            coordinator.startLiveSession()
            awaitTrue("[$mode] transport connected") {
                (if (mode == LiveTransportMode.WEBRTC) rtcClient.lastCallbacks else wsClient.lastCallbacks) != null
            }
            callbacks().onSetupComplete()
            awaitTrue("[$mode] connectionState == LIVE") {
                coordinator.uiState.value.connectionState == LiveConnectionState.LIVE
            }
        }

        fun speakFinal(text: String) {
            callbacks().onInputTranscription(text, finished = true)
        }

        fun sendCloudToolCall(id: String, name: String, argsJson: String) {
            callbacks().onToolCalls(listOf(LiveToolCall(id, name, argsJson)))
        }

        fun awaitToolResponse(id: String): JSONObject {
            awaitTrue("[$mode] tool response for $id") {
                toolResponses().any { it.first == id }
            }
            return toolResponses().first { it.first == id }.third
        }

        fun close() {
            coordinator.stopLiveSession()
            scope.cancel()
        }
    }

    private fun createHarness(
        mode: LiveTransportMode,
        initialPkg: String,
        initialNodes: List<IndexedScreenNode>,
        onBack: (() -> List<IndexedScreenNode>)? = null,
    ): TestHarness {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settingsFlow = MutableStateFlow(
            AppSettings(
                apiKey = "test-dual-mode-key",
                liveDeviceControlEnabled = true,
                liveAutoOverlay = false,
                liveTransportMode = mode,
            ),
        )
        val wsClient = FakeWsClient()
        val rtcClient = FakeWebRtcTransport()
        val svc = FakeA11yService(initialPkg, initialNodes, onBack)
        LiveDeviceControlBridge.setService(svc)
        val executor = FakeActionExecutor(app, svc)
        val coordinator = LiveSessionCoordinator(
            host = FakeHost(app, scope, settingsFlow),
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = wsClient,
            webRtcClient = rtcClient,
            audioEngine = NoOpAudioEngine(app),
            overlayController = NoOpOverlay(app),
            actionExecutor = executor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )
        return TestHarness(mode, scope, wsClient, rtcClient, svc, executor, coordinator)
    }

    private class FakeActionExecutor(
        app: Application,
        private val svc: FakeA11yService,
    ) : LiveDeviceActionExecutor(context = app, settleDelayFn = {}) {
        val recordedCalls = CopyOnWriteArrayList<Pair<String, String>>()
        @Volatile
        var lastUtteranceSeenDuringReplay: String = ""

        override suspend fun execute(name: String, argsJson: String): LiveActionExecutionResult {
            recordedCalls.add(name to argsJson)
            val args = JSONObject(argsJson)
            return when (name) {
                "open_settings" -> {
                    svc.currentPkg = "com.android.settings"
                    LiveActionExecutionResult(
                        summaryLabel = "Buka Pengaturan HP",
                        responseJson = JSONObject().put("ok", true).put("package", "com.android.settings"),
                    )
                }
                "open_app" -> {
                    val target = args.optString("app_name")
                    svc.currentPkg = target
                    LiveActionExecutionResult(
                        summaryLabel = "Buka $target",
                        responseJson = JSONObject().put("ok", true).put("verified", true).put("package", target),
                    )
                }
                "delegate_ui_mission" -> {
                    lastUtteranceSeenDuringReplay = activeUserUtterance
                    LiveActionExecutionResult(
                        summaryLabel = "Misi selesai",
                        responseJson = JSONObject()
                            .put("ok", true)
                            .put("completed", true)
                            .put("taskState", "COMPLETED")
                            .put("goal", args.optString("goal")),
                    )
                }
                "global_action" -> {
                    val res = svc.executeGlobalActionSuspend(args.optString("action"))
                    LiveActionExecutionResult(
                        summaryLabel = "Aksi ${args.optString("action")}",
                        responseJson = res,
                    )
                }
                "tap_node" -> {
                    LiveActionExecutionResult(
                        summaryLabel = "Tap #${args.optInt("index")}",
                        responseJson = JSONObject().put("ok", true).put("matched", "Item #${args.optInt("index")}"),
                    )
                }
                else -> LiveActionExecutionResult(
                    summaryLabel = name,
                    responseJson = JSONObject().put("ok", true).put("package", svc.currentPkg),
                )
            }
        }
    }

    private class FakeA11yService(
        @Volatile var currentPkg: String,
        @Volatile var currentNodes: List<IndexedScreenNode>,
        private val onBack: (() -> List<IndexedScreenNode>)? = null,
    ) : LiveDeviceControlService() {
        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)

        override fun getCurrentForegroundPackage(): String = currentPkg
        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes
        override fun getSnapshotNode(index: Int): IndexedScreenNode? = currentNodes.firstOrNull { it.index == index }
        override suspend fun executeGlobalActionSuspend(action: String): JSONObject {
            if (action.equals("back", ignoreCase = true) && onBack != null) {
                currentNodes = onBack.invoke()
            }
            return JSONObject().put("ok", true).put("action", action).put("package", currentPkg)
        }

        override fun dumpScreenElements(maxElements: Int): JSONObject =
            JSONObject()
                .put("ok", true)
                .put("package", currentPkg)
                .put("elementCount", currentNodes.size)
                .put("elements", JSONArray())
    }

    private class FakeWsClient : GeminiLiveClient(OkHttpClient()) {
        @Volatile var lastCallbacks: GeminiLiveCallbacks? = null
        val sentTextMessages = CopyOnWriteArrayList<String>()
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        private var connected = false
        override val isConnected: Boolean get() = connected
        override val supportsTextInput: Boolean = true

        override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
            lastCallbacks = callbacks
            connected = true
        }

        override fun disconnect() {
            connected = false
            lastCallbacks = null
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected
        override fun sendTextMessage(text: String): Boolean {
            if (!connected) return false
            sentTextMessages.add(text)
            return true
        }

        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, JSONObject(responseObj.toString())))
            return connected
        }
    }

    /**
     * Exact mirror of real GeminiLiveWebRtcClient contract: supportsTextInput=false, sendTextMessage()=false.
     */
    private class FakeWebRtcTransport : LiveSessionTransport {
        @Volatile var lastCallbacks: GeminiLiveCallbacks? = null
        val sentTextMessages = CopyOnWriteArrayList<String>()
        val toolResponses = CopyOnWriteArrayList<Triple<String, String, JSONObject>>()
        private var connected = false
        override val isConnected: Boolean get() = connected
        override val supportsTextInput: Boolean = false
        override val ownsAudioPipeline: Boolean = true

        override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
            lastCallbacks = callbacks
            connected = true
        }

        override fun disconnect() {
            connected = false
            lastCallbacks = null
        }

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected
        override fun sendTextMessage(text: String): Boolean = false

        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, JSONObject(responseObj.toString())))
            return connected
        }
    }

    private class NoOpAudioEngine(app: Application) : LiveDuplexAudioEngine(app) {
        override fun currentRouteLabel(): String = "Speaker"
        override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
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
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState =
            transform(SessionComposerState())
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { settings.value = next }
        override fun cancelRecording() {}
    }
}
