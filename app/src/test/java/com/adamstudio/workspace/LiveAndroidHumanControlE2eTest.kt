package com.adamstudio.workspace

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.graphics.Rect
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDeviceSystemTools
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveAndroidHumanControlE2eTest {

    @Test
    fun `human scroll timing, container-scoped swipe bounds, scrollable parent guard, and scrollUntilFound edge nudge work accurately`() = runBlocking {
        // 1. Human-like gesture timing: slow travel + endHoldMs > 0 (zero-fling stop)
        val smallTiming = LiveGeometryGuard.computeScrollGestureTiming("small")
        val medTiming = LiveGeometryGuard.computeScrollGestureTiming("medium")
        val largeTiming = LiveGeometryGuard.computeScrollGestureTiming("large")
        assertTrue(smallTiming.moveDurationMs >= 450L)
        assertTrue(smallTiming.endHoldMs >= 90L)
        assertTrue(smallTiming.moveDurationMs < medTiming.moveDurationMs)
        assertTrue(medTiming.moveDurationMs < largeTiming.moveDurationMs)

        // 2. Container-scoped swipe stays strictly inside a lower bottom sheet container
        val sheetBounds = Rect(60, 1100, 1020, 2220)
        val smallSwipe = LiveGeometryGuard.computeSwipeCoordsInBounds("down", "small", sheetBounds, 1080, 2400)!!
        val largeSwipe = LiveGeometryGuard.computeSwipeCoordsInBounds("down", "large", sheetBounds, 1080, 2400)!!
        assertTrue("Swipe start Y must stay inside bottom sheet top", smallSwipe[1] <= sheetBounds.bottom && smallSwipe[1] >= sheetBounds.top)
        assertTrue("Swipe end Y must stay inside bottom sheet bounds", smallSwipe[3] >= sheetBounds.top && smallSwipe[3] <= sheetBounds.bottom)
        assertTrue("Large swipe travel must exceed small swipe travel", (largeSwipe[1] - largeSwipe[3]) > (smallSwipe[1] - smallSwipe[3]))
        assertTrue("Small scroll fraction must stay gentle (< 40% of container height)", (smallSwipe[1] - smallSwipe[3]) < sheetBounds.height() * 0.40f)
        assertNull(LiveGeometryGuard.computeSwipeCoordsInBounds("diagonal", "medium", sheetBounds, 1080, 2400))

        // 3. Click parent-climbing MUST reject scrollable containers even when compact
        assertFalse(
            LiveGeometryGuard.shouldClimbToParentForClick(
                parentRect = Rect(100, 500, 980, 1200),
                screenW = 1080,
                screenH = 2400,
                parentScrollable = true,
            ),
        )
        assertTrue(
            LiveGeometryGuard.shouldClimbToParentForClick(
                parentRect = Rect(80, 500, 1000, 660),
                screenW = 1080,
                screenH = 2400,
                parentScrollable = false,
            ),
        )

        // 4. scrollUntilFound scans across multiple pages and nudges edge-positioned results toward center before tapping
        val svc = object : LiveDeviceControlService() {
            var scrollCount = 0
            val actions = mutableListOf<String>()
            private var snapshotNodes: List<IndexedScreenNode> = emptyList()

            override fun getCurrentForegroundPackage(): String = "com.android.settings"

            override fun getSnapshotNodes(): List<IndexedScreenNode> = snapshotNodes

            override fun dumpScreenElements(maxElements: Int): JSONObject {
                val arr = JSONArray()
                val nodes = mutableListOf<IndexedScreenNode>()
                val itemLabel = when (scrollCount) {
                    0 -> "Network & internet"
                    1 -> "Connected devices"
                    2 -> "Apps"
                    3 -> "Battery"
                    else -> "Developer options"
                }
                val visibleText = if (scrollCount < 3) itemLabel else "Developer options"
                val finalNode = makeNode(
                    index = 0,
                    text = visibleText,
                    yNorm = if (scrollCount == 3) 940 else 500,
                    pkg = "com.android.settings",
                    clickable = true,
                )
                nodes.add(finalNode)
                arr.put(
                    JSONObject()
                        .put("index", 0)
                        .put("text", visibleText)
                        .put("x", finalNode.xNorm)
                        .put("y", finalNode.yNorm)
                        .put("clickable", true),
                )
                snapshotNodes = nodes
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.android.settings")
                    .put("elementCount", arr.length())
                    .put("elements", arr)
            }

            override suspend fun swipeDirection(direction: String, amount: String): JSONObject {
                actions.add("swipe:$direction:$amount")
                if (direction == "down") scrollCount += 1 else if (direction == "up") scrollCount += 1
                return JSONObject().put("ok", true).put("direction", direction).put("amount", amount)
            }

            override suspend fun tapScreenNode(snapshot: IndexedScreenNode): JSONObject {
                actions.add("tap:${snapshot.text}@${snapshot.yNorm}")
                return JSONObject().put("ok", true).put("method", "test_tap")
            }
        }

        val res = svc.scrollUntilFound(
            query = "Developer options",
            direction = "down",
            amount = "small",
            maxScrolls = 25,
            tapIfFound = true,
        )
        assertTrue(res.optBoolean("ok"))
        assertTrue(res.optBoolean("found"))
        assertTrue(res.optBoolean("tapped"))
        assertEquals(3, res.optInt("scrollsPerformed"))
        assertTrue("Expected small edge nudge before tapping y=940 item, got ${svc.actions}", svc.actions.contains("swipe:down:small"))
        assertTrue("Expected refreshed centered tap after nudge, got ${svc.actions}", svc.actions.last().contains("Developer options@500"))
    }

    @Test
    fun `UI Navigator retries transient planner errors and adaptively extends steps while making real progress`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var currentScreen = "settings_root"
        var darkThemeChecked = false

        val svc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.android.settings"

            override fun dumpScreenElements(maxElements: Int): JSONObject {
                val arr = JSONArray()
                val title = when (currentScreen) {
                    "settings_root" -> "Settings"
                    "display_page" -> "Display"
                    "dark_theme_page" -> "Dark theme"
                    "dark_theme_on" -> "Dark theme ON"
                    else -> "Done"
                }
                arr.put(
                    JSONObject()
                        .put("index", 0)
                        .put("text", title)
                        .put("clickable", true)
                        .put("checked", darkThemeChecked),
                )
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.android.settings")
                    .put("keyboardOpen", false)
                    .put("elementCount", 1)
                    .put("titles", JSONArray().put(title))
                    .put("elements", arr)
            }

            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "$currentScreen|dark=$darkThemeChecked")

            override suspend fun tapNodeByIndex(index: Int): JSONObject {
                currentScreen = when (currentScreen) {
                    "settings_root" -> "display_page"
                    "display_page" -> "dark_theme_page"
                    "dark_theme_page" -> {
                        darkThemeChecked = true
                        "dark_theme_on"
                    }
                    else -> {
                        darkThemeChecked = true
                        "done_confirmed"
                    }
                }
                return JSONObject().put("ok", true)
            }

            override suspend fun swipeDirection(direction: String, amount: String): JSONObject {
                currentScreen = "display_page"
                return JSONObject().put("ok", true)
            }
        }

        var plannerInvocations = 0
        var simulatedTransientErrors = 0
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), currentScreen.hashCode().toByte()) },
                uiPlannerWithImage = { _, _ ->
                    plannerInvocations += 1
                    when (plannerInvocations) {
                        // Step 1, attempt 1: transient HTTP error -> must auto-retry!
                        1 -> {
                            simulatedTransientErrors += 1
                            Result.failure(IllegalStateException("HTTP 503 transient"))
                        }
                        // Step 1, attempt 2: malformed non-JSON text -> must auto-retry with format nudge!
                        2 -> {
                            simulatedTransientErrors += 1
                            Result.success("Sure, let me tap Display now...")
                        }
                        // Step 1, attempt 3: succeeds -> scroll/tap to progress beyond initial max_steps=3
                        3 -> Result.success("""{"done":false,"verification":"On Settings root","summary":"Scroll Display into view","tool":"swipe_scroll","args":{"direction":"down","amount":"small"}}""")
                        // Step 2:
                        4 -> Result.success("""{"done":false,"verification":"On Display","summary":"Open Dark theme","tool":"tap_node","args":{"index":0}}""")
                        // Step 3 (initial cap): still progressing!
                        5 -> Result.success("""{"done":false,"verification":"Dark theme toggle checked=false","summary":"Toggle Dark theme ON","tool":"tap_node","args":{"index":0}}""")
                        // Step 4 (requires adaptive step extension beyond max_steps=3!):
                        else -> Result.success("""{"done":true,"verification":"Dark theme Switch checked=true confirmed","summary":"Mode gelap aktif"}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val outcome = orch.executeStep(
            "delegate_ui_mission",
            """{"goal":"Aktifkan Dark theme di Settings","max_steps":3}""",
        )
        val json = outcome.result.responseJson
        assertEquals(2, simulatedTransientErrors)
        assertTrue("Expected mission to recover and finish via adaptive extension: $json", json.optBoolean("ok"))
        assertTrue(json.optBoolean("completed"))
        assertTrue(json.optInt("progressExtensionsUsed") >= 1)
        assertTrue(json.optInt("effectiveMaxSteps") > 3)
        assertTrue(darkThemeChecked)
    }

    @Test
    fun `Android OS close_app protects host app, clear_recents taps Hapus semua, open_settings handles extended pages, and registry stays 53 tools`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // 1. close_app closes third-party app via Recents swipe-dismiss, while protecting Adam Studio's own host
        val recordedCalls = mutableListOf<String>()
        var fgPkg = "com.whatsapp"
        val osSvc = object : LiveDeviceControlService() {
            init {
                attachBaseContext(app)
            }

            private var snapshotNodes: List<IndexedScreenNode> = emptyList()

            override fun getCurrentForegroundPackage(): String = fgPkg
            override fun getSnapshotNodes(): List<IndexedScreenNode> = snapshotNodes
            override fun dispatchSystemGlobalAction(actionCode: Int): Boolean {
                recordedCalls.add("global:$actionCode")
                return true
            }

            override fun dumpScreenElements(maxElements: Int): JSONObject {
                val arr = JSONArray()
                val nodes = mutableListOf<IndexedScreenNode>()
                val clearNode = makeNode(0, "Hapus semua", yNorm = 880, pkg = "com.android.systemui", clickable = true)
                val appCard = makeNode(1, "WhatsApp", yNorm = 480, pkg = "com.android.systemui", clickable = true)
                nodes.add(clearNode)
                nodes.add(appCard)
                arr.put(JSONObject().put("index", 0).put("text", "Hapus semua").put("clickable", true))
                arr.put(JSONObject().put("index", 1).put("text", "WhatsApp").put("clickable", true))
                snapshotNodes = nodes
                return JSONObject().put("ok", true).put("package", "com.android.systemui").put("elements", arr)
            }

            override suspend fun dragGesture(
                startX: Double,
                startY: Double,
                endX: Double,
                endY: Double,
                durationMs: Long,
            ): JSONObject {
                recordedCalls.add("drag:${startX.toInt()},${startY.toInt()}->${endX.toInt()},${endY.toInt()}")
                return JSONObject().put("ok", true)
            }

            override suspend fun tapScreenNode(snapshot: IndexedScreenNode): JSONObject {
                recordedCalls.add("tapNode:${snapshot.text}")
                return JSONObject().put("ok", true).put("method", "test_tap")
            }
        }

        val closeThirdParty = osSvc.executeGlobalActionSuspend("close_app")
        assertTrue(closeThirdParty.optBoolean("ok"))
        assertEquals("recents_swipe_dismiss", closeThirdParty.optString("method"))
        assertEquals("com.whatsapp", closeThirdParty.optString("closedPackage"))
        assertTrue(recordedCalls.contains("global:${AccessibilityService.GLOBAL_ACTION_RECENTS}"))
        assertTrue(recordedCalls.any { it.startsWith("drag:") })

        // Protect Adam Studio host app when close_app is called while Adam Studio is in foreground
        recordedCalls.clear()
        fgPkg = app.packageName
        val closeHost = osSvc.executeGlobalActionSuspend("close_app")
        assertTrue(closeHost.optBoolean("ok"))
        assertEquals("home_protect_live_host", closeHost.optString("method"))
        assertTrue(recordedCalls.contains("global:${AccessibilityService.GLOBAL_ACTION_HOME}"))

        recordedCalls.clear()
        val clearAllRes = osSvc.executeGlobalActionSuspend("clear_recents")
        assertTrue(clearAllRes.optBoolean("ok"))
        assertEquals("recents_clear_all_button", clearAllRes.optString("method"))
        assertTrue(recordedCalls.contains("tapNode:Hapus semua"))

        // 2. Extended Android Settings routes resolve cleanly & unknown stays blocked
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, LiveDeviceSystemTools.resolveSettingsAction("app_info"))
        assertEquals(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS, LiveDeviceSystemTools.resolveSettingsAction("notifications"))
        assertEquals(Settings.ACTION_SECURITY_SETTINGS, LiveDeviceSystemTools.resolveSettingsAction("security"))
        assertEquals(Settings.ACTION_PRIVACY_SETTINGS, LiveDeviceSystemTools.resolveSettingsAction("privacy"))
        assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, LiveDeviceSystemTools.resolveSettingsAction("developer"))
        assertNull(LiveDeviceSystemTools.resolveSettingsAction("secret_hidden_page"))

        // open_settings emits continuation note reminding to call delegate_ui_mission for toggles inside Settings
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { osSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val settingsOutcome = orch.executeStep(
            "open_settings",
            """{"page":"display","is_system_explicit":true}""",
        )
        // Robolectric launches the Intent cleanly or returns ok=true with continuation note
        if (settingsOutcome.result.responseJson.optBoolean("ok")) {
            assertTrue(settingsOutcome.result.responseJson.optString("note").contains("delegate_ui_mission"))
        }

        // 3. Bilingual Android permission / Settings / Recents synonyms score strongly
        val allowScore = LiveElementMatcher.scoreCandidate(
            query = "izinkan",
            text = "Allow",
            desc = "",
            hint = "",
            viewId = "permission_allow_button",
            clickable = true,
            editable = false,
            rect = Rect(550, 1500, 960, 1620),
            screenW = 1080,
            screenH = 2400,
        )
        val whileUsingScore = LiveElementMatcher.scoreCandidate(
            query = "saat aplikasi digunakan",
            text = "While using the app",
            desc = "",
            hint = "",
            viewId = "permission_allow_foreground_only_button",
            clickable = true,
            editable = false,
            rect = Rect(120, 1300, 960, 1420),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue(allowScore >= 85)
        assertTrue(whileUsingScore >= 85)

        // 4. Registry contract remains locked at 53 canonical tools (including highlight_screen_area, execute_action_batch, draw_strokes)
        assertEquals(53, LiveToolRegistry.DESCRIPTORS.size)
        assertEquals(LiveToolRegistry.ALL_CANONICAL_NAMES, LiveDeviceActionExecutor.ALL_CANONICAL_TOOLS)
        val declCount = GeminiLiveProtocol.buildDeviceControlToolsJson()
            .getJSONObject(0)
            .getJSONArray("functionDeclarations")
            .length()
        assertEquals(53, declCount)
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("close_app"))
    }

    @Test
    fun `Settings clickable row surfaces child Switch checked state and blocks climbing into scrollable parent`() {
        val listRoot = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.settings"
            className = "androidx.recyclerview.widget.RecyclerView"
            isClickable = true
            isScrollable = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 200, 1080, 2200))
        }
        val rowNode = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.settings"
            className = "android.widget.LinearLayout"
            text = "Dark theme"
            isClickable = true
            isCheckable = false
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 400, 1080, 560))
        }
        val switchNode = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
            packageName = "com.android.settings"
            className = "android.widget.Switch"
            isClickable = true
            isCheckable = true
            isChecked = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(880, 430, 1040, 530))
        }
        org.robolectric.Shadows.shadowOf(rowNode).addChild(switchNode)
        org.robolectric.Shadows.shadowOf(listRoot).addChild(rowNode)

        val app = ApplicationProvider.getApplicationContext<Application>()
        val svc = object : LiveDeviceControlService() {
            init {
                attachBaseContext(app)
            }

            override fun collectCandidateRoots(): List<Pair<android.view.accessibility.AccessibilityNodeInfo, String>> =
                listOf(listRoot to "app")
        }
        val res = svc.dumpScreenElements(40)
        assertTrue(res.optBoolean("ok"))
        val elements = res.getJSONArray("elements")
        val darkRow = (0 until elements.length())
            .map { elements.getJSONObject(it) }
            .firstOrNull { it.optString("text") == "Dark theme" }
        assertNotNull("Expected Dark theme row in scanned tree", darkRow)
        assertTrue("Clickable Settings row must inherit child Switch checked=true", darkRow!!.optBoolean("checked", false))
    }

    private fun makeNode(
        index: Int,
        text: String,
        yNorm: Int,
        pkg: String,
        clickable: Boolean,
    ): IndexedScreenNode {
        val screenH = 2400
        val cy = (yNorm * screenH) / 1000
        return IndexedScreenNode(
            index = index,
            text = text,
            desc = "",
            hint = "",
            viewId = "",
            className = "android.widget.TextView",
            packageName = pkg,
            windowType = "app",
            rect = Rect(80, (cy - 50).coerceAtLeast(0), 1000, (cy + 50).coerceAtMost(screenH)),
            xNorm = 500,
            yNorm = yNorm,
            observedScreenW = 1080,
            observedScreenH = screenH,
            clickable = clickable,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
            checkable = false,
            checked = false,
        )
    }
}
