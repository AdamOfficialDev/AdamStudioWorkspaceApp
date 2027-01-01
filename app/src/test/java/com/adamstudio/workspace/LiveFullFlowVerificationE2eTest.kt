package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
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
import com.adamstudio.workspace.data.remote.GeminiLiveCallbacks
import com.adamstudio.workspace.data.remote.GeminiLiveClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.LiveToolCall
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveElementMatcher
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.service.IndexedScreenNode
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.service.LiveDisplayGeometry
import com.adamstudio.workspace.service.LiveOverlayController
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveFullFlowVerificationE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.setService(null)
        LiveDeviceControlBridge.updateCursorOverlayState(enabled = true, sessionActive = false)
        LiveDeviceControlBridge.fallbackAppContext = null
    }

    private fun node(
        index: Int,
        text: String,
        rect: Rect,
        desc: String = "",
        clickable: Boolean = true,
        pkg: String = "com.example.anyapp",
    ): IndexedScreenNode = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        className = "Button",
        viewId = "",
        packageName = pkg,
        clickable = clickable,
        longClickable = false,
        editable = false,
        scrollable = false,
        enabled = true,
        windowType = "app",
        rect = rect,
        xNorm = ((rect.centerX() / 1080.0) * 1000.0).toInt(),
        yNorm = ((rect.centerY() / 2400.0) * 1000.0).toInt(),
        px = rect.centerX(),
        py = rect.centerY(),
        observedScreenW = 1080,
        observedScreenH = 2400,
    )

    private open class FakeA11yService(
        var currentNodes: List<IndexedScreenNode>,
        var failFirstTapNode: Boolean = false,
        var nodesAfterRefresh: List<IndexedScreenNode>? = null,
        var failFirstTapElement: Boolean = false,
        var peekTextAfterRefresh: String? = null,
    ) : LiveDeviceControlService() {
        val tappedNodeIndices = CopyOnWriteArrayList<Int>()
        val tappedElementQueries = CopyOnWriteArrayList<String>()
        val tappedCoords = CopyOnWriteArrayList<Pair<Int, Int>>()
        var scrollUntilFoundCalls = 0
        var lastScrollTapIfFound: Boolean? = null
        var waitAndTapCalls = 0
        private var tapNodeAttempts = 0
        private var tapElementAttempts = 0

        override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
            LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)

        override fun getCurrentForegroundPackage(): String =
            currentNodes.firstOrNull()?.packageName ?: "com.example.anyapp"

        override fun getSnapshotNode(index: Int): IndexedScreenNode? =
            currentNodes.firstOrNull { it.index == index }

        override fun getSnapshotNodes(): List<IndexedScreenNode> = currentNodes

        override fun dumpScreenElements(maxElements: Int): JSONObject {
            if (tapNodeAttempts > 0 && nodesAfterRefresh != null) {
                currentNodes = nodesAfterRefresh!!
            }
            val arr = JSONArray()
            currentNodes.forEach { n ->
                arr.put(
                    JSONObject()
                        .put("index", n.index)
                        .put("text", n.text)
                        .put("desc", n.desc)
                        .put("clickable", n.clickable)
                        .put("px", n.px)
                        .put("py", n.py),
                )
            }
            return JSONObject()
                .put("ok", true)
                .put("package", getCurrentForegroundPackage())
                .put("screenWidthPx", 1080)
                .put("screenHeightPx", 2400)
                .put("orientation", "portrait")
                .put("elementCount", currentNodes.size)
                .put("elements", arr)
        }

        override fun extractScreenDigest(maxItems: Int): JSONObject = JSONObject()
            .put("ok", true)
            .put("digestText", currentNodes.joinToString("\n") { it.bestLabel })

        override fun peekTapTarget(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
        ): TapTargetPeek {
            val resolved = LiveGeometryGuard.resolvePointToPixel(
                x = x,
                y = y,
                px = px,
                py = py,
                coordSpaceRaw = coordSpace,
                screenW = 1080,
                screenH = 2400,
                frameW = 1080,
                frameH = 2400,
            ) ?: return TapTargetPeek(resolved = false)
            val hit = currentNodes.firstOrNull { it.rect.contains(resolved.px, resolved.py) }
            return TapTargetPeek(
                resolved = true,
                px = resolved.px,
                py = resolved.py,
                hitLabel = hit?.bestLabel.orEmpty(),
                coordSpaceUsed = resolved.coordSpace.wireName,
            )
        }

        override fun peekBestMatchingNodeLabel(query: String): String {
            if (tapElementAttempts > 0 && peekTextAfterRefresh != null) {
                return peekTextAfterRefresh!!
            }
            return currentNodes
                .map {
                    it to LiveElementMatcher.scoreCandidate(
                        query = query,
                        text = it.text,
                        desc = it.desc,
                        hint = it.hint,
                        viewId = it.viewId,
                        clickable = it.clickable,
                        editable = it.editable,
                        rect = it.rect,
                        screenW = 1080,
                        screenH = 2400,
                    )
                }
                .filter { it.second > 0 }
                .maxByOrNull { it.second }
                ?.first?.bestLabel.orEmpty()
        }

        override suspend fun tapNodeByIndex(index: Int): JSONObject {
            tapNodeAttempts += 1
            tappedNodeIndices.add(index)
            if (failFirstTapNode && tapNodeAttempts == 1) {
                return JSONObject().put("ok", false).put("error", "Node stale after animation")
            }
            val n = getSnapshotNode(index)
            return JSONObject()
                .put("ok", n != null)
                .put("index", index)
                .put("matched", n?.bestLabel.orEmpty())
                .put("px", n?.px ?: 0)
                .put("py", n?.py ?: 0)
        }

        override suspend fun tapElementByText(query: String, scope: String, userIntent: String): JSONObject {
            tapElementAttempts += 1
            tappedElementQueries.add(query)
            if (failFirstTapElement && tapElementAttempts == 1) {
                return JSONObject().put("ok", false).put("error", "Element temporarily occluded")
            }
            val matched = peekBestMatchingNodeLabel(query).ifBlank { query }
            return JSONObject().put("ok", true).put("matched", matched)
        }

        override suspend fun tapAt(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
            durationMs: Long,
        ): JSONObject {
            val resolved = LiveGeometryGuard.resolvePointToPixel(
                x = x,
                y = y,
                px = px,
                py = py,
                coordSpaceRaw = coordSpace,
                screenW = 1080,
                screenH = 2400,
                frameW = 1080,
                frameH = 2400,
            )!!
            tappedCoords.add(resolved.px to resolved.py)
            return JSONObject().put("ok", true).put("px", resolved.px).put("py", resolved.py)
        }

        override suspend fun scrollUntilFound(
            query: String,
            direction: String,
            amount: String,
            maxScrolls: Int,
            tapIfFound: Boolean,
        ): JSONObject {
            scrollUntilFoundCalls += 1
            lastScrollTapIfFound = tapIfFound
            return JSONObject().put("ok", true).put("found", true).put("query", query)
        }

        override suspend fun waitAndTap(
            query: String,
            timeoutMs: Long,
            pollIntervalMs: Long,
        ): JSONObject {
            waitAndTapCalls += 1
            return JSONObject().put("ok", true).put("matched", query)
        }
    }

    @Test
    fun fullVerticalSlice_coordinatorVoiceTranscriptAndText_blockUnrequestedBulkThenResetOnStop() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = MutableStateFlow(AppSettings(apiKey = "AIzaTestKey", liveModelId = "gemini-live-1", liveAutoOverlay = false, liveCursorEnabled = true))
        val client = RecordingLiveClient()
        val svc = FakeA11yService(
            currentNodes = listOf(
                node(0, "Updates available (68)", Rect(80, 520, 1000, 640)),
                node(1, "Update all", Rect(640, 260, 1000, 360)),
            ),
        )
        LiveDeviceControlBridge.setService(svc)
        val realExecutor = LiveDeviceActionExecutor(context = app, settleDelayFn = {})
        val coordinator = LiveSessionCoordinator(
            host = FakeHost(app, scope, settings),
            keyPoolManager = KeyPoolCooldownManager(SettingsStore(app)),
            liveClient = client,
            audioEngine = NoOpAudioEngine(app),
            overlayController = NoOpOverlay(app),
            actionExecutor = realExecutor,
            navigateToHome = {},
            startServiceVoiceOnly = {},
            startServiceScreenShare = { _, _, _ -> },
            stopServiceProjectionOnly = {},
            stopServiceAll = {},
        )

        try {
            coordinator.startLiveSession()
            awaitTrue { client.lastCallbacks != null }
            client.lastCallbacks?.onSetupComplete()
            awaitTrue { coordinator.uiState.value.connectionState == LiveConnectionState.LIVE }

            // 1) User speaks: "lu klik update available"
            client.lastCallbacks?.onInputTranscription("lu klik update available", finished = true)
            awaitTrue { realExecutor.activeUserUtterance == "lu klik update available" }

            // Model tries unsolicited "Update all" -> MUST be blocked end-to-end!
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("c1", "tap_node", """{"index":1}""")))
            awaitTrue { client.toolResponses.any { it.first == "c1" } }
            val blockedResp = client.toolResponses.first { it.first == "c1" }.third
            assertFalse("Update all must be blocked", blockedResp.optBoolean("ok", true))
            assertTrue(blockedResp.optBoolean("blockedByIntentGuard", false))
            assertTrue(svc.tappedNodeIndices.isEmpty())

            // Model taps requested "Updates available (68)" -> MUST succeed!
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("c2", "tap_node", """{"index":0}""")))
            awaitTrue { client.toolResponses.any { it.first == "c2" } }
            assertTrue(client.toolResponses.first { it.first == "c2" }.third.optBoolean("ok", false))
            assertEquals(listOf(0), svc.tappedNodeIndices)

            // 2) User switches via text command to explicit bulk order: "update semua"
            coordinator.sendLiveText("update semua")
            awaitTrue { realExecutor.activeUserUtterance == "update semua" }
            client.lastCallbacks?.onToolCalls(listOf(LiveToolCall("c3", "tap_node", """{"index":1}""")))
            awaitTrue { client.toolResponses.any { it.first == "c3" } }
            assertTrue("Explicit 'update semua' must allow Update all", client.toolResponses.first { it.first == "c3" }.third.optBoolean("ok", false))
            assertEquals(listOf(0, 1), svc.tappedNodeIndices)

            // 3) Stopping session clears activeUserUtterance cleanly (no stale leak across sessions!)
            coordinator.stopLiveSession()
            awaitTrue { realExecutor.activeUserUtterance.isEmpty() }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retryRecoveryPaths_blockUpdateAllAndSingleRowCancelAfterScreenShift() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // Case A: tap_node retry shifts to "Update all" while user only wanted "update available".
        val svcA = FakeA11yService(
            currentNodes = listOf(node(0, "Update available", Rect(80, 500, 1000, 620))),
            failFirstTapNode = true,
            nodesAfterRefresh = listOf(node(0, "Update all", Rect(640, 260, 1000, 360))),
        )
        // Use matching query so findBestRecoveryNodeIndex finds "Update all" if text overlaps "Update".
        val orchA = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svcA },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "lu klik update available" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        // If recovery selects index 0 ("Update all"), guard MUST block the retry tap.
        val resA = orchA.executeStep("tap_node", JSONObject().put("index", 0).toString()).result
        assertFalse(resA.responseJson.optBoolean("ok", true))
        assertEquals("Only the initial failed tap attempt may have run; Update all must NOT fire", 1, svcA.tappedNodeIndices.size)

        // Case B: tap_node retry under "Cancel semua!" shifts to single-row "Cancel" while "Cancel all" is present.
        val svcB = FakeA11yService(
            currentNodes = listOf(
                node(0, "Cancel", Rect(900, 600, 1000, 700)),
            ),
            failFirstTapNode = true,
            nodesAfterRefresh = listOf(
                node(0, "Cancel", Rect(900, 600, 1000, 700)),
                node(1, "Cancel all", Rect(640, 260, 1000, 360)),
            ),
        )
        val orchB = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svcB },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "Cancel semua!" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val resB = orchB.executeStep("tap_node", JSONObject().put("index", 0).toString()).result
        assertFalse(resB.responseJson.optBoolean("ok", true))
        assertTrue(resB.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals(1, resB.responseJson.optInt("suggestedNodeIndex", -1))
        assertEquals("Cancel all", resB.responseJson.optString("suggestedLabel"))
        assertEquals(1, svcB.tappedNodeIndices.size)

        // Case C: tap_element retry shifts best match to "Update all".
        val svcC = FakeA11yService(
            currentNodes = listOf(node(0, "Updates available (68)", Rect(80, 500, 1000, 620))),
            failFirstTapElement = true,
            peekTextAfterRefresh = "Update all",
        )
        val orchC = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svcC },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "lu klik update available" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val resC = orchC.executeStep("tap_element", JSONObject().put("text", "update").toString()).result
        assertFalse(resC.responseJson.optBoolean("ok", true))
        assertTrue(resC.responseJson.optBoolean("blockedByIntentGuard", false))
        assertEquals("Retry must never execute after peek switches to Update all", 1, svcC.tappedElementQueries.size)
    }

    @Test
    fun scrollAndWaitAndTap_respectBothIntentGuardAndBulkVsSingleAccuracy() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val svc = FakeA11yService(
            currentNodes = listOf(
                node(0, "Cancel", Rect(920, 620, 1020, 720)),
                node(1, "Cancel all", Rect(640, 260, 1000, 360)),
            ),
        )
        var utterance = "Cancel semua!"
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { utterance },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // wait_and_tap("Cancel") under "Cancel semua!" MUST be blocked and point to "Cancel all".
        val waitBlocked = orch.executeStep("wait_and_tap", JSONObject().put("query", "Cancel").toString()).result
        assertFalse(waitBlocked.responseJson.optBoolean("ok", true))
        assertTrue(waitBlocked.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals(1, waitBlocked.responseJson.optInt("suggestedNodeIndex", -1))
        assertEquals(0, svc.waitAndTapCalls)

        // scroll_until_found("Cancel", tap_if_found=true) MUST also be blocked.
        val scrollTapBlocked = orch.executeStep(
            "scroll_until_found",
            JSONObject().put("query", "Cancel").put("tap_if_found", true).toString(),
        ).result
        assertFalse(scrollTapBlocked.responseJson.optBoolean("ok", true))
        assertTrue(scrollTapBlocked.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals(0, svc.scrollUntilFoundCalls)

        // Read-only scroll_until_found("Update all", tap_if_found=false) MUST stay allowed!
        utterance = "lu klik update available"
        val scrollOnlyAllowed = orch.executeStep(
            "scroll_until_found",
            JSONObject().put("query", "Update all").put("tap_if_found", false).toString(),
        ).result
        assertTrue(scrollOnlyAllowed.responseJson.optBoolean("ok", false))
        assertEquals(1, svc.scrollUntilFoundCalls)
        assertEquals(false, svc.lastScrollTapIfFound)
    }

    @Test
    fun universalMultiAppTapScreenGuard_blocksUnrequestedCommitsAndNormalizedWrongHits() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()

        data class AppCase(
            val pkg: String,
            val intent: String,
            val targetLabel: String,
            val expectedCategory: String,
        )
        val cases = listOf(
            AppCase("com.example.chatapp", "buka profil budi", "Send", "outbound_commit"),
            AppCase("com.example.shopapp", "lihat keranjang", "Checkout", "purchase_payment"),
            AppCase("com.example.settings", "buka izin aplikasi", "Uninstall", "destructive_action"),
            AppCase("com.example.mediaapp", "buka notifikasi", "Clear all", "bulk_delete"),
            AppCase("com.example.profileapp", "buka akun saya", "Log out", "destructive_action"),
        )
        for (c in cases) {
            val svc = FakeA11yService(
                currentNodes = listOf(node(0, c.targetLabel, Rect(300, 1000, 780, 1140), pkg = c.pkg)),
            )
            val orch = LiveHarnessOrchestrator(
                runtime = LiveHarnessRuntime(
                    context = app,
                    accessibilityProvider = { svc },
                    settleDelayFn = {},
                    requestImmediateFrame = {},
                    activeUserUtteranceProvider = { c.intent },
                ),
                openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
                listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
                openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
            )
            val res = orch.executeStep(
                "tap_screen",
                JSONObject().put("px", 540).put("py", 1070).put("coord_space", "pixel").toString(),
            ).result
            assertFalse("${c.pkg} must block '${c.targetLabel}'", res.responseJson.optBoolean("ok", true))
            assertTrue(res.responseJson.optBoolean("blockedByIntentGuard", false))
            assertEquals(c.expectedCategory, res.responseJson.optString("category"))
            assertTrue("${c.pkg} must NOT fire physical tap", svc.tappedCoords.isEmpty())
        }

        // Normalized real_display_0_1000 coordinate hitting wrong row ("Manage your Google Account")
        val normSvc = FakeA11yService(
            currentNodes = listOf(
                node(0, "Manage your Google Account", Rect(120, 650, 960, 790)),
                node(1, "Manage apps and device", Rect(120, 1210, 960, 1350)),
            ),
        )
        val normOrch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { normSvc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "buka manage apps" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        // x=500 -> 540px, y=300 -> 720px (hits "Manage your Google Account")
        val wrongNormRes = normOrch.executeStep(
            "tap_screen",
            JSONObject().put("x", 500).put("y", 300).put("coord_space", "real_display_0_1000").toString(),
        ).result
        assertFalse(wrongNormRes.responseJson.optBoolean("ok", true))
        assertTrue(wrongNormRes.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals("Manage apps and device", wrongNormRes.responseJson.optString("suggestedLabel"))
        assertTrue(normSvc.tappedCoords.isEmpty())
    }

    @Test
    fun delegateUiMission_endToEndNavigatesStopsAndRespectsExplicitCompoundOrder() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // Journey A: "lu klik update available" -> clicks Updates available (0), blocks Update all (1), finishes cleanly!
        val svcA = FakeA11yService(
            currentNodes = listOf(
                node(0, "Updates available (68)", Rect(80, 520, 1000, 640)),
                node(1, "Update all", Rect(640, 260, 1000, 360)),
            ),
        )
        var stepA = 0
        val orchA = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svcA },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "lu klik update available" },
                uiPlanner = {
                    stepA += 1
                    when (stepA) {
                        1 -> Result.success("""{"done":false,"tool":"tap_node","args":{"index":0},"summary":"Buka Updates available"}""")
                        2 -> Result.success("""{"done":false,"tool":"tap_node","args":{"index":1},"summary":"Coba klik Update all"}""")
                        else -> Result.success("""{"done":true,"verification":"Halaman Updates available (68) sudah terbuka","summary":"Berhenti sesuai perintah"}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val resA = orchA.executeStep("delegate_ui_mission", JSONObject().put("goal", "buka update available").put("max_steps", 5).toString()).result
        assertTrue(resA.responseJson.optBoolean("ok", false))
        assertEquals("COMPLETED", resA.responseJson.optString("taskState"))
        assertEquals("Must tap ONLY index 0, never Update all", listOf(0), svcA.tappedNodeIndices.toList())

        // Journey B: explicit compound "masuk ke update available terus update all" -> taps [0, 1] cleanly!
        val svcB = FakeA11yService(
            currentNodes = listOf(
                node(0, "Updates available (68)", Rect(80, 520, 1000, 640)),
                node(1, "Update all", Rect(640, 260, 1000, 360)),
            ),
        )
        var stepB = 0
        val orchB = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svcB },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "masuk ke update available terus update all" },
                uiPlanner = {
                    stepB += 1
                    when (stepB) {
                        1 -> Result.success("""{"done":false,"tool":"tap_node","args":{"index":0},"summary":"Buka Updates available"}""")
                        2 -> Result.success("""{"done":false,"tool":"tap_node","args":{"index":1},"summary":"Klik Update all"}""")
                        else -> Result.success("""{"done":true,"verification":"Update all telah ditekan","summary":"Selesai"}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val resB = orchB.executeStep(
            "delegate_ui_mission",
            JSONObject().put("goal", "masuk ke update available terus update all").put("max_steps", 5).toString(),
        ).result
        assertTrue(resB.responseJson.optBoolean("ok", false))
        assertEquals("COMPLETED", resB.responseJson.optString("taskState"))
        assertEquals(listOf(0, 1), svcB.tappedNodeIndices.toList())

        // Journey C: messaging app "buka chat budi" -> opens chat (0), blocks unrequested "Send" (1), finishes cleanly!
        val svcC = FakeA11yService(
            currentNodes = listOf(
                node(0, "Budi Santoso", Rect(60, 420, 1020, 560), pkg = "com.example.chatapp"),
                node(1, "Send", Rect(900, 2100, 1040, 2240), pkg = "com.example.chatapp"),
            ),
        )
        var stepC = 0
        val orchC = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svcC },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "buka chat budi" },
                uiPlanner = {
                    stepC += 1
                    when (stepC) {
                        1 -> Result.success("""{"done":false,"tool":"tap_node","args":{"index":0},"summary":"Buka chat Budi"}""")
                        2 -> Result.success("""{"done":false,"tool":"tap_node","args":{"index":1},"summary":"Kirim pesan"}""")
                        else -> Result.success("""{"done":true,"verification":"Chat Budi Santoso sudah terbuka","summary":"Selesai tanpa kirim pesan"}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val resC = orchC.executeStep("delegate_ui_mission", JSONObject().put("goal", "buka chat budi").put("max_steps", 5).toString()).result
        assertTrue(resC.responseJson.optBoolean("ok", false))
        assertEquals(listOf(0), svcC.tappedNodeIndices.toList())
    }

    @Test
    fun realPeekTapTarget_recoversNestedChildLabelAndHonorsCoordinateResolution() {
        @Suppress("DEPRECATION")
        val parent = AccessibilityNodeInfo.obtain()
        @Suppress("DEPRECATION")
        val child = AccessibilityNodeInfo.obtain()
        try {
            parent.isClickable = true
            parent.isVisibleToUser = true
            parent.text = null
            parent.contentDescription = null
            parent.setBoundsInScreen(Rect(80, 1180, 1000, 1340))
            child.isVisibleToUser = true
            child.text = "Manage apps and device"
            child.setBoundsInScreen(Rect(160, 1220, 880, 1300))
            Shadows.shadowOf(parent).addChild(child)

            val svc = object : LiveDeviceControlService() {
                override fun resolveActiveDisplayMetrics(): LiveDisplayGeometry.RealDisplayMetrics =
                    LiveDisplayGeometry.RealDisplayMetrics(widthPx = 1080, heightPx = 2400, densityDpi = 420)
            }
            val recovered = svc.collectConciseNodeLabel(parent)
            assertEquals("Manage apps and device", recovered)

            // Guard blocks raw hit against unrelated label when exact row exists.
            val decision = LiveActionIntentGuard.evaluateTargetAccuracy(
                hitLabel = "Manage your Google Account",
                userIntent = "buka manage apps",
                screenNodes = listOf(
                    node(0, "Manage your Google Account", Rect(80, 650, 1000, 790)),
                    node(1, recovered, Rect(80, 1180, 1000, 1340)),
                ),
                isCoordinateTap = true,
            )
            assertTrue(decision.blocked)
            assertTrue(decision.wrongTargetBlocked)
            assertEquals(1, decision.suggestedNodeIndex)
            assertEquals("Manage apps and device", decision.suggestedLabel)
        } finally {
            @Suppress("DEPRECATION")
            child.recycle()
            @Suppress("DEPRECATION")
            parent.recycle()
        }
    }

    @Test
    fun intentGuardMatrix_allowsBlankIntentAndPassiveRows_blocksHighImpactUnlessExplicit() {
        // Backward compatibility: blank utterance allows everything.
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Update all", "").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Delete all", "   ").blocked)

        // Passive labels allowed.
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Updates available (68)", "buka update available").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Available updates", "cek pembaruan").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Purchase history", "lihat riwayat").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Order details", "cek pesanan").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Activity log", "buka aktivitas").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Sign in", "buka akun").blocked)

        // Unrequested high-impact labels blocked.
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Factory reset", "buka pengaturan").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Subscribe", "lihat paket").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Pay now", "cek tagihan").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Install all", "buka daftar aplikasi").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Download all", "lihat file").blocked)

        // Explicitly requested bulk/commit labels allowed.
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Delete all", "hapus semua").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Download all", "download semua").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Install all", "pasang semua").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Buy now", "beli sekarang").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Pay now", "bayar sekarang").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Post", "posting foto ini").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Delete account", "hapus akun").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Log out", "keluar dari akun").blocked)
    }

    private fun awaitTrue(timeoutMs: Long = 2_500L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private class RecordingLiveClient : GeminiLiveClient(OkHttpClient()) {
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

        override fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean = connected
        override fun sendScreenFrameJpeg(jpegBytes: ByteArray): Boolean = connected
        override fun sendTextMessage(text: String): Boolean = connected
        override fun sendToolResponse(id: String, name: String, responseObj: JSONObject): Boolean {
            toolResponses.add(Triple(id, name, responseObj))
            return true
        }

        override fun disconnect() {
            connected = false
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
