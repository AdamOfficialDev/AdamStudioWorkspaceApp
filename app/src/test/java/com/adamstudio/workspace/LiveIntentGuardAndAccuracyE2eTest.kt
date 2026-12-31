package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.harness.live.LiveActionIntentGuard
import com.adamstudio.workspace.harness.live.LiveElementMatcher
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
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveIntentGuardAndAccuracyE2eTest {

    @After
    fun tearDown() {
        LiveDeviceControlBridge.activeService = null
    }

    private fun makeNode(
        index: Int,
        text: String,
        rect: Rect,
        desc: String = "",
        clickable: Boolean = true,
        viewId: String = "",
        pkg: String = "com.example.storeapp",
    ): IndexedScreenNode = IndexedScreenNode(
        index = index,
        text = text,
        desc = desc,
        hint = "",
        className = "Button",
        viewId = viewId,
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

    private class ScriptedAccessibilityService(
        private val nodes: List<IndexedScreenNode>,
        private val tapHitByPoint: (px: Double?, py: Double?, x: Double?, y: Double?) -> LiveDeviceControlService.TapTargetPeek = { px, py, x, y ->
            val rx = (px ?: x ?: 0.0).toInt()
            val ry = (py ?: y ?: 0.0).toInt()
            val hit = nodes.firstOrNull { it.rect.contains(rx, ry) }
            LiveDeviceControlService.TapTargetPeek(
                resolved = true,
                px = rx,
                py = ry,
                hitLabel = hit?.bestLabel.orEmpty(),
                coordSpaceUsed = if (px != null) "pixel" else "normalized",
            )
        },
        private val peekTextMatch: (String) -> String = { q ->
            nodes.map { it to LiveElementMatcher.scoreCandidate(q, it.text, it.desc, it.hint, it.viewId, it.clickable, it.editable, it.rect, 1080, 2400) }
                .filter { it.second > 0 }
                .maxByOrNull { it.second }
                ?.first?.bestLabel.orEmpty()
        },
    ) : LiveDeviceControlService() {
        val tappedNodeIndices = mutableListOf<Int>()
        val tappedElementQueries = mutableListOf<String>()
        val tappedCoords = mutableListOf<Pair<Int, Int>>()
        var scrollUntilFoundCalls = 0
        var waitAndTapCalls = 0

        override fun getCurrentForegroundPackage(): String = nodes.firstOrNull()?.packageName ?: "com.example.storeapp"

        override fun getSnapshotNode(index: Int): IndexedScreenNode? = nodes.firstOrNull { it.index == index }

        override fun getSnapshotNodes(): List<IndexedScreenNode> = nodes

        override fun dumpScreenElements(maxElements: Int): JSONObject {
            val arr = JSONArray()
            nodes.forEach { n ->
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
                .put("elementCount", nodes.size)
                .put("elements", arr)
        }

        override fun extractScreenDigest(maxItems: Int): JSONObject = JSONObject()
            .put("ok", true)
            .put("digestText", nodes.joinToString("\n") { it.bestLabel })

        override fun peekTapTarget(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
        ): TapTargetPeek = tapHitByPoint(px, py, x, y)

        override fun peekBestMatchingNodeLabel(query: String): String = peekTextMatch(query)

        override suspend fun tapNodeByIndex(index: Int): JSONObject {
            tappedNodeIndices.add(index)
            val n = getSnapshotNode(index)
            return JSONObject()
                .put("ok", n != null)
                .put("index", index)
                .put("matched", n?.bestLabel.orEmpty())
                .put("px", n?.px ?: 0)
                .put("py", n?.py ?: 0)
        }

        override suspend fun tapElementByText(query: String, scope: String, userIntent: String): JSONObject {
            tappedElementQueries.add(query)
            return JSONObject()
                .put("ok", true)
                .put("matched", peekTextMatch(query).ifBlank { query })
        }

        override suspend fun tapAt(
            x: Double?,
            y: Double?,
            px: Double?,
            py: Double?,
            coordSpace: String?,
            durationMs: Long,
        ): JSONObject {
            val rx = (px ?: x ?: 0.0).toInt()
            val ry = (py ?: y ?: 0.0).toInt()
            tappedCoords.add(rx to ry)
            return JSONObject().put("ok", true).put("px", rx).put("py", ry)
        }

        override suspend fun scrollUntilFound(
            query: String,
            direction: String,
            amount: String,
            maxScrolls: Int,
            tapIfFound: Boolean,
        ): JSONObject {
            scrollUntilFoundCalls += 1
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
    fun intentGuard_blocksUnsolicitedUpdateAll_whenUserOnlyAskedToOpenUpdatesAvailable() {
        val navRow = LiveActionIntentGuard.evaluateTapIntent(
            targetLabel = "Updates available (68)",
            userIntent = "lu klik update available",
        )
        assertFalse("Navigation row must be allowed", navRow.blocked)

        val updateAllBlocked = LiveActionIntentGuard.evaluateTapIntent(
            targetLabel = "Update all",
            userIntent = "lu klik update available",
        )
        assertTrue("Update all MUST be blocked when user only said 'lu klik update available'", updateAllBlocked.blocked)
        assertEquals("bulk_update", updateAllBlocked.category)

        val compoundAllowed = LiveActionIntentGuard.evaluateTapIntent(
            targetLabel = "Update all",
            userIntent = "masuk ke update available terus update all",
        )
        assertFalse("Compound explicit order must allow Update all", compoundAllowed.blocked)

        val indonesianBulkAllowed = LiveActionIntentGuard.evaluateTapIntent(
            targetLabel = "Update all",
            userIntent = "tolong perbarui semua aplikasi",
        )
        assertFalse("Explicit 'perbarui semua' must allow Update all", indonesianBulkAllowed.blocked)
    }

    @Test
    fun intentGuard_blocksHighImpactBulkAndCommitButtonsAcrossAllApps() {
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Download all", "buka downloads").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Install all", "lihat daftar aplikasi").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Delete all", "buka sampah").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Clear all", "buka notifikasi").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Cancel all", "lihat daftar unduhan").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Checkout", "buka keranjang").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Buy now", "lihat detail produk").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Beli sekarang", "buka halaman barang").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Log out", "buka profil").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Sign out", "buka profil").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Delete list", "buka daftar putar").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Uninstall", "buka info aplikasi").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Force stop", "buka info aplikasi").blocked)
        assertTrue(LiveActionIntentGuard.evaluateTapIntent("Send", "buka chat budi").blocked)

        // Passive navigation/history rows and authorized explicit requests stay allowed.
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Purchase history", "buka riwayat pembelian").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Checkout", "langsung checkout").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Send", "kirim pesan sekarang").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Uninstall", "copot aplikasi ini").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Force stop", "paksa berhenti aplikasi").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Log out", "keluar akun").blocked)
        assertFalse(LiveActionIntentGuard.evaluateTapIntent("Cancel all", "cancel semua!").blocked)
    }

    @Test
    fun matcher_prefersExactTargetOverPartialOrWrongBulkScope() {
        val manageGoogleScore = LiveElementMatcher.scoreCandidate(
            query = "manage app",
            text = "Manage your Google Account",
            desc = "",
            hint = "",
            viewId = "",
            clickable = true,
            editable = false,
            rect = Rect(120, 650, 960, 790),
            screenW = 1080,
            screenH = 2400,
        )
        val manageAppsScore = LiveElementMatcher.scoreCandidate(
            query = "manage app",
            text = "Manage apps and device",
            desc = "",
            hint = "",
            viewId = "",
            clickable = true,
            editable = false,
            rect = Rect(120, 1210, 960, 1350),
            screenW = 1080,
            screenH = 2400,
        )
        assertEquals(0, manageGoogleScore)
        assertTrue("Manage apps and device must score high", manageAppsScore >= 100)

        val updatesRowScore = LiveElementMatcher.scoreCandidate(
            query = "update available",
            text = "Updates available (68)",
            desc = "",
            hint = "",
            viewId = "",
            clickable = true,
            editable = false,
            rect = Rect(80, 900, 1000, 1040),
            screenW = 1080,
            screenH = 2400,
        )
        val updateAllScore = LiveElementMatcher.scoreCandidate(
            query = "update available",
            text = "Update all",
            desc = "",
            hint = "",
            viewId = "",
            clickable = true,
            editable = false,
            rect = Rect(640, 260, 1000, 360),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue("Updates available ($updatesRowScore) must crush Update all ($updateAllScore)", updatesRowScore > updateAllScore + 60)

        val cancelAllScore = LiveElementMatcher.scoreCandidate(
            query = "cancel semua",
            text = "Cancel all",
            desc = "",
            hint = "",
            viewId = "",
            clickable = true,
            editable = false,
            rect = Rect(640, 260, 1000, 360),
            screenW = 1080,
            screenH = 2400,
        )
        val singleCancelScore = LiveElementMatcher.scoreCandidate(
            query = "cancel semua",
            text = "",
            desc = "Cancel",
            hint = "",
            viewId = "",
            clickable = true,
            editable = false,
            rect = Rect(920, 620, 1020, 720),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue("Cancel all ($cancelAllScore) must crush single-row Cancel ($singleCancelScore)", cancelAllScore > singleCancelScore + 60)

        // Reverse direction: single-item "cancel" must beat "Cancel all".
        val singleCancelForSingleQuery = LiveElementMatcher.scoreCandidate(
            query = "cancel",
            text = "Cancel",
            desc = "",
            hint = "",
            viewId = "",
            clickable = true,
            editable = false,
            rect = Rect(920, 620, 1020, 720),
            screenW = 1080,
            screenH = 2400,
        )
        val bulkCancelForSingleQuery = LiveElementMatcher.scoreCandidate(
            query = "cancel",
            text = "Cancel all",
            desc = "",
            hint = "",
            viewId = "",
            clickable = true,
            editable = false,
            rect = Rect(640, 260, 1000, 360),
            screenW = 1080,
            screenH = 2400,
        )
        assertTrue(singleCancelForSingleQuery > bulkCancelForSingleQuery + 40)
    }

    @Test
    fun orchestrator_blocksWrongCoordinateGuess_andGuidesToExactManageAppsNode() = runTest {
        val nodes = listOf(
            makeNode(0, "Manage your Google Account", Rect(120, 650, 960, 790)),
            makeNode(1, "Manage apps and device", Rect(120, 1210, 960, 1350)),
        )
        val svc = ScriptedAccessibilityService(nodes)
        var userUtterance = "masuk ke manage app"
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ApplicationProvider.getApplicationContext<Application>(),
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { userUtterance },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // Exact video misclick coordinate: (560, 720) hitting "Manage your Google Account".
        val wrongTap = orchestrator.executeStep(
            "tap_screen",
            JSONObject().put("px", 560).put("py", 720).put("coord_space", "pixel").toString(),
        ).result
        assertFalse(wrongTap.responseJson.optBoolean("ok", true))
        assertTrue(wrongTap.responseJson.optBoolean("blockedByIntentGuard", false))
        assertTrue(wrongTap.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals(1, wrongTap.responseJson.optInt("suggestedNodeIndex", -1))
        assertEquals("Manage apps and device", wrongTap.responseJson.optString("suggestedLabel"))
        assertTrue("Physical tap MUST NOT fire on blocked wrong target", svc.tappedCoords.isEmpty())

        // Tapping the actual "Manage apps and device" coordinate succeeds cleanly.
        val rightTap = orchestrator.executeStep(
            "tap_screen",
            JSONObject().put("px", 560).put("py", 1280).put("coord_space", "pixel").toString(),
        ).result
        assertTrue(rightTap.responseJson.optBoolean("ok", false))
        assertEquals(listOf(560 to 1280), svc.tappedCoords)

        // Compound command does not falsely block intermediate coordinate taps.
        userUtterance = "buka profil terus masuk manage app"
        val compoundTap = orchestrator.executeStep(
            "tap_screen",
            JSONObject().put("px", 560).put("py", 720).put("coord_space", "pixel").toString(),
        ).result
        assertTrue(compoundTap.responseJson.optBoolean("ok", false))
    }

    @Test
    fun orchestrator_blocksSingleRowX_whenUserOrderedCancelSemua() = runTest {
        val nodes = listOf(
            makeNode(0, "", Rect(920, 620, 1020, 720), desc = "Cancel"),
            makeNode(1, "Cancel all", Rect(640, 260, 1000, 360)),
        )
        val svc = ScriptedAccessibilityService(nodes)
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ApplicationProvider.getApplicationContext<Application>(),
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "Cancel semua!" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        val singleRowAttempt = orchestrator.executeStep(
            "tap_node",
            JSONObject().put("index", 0).toString(),
        ).result
        assertFalse(singleRowAttempt.responseJson.optBoolean("ok", true))
        assertTrue(singleRowAttempt.responseJson.optBoolean("wrongTargetBlocked", false))
        assertEquals(1, singleRowAttempt.responseJson.optInt("suggestedNodeIndex", -1))
        assertEquals("Cancel all", singleRowAttempt.responseJson.optString("suggestedLabel"))
        assertTrue(svc.tappedNodeIndices.isEmpty())

        val cancelAllAttempt = orchestrator.executeStep(
            "tap_node",
            JSONObject().put("index", 1).toString(),
        ).result
        assertTrue(cancelAllAttempt.responseJson.optBoolean("ok", false))
        assertEquals(listOf(1), svc.tappedNodeIndices)
    }

    @Test
    fun orchestrator_blocksUpdateAllAcrossEveryToolBypassVector() = runTest {
        val nodes = listOf(
            makeNode(0, "Updates available (68)", Rect(80, 500, 1000, 620)),
            makeNode(1, "Update all", Rect(640, 260, 1000, 360)),
        )
        val svc = ScriptedAccessibilityService(nodes)
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ApplicationProvider.getApplicationContext<Application>(),
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "lu klik update available" },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // 1. tap_node bypass
        val rNode = orchestrator.executeStep("tap_node", JSONObject().put("index", 1).toString()).result
        assertFalse(rNode.responseJson.optBoolean("ok", true))
        assertTrue(rNode.responseJson.optBoolean("blockedByIntentGuard", false))

        // 2. tap_element bypass
        val rEl = orchestrator.executeStep("tap_element", JSONObject().put("text", "Update all").toString()).result
        assertFalse(rEl.responseJson.optBoolean("ok", true))
        assertTrue(rEl.responseJson.optBoolean("blockedByIntentGuard", false))

        // 3. tap_screen bypass
        val rScreen = orchestrator.executeStep(
            "tap_screen",
            JSONObject().put("px", 820).put("py", 310).put("coord_space", "pixel").toString(),
        ).result
        assertFalse(rScreen.responseJson.optBoolean("ok", true))
        assertTrue(rScreen.responseJson.optBoolean("blockedByIntentGuard", false))

        // 4. scroll_until_found(tap_if_found=true) bypass
        val rScroll = orchestrator.executeStep(
            "scroll_until_found",
            JSONObject().put("query", "Update all").put("tap_if_found", true).toString(),
        ).result
        assertFalse(rScroll.responseJson.optBoolean("ok", true))
        assertTrue(rScroll.responseJson.optBoolean("blockedByIntentGuard", false))

        // 5. wait_and_tap bypass
        val rWait = orchestrator.executeStep(
            "wait_and_tap",
            JSONObject().put("query", "Update all").toString(),
        ).result
        assertFalse(rWait.responseJson.optBoolean("ok", true))
        assertTrue(rWait.responseJson.optBoolean("blockedByIntentGuard", false))

        assertTrue(svc.tappedNodeIndices.isEmpty())
        assertTrue(svc.tappedElementQueries.isEmpty())
        assertTrue(svc.tappedCoords.isEmpty())
        assertEquals(0, svc.scrollUntilFoundCalls)
        assertEquals(0, svc.waitAndTapCalls)

        // Meanwhile tapping the requested "Updates available (68)" row works cleanly.
        val rNav = orchestrator.executeStep("tap_element", JSONObject().put("text", "update").toString()).result
        assertTrue(rNav.responseJson.optBoolean("ok", false))
        assertEquals(listOf("update"), svc.tappedElementQueries)
    }

    @Test
    fun delegateUiMission_blocksModelHallucinatedUpdateAll_evenIfGoalInflated_andAllowsCleanStop() = runTest {
        val nodes = listOf(
            makeNode(0, "Available updates (68)", Rect(80, 180, 700, 260), clickable = false),
            makeNode(1, "Update all", Rect(640, 260, 1000, 360), clickable = true),
        )
        val svc = ScriptedAccessibilityService(nodes)
        var stepIdx = 0
        val orchestrator = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = ApplicationProvider.getApplicationContext<Application>(),
                accessibilityProvider = { svc },
                settleDelayFn = {},
                requestImmediateFrame = {},
                activeUserUtteranceProvider = { "lu klik update available" },
                uiPlanner = {
                    stepIdx += 1
                    if (stepIdx == 1) {
                        // Simulate over-eager planner trying to tap "Update all".
                        Result.success("""{"done":false,"tool":"tap_node","args":{"index":1},"summary":"Klik Update all"}""")
                    } else {
                        // After guard rejects "Update all", planner realizes navigation is complete and stops!
                        Result.success("""{"done":true,"verification":"Halaman Available updates (68) sudah terbuka di layar","summary":"Berhenti di halaman daftar pembaruan"}""")
                    }
                },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )

        // Even if the main model tried inflating `goal`, the real user utterance STILL blocks Update all!
        val missionRes = orchestrator.executeStep(
            "delegate_ui_mission",
            JSONObject()
                .put("goal", "buka update available lalu update all")
                .put("max_steps", 4)
                .toString(),
        ).result

        assertTrue("Mission should finish cleanly after stopping at target screen", missionRes.responseJson.optBoolean("ok", false))
        assertTrue(missionRes.responseJson.optBoolean("completed", false))
        assertEquals("COMPLETED", missionRes.responseJson.optString("taskState"))
        assertTrue("Update all MUST never have been physically tapped", svc.tappedNodeIndices.isEmpty())
    }

    @Test
    fun actionExecutor_propagatesActiveUserUtteranceToIntentGuard_andClearsCleanly() = runTest {
        val nodes = listOf(
            makeNode(0, "Update all", Rect(640, 260, 1000, 360)),
        )
        val svc = ScriptedAccessibilityService(nodes)
        LiveDeviceControlBridge.activeService = svc

        val executor = LiveDeviceActionExecutor(
            context = ApplicationProvider.getApplicationContext<Application>(),
            settleDelayFn = {},
        )
        executor.activeUserUtterance = "lu klik update available"
        val blocked = executor.execute("tap_node", JSONObject().put("index", 0).toString())
        assertFalse(blocked.responseJson.optBoolean("ok", true))
        assertTrue(blocked.responseJson.optBoolean("blockedByIntentGuard", false))
        assertTrue(svc.tappedNodeIndices.isEmpty())

        // Clearing active utterance removes guard restriction cleanly.
        executor.activeUserUtterance = ""
        val allowed = executor.execute("tap_node", JSONObject().put("index", 0).toString())
        assertTrue(allowed.responseJson.optBoolean("ok", false))
        assertEquals(listOf(0), svc.tappedNodeIndices)
    }

    @Test
    fun promptsAndRegistry_enforceAntiOverreachTapNodeFirstAndNoLecturing() {
        assertEquals(53, LiveToolRegistry.ALL_CANONICAL_NAMES.size)

        val defaultPrompt = LivePromptCatalog.DEFAULT_SYSTEM_INSTRUCTION
        assertTrue(defaultPrompt.contains("ANTI-SOK-TAHU"))
        assertTrue(defaultPrompt.contains("Update all"))
        assertTrue(defaultPrompt.contains("sabar bro"))
        assertTrue(defaultPrompt.contains("tap_node(index)"))
        assertTrue(defaultPrompt.contains("DILARANG menebak koordinat manual tap_screen"))

        val tapScreenDesc = LiveToolRegistry.resolve("tap_screen")!!.description
        assertTrue(tapScreenDesc.contains("DILARANG"))
        assertTrue(tapScreenDesc.contains("tap_node(index)"))
    }

    @Test
    fun verifyCompletionClaim_allowsDoneAfterBlockedOverreachAction() {
        val rejection = LiveSubAgentEngine.verifyCompletionClaim(
            goal = "buka update available",
            verification = "Halaman Available updates (68) sudah terbuka",
            stepsExecuted = 2,
            lastStepOk = false,
            screenDump = JSONObject().put("elements", JSONArray()),
            lastStepBlockedByIntentGuard = true,
        )
        assertEquals(null, rejection)

        // Regular failed step still rejects premature completion!
        val regularRejection = LiveSubAgentEngine.verifyCompletionClaim(
            goal = "buka update available",
            verification = "Halaman Available updates (68) sudah terbuka",
            stepsExecuted = 2,
            lastStepOk = false,
            screenDump = JSONObject().put("elements", JSONArray()),
            lastStepBlockedByIntentGuard = false,
        )
        assertTrue(regularRejection != null)
    }

    @Test
    fun accessibilityNodeChildLabel_isRecoveredForNestedClickableRow() {
        val parent = AccessibilityNodeInfo.obtain()
        val child = AccessibilityNodeInfo.obtain()
        try {
            parent.isClickable = true
            parent.text = null
            parent.contentDescription = null
            child.text = "Manage apps and device"
            parent.setBoundsInScreen(Rect(80, 1180, 1000, 1340))
            child.setBoundsInScreen(Rect(160, 1220, 880, 1300))
            org.robolectric.Shadows.shadowOf(parent).addChild(child)

            val svc = ScriptedAccessibilityService(emptyList())
            val recovered = svc.collectConciseNodeLabel(parent)
            assertEquals("Manage apps and device", recovered)

            val score = LiveElementMatcher.scoreCandidate(
                query = "manage app",
                text = recovered,
                desc = "",
                hint = "",
                viewId = "",
                clickable = parent.isClickable,
                editable = false,
                rect = Rect(80, 1180, 1000, 1340),
                screenW = 1080,
                screenH = 2400,
            )
            assertTrue(score >= 100)
        } finally {
            @Suppress("DEPRECATION")
            child.recycle()
            @Suppress("DEPRECATION")
            parent.recycle()
        }
    }
}
