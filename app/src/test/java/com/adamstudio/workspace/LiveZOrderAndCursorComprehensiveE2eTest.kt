package com.adamstudio.workspace

import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveZOrderAndCursorComprehensiveE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.activeService = null
        LiveDeviceControlBridge.fallbackAppContext = null
        LiveDeviceControlBridge.resetAiGestureWindowForTest()
    }

    private fun makeNode(
        pkg: String = "com.whatsapp",
        className: String = "android.widget.TextView",
        text: String = "",
        desc: String = "",
        viewId: String = "",
        rect: Rect = Rect(100, 200, 900, 340),
        clickable: Boolean = false,
        checkable: Boolean = false,
        checked: Boolean = false,
        visible: Boolean = true,
        enabled: Boolean = true,
        children: List<AccessibilityNodeInfo> = emptyList(),
        actionClickResult: Boolean = false,
        onActionClick: (() -> Unit)? = null,
    ): AccessibilityNodeInfo {
        val node = AccessibilityNodeInfo.obtain().apply {
            packageName = pkg
            this.className = className
            if (text.isNotEmpty()) this.text = text
            if (desc.isNotEmpty()) contentDescription = desc
            if (viewId.isNotEmpty()) viewIdResourceName = viewId
            isVisibleToUser = visible
            isEnabled = enabled
            isClickable = clickable
            isCheckable = checkable
            isChecked = checked
            setBoundsInScreen(rect)
            if (clickable) {
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            }
        }
        val shadow = Shadows.shadowOf(node)
        children.forEach { child -> shadow.addChild(child) }
        if (clickable || onActionClick != null || actionClickResult) {
            shadow.setOnPerformActionListener { action, _ ->
                if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                    onActionClick?.invoke()
                    actionClickResult
                } else {
                    false
                }
            }
        }
        return node
    }

    private fun makeTestService(
        rootsProvider: () -> List<Pair<AccessibilityNodeInfo, String>>,
        onGesture: (GestureDescription) -> Boolean = { true },
    ): LiveDeviceControlService = object : LiveDeviceControlService() {
        override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = rootsProvider()
        override fun resolveStatusBarHeightPx(): Int = 0
        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(
                widthPx = 1080,
                heightPx = 2400,
                densityDpi = 420,
            )

        override suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean = onGesture(gesture)
    }

    @Test
    fun `multi-window popup root keeps its own children visible while occluding background window links`() {
        val popupRepos = makeNode(
            pkg = "com.android.chrome",
            text = "Repositories",
            viewId = "com.android.chrome:id/popup_repos",
            rect = Rect(440, 260, 980, 380),
            clickable = true,
        )
        val popupStars = makeNode(
            pkg = "com.android.chrome",
            text = "Stars",
            viewId = "com.android.chrome:id/popup_stars",
            rect = Rect(440, 400, 980, 520),
            clickable = true,
        )
        val popupRoot = makeNode(
            pkg = "com.android.chrome",
            className = "android.widget.PopupWindow",
            rect = Rect(380, 180, 1020, 920),
            children = listOf(popupRepos, popupStars),
        )

        val bgCovered = makeNode(
            pkg = "com.android.chrome",
            text = "Covered Feed Card",
            viewId = "com.android.chrome:id/bg_covered",
            rect = Rect(460, 300, 960, 420),
            clickable = true,
        )
        val bgVisible = makeNode(
            pkg = "com.android.chrome",
            text = "Visible Header Left",
            viewId = "com.android.chrome:id/bg_visible",
            rect = Rect(20, 180, 300, 280),
            clickable = true,
        )
        val appRoot = makeNode(
            pkg = "com.android.chrome",
            className = "android.widget.FrameLayout",
            rect = Rect(0, 0, 1080, 2400),
            children = listOf(bgCovered, bgVisible),
        )

        val svc = makeTestService(rootsProvider = { listOf(popupRoot to "app", appRoot to "app") })
        val dump = svc.dumpScreenElements(maxElements = 20)
        assertTrue(dump.getBoolean("ok"))

        val elements = dump.getJSONArray("elements")
        val labels = (0 until elements.length()).map { i -> elements.getJSONObject(i).optString("text") }
        assertTrue("Popup child Repositories must not be self-occluded", labels.contains("Repositories"))
        assertTrue("Popup child Stars must not be self-occluded", labels.contains("Stars"))
        assertFalse("Background node covered by popup window must be occluded", labels.contains("Covered Feed Card"))
        assertTrue("Unoccluded background node outside popup bounds must remain visible", labels.contains("Visible Header Left"))
        assertEquals("Popup item must be prioritized first", "Repositories", labels.first())
        assertEquals(LiveGeometryGuard.ZONE_MENU_POPUP, elements.getJSONObject(0).optString("zone"))
    }

    @Test
    fun `deep WebView tree beyond old 24 depth and observe_screen max_elements 160 both return expected nodes`() = runBlocking {
        // Build a 34-level nested WebView tree (beyond previous MAX_TREE_DEPTH = 24, within new 40).
        val deepTarget = makeNode(
            pkg = "com.android.chrome",
            text = "Deep Repositories Link",
            viewId = "com.android.chrome:id/deep_repos",
            rect = Rect(120, 600, 960, 720),
            clickable = true,
        )
        var current: AccessibilityNodeInfo = deepTarget
        for (i in 0 until 32) {
            current = makeNode(
                pkg = "com.android.chrome",
                className = "android.view.View",
                rect = Rect(0, 0, 1080, 2400),
                children = listOf(current),
            )
        }
        val manyItems = (1..145).map { idx ->
            makeNode(
                pkg = "com.android.chrome",
                text = "RepoItem $idx",
                viewId = "com.android.chrome:id/repo_$idx",
                rect = Rect(40, (idx * 14).coerceAtMost(2200), 1000, ((idx * 14) + 60).coerceAtMost(2360)),
                clickable = true,
            )
        }
        val webRoot = makeNode(
            pkg = "com.android.chrome",
            className = "android.webkit.WebView",
            rect = Rect(0, 0, 1080, 2400),
            children = listOf(current) + manyItems,
        )
        val svc = makeTestService(rootsProvider = { listOf(webRoot to "app") })
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
            ),
            openAppHandler = { LiveActionExecutionResult("", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("", JSONObject().put("ok", true)) },
        )

        // Verify schema documents the raised 10-160 limit.
        val maxElementsDesc = LiveToolRegistry.resolve("observe_screen")!!.params
            .first { it.name == "max_elements" }.description
        assertTrue(maxElementsDesc.contains("10–160"))

        val obs = orchestrator.executeStep("observe_screen", """{"max_elements":160}""").result.responseJson
        assertTrue(obs.getBoolean("ok"))
        val arr = obs.getJSONArray("elements")
        assertTrue("observe_screen(max_elements=160) must return > 120 elements (got ${arr.length()})", arr.length() > 120)
        val labels = (0 until arr.length()).map { i -> arr.getJSONObject(i).optString("text") }
        assertTrue("Depth-34 WebView node must be discovered", labels.contains("Deep Repositories Link"))
    }

    @Test
    fun `tapElementByText and tapScreenNode prevent double-tap on spinner or checked flip while dead clicks still fall back`() = runBlocking {
        // Case A: tapElementByText with async spinner appearing after ACTION_CLICK returns false -> 0 gestures.
        val spinnerA = makeNode(className = "android.widget.ProgressBar", rect = Rect(880, 1620, 960, 1720), visible = false)
        val switchA = makeNode(
            className = "android.widget.Switch",
            text = "Read receipts",
            viewId = "com.whatsapp:id/read_receipts_privacy_switch",
            rect = Rect(60, 1600, 1020, 1740),
            clickable = true,
            checkable = true,
            checked = false,
            actionClickResult = false,
            onActionClick = { spinnerA.isVisibleToUser = true },
        )
        val rootA = makeNode(className = "android.widget.FrameLayout", rect = Rect(0, 0, 1080, 2400), children = listOf(switchA, spinnerA))
        var gestureCountA = 0
        val svcA = makeTestService(rootsProvider = { listOf(rootA to "app") }, onGesture = { gestureCountA++; true })
        val resText = svcA.tapElementByText("Read receipts")
        assertTrue(resText.getBoolean("ok"))
        assertEquals("action_click_verified_change", resText.getString("method"))
        assertEquals("tapElementByText must not fire physical double-tap fallback", 0, gestureCountA)

        // Case B: tapScreenNode where isChecked flips without spinner -> 0 gestures.
        lateinit var switchB: AccessibilityNodeInfo
        switchB = makeNode(
            className = "android.widget.Switch",
            text = "Last seen",
            viewId = "com.whatsapp:id/last_seen_switch",
            rect = Rect(60, 1200, 1020, 1340),
            clickable = true,
            checkable = true,
            checked = false,
            actionClickResult = false,
            onActionClick = { switchB.isChecked = true },
        )
        val rootB = makeNode(className = "android.widget.FrameLayout", rect = Rect(0, 0, 1080, 2400), children = listOf(switchB))
        var gestureCountB = 0
        val svcB = makeTestService(rootsProvider = { listOf(rootB to "app") }, onGesture = { gestureCountB++; true })
        val snapB = IndexedScreenNode(
            index = 0,
            text = "Last seen",
            desc = "",
            hint = "",
            viewId = "last_seen_switch",
            className = "Switch",
            packageName = "com.whatsapp",
            windowType = "app",
            rect = Rect(60, 1200, 1020, 1340),
            xNorm = 500,
            yNorm = 529,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
            checkable = true,
            checked = false,
        )
        val resScreen = svcB.tapScreenNode(snapB)
        assertTrue(resScreen.getBoolean("ok"))
        assertEquals("action_click_verified_change", resScreen.getString("method"))
        assertEquals("tapScreenNode must not fire physical double-tap fallback after isChecked flip", 0, gestureCountB)

        // Case C: Truly dead ACTION_CLICK (false, no spinner, no check flip, no signature change) -> MUST fall back once.
        val deadBtn = makeNode(
            className = "android.widget.Button",
            text = "Dead Button",
            viewId = "com.whatsapp:id/dead_btn",
            rect = Rect(120, 800, 960, 940),
            clickable = true,
            actionClickResult = false,
        )
        val rootC = makeNode(className = "android.widget.FrameLayout", rect = Rect(0, 0, 1080, 2400), children = listOf(deadBtn))
        var gestureCountC = 0
        val svcC = makeTestService(rootsProvider = { listOf(rootC to "app") }, onGesture = { gestureCountC++; true })
        assertTrue(svcC.dumpScreenElements(maxElements = 20).getBoolean("ok"))
        val resDead = svcC.tapNodeByIndex(0)
        assertTrue(resDead.getBoolean("ok"))
        assertEquals("Truly dead ACTION_CLICK must fall back to exactly 1 physical gesture", 1, gestureCountC)
    }

    @Test
    fun `tapPixel cancels retry when screen signature changed after cancelled first gesture`() = runBlocking {
        val label = makeNode(
            className = "android.widget.TextView",
            text = "Before Click",
            rect = Rect(100, 200, 900, 320),
        )
        val root = makeNode(className = "android.widget.FrameLayout", rect = Rect(0, 0, 1080, 2400), children = listOf(label))
        var dispatchAttempts = 0
        val svc = makeTestService(
            rootsProvider = { listOf(root to "app") },
            onGesture = {
                dispatchAttempts += 1
                // Simulate OS delivering ACTION_DOWN (screen transitions) while reporting gesture cancelled.
                label.text = "After Click Transition"
                false
            },
        )
        val res = svc.tapPixel(540, 260)
        assertTrue(res.getBoolean("ok"))
        assertEquals("Must not dispatch retry gesture when screen already changed", 1, dispatchAttempts)
    }

    @Test
    fun `open_settings with blank utterance still honors explicit system flag while non-blank WhatsApp utterance blocks it`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val openedApps = mutableListOf<String>()
        var utterance = ""

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { null },
                settleDelayFn = {},
                requestImmediateFrame = {},
                foregroundPackageProvider = { "com.whatsapp" },
                launcherPackagesProvider = { setOf("com.google.android.apps.nexuslauncher") },
                activeUserUtteranceProvider = { utterance },
            ),
            openAppHandler = { name ->
                openedApps.add(name)
                LiveActionExecutionResult("open", JSONObject().put("ok", true).put("appName", name))
            },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // Blank utterance preserves direct caller contract.
        val directAllowed = orchestrator.executeStep("open_app", """{"app_name":"pengaturan","is_system_explicit":true}""").result.responseJson
        assertTrue(directAllowed.getBoolean("ok"))
        assertEquals(listOf("pengaturan"), openedApps)

        // Non-blank in-app utterance ("menu setting" / "setelan aplikasi") blocks spoofed is_system_explicit=true.
        for (phrase in listOf("menu setting", "setelan aplikasi", "buka settingan", "klik setting")) {
            utterance = phrase
            val blocked = orchestrator.executeStep("open_app", """{"app_name":"settingan","is_system_explicit":true}""").result.responseJson
            assertFalse("Expected '$phrase' to stay inside WhatsApp", blocked.getBoolean("ok"))
            assertTrue(blocked.getBoolean("blockedByContext"))
        }
        assertEquals("No extra system app launches should have happened", 1, openedApps.size)
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `cursor badge shows Ketuk only on ripple clears after 450ms and stays resting after tap plus observe_screen`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val realSvcController = org.robolectric.Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val realSvc = realSvcController.get()
        LiveDeviceControlService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(realSvc)
        val attachedCursor = requireNotNull(realSvc.cursorOverlayController)
        attachedCursor.addViewOverrideForTest = { _, _, _ -> }
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Expected real cursor overlay to be attached", attachedCursor.isOverlayAttached())

        // Gliding with actionLabel="" must keep badge empty.
        attachedCursor.moveToAndAwait(px = 760f, py = 740f, awaitArrival = true, actionLabel = "")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals("", attachedCursor.currentActionLabelForTest())

        // Tap ripple shows "Ketuk" immediately and auto-clears after ACTION_LABEL_TIMEOUT_MS (450ms).
        val tStart = android.os.SystemClock.uptimeMillis()
        attachedCursor.triggerTapRipple(px = 760f, py = 740f, doubleTap = false, actionLabel = "Ketuk")
        assertEquals("Ketuk", attachedCursor.currentActionLabelForTest())
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10L))
        assertEquals("Badge should still be visible right after ripple starts", "Ketuk", attachedCursor.currentActionLabelForTest())
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500L))
        val elapsedEnd = android.os.SystemClock.uptimeMillis() - tStart
        assertTrue("Expected clock to advance >= 450ms (was ${elapsedEnd}ms)", elapsedEnd >= 450L)
        assertEquals(
            "Badge must auto-clear after ACTION_LABEL_TIMEOUT_MS (450ms)",
            "",
            attachedCursor.currentActionLabelForTest(),
        )

        // End-to-end service test: tapNodeByIndex moves cursor to button center; subsequent dumpScreenElements keeps it there.
        val settingsRow = makeNode(
            className = "android.widget.TextView",
            text = "Settings",
            rect = Rect(500, 700, 900, 820),
            clickable = true,
            actionClickResult = true,
        )
        val header = makeNode(
            className = "android.widget.TextView",
            text = "Settings Header",
            rect = Rect(80, 120, 420, 200),
            clickable = false,
        )
        val root = makeNode(className = "android.widget.FrameLayout", rect = Rect(0, 0, 1080, 2400), children = listOf(settingsRow, header))
        val svc = makeTestService(rootsProvider = { listOf(root to "app") })
        LiveDeviceControlBridge.fallbackAppContext = ctx
        LiveDeviceControlBridge.setService(svc)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = true)
        val controller = requireNotNull(svc.cursorOverlayController)

        assertTrue(svc.dumpScreenElements(maxElements = 20).getBoolean("ok"))
        val tapRes = svc.tapNodeByIndex(0)
        assertTrue(tapRes.getBoolean("ok"))
        val posAfterTap = controller.getCurrentCursorPositionPx()
        assertEquals(700 to 760, posAfterTap)

        // Calling observe_screen afterward must NEVER move cursor to header or origin.
        assertTrue(svc.dumpScreenElements(maxElements = 20).getBoolean("ok"))
        assertEquals(posAfterTap, controller.getCurrentCursorPositionPx())
    }

    @Test
    fun `delegate_ui_mission planner prompt carries drawer fallback spinner anti-double-tap and cursor rest rules`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val root = makeNode(
            pkg = "com.android.chrome",
            className = "android.widget.FrameLayout",
            rect = Rect(0, 0, 1080, 2400),
            children = listOf(makeNode(pkg = "com.android.chrome", text = "Profile", rect = Rect(880, 120, 1020, 240), clickable = true)),
        )
        val svc = makeTestService(rootsProvider = { listOf(root to "app") })
        var capturedPrompt = ""
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                uiPlannerWithImage = { prompt, _ ->
                    capturedPrompt = prompt
                    Result.success("""{"done":true,"verification":"Selesai","summary":"Done","tool":"","args":{}}""")
                },
            ),
            openAppHandler = { LiveActionExecutionResult("", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("", JSONObject().put("ok", true)) },
        )

        orchestrator.executeStep("delegate_ui_mission", """{"goal":"Buka Repositories di GitHub","max_steps":3}""")
        assertTrue("Sub-agent prompt must include visual drawer fallback", capturedPrompt.contains("Repositories"))
        assertTrue("Sub-agent prompt must include spinner anti-double-tap rule", capturedPrompt.contains("loading spinner"))
        assertTrue("Sub-agent prompt must include cursor rest rule", capturedPrompt.contains("resting at the last clicked coordinate"))
    }
}
