package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveInteractionModePolicy
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSessionSheet
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveModeAndScrollAccuracyE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `adaptive wheel picker scroll removes velocity-killing endHold, scopes compact alarm wheels, and escalates stagnant lists`() = runTest {
        // 1. Wheel picker profile uses ZERO end-hold + single continuous stroke + stronger travel fraction
        val wheelSmall = LiveGeometryGuard.computeAdaptiveScrollProfile("small", LiveGeometryGuard.ScrollContainerKind.WHEEL_PICKER, 0)
        val wheelEsc = LiveGeometryGuard.computeAdaptiveScrollProfile("small", LiveGeometryGuard.ScrollContainerKind.WHEEL_PICKER, 2)
        assertEquals(0L, wheelSmall.timing.endHoldMs)
        assertTrue(wheelSmall.useSingleStroke)
        assertTrue(wheelSmall.timing.moveDurationMs in 180L..320L)
        assertTrue(wheelSmall.travelFraction >= 0.40f)
        assertTrue(wheelEsc.travelFraction > wheelSmall.travelFraction)
        assertTrue(wheelEsc.timing.moveDurationMs < wheelSmall.timing.moveDurationMs)

        // 2. Narrow alarm NumberPicker column (180x420 on 1080x2400) IS detected as wheel picker and gets compact swipe
        val hourWheelRect = Rect(260, 820, 440, 1240)
        assertTrue(
            LiveGeometryGuard.isWheelPickerContainer(
                className = "android.widget.NumberPicker",
                viewId = "hour_picker",
                rect = hourWheelRect,
                screenW = 1080,
                screenH = 2400,
            ),
        )
        val wheelSwipe = LiveGeometryGuard.computeSwipeCoordsInBounds(
            direction = "down",
            amount = "small",
            containerRect = hourWheelRect,
            screenW = 1080,
            screenH = 2400,
            compactWheelMode = true,
            fractionOverride = wheelSmall.travelFraction,
        )!!
        val wheelTravelPx = wheelSwipe[1] - wheelSwipe[3]
        assertTrue("Expected meaningful wheel travel >= 120px inside 420px picker, got $wheelTravelPx", wheelTravelPx >= 120f)
        assertTrue("Swipe X must stay inside hour wheel [260..440]", wheelSwipe[0] in 260f..440f)
        assertTrue("Swipe Y must stay inside hour wheel [820..1240]", wheelSwipe[1] in 820f..1240f && wheelSwipe[3] in 820f..1240f)

        // 3. Real LiveDeviceControlService detects compact NumberPicker and dispatches SINGLE continuous stroke (no continueStroke gap!)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val service = controller.get()
        val shadowSvc = Shadows.shadowOf(service)
        val mainLooperShadow = Shadows.shadowOf(Looper.getMainLooper())
        try {
            LiveDeviceControlBridge.setService(service)
            val root = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.alarm"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 0, 1080, 2400))
            }
            val minuteWheel = AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.alarm"
                className = "android.widget.NumberPicker"
                viewIdResourceName = "com.example.alarm:id/minute_picker"
                isScrollable = true
                isVisibleToUser = true
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
                setBoundsInScreen(Rect(580, 820, 760, 1240))
            }
            Shadows.shadowOf(root).addChild(minuteWheel)
            shadowSvc.setRootInActiveWindow(root)

            val initialGestures = shadowSvc.gesturesDispatched.size
            val deferred = CompletableDeferred<JSONObject>()
            val job = CoroutineScope(dispatcher).launch {
                deferred.complete(service.swipeDirection("down", "small"))
            }
            dispatcher.scheduler.runCurrent()
            mainLooperShadow.idle()
            dispatcher.scheduler.runCurrent()
            val last = shadowSvc.gesturesDispatched.last()
            last.callback().onCompleted(last.description())
            mainLooperShadow.idle()
            dispatcher.scheduler.runCurrent()
            job.join()

            val res = deferred.await()
            assertTrue(res.getBoolean("ok"))
            assertTrue(res.getBoolean("containerScoped"))
            assertEquals("wheel_picker", res.getString("containerKind"))
            assertEquals("adaptive_momentum_scroll", res.getString("method"))
            assertEquals(initialGestures + 1, shadowSvc.gesturesDispatched.size)
        } finally {
            LiveDeviceControlBridge.setService(null)
            controller.destroy()
        }

        // 4. Stagnant list scrollUntilFound escalates small -> medium -> large before declaring reachedEndOfList
        val recordedEscalations = mutableListOf<String>()
        val stagnantSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.example.list"
            override fun getSnapshotNodes(): List<IndexedScreenNode> = listOf(
                IndexedScreenNode(
                    index = 0, text = "Item Tetap", desc = "", hint = "", viewId = "row0",
                    className = "android.widget.TextView", packageName = "com.example.list",
                    windowType = "app", rect = Rect(0, 200, 1080, 320),
                    xNorm = 500, yNorm = 108, observedScreenW = 1080, observedScreenH = 2400,
                    clickable = true, longClickable = false, editable = false, scrollable = false, enabled = true,
                ),
            )
            override fun dumpScreenElements(maxElements: Int): JSONObject =
                JSONObject().put("ok", true).put("package", "com.example.list").put("elements", JSONArray())

            override suspend fun swipeDirection(direction: String, amount: String): JSONObject {
                recordedEscalations.add("base:$amount:0")
                return JSONObject().put("ok", true)
            }

            override suspend fun swipeDirectionAdaptive(direction: String, amount: String, escalationLevel: Int): JSONObject {
                recordedEscalations.add("adaptive:$amount:$escalationLevel")
                return JSONObject().put("ok", true)
            }
        }
        val stagnantRes = stagnantSvc.scrollUntilFound("Tidak Ada", "down", "small", maxScrolls = 8)
        assertTrue(stagnantRes.getBoolean("ok"))
        assertFalse(stagnantRes.getBoolean("found"))
        assertTrue(stagnantRes.getBoolean("reachedEndOfList"))
        assertEquals(3, stagnantRes.getInt("stagnantEscalations"))
        assertEquals(listOf("base:small:0", "adaptive:medium:1", "adaptive:large:2"), recordedEscalations)
    }

    @Test
    fun `delegate_ui_mission aborts immediately when user switches to Home launcher and stops canContinue loops on planner failure`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // 1. User switches to Home launcher mid-mission -> MUST abort with taskState=ABORTED & canContinue=false
        var currentPkg = "com.google.android.deskclock"
        val switchSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = currentPkg
            override fun dumpScreenElements(maxElements: Int): JSONObject =
                JSONObject()
                    .put("ok", true)
                    .put("package", currentPkg)
                    .put("elementCount", 1)
                    .put("elements", JSONArray().put(JSONObject().put("index", 0).put("text", "13:50").put("px", 540).put("py", 1200)))
            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "pkg=$currentPkg")
            override suspend fun tapNodeByIndex(index: Int): JSONObject {
                // Simulate user pressing Home right after step 1
                currentPkg = "com.google.android.apps.nexuslauncher"
                return JSONObject().put("ok", true)
            }
        }
        var plannerCalls = 0
        val switchOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { switchSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                uiPlannerWithImage = { _, _ ->
                    plannerCalls += 1
                    Result.success("""{"done":false,"verification":"Clock open","summary":"Tap time","tool":"tap_node","args":{"index":0}}""")
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val switchRes = switchOrch.executeStep("delegate_ui_mission", """{"goal":"Set alarm 13:50","max_steps":10}""").result.responseJson
        assertFalse(switchRes.getBoolean("ok"))
        assertFalse(switchRes.getBoolean("canContinue"))
        assertTrue(switchRes.getBoolean("abortedByUserAppSwitch"))
        assertEquals("ABORTED", switchRes.getString("taskState"))
        assertEquals(1, plannerCalls)

        // 2. Planner fails 3 times -> MUST return canContinue=false (no compulsion loop!)
        val failOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = {
                    object : LiveDeviceControlService() {
                        override fun getCurrentForegroundPackage(): String = "com.whatsapp"
                        override fun dumpScreenElements(maxElements: Int): JSONObject =
                            JSONObject().put("ok", true).put("package", "com.whatsapp").put("elementCount", 0).put("elements", JSONArray())
                        override fun extractScreenDigest(maxItems: Int): JSONObject =
                            JSONObject().put("ok", true).put("digestText", "WA")
                    }
                },
                settleDelayFn = {},
                requestImmediateFrame = {},
                uiPlannerWithImage = { _, _ -> Result.failure(IllegalStateException("timeout")) },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val failRes = failOrch.executeStep("delegate_ui_mission", """{"goal":"Buat status WA","max_steps":6}""").result.responseJson
        assertFalse(failRes.getBoolean("ok"))
        assertFalse(failRes.getBoolean("canContinue"))
    }

    @Test
    fun `compactSnapshotSafe never slices JSON mid-element, tight dedup keeps adjacent icons, and WhatsApp Status synonyms match cleanly`() {
        // 1. Build a big element list that exceeds 800 chars -> compactSnapshotSafe MUST remain valid JSON with intact elements
        val bigElements = JSONArray()
        for (i in 0 until 20) {
            bigElements.put(
                JSONObject()
                    .put("index", i)
                    .put("text", "Tombol Status Nomor $i dengan label panjang")
                    .put("px", 500)
                    .put("py", 100 + i * 90)
                    .put("pixelBounds", JSONArray().put(100).put(80 + i * 90).put(900).put(150 + i * 90))
                    .put("clickable", true),
            )
        }
        val fullDump = JSONObject()
            .put("package", "com.whatsapp")
            .put("screenWidthPx", 1080)
            .put("screenHeightPx", 2400)
            .put("orientation", "portrait")
            .put("elementCount", 20)
            .put("elements", bigElements)
        val safe = LiveHarnessOrchestrator.compactSnapshotSafe(fullDump, maxChars = 900)
        // Must re-parse cleanly as valid JSON and flag truncation without corrupting any element
        val reparsed = JSONObject(safe.toString())
        assertTrue(reparsed.optBoolean("elementsTruncated", false))
        assertTrue(reparsed.getJSONArray("elements").length() in 1..19)
        assertEquals("com.whatsapp", reparsed.getString("package"))

        // 2. Tight 5-unit dedup keeps neighboring icon buttons (e.g. 9 units apart) distinct
        val k1 = LiveDeviceControlService.buildDedupKey("", "", "", "icon", 100, 900, editable = false, scrollable = false)
        val k2 = LiveDeviceControlService.buildDedupKey("", "", "", "icon", 109, 900, editable = false, scrollable = false)
        assertTrue("Adjacent unlabeled icons 9 norm-units apart must not collapse into one key", k1 != k2)

        // 3. WhatsApp Status/Updates/composer/send bilingual matching
        val statusTabScore = LiveElementMatcher.scoreCandidate(
            query = "status", text = "Pembaruan", desc = "", hint = "",
            viewId = "updates_tab", clickable = true, editable = false,
            rect = Rect(270, 2180, 540, 2360), screenW = 1080, screenH = 2400,
        )
        val writeStatusScore = LiveElementMatcher.scoreCandidate(
            query = "tulis status", text = "", desc = "Type a status", hint = "Type a status",
            viewId = "entry", clickable = true, editable = true,
            rect = Rect(40, 900, 1040, 1200), screenW = 1080, screenH = 2400,
        )
        val sendPostScore = LiveElementMatcher.scoreCandidate(
            query = "kirim status", text = "", desc = "Send", hint = "",
            viewId = "fab_send", clickable = true, editable = false,
            rect = Rect(880, 2080, 1030, 2230), screenW = 1080, screenH = 2400,
        )
        assertTrue("Expected strong Pembaruan/Status match, got $statusTabScore", statusTabScore >= 90)
        assertTrue("Expected strong Type a status match, got $writeStatusScore", writeStatusScore >= 85)
        assertTrue("Expected strong Send/kirim status match, got $sendPostScore", sendPostScore >= 85)
    }

    @Test
    fun `Mode Kendali policy gates speech strictly to questions, errors, and confirmations while suppressing command chatter and legacy JSON stays compatible`() {
        // 1. Legacy AppSettings JSON without liveInteractionMode deserializes safely to OBROLAN
        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.decodeFromString<AppSettings>("""{"liveVoiceName":"Zephyr"}""")
        assertEquals(LiveInteractionMode.OBROLAN, legacy.liveInteractionMode)

        // 2. Round-trip KENDALI persists cleanly
        val encoded = json.encodeToString(AppSettings.serializer(), legacy.copy(liveInteractionMode = LiveInteractionMode.KENDALI))
        val decoded = json.decodeFromString<AppSettings>(encoded)
        assertEquals(LiveInteractionMode.KENDALI, decoded.liveInteractionMode)

        // 3. Mode Obrolan speaks for everything
        assertTrue(LiveInteractionModePolicy.shouldSpeakForUserUtterance(LiveInteractionMode.OBROLAN, "Buka alarm set 13:50"))
        assertTrue(
            LiveInteractionModePolicy.shouldSpeakForToolResult(
                LiveInteractionMode.OBROLAN, "open_app", JSONObject(), JSONObject().put("ok", true), "Buka WhatsApp",
            ),
        )
        assertTrue(LiveInteractionModePolicy.shouldForwardWatcherEventToModel(LiveInteractionMode.OBROLAN, isNotifyOnly = false))

        // 4. Mode Kendali (Hening): pure commands stay SILENT
        assertFalse(LiveInteractionModePolicy.shouldSpeakForUserUtterance(LiveInteractionMode.KENDALI, "Buka WhatsApp dan buat status hai semuanya"))
        assertFalse(LiveInteractionModePolicy.shouldSpeakForUserUtterance(LiveInteractionMode.KENDALI, "Set alarm jam 13:50"))
        assertFalse(
            LiveInteractionModePolicy.shouldSpeakForToolResult(
                LiveInteractionMode.KENDALI, "delegate_ui_mission", JSONObject(), JSONObject().put("ok", true).put("completed", true),
                "Buat status baru hai semuanya ini dibuat oleh AI",
            ),
        )
        assertFalse(LiveInteractionModePolicy.shouldForwardWatcherEventToModel(LiveInteractionMode.KENDALI, isNotifyOnly = false))
        assertTrue(LiveInteractionModePolicy.shouldForwardWatcherEventToModel(LiveInteractionMode.KENDALI, isNotifyOnly = true))

        // 5. Mode Kendali allows voice for explicit questions, errors, missing permissions, and sensitive confirmation
        assertTrue(LiveInteractionModePolicy.shouldSpeakForUserUtterance(LiveInteractionMode.KENDALI, "Menurut lu tampilan ini gimana?"))
        assertTrue(LiveInteractionModePolicy.shouldSpeakForUserUtterance(LiveInteractionMode.KENDALI, "Jam berapa sekarang?"))
        assertTrue(
            LiveInteractionModePolicy.shouldSpeakForToolResult(
                LiveInteractionMode.KENDALI, "open_app", JSONObject(), JSONObject().put("ok", true),
                "Menurut lu aplikasi ini bagus?",
            ),
        )
        assertTrue(
            LiveInteractionModePolicy.shouldSpeakForToolResult(
                LiveInteractionMode.KENDALI, "tap_node", JSONObject(), JSONObject().put("ok", false).put("permissionMissing", "ACCESSIBILITY"),
                "Buka WhatsApp",
            ),
        )
        assertTrue(
            LiveInteractionModePolicy.shouldSpeakForToolResult(
                LiveInteractionMode.KENDALI, "tap_node", JSONObject(), JSONObject().put("ok", false).put("abortedBySensitiveScreen", true),
                "Transfer saldo",
            ),
        )

        // 6. Preemption rule cancels stale mission for action tools but preserves read-only inspection
        assertTrue(LiveInteractionModePolicy.shouldPreemptActiveMissionForTool("open_app"))
        assertTrue(LiveInteractionModePolicy.shouldPreemptActiveMissionForTool("global_action"))
        assertTrue(LiveInteractionModePolicy.shouldPreemptActiveMissionForTool("delegate_ui_mission"))
        assertFalse(LiveInteractionModePolicy.shouldPreemptActiveMissionForTool("observe_screen"))

        // 7. System prompt contains Mode Kendali directive only when KENDALI is selected, and never mentions "Skyvern"
        val obrolanPrompt = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM, interactionMode = LiveInteractionMode.OBROLAN)
        val kendaliPrompt = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM, interactionMode = LiveInteractionMode.KENDALI)
        assertFalse(obrolanPrompt.contains("MODE KENDALI"))
        assertTrue(kendaliPrompt.contains("MODE KENDALI"))
        assertTrue(kendaliPrompt.contains("ZERO spoken narration"))
        assertFalse(kendaliPrompt.contains("Skyvern", ignoreCase = true))
    }

    @Test
    fun `Compose E2E switches between Mode Obrolan and Mode Kendali in both LiveSessionSheet bar and LiveSessionSettingsPanel`() {
        var sheetMode = LiveInteractionMode.OBROLAN

        composeTestRule.setContent {
            AdamStudioTheme {
                LiveSessionSheet(
                    state = LiveSessionUiState(
                        connectionState = LiveConnectionState.IDLE,
                        interactionMode = sheetMode,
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
                    onSelectInteractionMode = { sheetMode = it },
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("live_interaction_mode_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_mode_toggle_kendali").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(LiveInteractionMode.KENDALI, sheetMode)
        composeTestRule.onNodeWithTag("live_mode_toggle_obrolan").performClick()
        composeTestRule.waitForIdle()
        assertEquals(LiveInteractionMode.OBROLAN, sheetMode)
    }

    @Test
    fun `Compose E2E LiveSessionSettingsPanel allows switching to Mode Kendali even when live session is locked`() {
        var settingsMode = LiveInteractionMode.OBROLAN

        composeTestRule.setContent {
            AdamStudioTheme {
                LiveSessionSettingsPanel(
                    snapshot = LiveSettingsSnapshot(
                        activeModelId = "gemini-live-1",
                        activeTransportMode = com.adamstudio.workspace.data.model.LiveTransportMode.WEBRTC,
                        voiceName = "Zephyr",
                        autoOverlayEnabled = true,
                        hasOverlayPermission = true,
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                        isAccessibilitySettingOnButUnbound = false,
                        streamFps = 2,
                        streamJpegQuality = 60,
                        streamMaxEdgePx = 768,
                        customSystemInstruction = "",
                        webRtcAudioMode = com.adamstudio.workspace.data.model.LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
                        isLocked = true,
                        interactionMode = settingsMode,
                    ),
                    statusAccent = androidx.compose.ui.graphics.Color(0xFF10B981),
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
                    onSelectFps = {},
                    onSelectJpegQuality = {},
                    onSelectMaxEdgePx = {},
                    onUpdateSystemInstruction = {},
                    onSelectInteractionMode = { settingsMode = it },
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("live_settings_list").performScrollToKey("section_interaction_mode")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("live_mode_option_kendali").performClick()
        composeTestRule.waitForIdle()
        assertEquals(LiveInteractionMode.KENDALI, settingsMode)
        composeTestRule.onNodeWithText("Mode Kendali", substring = true).assertIsDisplayed()
        assertNotNull(LiveInteractionMode.entries.firstOrNull { it.badge == "HENING" })
    }
}
