package com.adamstudio.workspace

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.service.LiveCursorMotionMath
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveCursorGeometryAndVideoReproE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = false)
        LiveDeviceControlBridge.fallbackAppContext = null
    }

    private fun testMetrics(width: Int = 1080, height: Int = 2400, dpi: Int = 420) =
        LiveDisplayGeometry.RealDisplayMetrics(widthPx = width, heightPx = height, densityDpi = dpi)

    private fun makeNode(
        pkg: String = "com.example.browser",
        className: String = "android.view.View",
        text: String = "",
        contentDesc: String = "",
        viewId: String = "",
        bounds: Rect = Rect(0, 0, 1080, 2400),
        clickable: Boolean = false,
        editable: Boolean = false,
        visible: Boolean = true,
        paneTitle: String = "",
        roleHint: String = "",
        onAction: ((Int, Bundle?) -> Boolean)? = null,
    ): AccessibilityNodeInfo {
        val node = AccessibilityNodeInfo.obtain()
        node.packageName = pkg
        node.className = className
        node.text = text.ifEmpty { null }
        node.contentDescription = contentDesc.ifEmpty { null }
        node.viewIdResourceName = viewId.ifEmpty { null }
        node.setBoundsInScreen(bounds)
        node.isClickable = clickable
        node.isEditable = editable
        node.isVisibleToUser = visible
        node.isEnabled = true
        if (paneTitle.isNotEmpty()) {
            node.paneTitle = paneTitle
        }
        if (roleHint.isNotEmpty()) {
            node.extras.putCharSequence("AccessibilityNodeInfo.roleDescription", roleHint)
        }
        if (onAction != null) {
            shadowOf(node).setOnPerformActionListener { action, args -> onAction(action, args) }
        }
        return node
    }

    private fun makeWindow(
        type: Int,
        root: AccessibilityNodeInfo,
        isFocused: Boolean = false,
        isActive: Boolean = false,
    ): AccessibilityWindowInfo {
        val win = AccessibilityWindowInfo.obtain()
        shadowOf(win).apply {
            setType(type)
            setRoot(root)
            setFocused(isFocused)
            setActive(isActive)
        }
        return win
    }

    @Test
    fun `status bar strip is skipped when app window exists while focused notification shade stays interactive`() {
        val appRoot = makeNode(
            pkg = "com.example.browser",
            bounds = Rect(0, 0, 1080, 2400),
        )
        val statusBarRoot = makeNode(
            pkg = "com.android.systemui",
            className = "android.widget.FrameLayout",
            contentDesc = "Microphone in use",
            bounds = Rect(0, 0, 1080, 90),
            clickable = true,
        )
        val passiveStatusWin = makeWindow(
            type = AccessibilityWindowInfo.TYPE_SYSTEM,
            root = statusBarRoot,
            isFocused = false,
            isActive = false,
        )
        val appWin = makeWindow(
            type = AccessibilityWindowInfo.TYPE_APPLICATION,
            root = appRoot,
            isFocused = true,
            isActive = true,
        )

        val svc = object : LiveDeviceControlService() {
            override fun getWindows(): List<AccessibilityWindowInfo> = listOf(passiveStatusWin, appWin)
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx(): Int = 90
        }

        val roots = svc.collectCandidateRoots()
        assertEquals(1, roots.size)
        assertEquals("com.example.browser", roots.first().first.packageName?.toString())
        assertNull(svc.findBestMatchingNodeAcrossWindows("microphone"))

        // When the user pulls down the full focused notification shade / quick settings, it MUST stay interactive!
        val shadeRoot = makeNode(
            pkg = "com.android.systemui",
            className = "android.widget.FrameLayout",
            text = "Wi-Fi",
            bounds = Rect(0, 0, 1080, 2400),
            clickable = true,
        )
        val focusedShadeWin = makeWindow(
            type = AccessibilityWindowInfo.TYPE_SYSTEM,
            root = shadeRoot,
            isFocused = true,
            isActive = true,
        )
        val shadeSvc = object : LiveDeviceControlService() {
            override fun getWindows(): List<AccessibilityWindowInfo> = listOf(focusedShadeWin, appWin)
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx(): Int = 90
        }
        assertTrue(shadeSvc.collectCandidateRoots().any { it.first.packageName?.toString() == "com.android.systemui" })
        assertNotNull(shadeSvc.findBestMatchingNodeAcrossWindows("wi-fi"))
    }

    @Test
    fun `video repro 01_14 vs 01_40 - WebView avatar skips fake ACTION_CLICK and fires exact gesture tap with screenChanged`() = runBlocking {
        LiveDeviceControlBridge.fallbackAppContext = ApplicationProvider.getApplicationContext<Application>()
        var webViewActionClicks = 0
        var gestureDispatches = 0
        var sigCounter = 0

        val webViewRoot = makeNode(
            pkg = "com.example.browser",
            className = "android.webkit.WebView",
            bounds = Rect(0, 200, 1080, 2400),
        )
        val avatarNode = makeNode(
            pkg = "com.example.browser",
            className = "android.widget.Image",
            contentDesc = "User avatar",
            bounds = Rect(920, 295, 1016, 391),
            clickable = true,
            onAction = { action, _ ->
                if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                    webViewActionClicks += 1
                    true // Simulates Chromium WebView returning true without actually opening the dropdown!
                } else {
                    false
                }
            },
        )
        shadowOf(webViewRoot).addChild(avatarNode)

        val svc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(webViewRoot to "app")
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx(): Int = 90
            override fun captureQuickScreenSignature(): String = "sig_${sigCounter}"
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean {
                gestureDispatches += 1
                sigCounter += 1 // Simulates dropdown opening immediately after physical touch!
                return true
            }
        }
        LiveDeviceControlBridge.setService(svc)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = true)

        val res = svc.tapElementByText("User avatar")
        assertTrue(res.getBoolean("ok"))
        assertEquals("webview_gesture_tap_exact", res.getString("method"))
        assertTrue(res.getBoolean("screenChanged"))
        assertEquals(0, webViewActionClicks)
        assertEquals(1, gestureDispatches)

        // Verify unified coordinate debug log captured tapElementByText
        val logs = LiveDeviceControlBridge.coordinateDebugLog.value
        assertTrue(logs.any { it.tool == "tap_element" && it.tappedElement.contains("User avatar", ignoreCase = true) })
    }

    @Test
    fun `video repro 01_50 and 02_07 - foreground drawer Repositories beats smaller hidden background tab`() {
        val root = makeNode(
            pkg = "com.example.browser",
            className = "android.webkit.WebView",
            bounds = Rect(0, 180, 1080, 2400),
        )
        // Background tab (smaller area, earlier DOM order, sits behind drawer at y≈14%)
        val bgTab = makeNode(
            pkg = "com.example.browser",
            className = "android.view.View",
            text = "Repositories 121",
            bounds = Rect(360, 300, 620, 380),
            clickable = true,
        )
        // Open slide-over drawer (later DOM order, navigation/dialog role)
        val drawerContainer = makeNode(
            pkg = "com.example.browser",
            className = "android.view.View",
            viewId = "user-navigation-drawer",
            roleHint = "navigation",
            bounds = Rect(120, 180, 1080, 2400),
        )
        // Full-width row inside drawer (much larger area, y≈31%)
        val drawerReposRow = makeNode(
            pkg = "com.example.browser",
            className = "android.view.View",
            text = "Repositories",
            bounds = Rect(140, 700, 1040, 820),
            clickable = true,
        )
        shadowOf(drawerContainer).addChild(drawerReposRow)

        shadowOf(root).addChild(bgTab)
        shadowOf(root).addChild(drawerContainer)

        val svc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(root to "app")
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx(): Int = 90
        }

        val picked = svc.findBestMatchingNodeAcrossWindows("repositories")
        assertNotNull(picked)
        val pickedRect = Rect().also { picked!!.getBoundsInScreen(it) }
        assertEquals("Repositories", picked!!.text?.toString())
        assertTrue("Must pick foreground drawer row at y>=700, got $pickedRect", pickedRect.centerY() >= 700)
    }

    @Test
    fun `zero double click - false ACTION_CLICK with screen change stops immediately and never double-taps`() = runBlocking {
        var actionClicks = 0
        var gestureDispatches = 0
        var sigCounter = 0

        val root = makeNode(bounds = Rect(0, 0, 1080, 2400))
        val btn = makeNode(
            text = "Open Settings",
            bounds = Rect(100, 500, 600, 620),
            clickable = true,
            onAction = { action, _ ->
                if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                    actionClicks += 1
                    sigCounter += 1 // UI already navigated even though ACTION_CLICK falsely returned false!
                }
                false
            },
        )
        shadowOf(root).addChild(btn)

        val svc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(root to "app")
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx(): Int = 90
            override fun captureQuickScreenSignature(): String = "screen_$sigCounter"
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean {
                gestureDispatches += 1
                return true
            }
        }

        val res = svc.tapElementByText("Open Settings")
        assertTrue(res.getBoolean("ok"))
        assertEquals("action_click_verified_change", res.getString("method"))
        assertEquals(1, actionClicks)
        assertEquals(0, gestureDispatches)
    }

    @Test
    fun `zero double click - clickable parent chain clicks only first clickable ancestor`() = runBlocking {
        var parentClicks = 0
        var grandParentClicks = 0
        var gestureDispatches = 0

        val root = makeNode(bounds = Rect(0, 0, 1080, 2400))
        val grandParent = makeNode(
            className = "android.widget.LinearLayout",
            bounds = Rect(60, 400, 1020, 700),
            clickable = true,
            onAction = { action, _ ->
                if (action == AccessibilityNodeInfo.ACTION_CLICK) grandParentClicks += 1
                true
            },
        )
        val parent = makeNode(
            className = "android.widget.FrameLayout",
            bounds = Rect(80, 440, 1000, 640),
            clickable = true,
            onAction = { action, _ ->
                if (action == AccessibilityNodeInfo.ACTION_CLICK) parentClicks += 1
                true
            },
        )
        val label = makeNode(
            text = "Account",
            bounds = Rect(120, 480, 420, 580),
            clickable = false,
        )
        shadowOf(parent).addChild(label)
        shadowOf(grandParent).addChild(parent)
        shadowOf(root).addChild(grandParent)

        val svc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(root to "app")
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx(): Int = 90
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean {
                gestureDispatches += 1
                return true
            }
        }

        val res = svc.tapElementByText("Account")
        assertTrue(res.getBoolean("ok"))
        assertEquals(1, parentClicks)
        assertEquals(0, grandParentClicks)
        assertEquals(0, gestureDispatches)
    }

    @Test
    fun `zero double click - cancelled gesture retry is skipped when screen signature already changed`() = runBlocking {
        var gestureDispatches = 0
        var sigCounter = 0

        val svc = object : LiveDeviceControlService() {
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun captureQuickScreenSignature(): String = "tap_sig_$sigCounter"
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean {
                gestureDispatches += 1
                sigCounter += 1 // First touch already triggered transition despite onCancelled!
                return false
            }
        }

        val res = svc.tapPixel(500, 900)
        assertTrue(res.getBoolean("ok"))
        assertEquals("Must NOT fire stroke2 after screen changed", 1, gestureDispatches)
    }

    @Test
    fun `zero double click - typeTextIntoField does not double-click editable child after wrapper click`() = runBlocking {
        var wrapperClicks = 0
        var childClicks = 0
        var childSetTextCount = 0

        val root = makeNode(bounds = Rect(0, 0, 1080, 2400))
        val wrapper = makeNode(
            className = "android.widget.FrameLayout",
            contentDesc = "Search bar",
            bounds = Rect(40, 200, 1040, 320),
            clickable = true,
            editable = false,
            onAction = { action, _ ->
                if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                    wrapperClicks += 1
                    true
                } else {
                    false
                }
            },
        )
        val editChild = makeNode(
            className = "android.widget.EditText",
            bounds = Rect(60, 210, 960, 310),
            clickable = true,
            editable = true,
            onAction = { action, _ ->
                when (action) {
                    AccessibilityNodeInfo.ACTION_CLICK -> {
                        childClicks += 1
                        true
                    }
                    AccessibilityNodeInfo.ACTION_SET_TEXT -> {
                        childSetTextCount += 1
                        true
                    }
                    else -> true
                }
            },
        )
        shadowOf(wrapper).addChild(editChild)
        shadowOf(root).addChild(wrapper)

        val svc = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<AccessibilityNodeInfo, String>> = listOf(root to "app")
            override fun resolveActiveDisplayMetrics() = testMetrics()
            override fun resolveStatusBarHeightPx(): Int = 90
        }

        // Populate index cache first so index 1 targets the clickable search wrapper
        val obs = svc.dumpScreenElements(maxElements = 20)
        assertTrue(obs.getJSONArray("elements").length() >= 1)
        val wrapperIdx = (0 until obs.getJSONArray("elements").length())
            .map { obs.getJSONArray("elements").getJSONObject(it) }
            .firstOrNull { it.optString("desc").contains("Search bar", ignoreCase = true) }
            ?.getInt("index")
        assertNotNull(wrapperIdx)

        val res = svc.typeTextIntoField(text = "android compose", pressEnter = false, targetIndex = wrapperIdx)
        assertTrue(res.getBoolean("ok"))
        assertEquals(1, wrapperClicks)
        assertEquals(0, childClicks)
        assertEquals(1, childSetTextCount)
    }

    @Test
    fun `dp snap scaling adapts accurately across 320, 480, and 640 dpi with raw pixel fallback`() {
        val button = LiveGeometryGuard.ClickableCandidate(Rect(400, 800, 600, 900), "Save")
        // Point is 30px to the left of the button edge (370, 850)
        // 12dp @ 320dpi = 24px (should NOT snap)
        // 12dp @ 480dpi = 36px (SHOULD snap)
        // 12dp @ 640dpi = 48px (SHOULD snap)
        assertEquals(24, LiveGeometryGuard.dpToPx(LiveGeometryGuard.DEFAULT_SNAP_RADIUS_DP, 320))
        assertEquals(36, LiveGeometryGuard.dpToPx(LiveGeometryGuard.DEFAULT_SNAP_RADIUS_DP, 480))
        assertEquals(48, LiveGeometryGuard.dpToPx(LiveGeometryGuard.DEFAULT_SNAP_RADIUS_DP, 640))

        val snap320 = LiveGeometryGuard.snapPointToNearbyClickable(
            px = 370,
            py = 850,
            candidates = listOf(button),
            screenW = 1080,
            screenH = 2400,
            densityDpi = 320,
        )
        assertFalse("30px gap must not snap at 320dpi (max 24px)", snap320.snapped)

        val snap480 = LiveGeometryGuard.snapPointToNearbyClickable(
            px = 370,
            py = 850,
            candidates = listOf(button),
            screenW = 1080,
            screenH = 2400,
            densityDpi = 480,
        )
        assertTrue("30px gap must snap at 480dpi (max 36px)", snap480.snapped)

        val snap640 = LiveGeometryGuard.snapPointToNearbyClickable(
            px = 370,
            py = 850,
            candidates = listOf(button),
            screenW = 1440,
            screenH = 3200,
            densityDpi = 640,
        )
        assertTrue("30px gap must snap at 640dpi (max 48px)", snap640.snapped)

        // Backward compatibility: densityDpi = 0 uses raw maxSnapRadiusPx
        val snapLegacy = LiveGeometryGuard.snapPointToNearbyClickable(
            px = 370,
            py = 850,
            candidates = listOf(button),
            screenW = 1080,
            screenH = 2400,
            maxSnapRadiusPx = 32,
            densityDpi = 0,
        )
        assertTrue(snapLegacy.snapped)
    }

    @Test
    fun `pickSafeVisiblePointInRect avoids center occluders, respects status bar minTopY, and returns null when fully covered`() {
        val row = Rect(100, 600, 900, 760)
        // Clear -> exact center (500, 680)
        assertEquals(500 to 680, LiveGeometryGuard.pickSafeVisiblePointInRect(row, 1080, 2400, emptyList(), minTopY = 90))

        // Center occluded -> shifts to an unoccluded interior point inside row
        val centerOccluder = Rect(440, 620, 560, 740)
        val shifted = LiveGeometryGuard.pickSafeVisiblePointInRect(row, 1080, 2400, listOf(centerOccluder), minTopY = 90)
        assertNotNull(shifted)
        assertTrue(row.contains(shifted!!.first, shifted.second))
        assertFalse(centerOccluder.contains(shifted.first, shifted.second))

        // Fully occluded -> returns null
        assertNull(LiveGeometryGuard.pickSafeVisiblePointInRect(row, 1080, 2400, listOf(Rect(0, 0, 1080, 2400)), minTopY = 90))

        // Wholly inside status bar strip -> returns null
        assertNull(LiveGeometryGuard.pickSafeVisiblePointInRect(Rect(20, 10, 200, 70), 1080, 2400, emptyList(), minTopY = 90))
    }

    @Test
    @Config(qualifiers = "w1080dp-h2400dp-mdpi")
    fun `cursor motion math and overlay calibration render cleanly with zero NaN or tip drift`() = runBlocking {
        LiveDeviceControlBridge.fallbackAppContext = ApplicationProvider.getApplicationContext<Application>()
        val minDur = LiveCursorMotionMath.computeGlideDurationMs(100f, 100f, 110f, 110f)
        val maxDur = LiveCursorMotionMath.computeGlideDurationMs(0f, 0f, 1080f, 2400f)
        assertEquals(55L, minDur)
        assertEquals(145L, maxDur)

        val controller = com.adamstudio.workspace.service.LiveCursorOverlayController(
            ApplicationProvider.getApplicationContext<Application>(),
            isAccessibilityServiceContext = false,
        )
        controller.moveToAndAwait(px = 420f, py = 760f, awaitArrival = false, actionLabel = "Ketuk")
        val pos = controller.currentPosition()
        assertNotNull(pos)
        assertEquals(420f, pos!!.first, 0.5f)
        assertEquals(760f, pos.second, 0.5f)
        assertTrue(controller.recentMotionEvents().any { it.kind == "MOVE_TO" && it.toX == 420f && it.toY == 760f })

        val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        controller.renderOverlayToCanvasForTest(canvas, 1080, 2400)
        bmp.recycle()
    }
}
