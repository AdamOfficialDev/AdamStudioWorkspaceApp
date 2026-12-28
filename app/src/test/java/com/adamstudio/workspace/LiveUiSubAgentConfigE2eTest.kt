package com.adamstudio.workspace

import android.app.Application
import android.graphics.Rect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.model.LiveWebRtcAudioMode
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.ThemeSkin
import com.adamstudio.workspace.data.model.ThinkingLevel
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.live.LiveHarnessOrchestrator
import com.adamstudio.workspace.harness.live.LiveHarnessRuntime
import com.adamstudio.workspace.harness.transport.buildGeminiPayload
import com.adamstudio.workspace.service.LiveActionExecutionResult
import com.adamstudio.workspace.service.LiveDeviceControlService
import com.adamstudio.workspace.ui.components.QuickConfigPopoverDialog
import com.adamstudio.workspace.ui.dialogs.SettingsDialog
import com.adamstudio.workspace.ui.sheets.LiveSessionSettingsPanel
import com.adamstudio.workspace.ui.sheets.LiveSettingsSnapshot
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import com.adamstudio.workspace.ui.theme.LocalStudioColors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveUiSubAgentConfigE2eTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `AppSettings ignores legacy temperature JSON keys and round-trips UI sub-agent config`() {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val legacyJson = """{"apiKey":"k1","thinkingLevel":"high","temperature":0.7,"liveUiSubAgentTemperature":0.2}"""
        val legacyDecoded = json.decodeFromString(AppSettings.serializer(), legacyJson)
        assertEquals(ThinkingLevel.HIGH, legacyDecoded.thinkingLevel)
        assertEquals("", legacyDecoded.liveUiSubAgentModel)
        assertEquals(ThinkingLevel.OFF, legacyDecoded.liveUiSubAgentThinkingLevel)

        val custom = AppSettings(
            liveUiSubAgentModel = "models/gemini-custom-vision",
            liveUiSubAgentThinkingLevel = ThinkingLevel.LOW,
        )
        val decoded = json.decodeFromString(AppSettings.serializer(), json.encodeToString(AppSettings.serializer(), custom))
        assertEquals("models/gemini-custom-vision", decoded.liveUiSubAgentModel)
        assertEquals(ThinkingLevel.LOW, decoded.liveUiSubAgentThinkingLevel)

        // Resolution priority: explicit > tieredFastModel > DEFAULT_FAST_MODEL_ID (official) > proxy fallback
        assertEquals(
            "custom-ui",
            ModelCatalog.resolveLiveUiSubAgentModel(
                explicitModel = "models/custom-ui",
                fastModelOverride = "fast-tier",
            ),
        )
        assertEquals(
            "fast-tier",
            ModelCatalog.resolveLiveUiSubAgentModel(
                explicitModel = "",
                fastModelOverride = "fast-tier",
            ),
        )
        assertEquals(
            ModelCatalog.DEFAULT_FAST_MODEL_ID,
            ModelCatalog.resolveLiveUiSubAgentModel(
                explicitModel = "",
                geminiBaseUrl = AppSettings.DEFAULT_GEMINI_BASE_URL,
                enableTieredRouting = false,
                fastModelOverride = "",
                fallbackModel = "",
            ),
        )
        assertEquals(
            ModelCatalog.DEFAULT_MODEL_ID,
            ModelCatalog.resolveLiveUiSubAgentModel(
                explicitModel = "",
                geminiBaseUrl = "https://my-proxy.example.com",
                enableTieredRouting = false,
                fastModelOverride = "",
                fallbackModel = "",
            ),
        )
    }

    @Test
    fun `buildGeminiPayload configures thinkingLevel without deprecated temperature parameter`() {
        val payload = buildGeminiPayload(
            contents = JSONArray(),
            systemInstruction = "",
            maxOutputTokens = 4096,
            includeThoughts = true,
            thinkingLevel = ThinkingLevel.HIGH,
            withThinkingConfig = true,
            functionDeclarations = null,
            withGoogleSearch = false,
            withUrlContext = false,
            withToolConfig = false,
        )
        val genConfig = payload.getJSONObject("generationConfig")
        assertFalse(genConfig.has("temperature"))
        assertEquals("HIGH", genConfig.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertTrue(genConfig.getJSONObject("thinkingConfig").getBoolean("includeThoughts"))
    }

    @Test
    fun `LiveSubAgentEngine honors default fast model and custom model plus thinkingLevel without sending temperature`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val capturedUrls = mutableListOf<String>()
        val capturedBodies = mutableListOf<JSONObject>()
        val okClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val sink = okio.Buffer()
                req.body?.writeTo(sink)
                capturedUrls.add(req.url.toString())
                capturedBodies.add(JSONObject(sink.readUtf8()))
                val body = """{"candidates":[{"content":{"parts":[{"text":"{\"done\":true,\"verification\":\"ok\",\"summary\":\"done\"}"}]}}]}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val harnessRt = HarnessRuntime(
            quickClient = okClient,
            streamClient = okClient,
            gitHubClient = GitHubClient(okClient),
            daytonaClient = DaytonaClient(okClient),
            mediaJson = "application/json".toMediaType(),
            keyPoolManager = KeyPoolCooldownManager(loadCooldownJson = { null }, saveCooldownJson = {}),
            activeCalls = ConcurrentHashMap.newKeySet(),
        )
        val svc = object : LiveDeviceControlService() {
            override fun getCurrentForegroundPackage(): String = "com.example.clock"
            override fun dumpScreenElements(maxElements: Int): JSONObject = JSONObject()
                .put("ok", true)
                .put("package", "com.example.clock")
                .put("elementCount", 1)
                .put("elements", JSONArray().put(JSONObject().put("index", 0).put("text", "03:00").put("bounds", Rect(0, 0, 100, 100).toShortString())))
            override fun extractScreenDigest(maxItems: Int): JSONObject =
                JSONObject().put("ok", true).put("digestText", "Alarm 03:00")
        }

        // 1. Default settings -> gemini-3.8-flash, OFF, NO temperature field
        var activeSettings = AppSettings(apiKey = "KeyTest")
        val orch = LiveHarnessOrchestrator(
            runtime = LiveHarnessRuntime(
                context = app,
                accessibilityProvider = { svc },
                harnessRuntimeProvider = { harnessRt },
                settingsProvider = { activeSettings },
                settleDelayFn = {},
                requestImmediateFrame = {},
                latestFrameJpegProvider = { null },
            ),
            openAppHandler = { LiveActionExecutionResult("open", JSONObject().put("ok", true)) },
            listAppsHandler = { LiveActionExecutionResult("list", JSONObject().put("ok", true)) },
            openUrlHandler = { LiveActionExecutionResult("url", JSONObject().put("ok", true)) },
        )
        val resDefault = orch.executeStep("delegate_ui_mission", """{"goal":"Check alarm","max_steps":2}""")
        assertTrue(resDefault.result.responseJson.getBoolean("ok"))
        assertTrue(capturedUrls[0].contains("/models/gemini-3.8-flash:generateContent"))
        val genCfg0 = capturedBodies[0].getJSONObject("generationConfig")
        assertFalse(genCfg0.has("temperature"))
        assertEquals("OFF", genCfg0.getJSONObject("thinkingConfig").getString("thinkingLevel"))

        // 2. Custom user model + thinkingLevel, still NO temperature field
        capturedUrls.clear()
        capturedBodies.clear()
        activeSettings = AppSettings(
            apiKey = "KeyTest",
            liveUiSubAgentModel = "models/my-custom-ui-model",
            liveUiSubAgentThinkingLevel = ThinkingLevel.MEDIUM,
        )
        val resCustom = orch.executeStep("delegate_ui_mission", """{"goal":"Check alarm","max_steps":2}""")
        assertTrue(resCustom.result.responseJson.getBoolean("ok"))
        assertTrue(capturedUrls[0].contains("/models/my-custom-ui-model:generateContent"))
        val genCfg1 = capturedBodies[0].getJSONObject("generationConfig")
        assertFalse(genCfg1.has("temperature"))
        assertEquals("MEDIUM", genCfg1.getJSONObject("thinkingConfig").getString("thinkingLevel"))

        // 3. Flagship model clamps OFF -> MINIMAL with NO temperature field
        capturedUrls.clear()
        capturedBodies.clear()
        activeSettings = AppSettings(
            apiKey = "KeyTest",
            liveUiSubAgentModel = "gemini-helium",
            liveUiSubAgentThinkingLevel = ThinkingLevel.OFF,
        )
        val resHelium = orch.executeStep("delegate_ui_mission", """{"goal":"Check alarm","max_steps":2}""")
        assertTrue(resHelium.result.responseJson.getBoolean("ok"))
        assertTrue(capturedUrls[0].contains("/models/gemini-helium:generateContent"))
        val genCfg2 = capturedBodies[0].getJSONObject("generationConfig")
        assertFalse(genCfg2.has("temperature"))
        assertEquals("MINIMAL", genCfg2.getJSONObject("thinkingConfig").getString("thinkingLevel"))
    }

    @Test
    fun `SettingsDialog Persona tab omits temperature and saves custom UI sub-agent model and thinkingLevel`() {
        var saved: AppSettings? = null
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                SettingsDialog(
                    initialTab = 2,
                    settings = AppSettings(thinkingLevel = ThinkingLevel.HIGH),
                    activeModelId = ModelCatalog.DEFAULT_MODEL_ID,
                    keyPoolSummary = null,
                    onSaveSettings = { saved = it },
                    onProbeKeys = {},
                    onClearKeyCooldowns = {},
                    onExportBackup = {},
                    onImportBackup = {},
                    onClearAllConversations = {},
                    onDismiss = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Ensure no temperature UI controls exist
        composeTestRule.onAllNodesWithTag("settings_temperature_badge").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("settings_temperature_slider").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("settings_ui_subagent_temp_slider").assertCountEquals(0)

        composeTestRule.onNodeWithTag("settings_ui_subagent_model_input").performScrollTo().performTextReplacement("models/gemini-custom-ui")
        composeTestRule.onNodeWithTag("settings_ui_subagent_thinking_low").performScrollTo().performClick()

        composeTestRule.onNodeWithTag("settings_save_button").performClick()
        val result = requireNotNull(saved)
        assertEquals("gemini-custom-ui", result.liveUiSubAgentModel)
        assertEquals(ThinkingLevel.LOW, result.liveUiSubAgentThinkingLevel)
    }

    @Test
    fun `QuickConfigPopoverDialog omits temperature controls and shows thinking level`() {
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                QuickConfigPopoverDialog(
                    modelId = ModelCatalog.DEFAULT_MODEL_ID,
                    draft = "",
                    isEnhancingPrompt = false,
                    settings = AppSettings(thinkingLevel = ThinkingLevel.HIGH),
                    onDismiss = {},
                    onOpenModelSelector = {},
                    onOpenTemplates = {},
                    onEnhancePrompt = {},
                    onUpdateSettings = {},
                    onSelectPersona = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("quick_config_temperature_slider").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("quick_config_temperature_badge").assertCountEquals(0)
        composeTestRule.onNodeWithTag("quick_config_thinking_level_high").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `LiveSessionSettingsPanel keeps UI sub-agent model and thinkingLevel editable while locked without temperature`() {
        var lastModel = ""
        var lastThinking: ThinkingLevel? = null
        composeTestRule.setContent {
            AdamStudioTheme(skin = ThemeSkin.OBSIDIAN) {
                LiveSessionSettingsPanel(
                    snapshot = LiveSettingsSnapshot(
                        activeModelId = "gemini-live-1",
                        activeTransportMode = LiveTransportMode.WEBRTC,
                        voiceName = "Puck",
                        autoOverlayEnabled = true,
                        hasOverlayPermission = true,
                        deviceControlEnabled = true,
                        isAccessibilityActive = true,
                        isAccessibilitySettingOnButUnbound = false,
                        streamFps = 1,
                        streamJpegQuality = 70,
                        streamMaxEdgePx = 768,
                        customSystemInstruction = "",
                        uiSubAgentModel = "",
                        uiSubAgentDefaultModel = "gemini-3.8-flash",
                        uiSubAgentThinkingLevel = ThinkingLevel.OFF,
                        webRtcAudioMode = LiveWebRtcAudioMode.COMMUNICATION,
                        webRtcAntiClipEnabled = true,
                        isLocked = true,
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
                    onSelectFps = {},
                    onSelectJpegQuality = {},
                    onSelectMaxEdgePx = {},
                    onUpdateSystemInstruction = {},
                    onUpdateUiSubAgentModel = { lastModel = it },
                    onSelectUiSubAgentThinkingLevel = { lastThinking = it },
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("live_ui_subagent_temp_slider").assertCountEquals(0)

        composeTestRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_ui_subagent_effective_model"))
        composeTestRule.onNodeWithTag("live_ui_subagent_effective_model", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextEquals("gemini-3.8-flash")

        composeTestRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_ui_subagent_model_gemini-4-hydrogen"))
        composeTestRule.onNodeWithTag("live_ui_subagent_model_gemini-4-hydrogen").performClick()
        assertEquals("gemini-4-hydrogen", lastModel)

        composeTestRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_ui_subagent_model_input"))
        composeTestRule.onNodeWithTag("live_ui_subagent_model_input").performTextReplacement("custom-ui-nav")
        assertEquals("custom-ui-nav", lastModel)

        composeTestRule.onNodeWithTag("live_settings_list")
            .performScrollToNode(hasTestTag("live_ui_subagent_thinking_low"))
        composeTestRule.onNodeWithTag("live_ui_subagent_thinking_low").performClick()
        assertEquals(ThinkingLevel.LOW, lastThinking)
    }
}
