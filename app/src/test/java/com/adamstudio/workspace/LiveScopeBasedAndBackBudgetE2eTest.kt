package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveBackActionBudget
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveScopeBasedAndBackBudgetE2eTest {

    @org.junit.Before
    fun setUp() {
        LiveDeviceControlBridge.fallbackAppContext = null
    }

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.fallbackAppContext = null
    }

    @Test
    fun `E2E 1 - omniboxRect band anchoring classifies browser chrome accurately across screen sizes and bottom-bar browsers`() {
        // Tall phone (1220x2712): omnibox at y=110..240
        val topOmnibox = Rect(140, 110, 900, 240)
        assertTrue(
            LiveGeometryGuard.isBrowserChromeNode(
                viewId = "back_button",
                rect = Rect(16, 120, 120, 230),
                screenH = 2712,
                hasOmniboxInWindow = true,
                inWebView = false,
                omniboxRect = topOmnibox,
            ),
        )
        assertTrue(
            LiveGeometryGuard.isBrowserChromeNode(
                viewId = "menu_button",
                rect = Rect(1090, 120, 1200, 230),
                screenH = 2712,
                hasOmniboxInWindow = true,
                inWebView = false,
                omniboxRect = topOmnibox,
            ),
        )
        // Pinterest in-page controls (inWebView=true) are NEVER browser chrome even near the top edge.
        assertFalse(
            LiveGeometryGuard.isBrowserChromeNode(
                viewId = "pin_back",
                rect = Rect(20, 130, 120, 230),
                screenH = 2712,
                hasOmniboxInWindow = true,
                inWebView = true,
                omniboxRect = topOmnibox,
            ),
        )
        // Bottom-address-bar browser layout: omnibox at y=2450..2580 -> adjacent icons are chrome, mid-page is NOT.
        val bottomOmnibox = Rect(120, 2450, 920, 2580)
        assertTrue(
            LiveGeometryGuard.isBrowserChromeNode(
                viewId = "share_btn",
                rect = Rect(940, 2460, 1060, 2570),
                screenH = 2712,
                hasOmniboxInWindow = true,
                inWebView = false,
                omniboxRect = bottomOmnibox,
            ),
        )
        assertFalse(
            LiveGeometryGuard.isBrowserChromeNode(
                viewId = "pin_menu",
                rect = Rect(600, 1800, 700, 1900),
                screenH = 2712,
                hasOmniboxInWindow = true,
                inWebView = false,
                omniboxRect = bottomOmnibox,
            ),
        )
    }

    @Test
    fun `E2E 2 - automatic Content-First scope policy separates content vs host chrome without hardcoded button names`() {
        // Brand-new unseen button name defaults to CONTENT whenever browser chrome + web content coexist.
        assertEquals(
            LiveGeometryGuard.UiScope.CONTENT,
            LiveGeometryGuard.resolveEffectiveScope(
                requestedScope = LiveGeometryGuard.UiScope.AUTO,
                userIntent = "klik tombol foobar xyz di halaman ini",
                hasBrowserChrome = true,
                hasWebContent = true,
            ),
        )
        assertEquals(
            LiveGeometryGuard.UiScope.CONTENT,
            LiveGeometryGuard.resolveEffectiveScope(
                requestedScope = LiveGeometryGuard.UiScope.AUTO,
                userIntent = "klik titik tiga untuk download gambar",
                hasBrowserChrome = true,
                hasWebContent = true,
            ),
        )
        assertEquals(
            LiveGeometryGuard.UiScope.CONTENT,
            LiveGeometryGuard.resolveEffectiveScope(
                requestedScope = LiveGeometryGuard.UiScope.AUTO,
                userIntent = "klik titik tiga di pinterest-nya",
                hasBrowserChrome = true,
                hasWebContent = true,
            ),
        )
        // Explicit host-browser intents automatically route to CHROME.
        assertEquals(
            LiveGeometryGuard.UiScope.CHROME,
            LiveGeometryGuard.resolveEffectiveScope(
                requestedScope = LiveGeometryGuard.UiScope.AUTO,
                userIntent = "buka pengaturan browser",
                hasBrowserChrome = true,
                hasWebContent = true,
            ),
        )
        assertEquals(
            LiveGeometryGuard.UiScope.CHROME,
            LiveGeometryGuard.resolveEffectiveScope(
                requestedScope = LiveGeometryGuard.UiScope.AUTO,
                userIntent = "klik titik tiga chrome",
                hasBrowserChrome = true,
                hasWebContent = true,
            ),
        )
        assertEquals(
            LiveGeometryGuard.UiScope.CHROME,
            LiveGeometryGuard.resolveEffectiveScope(
                requestedScope = LiveGeometryGuard.UiScope.AUTO,
                userIntent = "refresh halaman",
                hasBrowserChrome = true,
                hasWebContent = true,
            ),
        )
        // Explicit scope parameter always overrides AUTO.
        assertEquals(
            LiveGeometryGuard.UiScope.CHROME,
            LiveGeometryGuard.resolveEffectiveScope(
                requestedScope = LiveGeometryGuard.UiScope.CHROME,
                userIntent = "klik opsi lainnya",
                hasBrowserChrome = true,
                hasWebContent = true,
            ),
        )
    }

    @Test
    fun `E2E 3 - exact Chrome+Pinterest screenshot layout blocks Chrome duplicate icons and routes to WebView controls`() = runBlocking {
        // Mirrors exact screenshot layout (1080x2400):
        // Orange Box 1 (top-right Chrome toolbar): Share (870,175), More options ⋮ (1010,175)
        // Orange Box 2 (Pinterest WebView next to Simpan): Share (485,1740), More options ... (615,1740)
        val chromeBack = makeNode(0, desc = "Back", rect = Rect(20, 120, 130, 230), zone = LiveGeometryGuard.ZONE_BROWSER_CHROME, inWebView = false)
        val omnibox = makeNode(1, text = "id.pinterest.com/pin/123", viewId = "url_bar", rect = Rect(140, 120, 800, 230), zone = LiveGeometryGuard.ZONE_OMNIBOX, editable = true, inWebView = false)
        val chromeShare = makeNode(2, desc = "Share", rect = Rect(810, 120, 930, 230), zone = LiveGeometryGuard.ZONE_BROWSER_CHROME, inWebView = false)
        val chromeMore = makeNode(3, desc = "More options", rect = Rect(950, 120, 1065, 230), zone = LiveGeometryGuard.ZONE_BROWSER_CHROME, inWebView = false)
        val pinBack = makeNode(4, desc = "Back", rect = Rect(35, 280, 155, 400), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true)
        val pinShare = makeNode(5, desc = "Share", rect = Rect(430, 1685, 540, 1795), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true)
        val pinMore = makeNode(6, desc = "More options", rect = Rect(560, 1685, 670, 1795), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true)
        val pinSave = makeNode(7, text = "Simpan", rect = Rect(810, 1685, 1050, 1795), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true)
        val nodes = listOf(chromeBack, omnibox, chromeShare, chromeMore, pinBack, pinShare, pinMore, pinSave)

        val tappedIndices = mutableListOf<Int>()
        val spyService = object : LiveDeviceControlService() {
            override fun getSnapshotNodes(): List<IndexedScreenNode> = nodes
            override fun getSnapshotNode(index: Int): IndexedScreenNode? = nodes.firstOrNull { it.index == index }
            override suspend fun tapNodeByIndex(index: Int): JSONObject {
                tappedIndices.add(index)
                return JSONObject().put("ok", true).put("index", index).put("matched", getSnapshotNode(index)?.bestLabel.orEmpty())
            }
            override fun peekTapTarget(x: Double?, y: Double?, px: Double?, py: Double?, coordSpace: String?): TapTargetPeek {
                val tx = (px ?: 0.0).toInt()
                val ty = (py ?: 0.0).toInt()
                val hit = nodes.firstOrNull { it.rect.contains(tx, ty) }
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
                    hitRect = hit?.rect,
                )
            }
        }
        var currentUtterance = ""
        val app = ApplicationProvider.getApplicationContext<Application>()
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { spyService },
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { currentUtterance },
                settleDelayFn = {},
            ),
            openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
        )

        // 1) AI wrongly calls tap_node(3) (Chrome top-right ⋮) for "Klik titik tiga untuk download gambar" -> BLOCKED & points to #6!
        currentUtterance = "Klik titik tiga untuk men-download gambar"
        val blockedChromeMore = orchestrator.executeStepFast("tap_node", JSONObject().put("index", 3).toString()).result
        assertFalse(blockedChromeMore.responseJson.optBoolean("ok", true))
        assertTrue(blockedChromeMore.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals(6, blockedChromeMore.responseJson.optInt("suggestedNodeIndex", -1))
        assertTrue(tappedIndices.isEmpty())

        // 2) AI wrongly taps Chrome top-right Share via raw tap_screen(870, 175) with identical label "Share" -> BLOCKED by exact (px, py) hit-test!
        currentUtterance = "Klik share di halaman ini"
        val blockedChromeShare = orchestrator.executeStepFast(
            "tap_screen",
            JSONObject().put("px", 870).put("py", 175).put("coord_space", "pixel").toString(),
        ).result
        assertFalse(blockedChromeShare.responseJson.optBoolean("ok", true))
        assertTrue(blockedChromeShare.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals(5, blockedChromeShare.responseJson.optInt("suggestedNodeIndex", -1))
        assertTrue(tappedIndices.isEmpty())

        // 3) AI taps Pinterest ... (#6) -> ALLOWED & executed!
        currentUtterance = "Klik titik tiga di Pinterest-nya"
        val allowedPinMore = orchestrator.executeStepFast("tap_node", JSONObject().put("index", 6).toString()).result
        assertTrue(allowedPinMore.responseJson.optBoolean("ok", false))
        assertEquals(listOf(6), tappedIndices)

        // 4) User explicitly asks for browser settings OR AI passes scope="chrome" -> Chrome ⋮ (#3) is ALLOWED!
        currentUtterance = "Buka setting browser chrome"
        val allowedChromeExplicit = orchestrator.executeStepFast("tap_node", JSONObject().put("index", 3).toString()).result
        assertTrue(allowedChromeExplicit.responseJson.optBoolean("ok", false))
        assertEquals(listOf(6, 3), tappedIndices)

        // 5) Explicit scope="chrome" overrides even neutral utterance.
        currentUtterance = "Klik titik tiga"
        val allowedScopeChrome = orchestrator.executeStepFast(
            "tap_node",
            JSONObject().put("index", 3).put("scope", "chrome").toString(),
        ).result
        assertTrue(allowedScopeChrome.responseJson.optBoolean("ok", false))
        assertEquals(listOf(6, 3, 3), tappedIndices)
    }

    @Test
    fun `E2E 4 - findBestMatchingNodeAcrossWindows picks WebView node over Chrome duplicate by structural scope even for unseen labels`() {
        val root = createMockNode(className = "android.widget.FrameLayout", rect = Rect(0, 0, 1080, 2400))
        val omnibox = createMockNode(
            className = "android.widget.EditText",
            viewId = "com.android.chrome:id/url_bar",
            text = "id.pinterest.com/pin/999",
            rect = Rect(140, 120, 800, 230),
            clickable = true,
            editable = true,
        )
        val chromeBack = createMockNode(
            className = "android.widget.ImageButton",
            viewId = "com.android.chrome:id/back_button",
            desc = "Back",
            rect = Rect(20, 120, 130, 230),
            clickable = true,
        )
        val chromeMore = createMockNode(
            className = "android.widget.ImageButton",
            viewId = "com.android.chrome:id/menu_button",
            desc = "More options",
            rect = Rect(950, 120, 1065, 230),
            clickable = true,
        )
        val chromeUnseen = createMockNode(
            className = "android.widget.ImageButton",
            viewId = "com.android.chrome:id/toolbar_custom",
            desc = "Foobar Widget",
            rect = Rect(820, 120, 930, 230),
            clickable = true,
        )
        val webView = createMockNode(
            className = "android.webkit.WebView",
            rect = Rect(0, 240, 1080, 2200),
        )
        val pinBack = createMockNode(
            className = "android.widget.Button",
            desc = "Back",
            rect = Rect(35, 280, 155, 400),
            clickable = true,
        )
        val pinMore = createMockNode(
            className = "android.widget.Button",
            desc = "More options",
            rect = Rect(560, 1685, 670, 1795),
            clickable = true,
        )
        val pinUnseen = createMockNode(
            className = "android.widget.Button",
            desc = "Foobar Widget",
            rect = Rect(400, 1685, 540, 1795),
            clickable = true,
        )
        // Deliberately place Chrome buttons AFTER WebView so naive domOrder tie-breakers would pick Chrome!
        addChildren(webView, pinBack, pinMore, pinUnseen)
        addChildren(root, omnibox, webView, chromeBack, chromeMore, chromeUnseen)

        val spyService = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(root to "app")
        }

        // Visual synonym "titik tiga" + default scope="auto" -> MUST pick Pinterest WebView `...`!
        assertSameNode(pinMore, spyService.findBestMatchingNodeAcrossWindows("titik tiga", scope = "auto"))
        assertSameNode(pinMore, spyService.findBestMatchingNodeAcrossWindows("More options", scope = "auto"))
        // Explicit chrome scope -> MUST pick Chrome toolbar `⋮`!
        assertSameNode(chromeMore, spyService.findBestMatchingNodeAcrossWindows("More options", scope = "chrome"))
        // Duplicate Back arrow -> auto picks Pinterest `<`, chrome picks Chrome `←`!
        assertSameNode(pinBack, spyService.findBestMatchingNodeAcrossWindows("Back", scope = "auto"))
        assertSameNode(chromeBack, spyService.findBestMatchingNodeAcrossWindows("Back", scope = "chrome"))
        // Brand-new unseen button name (ZERO hardcoding!) -> auto picks WebView, chrome picks toolbar!
        assertSameNode(pinUnseen, spyService.findBestMatchingNodeAcrossWindows("Foobar Widget", scope = "auto"))
        assertSameNode(chromeUnseen, spyService.findBestMatchingNodeAcrossWindows("Foobar Widget", scope = "chrome"))
    }

    private fun assertSameNode(expected: AccessibilityNodeInfo, actual: AccessibilityNodeInfo?) {
        assertNotNull("Expected matching AccessibilityNodeInfo", actual)
        val expRect = Rect().also { expected.getBoundsInScreen(it) }
        val actRect = Rect().also { actual!!.getBoundsInScreen(it) }
        assertEquals("Matched wrong bounds", expRect, actRect)
        assertEquals("Matched wrong contentDescription", expected.contentDescription?.toString(), actual!!.contentDescription?.toString())
        assertEquals("Matched wrong viewIdResourceName", expected.viewIdResourceName, actual.viewIdResourceName)
        assertEquals("Matched wrong className", expected.className?.toString(), actual.className?.toString())
    }

    @Test
    fun `E2E 5 - overlay popup item wins automatically without being blocked as browser chrome`() {
        val chromeMore = makeNode(0, desc = "More options", rect = Rect(950, 120, 1065, 230), zone = LiveGeometryGuard.ZONE_BROWSER_CHROME, inWebView = false)
        val pinMore = makeNode(1, desc = "More options", rect = Rect(560, 1685, 670, 1795), zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, inWebView = true)
        val popupDownload = makeNode(2, text = "Unduh gambar", rect = Rect(400, 1400, 900, 1520), zone = LiveGeometryGuard.ZONE_MENU_POPUP, inWebView = false)
        val nodes = listOf(chromeMore, pinMore, popupDownload)

        val decision = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "Unduh gambar",
            userIntent = "unduh gambar",
            screenNodes = nodes,
            isCoordinateTap = false,
            hitIndex = 2,
            hitZone = LiveGeometryGuard.ZONE_MENU_POPUP,
            hitInWebView = false,
            screenW = 1080,
            screenH = 2400,
        )
        assertFalse(decision.blocked)
    }

    @Test
    fun `E2E 6 - snapPointToNearbyClickable preserves exact zone and inWebView metadata`() {
        val chromeBtn = LiveGeometryGuard.ClickableCandidate(
            rect = Rect(950, 120, 1065, 230),
            label = "More options",
            zone = LiveGeometryGuard.ZONE_BROWSER_CHROME,
            inWebView = false,
        )
        val pinBtn = LiveGeometryGuard.ClickableCandidate(
            rect = Rect(560, 1685, 670, 1795),
            label = "More options",
            zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
            inWebView = true,
        )
        val directChrome = LiveGeometryGuard.snapPointToNearbyClickable(1000, 175, listOf(chromeBtn, pinBtn), 1080, 2400, densityDpi = 420)
        assertEquals(LiveGeometryGuard.ZONE_BROWSER_CHROME, directChrome.zone)
        assertFalse(directChrome.inWebView)

        val snappedPin = LiveGeometryGuard.snapPointToNearbyClickable(680, 1740, listOf(chromeBtn, pinBtn), 1080, 2400, densityDpi = 420)
        assertTrue(snappedPin.snapped)
        assertEquals(LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, snappedPin.zone)
        assertTrue(snappedPin.inWebView)
    }

    @Test
    fun `E2E 7 - LiveBackActionBudget strictly enforces 1x default, explicit counts, failure release, and dismiss_keyboard protection`() {
        var nowMs = 1_000L
        val budget = LiveBackActionBudget(defaultClock = { nowMs })

        // Default single back command ("kembali") -> strictly 1 allowed, 2nd & 3rd blocked even after 15 seconds!
        val cmd1 = budget.onUserUtterance("kembali", transcriptId = "u1", isFinal = false, nowMs = nowMs)
        assertTrue(budget.tryConsume(nowMs).allowed)
        // Interim -> final on same bubble must NEVER reset executed count.
        budget.onUserUtterance("kembali", transcriptId = "u1", isFinal = true, nowMs = nowMs + 400L)
        assertFalse(budget.tryConsume(nowMs + 400L).allowed)
        // Duplicate finalization within merge window must NEVER reset executed count.
        budget.onUserUtterance("kembali", transcriptId = null, isFinal = true, nowMs = nowMs + 1_200L)
        assertFalse(budget.tryConsume(nowMs + 1_200L).allowed)
        // Even 15 seconds later (beyond old 6.5s dedup window!), still blocked on the same command!
        assertFalse(budget.tryConsume(nowMs + 15_000L).allowed)
        // Recent back guard blocks accidental dismiss_keyboard extra back within 2s.
        assertTrue(budget.wasBackExecutedRecently(windowMs = 2_000L, nowMs = nowMs + 1_500L))
        assertFalse(budget.wasBackExecutedRecently(windowMs = 2_000L, nowMs = nowMs + 2_500L))

        // Failure release lets a failed OS call retry once without doubling.
        nowMs = 20_000L
        val cmd2 = budget.onUserUtterance("kembali dong", transcriptId = "u2", isFinal = true, nowMs = nowMs)
        assertTrue(cmd2 > cmd1)
        assertTrue(budget.tryConsume(nowMs).allowed)
        budget.releaseOnFailure(cmd2)
        assertTrue(budget.tryConsume(nowMs + 100L).allowed)
        assertFalse(budget.tryConsume(nowMs + 200L).allowed)

        // Explicit repeat count ("kembali dua kali") allows strictly 2, blocks 3rd!
        nowMs = 30_000L
        budget.onUserUtterance("kembali dua kali", transcriptId = "u3", isFinal = true, nowMs = nowMs)
        assertTrue(budget.tryConsume(nowMs).allowed)
        assertTrue(budget.tryConsume(nowMs + 200L).allowed)
        assertFalse(budget.tryConsume(nowMs + 400L).allowed)

        // Repeat count parsing edge cases.
        assertEquals(1, LiveBackActionBudget.parseRequestedBackCount("kembali"))
        assertEquals(1, LiveBackActionBudget.parseRequestedBackCount("back sekali"))
        assertEquals(1, LiveBackActionBudget.parseRequestedBackCount("kembali dulu"))
        assertEquals(2, LiveBackActionBudget.parseRequestedBackCount("back 2x"))
        assertEquals(2, LiveBackActionBudget.parseRequestedBackCount("kembali 2 kali"))
        assertEquals(2, LiveBackActionBudget.parseRequestedBackCount("go back twice"))
        assertEquals(3, LiveBackActionBudget.parseRequestedBackCount("mundur tiga kali"))
        assertEquals(5, LiveBackActionBudget.parseRequestedBackCount("kembali 5 kali"))

        // Pure back matcher accepts natural single-step variants, rejects non-back & multi-back & compound.
        assertTrue(LiveBackActionBudget.isPureBackCommand("kembali"))
        assertTrue(LiveBackActionBudget.isPureBackCommand("kembali dong"))
        assertTrue(LiveBackActionBudget.isPureBackCommand("pencet tombol back"))
        assertTrue(LiveBackActionBudget.isPureBackCommand("kembali sekali"))
        assertFalse(LiveBackActionBudget.isPureBackCommand("kembali ke home"))
        assertFalse(LiveBackActionBudget.isPureBackCommand("kembali ke atas"))
        assertFalse(LiveBackActionBudget.isPureBackCommand("kembali lalu buka youtube"))

        // Fast-path router routes natural single back to global_action("back") and skips multi-back for coordinator budget.
        val singleMatch = LiveFastCommandRouter.match("kembali dong", null)
        assertNotNull(singleMatch)
        assertEquals(LiveDeviceActionExecutor.TOOL_GLOBAL_ACTION, singleMatch?.toolName)
        assertEquals("back", JSONObject(singleMatch!!.argsJson).optString("action"))
        assertNull(LiveFastCommandRouter.match("kembali dua kali", null))
    }

    @Test
    fun `E2E 8 - LiveSubAgentEngine enforces mandatory 1x back budget and respects explicit 2x goal`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val spyService = object : LiveDeviceControlService() {
            override fun dumpScreenElements(maxElements: Int): JSONObject {
                return JSONObject()
                    .put("ok", true)
                    .put("package", "com.android.chrome")
                    .put("screenWidthPx", 1080)
                    .put("screenHeightPx", 2400)
                    .put("elements", org.json.JSONArray())
            }
            override fun getCurrentForegroundPackage(): String = "com.android.chrome"
        }

        // Case A: neutral goal (no repeat count) -> planner tries back 3x, ONLY 1 executes!
        var singleGoalBackCount = 0
        val runtimeSingle = LiveHarnessRuntime(
            context = app,
            accessibilityProvider = { spyService },
            requestImmediateFrame = {},
            foregroundPackageProvider = { "com.android.chrome" },
            settleDelayFn = {},
            uiPlanner = {
                Result.success("""{"done":false,"tool":"global_action","args":{"action":"back"},"summary":"back"}""")
            },
        )
        val resSingle = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "kembali ke halaman sebelumnya",
            maxStepsRaw = 5,
            startAppRaw = "",
            runtime = runtimeSingle,
            openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            executeStepFn = { tool, argsJson ->
                if (tool == "global_action" && JSONObject(argsJson).optString("action") == "back") {
                    singleGoalBackCount += 1
                }
                LiveActionExecutionResult("back", JSONObject().put("ok", true))
            },
        )
        assertEquals(1, singleGoalBackCount)
        assertFalse(resSingle.responseJson.optBoolean("completed", true))

        // Case B: explicit "kembali dua kali" -> planner tries back 4x, EXACTLY 2 execute!
        var doubleGoalBackCount = 0
        val runtimeDouble = LiveHarnessRuntime(
            context = app,
            accessibilityProvider = { spyService },
            requestImmediateFrame = {},
            foregroundPackageProvider = { "com.android.chrome" },
            settleDelayFn = {},
            uiPlanner = {
                Result.success("""{"done":false,"tool":"global_action","args":{"action":"back"},"summary":"back"}""")
            },
        )
        val resDouble = LiveSubAgentEngine.runUiNavigatorMission(
            goalRaw = "kembali dua kali",
            maxStepsRaw = 6,
            startAppRaw = "",
            runtime = runtimeDouble,
            openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            executeStepFn = { tool, argsJson ->
                if (tool == "global_action" && JSONObject(argsJson).optString("action") == "back") {
                    doubleGoalBackCount += 1
                }
                LiveActionExecutionResult("back", JSONObject().put("ok", true))
            },
        )
        assertEquals(2, doubleGoalBackCount)
        assertFalse(resDouble.responseJson.optBoolean("completed", true))
    }

    @Test
    fun `E2E 9 - tool registry exposes scope parameter and prompt enforces Content-First plus 1x back`() {
        for (toolName in listOf("tap_node", "tap_element", "tap_screen")) {
            val desc = LiveToolRegistry.resolve(toolName)
            assertNotNull("Missing descriptor for $toolName", desc)
            assertTrue(
                "$toolName must expose scope parameter",
                desc!!.params.any { it.name == "scope" },
            )
        }
        val globalDesc = LiveToolRegistry.resolve("global_action")
        assertNotNull(globalDesc)
        assertTrue(globalDesc!!.description.contains("1X", ignoreCase = true))

        val prompt = LivePromptCatalog.buildSystemInstruction(personaStyle = LivePersonaStyle.JARVIS_ADAM)
        assertTrue(prompt.contains("CONTENT-FIRST", ignoreCase = true))
        assertTrue(prompt.contains("scope=\"chrome\"", ignoreCase = true))
        assertTrue(prompt.contains("EXACTLY ONCE", ignoreCase = true))
    }

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        viewId: String = "",
        rect: Rect,
        zone: String,
        clickable: Boolean = true,
        editable: Boolean = false,
        inWebView: Boolean = false,
        pkg: String = "com.android.chrome",
    ): IndexedScreenNode {
        return IndexedScreenNode(
            index = index,
            text = text,
            desc = desc,
            hint = "",
            viewId = viewId,
            className = if (editable) "android.widget.EditText" else "android.widget.Button",
            packageName = pkg,
            windowType = "app",
            rect = rect,
            xNorm = ((rect.centerX() / 1080f) * 1000).toInt(),
            yNorm = ((rect.centerY() / 2400f) * 1000).toInt(),
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = clickable,
            longClickable = false,
            editable = editable,
            scrollable = false,
            enabled = true,
            px = rect.centerX(),
            py = rect.centerY(),
            zone = zone,
            inWebView = inWebView,
        )
    }

    private fun createMockNode(
        className: String,
        viewId: String = "",
        text: String = "",
        desc: String = "",
        rect: Rect,
        clickable: Boolean = false,
        editable: Boolean = false,
    ): AccessibilityNodeInfo {
        val node = AccessibilityNodeInfo.obtain()
        node.className = className
        if (viewId.isNotEmpty()) node.viewIdResourceName = viewId
        if (text.isNotEmpty()) node.text = text
        if (desc.isNotEmpty()) node.contentDescription = desc
        node.setBoundsInScreen(rect)
        node.isClickable = clickable
        node.isEditable = editable
        node.isEnabled = true
        node.isVisibleToUser = true
        return node
    }

    private fun addChildren(parent: AccessibilityNodeInfo, vararg children: AccessibilityNodeInfo) {
        val shadowParent = Shadows.shadowOf(parent)
        children.forEach { shadowParent.addChild(it) }
    }
}
