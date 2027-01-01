package com.adamstudio.workspace

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.LiveAppCatalogConfig
import com.adamstudio.workspace.data.model.LiveConnectionState
import com.adamstudio.workspace.data.model.LiveFailureKind
import com.adamstudio.workspace.data.model.LiveIceServerSpec
import com.adamstudio.workspace.data.model.LiveInteractionMode
import com.adamstudio.workspace.data.model.LiveLexiconConfig
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveModelSpec
import com.adamstudio.workspace.data.model.LiveNetworkBadgeTier
import com.adamstudio.workspace.data.model.LiveNetworkQuality
import com.adamstudio.workspace.data.model.LivePersonaStyle
import com.adamstudio.workspace.data.model.LivePrivacyPolicyConfig
import com.adamstudio.workspace.data.model.LiveProtocolMode
import com.adamstudio.workspace.data.model.LiveSessionConfig
import com.adamstudio.workspace.data.model.LiveSessionUiState
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.data.model.LiveTransportMode
import com.adamstudio.workspace.data.remote.GeminiLiveInteractionsProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveProtocol
import com.adamstudio.workspace.data.remote.GeminiLiveWebRtcProtocol
import com.adamstudio.workspace.harness.live.LivePrivacyGuard
import com.adamstudio.workspace.harness.live.LivePromptCatalog
import com.adamstudio.workspace.harness.live.LiveToolRegistry
import com.adamstudio.workspace.service.LaunchableAppInfo
import com.adamstudio.workspace.service.LiveBalGuard
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveOverlayFormatter
import com.adamstudio.workspace.service.LivePersonalSenseTools
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveZeroHardcodeComprehensiveE2eTest {

    private val lenientJson = Json { ignoreUnknownKeys = true }
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        LiveConfigRegistry.resetToDefaults()
        LiveBalGuard.isAppInForegroundOverride = null
        LiveBalGuard.canDrawOverlaysOverride = null
        LiveBalGuard.accessibilityServiceOverride = null
    }

    @After
    fun tearDown() {
        LiveConfigRegistry.resetToDefaults()
        LiveBalGuard.isAppInForegroundOverride = null
        LiveBalGuard.canDrawOverlaysOverride = null
        LiveBalGuard.accessibilityServiceOverride = null
        File(context.filesDir, LiveConfigRegistry.OVERRIDE_FILE_NAME).delete()
    }

    @Test
    fun allSixBundledJsonConfigs_loadCleanlyWithNonEmptyCatalogs() {
        assertTrue(LiveConfigRegistry.modelsConfig.models.isNotEmpty())
        assertTrue(LiveConfigRegistry.modelsConfig.voices.isNotEmpty())
        assertTrue(LiveConfigRegistry.modelsConfig.transports.isNotEmpty())
        assertTrue(LiveConfigRegistry.modelsConfig.fpsOptions.isNotEmpty())
        assertTrue(LiveConfigRegistry.modelsConfig.jpegQualityOptions.isNotEmpty())
        assertTrue(LiveConfigRegistry.modelsConfig.maxFrameEdgeOptions.isNotEmpty())
        assertTrue(LiveConfigRegistry.personasConfig.personas.isNotEmpty())
        assertTrue(LiveConfigRegistry.personasConfig.interactionModes.isNotEmpty())
        assertTrue(LiveConfigRegistry.personasConfig.quickCommands.isNotEmpty())
        assertTrue(LiveConfigRegistry.networkConfig.iceServers.isNotEmpty())
        assertTrue(LiveConfigRegistry.networkConfig.defaultLanguageCodes.isNotEmpty())
        assertTrue(LiveConfigRegistry.privacyConfig.exactSensitivePackages.isNotEmpty())
        assertTrue(LiveConfigRegistry.privacyConfig.packageSegmentTokens.isNotEmpty())
        assertTrue(LiveConfigRegistry.appCatalogConfig.appAliasGroups.isNotEmpty())
        assertTrue(LiveConfigRegistry.lexiconConfig.ctaPriorityKeywords.isNotEmpty())
        assertTrue(LiveConfigRegistry.lexiconConfig.nonDismissLabels.isNotEmpty())
        assertTrue(LiveConfigRegistry.lexiconConfig.genericPlaceholderPhrases.isNotEmpty())
    }

    @Test
    fun runtimeOverrideJsonAndFileOverride_applyDynamicallyAndResetCleanly() {
        val defaultUser = LiveConfigRegistry.userName
        val defaultAssistant = LiveConfigRegistry.assistantName
        val defaultApp = LiveConfigRegistry.appName

        val overrideJson = """
            {
              "userName": "Budi",
              "assistantName": "F.R.I.D.A.Y.",
              "appName": "Nova Studio",
              "languageCodes": ["ja-JP", "en-US"],
              "models": {
                "defaultModelId": "gemini-live-future-9",
                "duplexModelId": "gemini-live-duplex-9",
                "defaultVoiceName": "Leda",
                "models": [
                  {
                    "id": "gemini-live-future-9",
                    "name": "Gemini Future 9",
                    "description": "Dynamic test model",
                    "badge": "TEST",
                    "wsProtocol": "LIVE_INTERACTIONS",
                    "supportsInteractionsWebRtc": true,
                    "supportsTextInput": true
                  }
                ],
                "voices": ["Leda", "Zephyr"],
                "tuning": {
                  "defaultApprovalTimeoutMs": 90000,
                  "defaultDisplayWidthPx": 1440,
                  "defaultDisplayHeightPx": 3200
                }
              }
            }
        """.trimIndent()

        val result = LiveConfigRegistry.applyOverrideJson(overrideJson)
        assertTrue(result.isSuccess)
        assertEquals("Budi", LiveConfigRegistry.userName)
        assertEquals("F.R.I.D.A.Y.", LiveConfigRegistry.assistantName)
        assertEquals("Nova Studio", LiveConfigRegistry.appName)
        assertEquals(listOf("ja-JP", "en-US"), LiveConfigRegistry.resolveLanguageCodes())
        assertEquals("gemini-live-future-9", LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)
        assertEquals(LiveProtocolMode.LIVE_INTERACTIONS, LiveModelCatalog.protocolForModel("gemini-live-future-9"))
        assertTrue(LiveModelCatalog.supportsInteractionsWebRtc("gemini-live-future-9"))
        assertEquals(90_000L, LiveConfigRegistry.tuning.defaultApprovalTimeoutMs)
        assertEquals(1440, LiveConfigRegistry.tuning.defaultDisplayWidthPx)

        // File override path
        LiveConfigRegistry.resetToDefaults()
        assertEquals(defaultUser, LiveConfigRegistry.userName)
        assertEquals(defaultAssistant, LiveConfigRegistry.assistantName)
        assertEquals(defaultApp, LiveConfigRegistry.appName)

        val overrideFile = File(context.filesDir, LiveConfigRegistry.OVERRIDE_FILE_NAME)
        overrideFile.writeText("""{"userName":"Siti","assistantName":"Juno","appName":"Echo IDE"}""")
        assertTrue(LiveConfigRegistry.loadOverrideFromAppFilesDir(context))
        assertEquals("Siti", LiveConfigRegistry.userName)
        assertEquals("Juno", LiveConfigRegistry.assistantName)
        assertEquals("Echo IDE", LiveConfigRegistry.appName)

        // Reset leaves zero stale state
        LiveConfigRegistry.resetToDefaults()
        assertEquals(defaultUser, LiveConfigRegistry.userName)
        assertEquals(defaultAssistant, LiveConfigRegistry.assistantName)
        assertEquals(defaultApp, LiveConfigRegistry.appName)
        assertEquals("gemini-live-duplex-1", LiveModelCatalog.DEFAULT_LIVE_MODEL_ID)
    }

    @Test
    fun modelCatalog_registerModelAndDualTransportMatrix_followConfig() {
        assertEquals(LiveProtocolMode.BIDI_GENERATE_CONTENT, LiveModelCatalog.protocolForModel("gemini-live-1"))
        assertEquals(LiveProtocolMode.LIVE_INTERACTIONS, LiveModelCatalog.protocolForModel("gemini-live-duplex-1"))
        assertTrue(LiveModelCatalog.supportsInteractionsWebRtc("gemini-live-1"))
        assertFalse(LiveModelCatalog.supportsInteractionsWebRtc("gemini-3.8-live"))

        // Register a brand-new future model at runtime without rebuilding
        LiveConfigRegistry.registerModel(
            LiveModelSpec(
                id = "gemini-custom-ultra-live",
                name = "Ultra Live",
                description = "Runtime-registered model",
                badge = "NEW",
                wsProtocol = LiveProtocolMode.LIVE_INTERACTIONS.name,
                supportsInteractionsWebRtc = true,
                supportsTextInput = false,
            ),
        )
        assertTrue(LiveModelCatalog.isPresetLiveModel("gemini-custom-ultra-live"))
        assertEquals(LiveProtocolMode.LIVE_INTERACTIONS, LiveModelCatalog.protocolForModel("gemini-custom-ultra-live"))
        assertTrue(LiveModelCatalog.supportsInteractionsWebRtc("gemini-custom-ultra-live"))
        assertFalse(LiveModelCatalog.supportsTextInput("gemini-custom-ultra-live"))
    }

    @Test
    fun promptCatalogAndToolRegistry_resolveDynamicToolCountAndIdentityTokens() {
        val toolCount = LiveToolRegistry.DESCRIPTORS.size
        LiveConfigRegistry.setIdentity(
            userName = "Rina",
            assistantName = "Orion",
            appName = "OrbitLab",
        )

        val prompt = LivePromptCatalog.buildSystemInstruction(
            personaStyle = LivePersonaStyle.JARVIS_ADAM,
            interactionMode = LiveInteractionMode.KENDALI,
        )
        assertTrue("Expected dynamic tool count '$toolCount TOOLS'", prompt.contains("$toolCount TOOLS"))
        assertTrue(prompt.contains("Rina"))
        assertTrue(prompt.contains("Orion"))
        assertTrue(prompt.contains("OrbitLab"))
        assertFalse(prompt.contains("{{USER_NAME}}"))
        assertFalse(prompt.contains("{{ASSISTANT_NAME}}"))
        assertFalse(prompt.contains("{{APP_NAME}}"))
        assertFalse(prompt.contains("{{TOOL_COUNT}}"))

        // Check both WebSocket & Interactions tool declaration exports resolve tokens dynamically
        val bidiTools = GeminiLiveProtocol.buildDeviceControlToolsJson()
        val bidiRaw = bidiTools.toString()
        assertTrue(bidiRaw.contains("OrbitLab"))
        assertTrue(bidiRaw.contains("Orion"))
        assertTrue(bidiRaw.contains("Rina"))
        assertFalse(bidiRaw.contains("{{APP_NAME}}"))
        assertFalse(bidiRaw.contains("{{ASSISTANT_NAME}}"))
        assertFalse(bidiRaw.contains("{{USER_NAME}}"))

        val interactionsTools = GeminiLiveInteractionsProtocol.buildToolsJsonArray()
        val interactionsRaw = interactionsTools.toString()
        assertTrue(interactionsRaw.contains("OrbitLab"))
        assertTrue(interactionsRaw.contains("Orion"))
        assertTrue(interactionsRaw.contains("Rina"))
        assertFalse(interactionsRaw.contains("{{APP_NAME}}"))
        assertFalse(interactionsRaw.contains("{{ASSISTANT_NAME}}"))
        assertFalse(interactionsRaw.contains("{{USER_NAME}}"))
    }

    @Test
    fun geminiLiveProtocol_languageCodesHonorDefaultConfigAndOverride() {
        val defaultSetup = JSONObject(
            GeminiLiveProtocol.buildSetupJson(
                LiveSessionConfig(modelId = "gemini-live-1", voiceName = "Puck"),
            ),
        )
        val defaultLangs = defaultSetup.getJSONObject("setup")
            .getJSONObject("inputAudioTranscription")
            .getJSONArray("languageCodes")
        assertEquals("id-ID", defaultLangs.getString(0))

        // Explicit per-session override
        val explicitSetup = JSONObject(
            GeminiLiveProtocol.buildSetupJson(
                LiveSessionConfig(
                    modelId = "gemini-live-1",
                    voiceName = "Puck",
                    languageCodes = listOf("fr-FR", "en-GB"),
                ),
            ),
        )
        val explicitLangs = explicitSetup.getJSONObject("setup")
            .getJSONObject("inputAudioTranscription")
            .getJSONArray("languageCodes")
        assertEquals("fr-FR", explicitLangs.getString(0))
        assertEquals("en-GB", explicitLangs.getString(1))

        // Global runtime override
        LiveConfigRegistry.setLanguageCodes(listOf("ko-KR"))
        val overrideCodes = LiveConfigRegistry.resolveLanguageCodes(preferredLocale = Locale.US)
        assertEquals(listOf("ko-KR"), overrideCodes)
    }

    @Test
    fun webrtcProtocol_dynamicIceServersAndRtpBudgetAndQualityThresholds() {
        val customIce = listOf(
            LiveIceServerSpec(
                urls = listOf("turn:relay.example.com:443?transport=tcp"),
                username = "test-user",
                credential = "test-pass",
            ),
        )
        LiveConfigRegistry.setIceServers(customIce)
        assertEquals(1, GeminiLiveWebRtcProtocol.DEFAULT_ICE_SERVERS.size)
        assertEquals("turn:relay.example.com:443?transport=tcp", GeminiLiveWebRtcProtocol.DEFAULT_STUN_SERVERS.first())

        val goodBudget = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(
            fps = 2,
            maxEdgePx = 768,
            quality = LiveNetworkQuality.GOOD,
        )
        val poorBudget = GeminiLiveWebRtcProtocol.computeVideoRtpBudget(
            fps = 2,
            maxEdgePx = 768,
            quality = LiveNetworkQuality.POOR,
        )
        assertTrue(poorBudget.maxBitrateBps < goodBudget.maxBitrateBps)
        assertEquals(LiveNetworkQuality.POOR, GeminiLiveWebRtcProtocol.classifyNetworkQuality(packetsLostDelta = 99, packetsRecvDelta = 100, jitterMs = 200))
        assertEquals(LiveNetworkQuality.GOOD, GeminiLiveWebRtcProtocol.classifyNetworkQuality(packetsLostDelta = 0, packetsRecvDelta = 100, jitterMs = 5))
    }

    @Test
    fun privacyGuard_dynamicAllowlistAndDenylistOverrideDefaults() {
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.bca"))
        assertFalse(LivePrivacyGuard.isSensitivePackage("com.example.customvault"))

        LiveConfigRegistry.overridePrivacyPolicy(
            LivePrivacyPolicyConfig(
                allowlistPackages = listOf("com.bca"),
                denylistPackages = listOf("com.example.customvault"),
                exactSensitivePackages = listOf("com.bank.demo"),
                packageSegmentTokens = listOf("secret"),
            ),
        )
        assertFalse(LivePrivacyGuard.isSensitivePackage("com.bca"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.example.customvault"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.bank.demo"))
        assertTrue(LivePrivacyGuard.isSensitivePackage("com.corp.secret.app"))
    }

    @Test
    fun singleSourceOfTruthParity_appAliasesLexiconOverlayAndLegacyJson() {
        // App alias parity
        LiveConfigRegistry.overrideAppCatalog(
            LiveAppCatalogConfig(
                appAliasGroups = listOf(listOf("chatx", "pesan cepat", "quickmsg")),
                knownDisplayLabels = mapOf("com.example.chatx" to "ChatX"),
            ),
        )
        assertTrue(LiveConfigRegistry.areAppAliasesEquivalent("chatx", "pesan cepat"))
        val match = LiveDeviceActionExecutor.findBestAppMatch(
            query = "quickmsg",
            apps = listOf(LaunchableAppInfo(label = "ChatX", packageName = "com.example.chatx")),
        )
        assertNotNull(match)
        assertEquals("com.example.chatx", match?.packageName)

        // Reset to inspect bundled lexicon superset
        LiveConfigRegistry.resetToDefaults()
        val ctas = LiveConfigRegistry.lexiconConfig.ctaPriorityKeywords
        assertTrue(ctas.contains("ok"))
        assertTrue(ctas.contains("save"))
        assertTrue(ctas.contains("simpan"))

        // Lexicon override updates filler prefix regex dynamically
        LiveConfigRegistry.overrideLexicon(
            LiveLexiconConfig(
                fillerPrefixes = listOf("hey"),
                fillerSuffixes = listOf("please"),
            ),
        )
        assertTrue(LiveConfigRegistry.buildFillerPrefixRegex().containsMatchIn("hey buka youtube"))
        assertTrue(LiveConfigRegistry.buildFillerSuffixRegex().containsMatchIn("buka youtube please"))

        // Overlay formatter typed qualityTier + preserved display text
        val poorSnap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                activeTransportMode = LiveTransportMode.WEBRTC,
                webRtcQuality = LiveNetworkQuality.POOR,
            ),
        )
        assertEquals(LiveNetworkBadgeTier.POOR, poorSnap.qualityTier)
        assertEquals("UDP Lemah", poorSnap.qualityBadge)

        val goodSnap = LiveOverlayFormatter.buildSnapshot(
            LiveSessionUiState(
                connectionState = LiveConnectionState.LIVE,
                activeTransportMode = LiveTransportMode.WEBRTC,
                webRtcQuality = LiveNetworkQuality.GOOD,
            ),
        )
        assertEquals(LiveNetworkBadgeTier.NONE, goodSnap.qualityTier)
        assertEquals("", goodSnap.qualityBadge)

        // Typed failure enum contract
        assertEquals("APP_SWITCHED", LiveFailureKind.APP_SWITCHED.name)

        // Legacy persisted JSON without isError deserializes cleanly
        val legacyJson = """{"id":"t1","role":"action","text":"Gagal klik tombol","timestamp":12345,"isFinal":true}"""
        val decoded = lenientJson.decodeFromString<LiveTranscriptEntry>(legacyJson)
        assertFalse(decoded.isError)
        assertEquals("Gagal klik tombol", decoded.text)
    }

    @Test
    fun balGuardAndPersonalSenseTools_useDynamicAppAndUserIdentity() = runBlocking {
        LiveConfigRegistry.setIdentity(userName = "Dewi", assistantName = "Aria", appName = "MyCustomApp")
        LiveBalGuard.isAppInForegroundOverride = { false }
        LiveBalGuard.canDrawOverlaysOverride = { false }
        LiveBalGuard.accessibilityServiceOverride = { null }

        val balRes = LiveBalGuard.launchActivitySafely(context, Intent("android.intent.action.MAIN"), "YouTube")
        assertFalse(balRes.ok)
        assertTrue(balRes.blockedByBal)
        assertTrue(balRes.error.contains("MyCustomApp"))
        assertFalse(balRes.error.contains("Adam Studio"))

        val contactsRes = LivePersonalSenseTools.findContacts(context, "Budi", limit = 5)
        assertFalse(contactsRes.responseJson.optBoolean("ok", true))
        val err = contactsRes.responseJson.optString("error")
        assertTrue("Expected dynamic user name Dewi in error: $err", err.contains("Dewi"))
    }

    @Test
    fun androidColorAndStringResources_resolveCleanly() {
        val colorIds = listOf(
            R.color.live_overlay_surface_dark,
            R.color.live_overlay_surface_elevated,
            R.color.live_overlay_secondary,
            R.color.live_overlay_border,
            R.color.live_overlay_border_soft,
            R.color.live_overlay_text_primary,
            R.color.live_overlay_text_muted,
            R.color.live_overlay_emerald,
            R.color.live_overlay_emerald_soft,
            R.color.live_overlay_jarvis_cyan,
            R.color.live_overlay_speaking,
            R.color.live_overlay_action_violet,
            R.color.live_overlay_amber,
            R.color.live_overlay_amber_soft,
            R.color.live_overlay_primary,
            R.color.live_overlay_primary_soft,
            R.color.live_overlay_primary_border,
            R.color.live_overlay_destructive,
            R.color.live_overlay_destructive_soft,
            R.color.live_cursor_stroke,
            R.color.live_cursor_core,
            R.color.live_cursor_glow,
            R.color.live_cursor_success_ring,
            R.color.live_cursor_error_ring,
            R.color.live_cursor_annotation_cyan,
            R.color.live_cursor_annotation_amber,
            R.color.live_cursor_crosshair,
            R.color.live_cursor_label_bg,
            R.color.live_cursor_label_text,
        )
        for (id in colorIds) {
            val resolved = ContextCompat.getColor(context, id)
            assertTrue("Expected non-zero color for $id", resolved != 0)
        }

        val stringIds = listOf(
            R.string.live_hud_badge_online,
            R.string.live_hud_badge_offline,
            R.string.live_hud_title_default,
            R.string.live_role_assistant,
            R.string.live_role_user,
            R.string.live_role_action,
            R.string.live_role_approval,
            R.string.live_role_status,
            R.string.live_sheet_input_placeholder,
            R.string.live_settings_model_placeholder,
            R.string.live_notification_listener_label,
        )
        for (id in stringIds) {
            assertTrue("Expected non-blank string for $id", context.getString(id).isNotBlank())
        }
    }
}
