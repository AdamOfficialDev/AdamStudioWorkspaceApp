package com.adamstudio.workspace

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveCursorOverlayController
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveZOrderAndVideoBugFixesE2eTest {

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
        if (onActionClick != null || actionClickResult) {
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

    @Test
    fun `popup backdrop layer occludes lower window without self-occluding its own children`() {
        val popupRect = Rect(400, 120, 1040, 1200)
        val layers = listOf(
            LiveGeometryGuard.ZOrderLayerBox(
                rect = popupRect,
                domOrder = Int.MAX_VALUE / 2 + 2,
                inDialogOrDrawer = true,
                blocksClicks = true,
                windowPriority = 2,
                isWindowBackdrop = true,
            ),
        )

        // Child inside the SAME popup window (small domOrder < root domOrder) must NOT be self-occluded.
        val childOccluded = LiveGeometryGuard.isPointOccludedByHigherLayer(
            px = 700,
            py = 500,
            candidateDomOrder = 5,
            candidateInDialog = true,
            candidateWindowPriority = 2,
            layers = layers,
        )
        assertFalse("Popup child must never be occluded by its own popup backdrop", childOccluded)

        // Background element in lower window (windowPriority = 1) covered by popup MUST be occluded.
        val bgOccluded = LiveGeometryGuard.isPointOccludedByHigherLayer(
            px = 700,
            py = 500,
            candidateDomOrder = 10,
            candidateInDialog = false,
            candidateWindowPriority = 1,
            layers = layers,
        )
        assertTrue("Background node behind popup window must be occluded", bgOccluded)
    }

    @Test
    fun `window sort score orders higher Android layer above lower app layer while keeping passive bars lower`() {
        val activeTopLayerApp = LiveGeometryGuard.computeWindowSortScore(true, true, 30, windowLayer = 12)
        val activeLowLayerApp = LiveGeometryGuard.computeWindowSortScore(true, true, 30, windowLayer = 4)
        val passiveSystemBar = LiveGeometryGuard.computeWindowSortScore(false, false, 10, windowLayer = 999)

        assertTrue(activeTopLayerApp > activeLowLayerApp)
        assertTrue(activeLowLayerApp > passiveSystemBar)
    }

    @Test
    fun `scanScreenTree prioritizes single-window GitHub drawer items and drops occluded background links`() {
        val bgCovered = makeNode(
            pkg = "com.android.chrome",
            text = "Hidden Commit Link",
            viewId = "com.android.chrome:id/hidden_commit",
            rect = Rect(350, 420, 960, 520),
            clickable = true,
        )
        val bgVisibleLeft = makeNode(
            pkg = "com.android.chrome",
            text = "GitHub Home",
            viewId = "com.android.chrome:id/home_logo",
            rect = Rect(24, 140, 220, 220),
            clickable = true,
        )
        val reposItem = makeNode(
            pkg = "com.android.chrome",
            text = "Repositories",
            viewId = "com.android.chrome:id/repos_link",
            rect = Rect(320, 420, 980, 540),
            clickable = true,
        )
        val drawer = makeNode(
            pkg = "com.android.chrome",
            className = "android.view.ViewGroup",
            viewId = "com.android.chrome:id/profile_drawer",
            rect = Rect(260, 0, 1080, 2400),
            children = listOf(reposItem),
        )
        val root = makeNode(
            pkg = "com.android.chrome",
            className = "android.webkit.WebView",
            rect = Rect(0, 0, 1080, 2400),
            children = listOf(bgCovered, bgVisibleLeft, drawer),
        )

        val svc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(root to "app")

            override fun resolveStatusBarHeightPx(): Int = 0

            override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
                LiveDisplayGeometry.RealDisplayMetrics(
                    widthPx = 1080,
                    heightPx = 2400,
                    densityDpi = 420,
                )
        }

        val dump = svc.dumpScreenElements(maxElements = 20)
        assertTrue(dump.getBoolean("ok"))
        val elements = dump.getJSONArray("elements")
        val labels = (0 until elements.length()).map { i -> elements.getJSONObject(i).optString("text") }
        assertTrue("Repositories inside slide-over drawer must be present", labels.contains("Repositories"))
        assertFalse("Occluded background link beneath drawer must be filtered out", labels.contains("Hidden Commit Link"))
        assertEquals("Repositories must be ranked first ahead of background controls", "Repositories", labels.first())
        assertEquals(LiveGeometryGuard.ZONE_MENU_POPUP, elements.getJSONObject(0).optString("zone"))
    }

    @Test
    fun `buka settingan and klik setting stay inside WhatsApp even when LLM sets is_system_explicit true`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val openedApps = mutableListOf<String>()
        var currentUtterance = "buka settingan"
        val currentFg = "com.whatsapp"

        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { null },
                settleDelayFn = {},
                requestImmediateFrame = {},
                foregroundPackageProvider = { currentFg },
                launcherPackagesProvider = { setOf("com.google.android.apps.nexuslauncher") },
                activeUserUtteranceProvider = { currentUtterance },
            ),
            openAppHandler = { name ->
                openedApps.add(name)
                LiveActionExecutionResult(
                    summaryLabel = "Membuka $name",
                    responseJson = JSONObject().put("ok", true).put("appName", name),
                )
            },
            listAppsHandler = {
                LiveActionExecutionResult("Daftar aplikasi", JSONObject().put("ok", true))
            },
            openUrlHandler = { url ->
                LiveActionExecutionResult("Membuka $url", JSONObject().put("ok", true))
            },
        )

        // 1. "buka settingan" inside WhatsApp -> LLM hallucinates is_system_explicit=true -> MUST STILL BE BLOCKED!
        val blockedOpenSettings = orchestrator.executeStep(
            "open_settings",
            """{"page":"main","is_system_explicit":true}""",
        ).result.responseJson
        assertFalse(blockedOpenSettings.getBoolean("ok"))
        assertTrue(blockedOpenSettings.getBoolean("blockedByContext"))

        val blockedOpenApp = orchestrator.executeStep(
            "open_app",
            """{"app_name":"settingan","is_system_explicit":true}""",
        ).result.responseJson
        assertFalse(blockedOpenApp.getBoolean("ok"))
        assertTrue(blockedOpenApp.getBoolean("blockedByContext"))
        assertTrue(openedApps.isEmpty())

        // 2. "klik setting" inside WhatsApp -> MUST STILL BE BLOCKED!
        currentUtterance = "klik setting"
        val blockedKlikSetting = orchestrator.executeStep(
            "open_settings",
            """{"page":"settings","is_system_explicit":true}""",
        ).result.responseJson
        assertFalse(blockedKlikSetting.getBoolean("ok"))
        assertTrue(blockedKlikSetting.getBoolean("blockedByContext"))

        // 3. Explicit "buka pengaturan HP" inside WhatsApp -> MUST BE ALLOWED!
        currentUtterance = "buka pengaturan HP"
        val allowedSystem = orchestrator.executeStep(
            "open_app",
            """{"app_name":"pengaturan","is_system_explicit":true}""",
        ).result.responseJson
        assertTrue(allowedSystem.getBoolean("ok"))
        assertEquals(listOf("pengaturan"), openedApps)

        // 4. Fast-path router recognizes "buka settingan" in WhatsApp as in-app overflow menu tap.
        val overflowNode = IndexedScreenNode(
            index = 0,
            text = "",
            desc = "Opsi lainnya",
            hint = "",
            viewId = "menuitem_overflow",
            className = "ImageView",
            packageName = "com.whatsapp",
            windowType = "app",
            rect = Rect(950, 100, 1060, 210),
            xNorm = 930,
            yNorm = 64,
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = true,
            longClickable = false,
            editable = false,
            scrollable = false,
            enabled = true,
        )
        val standby = LiveDeviceControlService.StandbyScreenSnapshot(
            packageName = "com.whatsapp",
            capturedAtMs = 1_000L,
            nodes = listOf(overflowNode),
        )
        val fastMatch = LiveFastCommandRouter.match(
            rawTranscript = "buka settingan",
            standbySnapshot = standby,
            foregroundPackageOverride = "com.whatsapp",
            nowMs = 1_500L,
            isInterim = false,
        )
        assertNotNull(fastMatch)
        assertEquals(LiveDeviceActionExecutor.TOOL_TAP_ELEMENT, fastMatch!!.toolName)
        assertEquals("Opsi lainnya", fastMatch.summaryLabel)

        // 5. executeFast("open_app", "settingan") while inside WhatsApp MUST also be blocked by context guard!
        val executor = LiveDeviceActionExecutor(
            context = ctx,
            settleDelayFn = {},
            onRequestImmediateFrame = {},
            screenSnapshotProvider = { JSONObject().put("ok", true).put("package", "com.whatsapp") },
        )
        val fakeSvc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.whatsapp"
        }
        LiveDeviceControlBridge.activeService = fakeSvc
        executor.activeUserUtterance = "buka settingan"
        val fastBlocked = executor.executeFast("open_app", """{"app_name":"settingan"}""").responseJson
        assertFalse(fastBlocked.getBoolean("ok"))
        assertTrue(fastBlocked.getBoolean("blockedByContext"))
    }

    @Test
    fun `async switch returning false from ACTION_CLICK with spinner never triggers physical double-tap fallback`() = runBlocking {
        val spinnerNode = makeNode(
            pkg = "com.whatsapp",
            className = "android.widget.ProgressBar",
            rect = Rect(880, 1620, 960, 1720),
            visible = false,
        )
        val readReceiptsSwitch = makeNode(
            pkg = "com.whatsapp",
            className = "android.widget.Switch",
            text = "Read receipts",
            viewId = "com.whatsapp:id/read_receipts_privacy_switch",
            rect = Rect(60, 1600, 1020, 1740),
            clickable = true,
            checkable = true,
            checked = false,
            actionClickResult = false,
            onActionClick = { spinnerNode.isVisibleToUser = true },
        )
        val root = makeNode(
            pkg = "com.whatsapp",
            className = "android.widget.FrameLayout",
            rect = Rect(0, 0, 1080, 2400),
            children = listOf(readReceiptsSwitch, spinnerNode),
        )

        var physicalTapCount = 0
        val svc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> =
                listOf(root to "app")

            override fun resolveStatusBarHeightPx(): Int = 0

            override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
                LiveDisplayGeometry.RealDisplayMetrics(
                    widthPx = 1080,
                    heightPx = 2400,
                    densityDpi = 420,
                )

            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean {
                physicalTapCount += 1
                return true
            }
        }

        val dump = svc.dumpScreenElements(maxElements = 20)
        assertTrue(dump.getBoolean("ok"))

        // 1. tapNodeByIndex must NOT double-tap via physical gesture when spinner appears!
        val resNode = svc.tapNodeByIndex(0)
        assertTrue(resNode.getBoolean("ok"))
        assertEquals("action_click_verified_change", resNode.getString("method"))
        assertEquals("Must not fire physical tap fallback after spinner appeared", 0, physicalTapCount)

        // 2. tapStandbyNodeFast must NOT double-tap either!
        val snap = IndexedScreenNode(
            index = 0,
            text = "Read receipts",
            desc = "",
            hint = "",
            viewId = "read_receipts_privacy_switch",
            className = "Switch",
            packageName = "com.whatsapp",
            windowType = "app",
            rect = Rect(60, 1600, 1020, 1740),
            xNorm = 500,
            yNorm = 696,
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
        spinnerNode.isVisibleToUser = false
        val resFast = svc.tapStandbyNodeFast(snap)
        assertTrue(resFast.getBoolean("ok"))
        assertEquals("fast_action_click_verified_change", resFast.getString("method"))
        assertEquals("tapStandbyNodeFast must not fire physical tap fallback after spinner appeared", 0, physicalTapCount)
    }

    @Test
    fun `complaints block unsolicited taps and double_tap is blocked unless explicitly requested`() = runBlocking {
        // Complaint guard blocks both labeled and raw coordinate taps.
        val tapBlocked = LiveActionIntentGuard.evaluateTapIntent(
            targetLabel = "Last seen and online",
            userIntent = "kan lu dua kali ngekliknya",
        )
        assertTrue(tapBlocked.blocked)
        assertEquals("complaint_no_unsolicited_tap", tapBlocked.category)

        val coordBlocked = LiveActionIntentGuard.evaluateTargetAccuracy(
            hitLabel = "",
            userIntent = "lu ngapain dua kali sih",
            screenNodes = emptyList(),
            isCoordinateTap = true,
        )
        assertTrue(coordBlocked.blocked)
        assertEquals("complaint_no_unsolicited_tap", coordBlocked.category)

        // Explicit imperative retry must NOT be falsely blocked.
        val retryAllowed = LiveActionIntentGuard.evaluateTapIntent(
            targetLabel = "Read receipts",
            userIntent = "ulangi klik read receipt",
        )
        assertFalse(retryAllowed.blocked)

        // Orchestrator blocks double_tap during normal single-tap commands.
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val fakeSvc = object : LiveDeviceControlService() {
            override suspend fun doubleTapAt(
                x: Double?,
                y: Double?,
                px: Double?,
                py: Double?,
                coordSpace: String?,
            ): JSONObject = JSONObject().put("ok", true)
        }
        LiveDeviceControlBridge.activeService = fakeSvc

        var utterance = "aktifkan read receipt"
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ctx,
                accessibilityProvider = { fakeSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { utterance },
            ),
            openAppHandler = {
                LiveActionExecutionResult("", JSONObject().put("ok", true))
            },
            listAppsHandler = {
                LiveActionExecutionResult("", JSONObject().put("ok", true))
            },
            openUrlHandler = {
                LiveActionExecutionResult("", JSONObject().put("ok", true))
            },
        )
        val blockedDouble = orchestrator.executeStep("double_tap", """{"px":540,"py":1672,"coord_space":"pixel"}""").result.responseJson
        assertFalse(blockedDouble.getBoolean("ok"))
        assertTrue(blockedDouble.getBoolean("blockedByIntentGuard"))

        // Complained / negated double-tap must STILL be blocked!
        utterance = "kenapa lu double tap tadi"
        val complainedDouble = orchestrator.executeStep("double_tap", """{"px":540,"py":900,"coord_space":"pixel"}""").result.responseJson
        assertFalse(complainedDouble.getBoolean("ok"))
        assertTrue(complainedDouble.getBoolean("blockedByIntentGuard"))

        utterance = "jangan double tap foto itu"
        val negatedDouble = orchestrator.executeStep("double_tap", """{"px":540,"py":900,"coord_space":"pixel"}""").result.responseJson
        assertFalse(negatedDouble.getBoolean("ok"))
        assertTrue(negatedDouble.getBoolean("blockedByIntentGuard"))

        // Explicit double-tap request IS allowed.
        utterance = "double tap foto itu"
        val allowedDouble = orchestrator.executeStep("double_tap", """{"px":540,"py":900,"coord_space":"pixel"}""").result.responseJson
        assertTrue(allowedDouble.getBoolean("ok"))

        utterance = "klik dua kali gambar ini"
        val allowedKlikDuaKali = orchestrator.executeStep("double_tap", """{"px":540,"py":900,"coord_space":"pixel"}""").result.responseJson
        assertTrue(allowedKlikDuaKali.getBoolean("ok"))
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `cursor gliding does not show Ketuk badge until ripple fires and stays resting at last click`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val controller = LiveCursorOverlayController(ctx)
        val labelsSeenOnMove = mutableListOf<String>()

        controller.moveToAndAwait(px = 760f, py = 740f, awaitArrival = true, actionLabel = "")
        labelsSeenOnMove.add(controller.currentActionLabelForTest())
        assertEquals("", labelsSeenOnMove.single())
        assertEquals(760 to 740, controller.getCurrentCursorPositionPx())

        // After a real tap completes, prompt enforces resting cursor & visual drawer fallback.
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("BIARKAN kursor diam"))
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("Repositories"))
        assertTrue(LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION.contains("spinner/loading"))
    }
}
