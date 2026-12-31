package com.adamstudio.workspace

import android.app.Application
import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.audio.LiveDuplexAudioEngine
import com.adamstudio.workspace.data.local.SettingsStore
import com.adamstudio.workspace.data.local.StudioDatabase
import com.adamstudio.workspace.data.local.StudioRepository
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Conversation
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveSessionTransport
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.harness.live.LiveWatchRuleEngine
import com.adamstudio.workspace.harness.live.LiveWatchRuleType
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveOverlayController
import com.adamstudio.workspace.service.LiveOverlayFormatter
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import com.adamstudio.workspace.ui.viewmodel.SessionComposerState
import com.adamstudio.workspace.ui.viewmodel.StudioDialog
import com.adamstudio.workspace.ui.viewmodel.StudioSessionRegistry
import com.adamstudio.workspace.ui.viewmodel.coordinators.LiveSessionCoordinator
import com.adamstudio.workspace.ui.viewmodel.coordinators.StudioCoordinatorHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class LiveAutonomousAgentAndOverlayE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val json = Json { ignoreUnknownKeys = true }

    @After
    fun tearDown() {
        LiveScreenShareBridge.onFrameArgb = null
        LiveScreenShareBridge.onFrameEncoded = null
        LiveScreenShareBridge.setSharingActive(false)
        LiveScreenShareBridge.setPrivacyPaused(false)
    }

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        hint: String = "",
        viewId: String = "",
        pkg: String = "com.google.android.youtube",
        rect: Rect = Rect(800, 1750, 1050, 1850),
        clickable: Boolean = true,
        enabled: Boolean = true,
        screenW: Int = 1080,
        screenH: Int = 2400,
    ) = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = hint,
        viewId = viewId,
        className = "android.widget.Button",
        packageName = pkg,
        windowType = "application",
        rect = rect,
        xNorm = ((rect.centerX() * 1000f) / screenW).toInt(),
        yNorm = ((rect.centerY() * 1000f) / screenH).toInt(),
        observedScreenW = screenW,
        observedScreenH = screenH,
        clickable = clickable,
        longClickable = false,
        editable = false,
        scrollable = false,
        enabled = enabled,
    )

    @Test
    fun `LiveWatchRuleEngine skips actionable ads rejects countdowns respects privacy and handles oneShot`() {
        var nowMs = 1_000L
        var ruleChangedEvents = 0
        val engine = LiveWatchRuleEngine(clockMs = { nowMs })
        engine.onRulesChanged = { ruleChangedEvents += 1 }

        val adRule = engine.addOrUpdateRule(
            type = LiveWatchRuleType.AUTO_SKIP_ADS,
            targetPackage = "youtube",
            oneShot = false,
            cooldownMs = 2_200L,
        )
        // Adding identical rule deduplicates rather than stacking
        val deduped = engine.addOrUpdateRule(
            type = LiveWatchRuleType.AUTO_SKIP_ADS,
            targetPackage = "youtube",
            oneShot = false,
        )
        assertEquals(adRule.id, deduped.id)
        assertEquals(1, engine.activeRules().size)
        assertEquals("Auto-Skip Iklan", engine.activeSummaryLabel())
        assertTrue(ruleChangedEvents >= 1)

        // 1. Rejects countdown labels and full-screen containers
        val countdownNodes = listOf(
            makeNode(index = 0, text = "Ad 1 of 2", viewId = "ad_badge", clickable = false),
            makeNode(index = 1, text = "Skip in 4", viewId = "skip_ad_button", clickable = false),
            makeNode(index = 2, text = "Lewati iklan dalam 3 detik", clickable = true),
            makeNode(index = 3, text = "Skip Ad", rect = Rect(0, 0, 1080, 2300), clickable = true),
        )
        assertNull(engine.evaluate("com.google.android.youtube", countdownNodes))

        // 2. Matches genuine actionable Skip Ad button
        val skipNodes = listOf(
            makeNode(index = 0, text = "Sponsored", clickable = false),
            makeNode(index = 1, text = "Skip Ad", viewId = "com.google.android.youtube:id/skip_ad_button", clickable = true),
        )
        val skipMatch = engine.evaluate("com.google.android.youtube", skipNodes)
        assertNotNull(skipMatch)
        assertEquals(1, skipMatch?.matchedNode?.index)
        assertTrue(skipMatch?.shouldTap == true)

        // 3. Respects cooldown after markTriggered and fires again once cooldown expires
        engine.markTriggered(adRule.id)
        nowMs += 1_000L
        assertNull(engine.evaluate("com.google.android.youtube", skipNodes))
        nowMs += 1_500L
        assertNotNull(engine.evaluate("com.google.android.youtube", skipNodes))

        // 4. Respects targetPackage filter and LivePrivacyGuard sensitive apps
        assertNull(engine.evaluate("com.zhiliaoapp.musically", skipNodes))
        assertNull(engine.evaluate("com.bca.mobile", skipNodes))

        // 5. NOTIFY_ON_APPEAR finds comments without requiring clickable=true and sets shouldTap=false
        engine.clearAll()
        val notifyRule = engine.addOrUpdateRule(
            type = LiveWatchRuleType.NOTIFY_ON_APPEAR,
            query = "kucing lucu",
            oneShot = false,
        )
        val commentNodes = listOf(
            makeNode(index = 0, text = "Videonya mantap banget", rect = Rect(40, 800, 980, 920), clickable = false),
            makeNode(index = 1, text = "Suka banget sama kucing lucu di menit kedua!", rect = Rect(40, 940, 980, 1080), clickable = false),
        )
        val notifyMatch = engine.evaluate("com.google.android.youtube", commentNodes)
        assertNotNull(notifyMatch)
        assertEquals(notifyRule.id, notifyMatch?.rule?.id)
        assertFalse(notifyMatch?.shouldTap ?: true)

        // 6. TAP_ON_APPEAR with oneShot=true auto-removes rule after markTriggered
        val oneShotRule = engine.addOrUpdateRule(
            type = LiveWatchRuleType.TAP_ON_APPEAR,
            query = "Lanjutkan",
            oneShot = true,
        )
        assertEquals("2 Pantauan Aktif", engine.activeSummaryLabel())
        val continueNodes = listOf(
            makeNode(index = 4, text = "Lanjutkan", rect = Rect(200, 1400, 800, 1520), clickable = true),
        )
        // evaluate checks active rules in order; clear notifyRule first so TAP_ON_APPEAR matches cleanly
        assertTrue(engine.removeRule(notifyRule.id))
        val tapMatch = engine.evaluate("com.google.android.youtube", continueNodes)
        assertNotNull(tapMatch)
        assertTrue(tapMatch?.shouldTap == true)
        engine.markTriggered(oneShotRule.id)
        assertEquals(0, engine.activeRules().size)
    }

    @Test
    fun `LivePromptCatalog generates English adaptive free-will instructions with Adam across all persona styles`() {
        val styles = LivePersonaStyle.entries
        assertEquals(5, styles.size)

        for (style in styles) {
            val prompt = LivePromptCatalog.buildSystemInstruction(style)
            assertTrue("Prompt for $style must name Adam", prompt.contains("Adam"))
            assertTrue("Prompt for $style must contain English harness directives", prompt.contains("CONTINUOUS VISION, PERSONAL SENSES & ADAPTIVE FREE WILL HARNESS"))
            assertTrue("Prompt for $style must instruct watch_screen_rule", prompt.contains("watch_screen_rule"))
            assertTrue("Prompt for $style must instruct scroll_until_found", prompt.contains("scroll_until_found"))
            assertTrue("Prompt for $style must instruct wait_and_tap", prompt.contains("wait_and_tap"))
        }

        val jarvis = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM)
        assertTrue(jarvis.contains("J.A.R.V.I.S."))
        assertTrue(jarvis.contains("adaptive free will"))

        val casual = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.CASUAL_ADAM)
        assertTrue(casual.contains("sidekick"))

        val boss = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.BOSS_ADAM)
        assertTrue(boss.contains("Bos Adam"))

        val formal = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.FORMAL_ADAM)
        assertTrue(formal.contains("Sir Adam"))

        val withCustom = LivePromptCatalog.buildSystemInstruction(
            personaStyle = LivePersonaStyle.JARVIS_ADAM,
            customInstruction = "Always reply with tactical brevity.",
        )
        assertTrue(withCustom.contains("ADAM'S CUSTOM DIRECTIVE"))
        assertTrue(withCustom.contains("Always reply with tactical brevity."))
    }

    @Test
    fun `LiveHarnessOrchestrator exposes 51 tools and handles watcher and loop validation errors cleanly`() = runTest {
        assertEquals(51, LiveToolRegistry.DESCRIPTORS.size)
        val expectedNewTools = listOf(
            "scroll_until_found",
            "wait_and_tap",
            "watch_screen_rule",
            "list_watch_rules",
            "clear_watch_rules",
            "delegate_ui_mission",
            "delegate_web_research",
            "delegate_workspace_task",
            "jarvis_memory",
            "jarvis_routine",
            "get_notifications",
            "capture_camera_look",
        )
        expectedNewTools.forEach { name ->
            assertNotNull("Missing tool in LiveToolRegistry: $name", LiveToolRegistry.resolve(name))
        }
        assertEquals(51, GeminiLiveProtocol.buildDeviceControlToolsJson().getJSONObject(0).getJSONArray("functionDeclarations").length())
        assertEquals(51, GeminiLiveInteractionsProtocol.buildToolsJsonArray().length())

        val engine = LiveWatchRuleEngine()
        var watchChangedCount = 0
        val app = ApplicationProvider.getApplicationContext<Application>()
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { null },
                settleDelayFn = {},
                requestImmediateFrame = {},
                watchRuleEngine = engine,
                onWatchRulesChanged = { watchChangedCount += 1 },
            ),
            openAppHandler = { LiveActionExecutionResult("OK", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("OK", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("OK", JSONObject().put("ok", true)) },
        )

        // 1. Invalid watch_screen_rule type & missing query
        val invalidType = orchestrator.executeStep("watch_screen_rule", """{"rule_type":"bogus"}""").result.responseJson
        assertFalse(invalidType.getBoolean("ok"))

        val missingQuery = orchestrator.executeStep("watch_screen_rule", """{"rule_type":"tap_on_appear","query":""}""").result.responseJson
        assertFalse(missingQuery.getBoolean("ok"))

        // 2. Valid auto_skip_ads rule & list_watch_rules & clear_watch_rules
        val added = orchestrator.executeStep(
            "watch_screen_rule",
            """{"rule_type":"auto_skip_ads","target_package":"youtube"}""",
        ).result.responseJson
        assertTrue(added.getBoolean("ok"))
        assertEquals(1, added.getInt("activeCount"))
        val ruleId = added.getJSONObject("rule").getString("id")
        assertTrue(watchChangedCount >= 1)

        val listed = orchestrator.executeStep("list_watch_rules", "{}").result.responseJson
        assertTrue(listed.getBoolean("ok"))
        assertEquals(1, listed.getInt("count"))

        val wrongClear = orchestrator.executeStep("clear_watch_rules", """{"rule_id":"missing123"}""").result.responseJson
        assertFalse(wrongClear.getBoolean("ok"))

        val clearedOne = orchestrator.executeStep("clear_watch_rules", """{"rule_id":"$ruleId"}""").result.responseJson
        assertTrue(clearedOne.getBoolean("ok"))
        assertEquals(0, clearedOne.getInt("remaining"))

        // 3. scroll_until_found and wait_and_tap surface honest Accessibility error when service is null
        val scrollRes = orchestrator.executeStep("scroll_until_found", """{"query":"kucing"}""").result.responseJson
        assertFalse(scrollRes.getBoolean("ok"))
        assertTrue(scrollRes.getString("error").contains("Aksesibilitas"))

        val waitTapRes = orchestrator.executeStep("wait_and_tap", """{"query":"skip ad"}""").result.responseJson
        assertFalse(waitTapRes.getBoolean("ok"))
        assertTrue(waitTapRes.getString("error").contains("Aksesibilitas"))
    }

    @Test
    fun `streaming continuity constants, keepalive cadence, and 5 FPS WebRTC budgets work cleanly`() {
        assertEquals(30, LiveModelCatalog.MAX_FPS)
        assertTrue(LiveModelCatalog.DEFAULT_KEEPALIVE_INTERVAL_MS <= 1000L)
        assertTrue(LiveModelCatalog.DEFAULT_MIN_CHANGE_INTERVAL_MS <= 250L)

        // Should keep sending static keepalive frames every keepaliveMs without gaps
        assertFalse(
            LiveScreenFrameEncoder.shouldSendFrame(
                nowMs = 1_500L,
                lastSentMs = 1_000L,
                minIntervalMs = 200L,
                keepaliveMs = 900L,
                forced = false,
                signatureChanged = false,
            ),
        )
        assertTrue(
            LiveScreenFrameEncoder.shouldSendFrame(
                nowMs = 1_900L,
                lastSentMs = 1_000L,
                minIntervalMs = 200L,
                keepaliveMs = 900L,
                forced = false,
                signatureChanged = false,
            ),
        )
        assertTrue(
            LiveScreenFrameEncoder.shouldSendFrame(
                nowMs = 1_220L,
                lastSentMs = 1_000L,
                minIntervalMs = 200L,
                keepaliveMs = 900L,
                forced = false,
                signatureChanged = true,
            ),
        )

        val good5 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps = 5, maxEdgePx = 1024, quality = LiveNetworkQuality.GOOD)
        assertEquals(5, good5.maxFramerate)
        assertEquals(980_000, good5.maxBitrateBps)

        val degraded5 = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(fps = 5, maxEdgePx = 768, quality = LiveNetworkQuality.DEGRADED)
        assertEquals(2, degraded5.maxFramerate)
    }

    @Test
    fun `responsive LiveOverlayFormatter and LiveOverlayController scale and center cleanly in portrait and landscape`() {
        val density = 2.625f
        val marginPx = (12 * density).toInt()
        val narrowPortraitW = LiveOverlayFormatter.computeResponsiveExpandedWidthPx(
            screenWidthPx = (320 * density).toInt(),
            screenHeightPx = (640 * density).toInt(),
            density = density,
            marginPx = marginPx,
        )
        assertEquals((320 * density).toInt() - marginPx * 2, narrowPortraitW)

        val standardPortraitW = LiveOverlayFormatter.computeResponsiveExpandedWidthPx(
            screenWidthPx = (411 * density).toInt(),
            screenHeightPx = (915 * density).toInt(),
            density = density,
            marginPx = marginPx,
        )
        assertTrue("Expected > 292dp on 411dp screen, got $standardPortraitW px", standardPortraitW > (350 * density).toInt())
        assertTrue(standardPortraitW <= (380 * density).toInt())

        val landscapeW = LiveOverlayFormatter.computeResponsiveExpandedWidthPx(
            screenWidthPx = (840 * density).toInt(),
            screenHeightPx = (411 * density).toInt(),
            density = density,
            marginPx = marginPx,
        )
        assertTrue(landscapeW > (380 * density).toInt())
        assertTrue(landscapeW <= (420 * density).toInt())

        val (cx, cy) = LiveOverlayFormatter.computeCenteredExpandedPosition(
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            viewWidthPx = 960,
            viewHeightPx = 420,
            currentY = 10,
            marginPx = 30,
            topInsetPx = 80,
            bottomInsetPx = 60,
        )
        assertEquals(60, cx)
        assertEquals(110, cy)

        // Overlay snapshot exposes active watcher summary in metaLine
        val watchSnap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                activeWatchRulesCount = 1,
                activeWatchSummary = "Auto-Skip Iklan",
            ),
        )
        assertEquals("Auto-Skip Iklan", watchSnap.activeWatchSummary)
        assertTrue(watchSnap.metaLine.contains("Auto-Skip Iklan"))

        // Controller creates symmetric wider expanded card
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = object : LiveOverlayController(app) {
            override fun canDrawOverlays(): Boolean = true
        }
        controller.showOrUpdate(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                activeWatchRulesCount = 1,
                activeWatchSummary = "Auto-Skip Iklan",
            ),
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val expectedW = LiveOverlayFormatter.computeResponsiveExpandedWidthPx(
            screenWidthPx = app.resources.displayMetrics.widthPixels,
            screenHeightPx = app.resources.displayMetrics.heightPixels,
            density = app.resources.displayMetrics.density,
            marginPx = (12 * app.resources.displayMetrics.density).toInt(),
        )
        assertEquals(expectedW, controller.expandedCardWidthForTest())
        controller.hide()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `LiveSessionSettingsPanel and LiveSessionSheet render persona selector, 5 FPS chips, and active watcher pill`() {
        var selectedPersona = LivePersonaStyle.JARVIS_ADAM
        var selectedFps = 2

        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = LiveSettingsSnapshot(
                        activeModelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = LiveModelCatalog.DEFAULT_VOICE_NAME,
                        autoOverlayEnabled = true,
                        hasOverlayPermission = true,
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                        isAccessibilitySettingOnButUnbound = false,
                        streamFps = selectedFps,
                        streamJpegQuality = 60,
                        streamMaxEdgePx = 768,
                        customSystemInstruction = "",
                        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
                        isLocked = false,
                        personaStyle = selectedPersona,
                    ),
                    statusAccent = LocalStudioColors.current.primary,
                    onClose = {},
                    onSelectModel = {},
                    onSelectTransportMode = {},
                    onSelectVoice = {},
                    onSelectWebRtcAudioMode = {},
                    onToggleWebRtcAntiClip = {},
                    onToggleAutoOverlay = {},
                    onRequestOverlayPermission = {},
                    onToggleDeviceControl = {},
                    onRequestAccessibilityPermission = {},
                    onSelectFps = { selectedFps = it },
                    onSelectJpegQuality = {},
                    onSelectMaxEdgePx = {},
                    onUpdateSystemInstruction = {},
                    onSelectPersonaStyle = { selectedPersona = it },
                )
            }
        }

        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_persona_option_casual_adam"))
        composeRule.onNodeWithTag("live_persona_option_casual_adam").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(LivePersonaStyle.CASUAL_ADAM, selectedPersona)

        composeRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_fps_option_5"))
        composeRule.onNodeWithTag("live_fps_option_5").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(5, selectedFps)
    }

    @Test
    fun `LiveSessionSheet displays active watcher pill when background watch rules are active`() {
        composeRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.LIVE,
                        isScreenSharing = true,
                        activeWatchRulesCount = 1,
                        activeWatchSummary = "Auto-Skip Iklan",
                    ),
                    hasApiKey = true,
                    onMinimize = {},
                    onStartLive = {},
                    onStopLive = {},
                    onRequestScreenShare = {},
                    onStopScreenShare = {},
                    onToggleMute = {},
                    onSendText = { true },
                    onSelectModel = {},
                    onSelectVoice = {},
                    onClearTranscripts = {},
                    onOpenSettings = {},
                )
            }
        }

        composeRule.onNodeWithTag("live_active_watcher_pill").assertIsDisplayed()
        composeRule.onNodeWithText("Auto-Skip Iklan").assertIsDisplayed()
    }

    @Test
    fun `LiveSessionCoordinator persists persona style 5 FPS builds Adam English harness prompt and clears watchers on stop`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val dbExecutor = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(app, StudioDatabase::class.java)
            .setQueryExecutor(dbExecutor)
            .setTransactionExecutor(dbExecutor)
            .allowMainThreadQueries()
            .build()
        try {
            val host = TestCoordinatorHost(
                application = app,
                scope = scope,
                db = db,
                initialSettings = AppSettings(apiKey = "AIzaTestAdamLiveKey"),
            )
            var lastConnectedConfig: LiveSessionConfig? = null
            var lastCallbacks: GeminiLiveCallbacks? = null
            val wsTransport = object : GeminiLiveClient(OkHttpClient()) {
                override val isConnected: Boolean = true
                override fun connect(geminiBaseUrl: String, apiKey: String, config: LiveSessionConfig, callbacks: GeminiLiveCallbacks) {
                    lastConnectedConfig = config
                    lastCallbacks = callbacks
                }
                override fun disconnect() {}
            }
            val executor = LiveDeviceActionExecutor(app)
            val coordinator = LiveSessionCoordinator(
                host = host,
                keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
                liveClient = wsTransport,
                audioEngine = object : LiveDuplexAudioEngine(app) {
                    override fun start(onMicChunk: (ByteArray) -> Unit, onError: (String) -> Unit, onSpeakingChanged: (Boolean) -> Unit): Boolean = true
                    override fun stop() {}
                    override fun interruptPlayback() {}
                    override fun setMicMuted(muted: Boolean) {}
                },
                webRtcClient = null,
                actionExecutor = executor,
                navigateToHome = {},
                startServiceVoiceOnly = {},
                startServiceScreenShare = { _, _, _ -> },
                stopServiceProjectionOnly = {},
                stopServiceAll = {},
            )

            // Verify AppSettings backward-compatible deserialization + roundtrip
            val legacy = json.decodeFromString<AppSettings>("""{"liveModelId":"gemini-live-1"}""")
            assertEquals(LivePersonaStyle.JARVIS_ADAM, legacy.livePersonaStyle)

            coordinator.selectLivePersonaStyle(LivePersonaStyle.BOSS_ADAM)
            coordinator.selectLiveFps(5)
            assertEquals(LivePersonaStyle.BOSS_ADAM, host.settings.value.livePersonaStyle)
            assertEquals(LivePersonaStyle.BOSS_ADAM, coordinator.uiState.value.personaStyle)
            assertEquals(5, host.settings.value.liveFps)
            assertEquals(5, coordinator.uiState.value.streamFps)

            val encoded = json.encodeToString(host.settings.value)
            assertEquals(LivePersonaStyle.BOSS_ADAM, json.decodeFromString<AppSettings>(encoded).livePersonaStyle)

            coordinator.startLiveSession(projectionResult = null, micAvailable = false)
            val deadline = System.currentTimeMillis() + 5_000L
            while (lastConnectedConfig == null && System.currentTimeMillis() < deadline) {
                dispatcher.scheduler.runCurrent()
                Thread.sleep(15L)
            }
            assertNotNull(lastConnectedConfig)
            assertEquals(LivePersonaStyle.BOSS_ADAM, lastConnectedConfig?.personaStyle)
            assertTrue(lastConnectedConfig?.systemInstruction?.contains("Bos Adam") == true)
            assertTrue(lastConnectedConfig?.systemInstruction?.contains("watch_screen_rule") == true)

            lastCallbacks?.onSetupComplete()
            dispatcher.scheduler.runCurrent()

            // Add a watch rule through executor and verify state syncs and cleans up on stop
            val addRes = executor.execute("watch_screen_rule", """{"rule_type":"auto_skip_ads"}""")
            assertTrue(addRes.responseJson.getBoolean("ok"))
            assertEquals(1, coordinator.uiState.value.activeWatchRulesCount)
            assertEquals("Auto-Skip Iklan", coordinator.uiState.value.activeWatchSummary)

            coordinator.stopLiveSession()
            runCurrent()
            assertEquals(0, executor.watchRuleEngine.activeRules().size)
            assertEquals(0, coordinator.uiState.value.activeWatchRulesCount)
            assertEquals("", coordinator.uiState.value.activeWatchSummary)
            coordinator.release()
        } finally {
            scope.cancel()
            db.close()
            dbExecutor.shutdownNow()
        }
    }

    private class TestCoordinatorHost(
        override val application: Application,
        override val scope: CoroutineScope,
        db: StudioDatabase,
        initialSettings: AppSettings,
    ) : StudioCoordinatorHost {
        override val persistenceFallbackScope: CoroutineScope = scope
        override val settingsStore: SettingsStore = SettingsStore(application)
        override val repository: StudioRepository = StudioRepository(db.conversationDao())
        override val sessionRegistry: StudioSessionRegistry = StudioSessionRegistry()
        override val convMutationLocks: ConcurrentHashMap<String, Mutex> = ConcurrentHashMap()
        private val _settings = MutableStateFlow(initialSettings)
        override val settings: StateFlow<AppSettings> = _settings.asStateFlow()
        override val conversations: StateFlow<List<Conversation>> = MutableStateFlow(emptyList())
        override val activeConversation: StateFlow<Conversation?> = MutableStateFlow(null)
        override val activeConversationId: StateFlow<String?> = MutableStateFlow(null)
        override val activeModelId: StateFlow<String> = MutableStateFlow(initialSettings.liveModelId)
        override fun currentSessionKey(): String = "test"
        override fun markUserChangedSession() {}
        override fun syncActiveSessionUiState() {}
        override suspend fun updateConversationById(convId: String, fallback: Conversation?, transform: (Conversation) -> Conversation): Conversation? = null
        override fun mutateComposerStateFor(sessionKey: String, transform: (SessionComposerState) -> SessionComposerState): SessionComposerState =
            SessionComposerState()
        override fun showToast(msg: String) {}
        override fun openDialog(dialog: StudioDialog?) {}
        override fun setActiveArtifactFor(sessionKey: String, artifact: com.adamstudio.workspace.data.model.ArtifactItem?) {}
        override fun setWorkspaceSheetOpenFor(sessionKey: String, open: Boolean) {}
        override fun refreshKeyPoolStatus(probe: Boolean) {}
        override fun updateSettings(next: AppSettings) { _settings.value = next }
        override fun cancelRecording() {}
    }
}
