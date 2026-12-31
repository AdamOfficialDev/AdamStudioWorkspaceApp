package com.adamstudio.workspace

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Rect
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveSubAgentEngine
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveUniversalIntelligenceE2eTest {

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

    private fun registerLaunchableApp(packageName: String, label: String = packageName) {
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

    private fun makeNode(
        index: Int,
        text: String = "",
        desc: String = "",
        hint: String = "",
        viewId: String = "",
        className: String = "android.view.View",
        packageName: String = "com.example.anybrowser",
        rect: Rect = Rect(0, 0, 100, 100),
        clickable: Boolean = false,
        editable: Boolean = false,
        zone: String = "",
        inWebView: Boolean = false,
        isUriInput: Boolean = false,
    ): IndexedScreenNode {
        return IndexedScreenNode(
            index = index,
            text = text,
            desc = desc,
            hint = hint,
            viewId = viewId,
            className = className,
            packageName = packageName,
            windowType = "application",
            rect = rect,
            xNorm = ((rect.centerX() * 1000) / 1080).coerceIn(0, 1000),
            yNorm = ((rect.centerY() * 1000) / 2400).coerceIn(0, 1000),
            observedScreenW = 1080,
            observedScreenH = 2400,
            clickable = clickable,
            longClickable = false,
            editable = editable,
            scrollable = false,
            enabled = true,
            zone = zone,
            inWebView = inWebView,
            isUriInput = isUriInput,
        )
    }

    @Test
    fun `open_app short-circuits cleanly when target app is already foreground`() = runBlocking {
        val targetPkg = "com.example.alreadyopen"
        registerLaunchableApp(targetPkg, "AlphaApp")
        val pollCount = AtomicInteger(0)
        LiveDeviceControlBridge.setService(object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String {
                pollCount.incrementAndGet()
                return targetPkg
            }
        })

        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})
        val res = executor.execute("open_app", JSONObject().put("app_name", "AlphaApp").toString())

        assertTrue("Expected ok=true, got ${res.responseJson}", res.responseJson.optBoolean("ok"))
        assertTrue(res.responseJson.optBoolean("verified"))
        assertTrue(res.responseJson.optBoolean("alreadyOpen"))
        assertEquals("COMPLETED", res.responseJson.optString("taskState"))
        assertEquals(targetPkg, res.responseJson.optString("foregroundPackage"))
        // 1 privacy-check call in orchestrator + 1 beforePkg check inside handleOpenApp (zero launch polls!).
        assertEquals(2, pollCount.get())
    }

    @Test
    fun `open_app succeeds on delayed cold launch beyond old 750ms window`() = runBlocking {
        val targetPkg = "com.example.slowcoldstart"
        registerLaunchableApp(targetPkg, "SlowApp")
        val pollCount = AtomicInteger(0)
        LiveDeviceControlBridge.setService(object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String {
                val n = pollCount.getAndIncrement()
                // 0 = orchestrator privacy check, 1 = beforePkg (launcher), 2..8 = launcher (~700ms+), 9 = targetPkg (~800ms)
                return if (n >= 9) targetPkg else "com.android.launcher"
            }
        })

        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})
        val res = executor.execute("open_app", JSONObject().put("app_name", "SlowApp").toString())

        assertTrue("Expected delayed launch ok=true, got ${res.responseJson}", res.responseJson.optBoolean("ok"))
        assertTrue(res.responseJson.optBoolean("verified"))
        assertEquals("COMPLETED", res.responseJson.optString("taskState"))
        assertEquals(targetPkg, res.responseJson.optString("foregroundPackage"))
        assertEquals(10, pollCount.get())
    }

    @Test
    fun `open_app does not falsely report stuckOnPreviousPkg during splash or trampoline transition`() = runBlocking {
        val targetPkg = "com.example.myapp"
        val splashPkg = "com.example.myapp.splash"
        registerLaunchableApp(targetPkg, "Splashy")
        val pollCount = AtomicInteger(0)
        LiveDeviceControlBridge.setService(object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String {
                val n = pollCount.getAndIncrement()
                return if (n <= 1) "com.android.launcher" else splashPkg
            }
        })

        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})
        val res = executor.execute("open_app", JSONObject().put("app_name", "Splashy").toString())

        assertTrue("Expected ok=true on trampoline transition, got ${res.responseJson}", res.responseJson.optBoolean("ok"))
        assertFalse(res.responseJson.optBoolean("stuckOnPreviousPkg", false))
        assertTrue(res.responseJson.optBoolean("transitionedToForeground"))
        assertEquals(splashPkg, res.responseJson.optString("foregroundPackage"))
        assertEquals("LAUNCH_SENT", res.responseJson.optString("taskState"))
    }

    @Test
    fun `open_app honestly fails when launcher never leaves across all polling attempts`() = runBlocking {
        val targetPkg = "com.example.brokenapp"
        registerLaunchableApp(targetPkg, "BrokenApp")
        LiveDeviceControlBridge.setService(object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.android.launcher"
        })

        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})
        val res = executor.execute("open_app", JSONObject().put("app_name", "BrokenApp").toString())

        assertFalse("Expected ok=false, got ${res.responseJson}", res.responseJson.optBoolean("ok"))
        assertEquals("FAILED", res.responseJson.optString("taskState"))
        assertTrue(res.responseJson.optBoolean("stuckOnPreviousPkg"))
    }

    @Test
    fun `open_url routes through openUrlWithBrowserHandler when browser arg is supplied`() = runBlocking {
        var capturedUrl = ""
        var capturedBrowser = ""
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { LiveDeviceControlBridge.activeService },
                requestImmediateFrame = {},
                settleDelayFn = {},
            ),
            openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            openUrlHandler = { url ->
                LiveActionExecutionResult("default", JSONObject().put("ok", true).put("used", "default").put("url", url))
            },
            openUrlWithBrowserHandler = { url, browser ->
                capturedUrl = url
                capturedBrowser = browser
                LiveActionExecutionResult("targeted", JSONObject().put("ok", true).put("used", "browser").put("browser", browser).put("url", url))
            },
        )

        val step = orchestrator.executeStep(
            "open_url",
            JSONObject().put("url", "pinterest.com").put("browser", "current").toString(),
        )
        assertTrue(step.result.responseJson.optBoolean("ok"))
        assertEquals("browser", step.result.responseJson.optString("used"))
        assertEquals("current", capturedBrowser)
        assertTrue(capturedUrl.contains("pinterest.com"))

        // Also verify real LiveDeviceActionExecutor handler targets current foreground browser when it handles ACTION_VIEW.
        val browserPkg = "com.example.custombrowser"
        val pm = shadowOf(app.packageManager)
        val viewResolve = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = browserPkg
                name = "$browserPkg.BrowserActivity"
                applicationInfo = ApplicationInfo().apply { packageName = browserPkg }
            }
        }
        pm.addResolveInfoForIntent(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://pinterest.com")).setPackage(browserPkg),
            viewResolve,
        )
        registerLaunchableApp(browserPkg, "CustomBrowser")
        LiveDeviceControlBridge.setService(object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = browserPkg
        })
        val executor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})
        val realRes = executor.handleOpenUrlWithBrowser("https://pinterest.com", "current")
        assertTrue("Expected real targeted open_url ok=true, got ${realRes.responseJson}", realRes.responseJson.optBoolean("ok"))
        assertEquals(browserPkg, realRes.responseJson.optString("browserPackage"))
    }

    @Test
    fun `element matcher rejects unrequested incognito and destructive variants across any app`() {
        val normalTab = LiveElementMatcher.scoreCandidate(
            query = "new tab",
            text = "New tab",
            desc = "",
            hint = "",
            viewId = "new_tab_menu_id",
            clickable = true,
            editable = false,
            rect = Rect(400, 120, 980, 220),
            screenW = 1080,
            screenH = 2400,
        )
        val incognitoTab = LiveElementMatcher.scoreCandidate(
            query = "new tab",
            text = "New Incognito tab",
            desc = "",
            hint = "",
            viewId = "new_incognito_tab_menu_id",
            clickable = true,
            editable = false,
            rect = Rect(400, 225, 980, 325),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue("Expected normal 'New tab' ($normalTab) >> 'New Incognito tab' ($incognitoTab)", normalTab > incognitoTab + 40)

        val tabBaru = LiveElementMatcher.scoreCandidate(
            query = "tab baru",
            text = "Tab baru",
            desc = "",
            hint = "",
            viewId = "tab_new",
            clickable = true,
            editable = false,
            rect = Rect(400, 120, 980, 220),
            screenW = 1080,
            screenH = 2400,
        )
        val tabSamaran = LiveElementMatcher.scoreCandidate(
            query = "tab baru",
            text = "Tab samaran baru",
            desc = "",
            hint = "",
            viewId = "tab_private",
            clickable = true,
            editable = false,
            rect = Rect(400, 225, 980, 325),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue("Expected 'Tab baru' ($tabBaru) >> 'Tab samaran baru' ($tabSamaran)", tabBaru > tabSamaran + 40)

        // When user explicitly asks for incognito/samaran, it must NOT be penalized below normal tab.
        val explicitIncognito = LiveElementMatcher.scoreCandidate(
            query = "tab samaran baru",
            text = "Tab samaran baru",
            desc = "",
            hint = "",
            viewId = "tab_private",
            clickable = true,
            editable = false,
            rect = Rect(400, 225, 980, 325),
            screenW = 1080,
            screenH = 2400,
        )
        val normalUnderIncognitoQuery = LiveElementMatcher.scoreCandidate(
            query = "tab samaran baru",
            text = "Tab baru",
            desc = "",
            hint = "",
            viewId = "tab_new",
            clickable = true,
            editable = false,
            rect = Rect(400, 120, 980, 220),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue(
            "Explicit incognito request ($explicitIncognito) should beat normal tab ($normalUnderIncognitoQuery)",
            explicitIncognito > normalUnderIncognitoQuery,
        )

        // Destructive penalty when user didn't request delete.
        val openItem = LiveElementMatcher.scoreCandidate(
            query = "file laporan",
            text = "File laporan",
            desc = "",
            hint = "",
            viewId = "item_open",
            clickable = true,
            editable = false,
            rect = Rect(50, 300, 800, 420),
            screenW = 1080,
            screenH = 2400,
        )
        val deleteItem = LiveElementMatcher.scoreCandidate(
            query = "file laporan",
            text = "Hapus file laporan",
            desc = "",
            hint = "",
            viewId = "item_delete",
            clickable = true,
            editable = false,
            rect = Rect(50, 430, 800, 550),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue("Safe item ($openItem) must beat destructive item ($deleteItem)", openItem > deleteItem + 40)
    }

    @Test
    fun `snapPointToNearbyClickable avoids yanking gap taps in dense popup menus while snapping isolated buttons`() {
        val denseRows = listOf(
            LiveGeometryGuard.ClickableCandidate(Rect(500, 200, 1000, 290), "New tab"),
            LiveGeometryGuard.ClickableCandidate(Rect(500, 296, 1000, 386), "New Incognito tab"),
        )
        // Gap is 6px -> denseNeighborCap = max(4.0, 6*0.45) = 4.0px. Point at y=295 is 5px below row 0, 1px above row 1 -> Wait, row 1 is closer (1px),
        // let's test y=295 vs dense neighbor cap when tapping 10px away from side edge next to packed rows:
        val sideGapSnap = LiveGeometryGuard.snapPointToNearbyClickable(
            px = 490, // 10px left of both tightly packed rows (6px vertical gap)
            py = 240, // closest to row 0 (10px), row 1 further (~57px)
            candidates = denseRows,
            screenW = 1080,
            screenH = 2400,
            maxSnapRadiusPx = 32,
        )
        assertFalse("Tightly packed menu rows must not yank off-row taps", sideGapSnap.snapped)

        val isolated = listOf(
            LiveGeometryGuard.ClickableCandidate(Rect(400, 1000, 680, 1120), "Submit"),
        )
        val isolatedSnap = LiveGeometryGuard.snapPointToNearbyClickable(
            px = 385, // 15px left of isolated button
            py = 1060,
            candidates = isolated,
            screenW = 1080,
            screenH = 2400,
            maxSnapRadiusPx = 32,
        )
        assertTrue("Isolated button within radius should snap cleanly", isolatedSnap.snapped)
        assertEquals(540, isolatedSnap.px)
        assertEquals(1060, isolatedSnap.py)
    }

    @Test
    fun `universal browser search targets in-page search and refuses omnibox hijack across unknown browsers`() = runBlocking {
        val browserNodes = listOf(
            makeNode(
                index = 0,
                text = "id.pinterest.com",
                hint = "Search or type web address",
                viewId = "com.example.anybrowser:id/address_bar",
                className = "android.widget.EditText",
                rect = Rect(120, 90, 920, 210),
                clickable = true,
                editable = true,
                zone = LiveGeometryGuard.ZONE_OMNIBOX,
                isUriInput = true,
            ),
            makeNode(
                index = 1,
                text = "",
                hint = "Search ideas",
                desc = "Search",
                viewId = "search-input",
                className = "android.widget.EditText",
                rect = Rect(40, 300, 1040, 420),
                clickable = true,
                editable = true,
                zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
                inWebView = true,
            ),
        )

        assertTrue(LiveHarnessOrchestrator.isBrowserWebpageScreen(browserNodes))
        assertTrue(LiveHarnessOrchestrator.shouldAvoidBrowserChromeForSearch(browserNodes, scope = "auto", query = "upin ipin"))
        assertFalse(LiveHarnessOrchestrator.shouldAvoidBrowserChromeForSearch(browserNodes, scope = "auto", query = "https://example.com"))
        assertEquals(1, LiveHarnessOrchestrator.selectSearchInputNodeIndex(browserNodes, scope = "auto", query = "upin ipin"))
        assertEquals(1, LiveHarnessOrchestrator.selectSearchInputNodeIndex(browserNodes, scope = "in_page", query = "upin ipin"))
        assertEquals(0, LiveHarnessOrchestrator.selectSearchInputNodeIndex(browserNodes, scope = "browser_url", query = "upin ipin"))

        // If page only has an unrelated non-search editable + a non-editable search trigger, prefer returning null so trigger is tapped.
        val pageWithEmailAndSearchIcon = listOf(
            browserNodes[0],
            makeNode(
                index = 1,
                text = "",
                hint = "Email address",
                viewId = "login_email",
                className = "android.widget.EditText",
                rect = Rect(60, 600, 1020, 720),
                clickable = true,
                editable = true,
                zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
                inWebView = true,
            ),
            makeNode(
                index = 2,
                text = "Search",
                desc = "Search",
                viewId = "header_search_btn",
                className = "android.widget.Button",
                rect = Rect(880, 260, 1000, 360),
                clickable = true,
                editable = false,
                zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
                inWebView = true,
            ),
        )
        assertNull(LiveHarnessOrchestrator.selectSearchInputNodeIndex(pageWithEmailAndSearchIcon, scope = "auto", query = "upin ipin"))
        assertEquals(2, LiveHarnessOrchestrator.findInPageSearchTriggerIndex(pageWithEmailAndSearchIcon))

        // End-to-end: handleSearchInApp refuses blind omnibox fallback when no in-page search exists (both in_page and auto!).
        val omniboxOnlyNodes = listOf(browserNodes[0])
        val fakeSvc = object : LiveDeviceControlService() {
            override fun getSnapshotNodes(): List<IndexedScreenNode> = omniboxOnlyNodes
            override fun getCurrentForegroundPackage(): String = "com.example.anybrowser"
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject().put("ok", true).put("elementCount", 1)
            override suspend fun tapElementByText(query: String, scope: String, userIntent: String): JSONObject = JSONObject().put("ok", false)
            override suspend fun typeTextIntoField(
                text: String,
                clearExisting: Boolean,
                pressEnter: Boolean,
                targetIndex: Int?,
            ): JSONObject {
                throw AssertionError("Must NEVER fall back to typing '$text' into browser omnibox!")
            }
        }
        LiveDeviceControlBridge.setService(fakeSvc)
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { LiveDeviceControlBridge.activeService },
                requestImmediateFrame = {},
                settleDelayFn = {},
            ),
            openAppHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
        )

        val autoRes = orch.executeStep("search_in_app", JSONObject().put("query", "upin ipin").toString()).result.responseJson
        assertFalse("auto search on webpage must NOT hijack omnibox", autoRes.optBoolean("ok"))
        assertTrue(autoRes.optBoolean("avoidedBrowserOmnibox"))

        val inPageRes = orch.executeStep(
            "search_in_app",
            JSONObject().put("query", "upin ipin").put("scope", "in_page").toString(),
        ).result.responseJson
        assertFalse(inPageRes.optBoolean("ok"))
        assertTrue(inPageRes.optBoolean("avoidedBrowserOmnibox"))
    }

    @Test
    fun `universal in-app settings guard blocks system settings jump from any third-party app unless explicit`() = runBlocking {
        val customSettingsPkg = "com.vendor.customsettings"
        val pm = shadowOf(app.packageManager)
        pm.addResolveInfoForIntent(
            Intent(Settings.ACTION_SETTINGS),
            ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = customSettingsPkg
                    name = "$customSettingsPkg.SettingsHome"
                    applicationInfo = ApplicationInfo().apply { packageName = customSettingsPkg }
                }
            },
        )
        assertTrue(LiveHarnessOrchestrator.querySystemSettingsPackages(app).contains(customSettingsPkg))

        LiveDeviceControlBridge.setService(object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.example.randomnotes"
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject().put("ok", true).put("elementCount", 0)
        })
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { LiveDeviceControlBridge.activeService },
                requestImmediateFrame = {},
                settleDelayFn = {},
            ),
            openAppHandler = { LiveActionExecutionResult("opened", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("ok", JSONObject().put("ok", true)) },
        )

        val blockedApp = orch.executeStep("open_app", JSONObject().put("app_name", "Setelan").toString()).result.responseJson
        assertFalse(blockedApp.optBoolean("ok"))
        assertTrue(blockedApp.optBoolean("blockedByContext"))

        val blockedSettings = orch.executeStep("open_settings", JSONObject().put("page", "main").toString()).result.responseJson
        assertFalse(blockedSettings.optBoolean("ok"))
        assertTrue(blockedSettings.optBoolean("blockedByContext"))

        // Explicit system settings request bypasses guard.
        val allowedExplicit = orch.executeStep(
            "open_app",
            JSONObject().put("app_name", "Setelan").put("is_system_explicit", true).toString(),
        ).result.responseJson
        assertTrue(allowedExplicit.optBoolean("ok"))
    }

    @Test
    fun `universal VERTICAL_PAGER detection uses viewport structure and zero end-hold flick profile`() {
        val fullViewport = Rect(0, 0, 1080, 2260)
        val detectedByStructure = LiveGeometryGuard.isVerticalPagerContainer(
            className = "androidx.recyclerview.widget.RecyclerView",
            viewId = "com.example.randomvideo:id/feed_list",
            rect = fullViewport,
            screenW = 1080,
            screenH = 2400,
            scrollAxis = LiveGeometryGuard.SCROLL_AXIS_VERTICAL,
            hasDominantChild = true,
            collectionRowCount = -1,
        )
        assertTrue("Any full-screen vertical scroller with a single dominant child must be VERTICAL_PAGER", detectedByStructure)

        val regularList = LiveGeometryGuard.isVerticalPagerContainer(
            className = "androidx.recyclerview.widget.RecyclerView",
            viewId = "com.example.randomnotes:id/notes_list",
            rect = fullViewport,
            screenW = 1080,
            screenH = 2400,
            scrollAxis = LiveGeometryGuard.SCROLL_AXIS_VERTICAL,
            hasDominantChild = false,
            collectionRowCount = 12,
        )
        assertFalse("Multi-row scrolling list must NOT be misclassified as VERTICAL_PAGER", regularList)

        val profile = LiveGeometryGuard.computeAdaptiveScrollProfile(
            amount = "medium",
            containerKind = LiveGeometryGuard.ScrollContainerKind.VERTICAL_PAGER,
            escalationLevel = 0,
        )
        assertEquals(LiveGeometryGuard.ScrollContainerKind.VERTICAL_PAGER, profile.containerKind)
        assertEquals(0L, profile.timing.endHoldMs)
        assertTrue(profile.useSingleStroke)
        assertTrue("VERTICAL_PAGER travelFraction must be strong enough to advance item (${profile.travelFraction})", profile.travelFraction >= 0.56f)
    }

    @Test
    fun `computeScreenFingerprint ignores playing video bytes when accessibility elements exist`() {
        val dump = JSONObject()
            .put("elementCount", 2)
            .put(
                "elements",
                JSONArray()
                    .put(JSONObject().put("text", "Like 12K").put("desc", "").put("px", 980).put("py", 1200))
                    .put(JSONObject().put("text", "@creator").put("desc", "").put("px", 200).put("py", 2000)),
            )
        val digest = JSONObject().put("digestText", "Like 12K | @creator")
        val frameA = ByteArray(1024) { (it % 127).toByte() }
        val frameB = ByteArray(1024) { ((it * 7 + 13) % 127).toByte() }

        val fpA = LiveSubAgentEngine.computeScreenFingerprint("com.example.video", dump, digest, frameA)
        val fpB = LiveSubAgentEngine.computeScreenFingerprint("com.example.video", dump, digest, frameB)
        assertEquals("Playing video bytes must NOT mask identical accessibility tree", fpA, fpB)

        // When accessibility returns zero elements, frame hash MUST still differentiate screens.
        val emptyDump = JSONObject().put("elementCount", 0).put("elements", JSONArray())
        val emptyDigest = JSONObject().put("digestText", "")
        val fpEmptyA = LiveSubAgentEngine.computeScreenFingerprint("com.example.game", emptyDump, emptyDigest, frameA)
        val fpEmptyB = LiveSubAgentEngine.computeScreenFingerprint("com.example.game", emptyDump, emptyDigest, frameB)
        assertNotEquals("Frame hash must remain active for zero-element canvas screens", fpEmptyA, fpEmptyB)
    }

    @Test
    fun `tool registry preserves 53 canonical tools and exposes browser and scope params across protocols`() {
        assertEquals(53, LiveToolRegistry.DESCRIPTORS.size)

        val liveTools = GeminiLiveProtocol.buildDeviceControlToolsJson().toString()
        assertTrue(liveTools.contains("\"search_in_app\""))
        assertTrue(liveTools.contains("\"scope\""))
        assertTrue(liveTools.contains("\"open_url\""))
        assertTrue(liveTools.contains("\"browser\""))

        val interactionsTools = GeminiLiveInteractionsProtocol.buildToolsJsonArray().toString()
        assertTrue(interactionsTools.contains("\"search_in_app\""))
        assertTrue(interactionsTools.contains("\"scope\""))
        assertTrue(interactionsTools.contains("\"open_url\""))
        assertTrue(interactionsTools.contains("\"browser\""))

        assertNotNull(LiveToolRegistry.resolve("search_in_app")?.params?.firstOrNull { it.name == "scope" })
        assertNotNull(LiveToolRegistry.resolve("open_url")?.params?.firstOrNull { it.name == "browser" })
    }

    @Test
    fun `prompt catalog keeps universal intent rules and truthful open_app guidance`() {
        val def = LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION
        assertTrue(def.contains("KONTEKS APLIKASI AKTIF"))
        assertTrue(def.contains("is_system_explicit"))

        val sys = LivePromptCatalog.buildSystemInstruction(LivePersonaStyle.JARVIS_ADAM, "")
        assertTrue(sys.contains("is_system_explicit"))
        assertTrue(sys.contains("alreadyOpen"))
        assertTrue(sys.contains("scope='in_page'") || sys.contains("in_page"))
        assertTrue(sys.contains("Incognito") || sys.contains("Samaran"))
        assertFalse(sys.contains("Skyvern"))
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `real LiveDeviceControlService classifies DFS-before-omnibox toolbar controls as browser_chrome and extracts activePageHost`() {
        val controller = org.robolectric.Robolectric.buildService(LiveDeviceControlService::class.java).create()
        val service = controller.get()
        val shadowSvc = shadowOf(service)
        try {
            val root = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.randombrowser"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 0, 1080, 2400))
            }
            // Deliberately add toolbar button BEFORE url_bar in DFS order!
            val topBtnBeforeOmnibox = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.randombrowser"
                className = "android.widget.ImageButton"
                contentDescription = "Options"
                viewIdResourceName = "com.example.randombrowser:id/top_extra_btn"
                isClickable = true
                isEnabled = true
                isVisibleToUser = true
                setBoundsInScreen(Rect(920, 80, 1050, 200))
            }
            val urlBar = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.randombrowser"
                className = "android.widget.EditText"
                text = "https://id.pinterest.com/home"
                hintText = "Search or type web address"
                viewIdResourceName = "com.example.randombrowser:id/address_bar"
                isClickable = true
                isEditable = true
                isEnabled = true
                isVisibleToUser = true
                setBoundsInScreen(Rect(100, 80, 880, 200))
            }
            val webView = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.randombrowser"
                className = "android.webkit.WebView"
                isVisibleToUser = true
                setBoundsInScreen(Rect(0, 220, 1080, 2360))
            }
            val webSearch = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.randombrowser"
                className = "android.widget.EditText"
                hintText = "Search ideas"
                contentDescription = "Search"
                viewIdResourceName = "web-search-box"
                isClickable = true
                isEditable = true
                isEnabled = true
                isVisibleToUser = true
                setBoundsInScreen(Rect(40, 260, 1040, 380))
            }
            shadowOf(webView).addChild(webSearch)
            shadowOf(root).addChild(topBtnBeforeOmnibox)
            shadowOf(root).addChild(urlBar)
            shadowOf(root).addChild(webView)
            shadowSvc.setRootInActiveWindow(root)

            val (dump, digest) = service.dumpScreenElementsAndDigest(maxElements = 40, maxDigestItems = 20)
            assertTrue("Expected dump ok=true, got $dump", dump.optBoolean("ok"))
            assertTrue("Expected digest ok=true, got $digest", digest.optBoolean("ok"))
            assertTrue("Expected isBrowser=true, got $dump", dump.optBoolean("isBrowser"))
            assertTrue("Expected hasWebContent=true, got $dump", dump.optBoolean("hasWebContent"))
            assertEquals("id.pinterest.com", dump.optString("activePageHost"))

            val nodes = service.getSnapshotNodes()
            val topBtnNode = nodes.firstOrNull { it.desc == "Options" }
            val omniboxNode = nodes.firstOrNull { it.viewId == "address_bar" }
            val webSearchNode = nodes.firstOrNull { it.viewId == "web-search-box" }
            assertNotNull(topBtnNode)
            assertNotNull(omniboxNode)
            assertNotNull(webSearchNode)
            assertEquals(LiveGeometryGuard.ZONE_BROWSER_CHROME, topBtnNode!!.zone)
            assertEquals(LiveGeometryGuard.ZONE_OMNIBOX, omniboxNode!!.zone)
            assertEquals(LiveGeometryGuard.ZONE_WEBVIEW_CONTENT, webSearchNode!!.zone)
            assertTrue(webSearchNode.inWebView)
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `real LiveDeviceControlService tapElementByText prefers in-page WebView search over browser omnibox`() = runBlocking {
        val dispatchedPoints = mutableListOf<Pair<Float, Float>>()
        val root = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
            packageName = "com.example.anybrowser"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 1080, 2400))
        }
        val urlBar = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
            packageName = "com.example.anybrowser"
            className = "android.widget.EditText"
            text = "id.pinterest.com"
            hintText = "Search or type web address"
            contentDescription = "Search"
            viewIdResourceName = "com.example.anybrowser:id/url_bar"
            isClickable = true
            isEditable = true
            isEnabled = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(100, 80, 920, 200))
        }
        val webView = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
            packageName = "com.example.anybrowser"
            className = "android.webkit.WebView"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 220, 1080, 2360))
        }
        val pageSearch = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
            packageName = "com.example.anybrowser"
            className = "android.widget.Button"
            text = "Search"
            contentDescription = "Search"
            viewIdResourceName = "page_search_btn"
            isClickable = true
            isEnabled = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(60, 280, 980, 400))
        }
        shadowOf(webView).addChild(pageSearch)
        shadowOf(root).addChild(urlBar)
        shadowOf(root).addChild(webView)

        val service = object : LiveDeviceControlService() {
            override fun collectCandidateRoots(): List<Pair<android.view.accessibility.AccessibilityNodeInfo, String>> =
                listOf(root to "app")
            override fun resolveActiveDisplayMetrics() =
                com.adamstudio.workspace.service.LiveDisplayGeometry.RealDisplayMetrics(1080, 2400, 480)
            override suspend fun dispatchGestureAsync(gesture: android.accessibilityservice.GestureDescription): Boolean {
                val p = gesture.getStroke(0).path
                val bounds = android.graphics.RectF()
                @Suppress("DEPRECATION")
                p.computeBounds(bounds, true)
                dispatchedPoints.add(bounds.centerX() to bounds.centerY())
                return true
            }
        }

        val res = service.tapElementByText("cari")
        assertTrue("Expected tap ok=true, got $res", res.optBoolean("ok"))
        val urlActions = shadowOf(urlBar).performedActions
        val pageActions = shadowOf(pageSearch).performedActions
        assertTrue("Omnibox must NOT be clicked when searching inside webpage, got $urlActions", urlActions.isEmpty())
        assertEquals("webview_gesture_tap_exact", res.optString("method"))
        assertTrue("WebView search must skip unreliable ACTION_CLICK", pageActions.isEmpty())
        assertEquals(1, dispatchedPoints.size)
        val tapX = res.optInt("px", -1)
        val tapY = res.optInt("py", -1)
        assertTrue("Tap ($tapX,$tapY) must land inside in-page WebView Search button (60..980, 280..400)", tapX in 60..980 && tapY in 280..400)
    }

    @Test
    fun `findBestRecoveryNodeIndex avoids browser omnibox when recovering in-page WebView element`() {
        val nodes = listOf(
            makeNode(
                index = 0,
                text = "Search",
                hint = "Search or type web address",
                viewId = "url_bar",
                rect = Rect(100, 80, 920, 200),
                clickable = true,
                editable = true,
                zone = LiveGeometryGuard.ZONE_OMNIBOX,
                isUriInput = true,
            ),
            makeNode(
                index = 1,
                text = "Search ideas",
                desc = "Search",
                viewId = "page_search",
                rect = Rect(60, 300, 980, 420),
                clickable = true,
                editable = false,
                zone = LiveGeometryGuard.ZONE_WEBVIEW_CONTENT,
                inWebView = true,
            ),
        )
        val recovered = LiveElementMatcher.findBestRecoveryNodeIndex(
            targetQuery = "search",
            nodes = nodes,
            avoidBrowserChrome = true,
        )
        assertEquals(1, recovered)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `real LiveDeviceControlService detects arbitrary full-screen vertical pager as VERTICAL_PAGER with zero end-hold flick`() {
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
        kotlinx.coroutines.test.runTest(dispatcher) {
            val controller = org.robolectric.Robolectric.buildService(LiveDeviceControlService::class.java).create()
            val service = controller.get()
            val shadowSvc = shadowOf(service)
            val mainLooperShadow = shadowOf(android.os.Looper.getMainLooper())
            try {
                val root = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                    packageName = "com.example.unknownvideoapp"
                    className = "android.widget.FrameLayout"
                    isVisibleToUser = true
                    setBoundsInScreen(Rect(0, 0, 1080, 2400))
                }
                val pager = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                    packageName = "com.example.unknownvideoapp"
                    className = "androidx.recyclerview.widget.RecyclerView"
                    viewIdResourceName = "com.example.unknownvideoapp:id/video_feed"
                    isScrollable = true
                    isVisibleToUser = true
                    addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
                    addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
                    setBoundsInScreen(Rect(0, 0, 1080, 2280))
                }
                val singlePageChild = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                    packageName = "com.example.unknownvideoapp"
                    className = "android.widget.FrameLayout"
                    isVisibleToUser = true
                    setBoundsInScreen(Rect(0, 0, 1080, 2280))
                }
                shadowOf(pager).addChild(singlePageChild)
                shadowOf(root).addChild(pager)
                shadowSvc.setRootInActiveWindow(root)

                val initial = shadowSvc.gesturesDispatched.size
                val deferred = kotlinx.coroutines.CompletableDeferred<JSONObject>()
                val job = launch {
                    deferred.complete(service.swipeDirectionAdaptive("down", "medium", escalationLevel = 0))
                }
                testScheduler.runCurrent()
                mainLooperShadow.idle()
                testScheduler.runCurrent()
                var guard = 0
                while (!job.isCompleted && guard < 8) {
                    if (shadowSvc.gesturesDispatched.size > initial) {
                        val last = shadowSvc.gesturesDispatched.last()
                        last.callback().onCompleted(last.description())
                    }
                    mainLooperShadow.idle()
                    testScheduler.advanceTimeBy(150L)
                    testScheduler.runCurrent()
                    guard += 1
                }
                assertTrue("Swipe coroutine must finish promptly (dispatched=${shadowSvc.gesturesDispatched.size - initial})", job.isCompleted)
                val res = deferred.await()
                assertTrue("Expected swipe ok=true, got $res", res.optBoolean("ok"))
                assertEquals("vertical_pager", res.optString("containerKind"))
                assertEquals("adaptive_momentum_scroll", res.optString("method"))
                assertEquals("Single-stroke flick should emit exactly 1 gesture dispatch", 1, shadowSvc.gesturesDispatched.size - initial)
            } finally {
                controller.destroy()
            }
        }
    }
}
