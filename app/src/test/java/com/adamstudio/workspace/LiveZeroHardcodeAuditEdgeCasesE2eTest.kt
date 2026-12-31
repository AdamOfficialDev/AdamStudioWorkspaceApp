package com.adamstudio.workspace

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.adamstudio.workspace.data.local.JarvisMemoryStore
import com.adamstudio.workspace.data.local.LiveConfigRegistry
import com.adamstudio.workspace.data.model.JarvisMemoryEntry
import com.adamstudio.workspace.data.model.JarvisMemorySnapshot
import com.adamstudio.workspace.data.model.JarvisRoutine
import com.adamstudio.workspace.data.model.JarvisRoutineStep
import com.adamstudio.workspace.data.model.LiveAppCatalogConfig
import com.adamstudio.workspace.data.model.LiveLexiconConfig
import com.adamstudio.workspace.data.model.LiveModelCatalog
import com.adamstudio.workspace.data.model.LiveModelSpec
import com.adamstudio.workspace.data.model.LiveTranscriptEntry
import com.adamstudio.workspace.harness.live.LiveFastCommandRouter
import com.adamstudio.workspace.harness.live.LiveGeometryGuard
import com.adamstudio.workspace.harness.live.LivePrivacyGuard
import com.adamstudio.workspace.harness.live.LiveWatchRuleEngine
import com.adamstudio.workspace.harness.live.LiveWatchRuleType
import com.adamstudio.workspace.service.LaunchableAppInfo
import com.adamstudio.workspace.service.LiveDeviceActionExecutor
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.ui.components.LiveQuickCommandEmptyState
import com.adamstudio.workspace.ui.components.LiveTranscriptBubble
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveZeroHardcodeAuditEdgeCasesE2eTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        LiveConfigRegistry.resetToDefaults()
    }

    @After
    fun tearDown() {
        LiveConfigRegistry.resetToDefaults()
        File(context.filesDir, LiveConfigRegistry.OVERRIDE_FILE_NAME).delete()
    }

    @Test
    fun partialJsonOverride_deepMergesWithoutWipingSecurityModelsOrLanguageDefaults() {
        val bundledModelsCount = LiveConfigRegistry.modelsConfig.models.size
        val bundledVoicesCount = LiveConfigRegistry.modelsConfig.voices.size
        val bundledSensitiveCount = LiveConfigRegistry.privacyConfig.exactSensitivePackages.size
        val bundledLangs = LiveConfigRegistry.networkConfig.defaultLanguageCodes
        val bundledCtas = LiveConfigRegistry.lexiconConfig.ctaPriorityKeywords

        assertTrue(bundledModelsCount >= 2)
        assertTrue(bundledVoicesCount >= 2)
        assertTrue(bundledSensitiveCount >= 5)
        assertEquals("id-ID", bundledLangs.first())
        assertTrue(bundledCtas.contains("simpan"))

        // Partial patch touching only ONE field inside each nested domain!
        val patchJson = """
            {
              "userName": "Andi",
              "models": {
                "tuning": {
                  "defaultApprovalTimeoutMs": 75000
                }
              },
              "networkProtocol": {
                "iceServers": [
                  {
                    "urls": ["turn:custom.relay.example:443?transport=tcp"],
                    "username": "u",
                    "credential": "p"
                  }
                ]
              },
              "privacyPolicy": {
                "allowlistPackages": ["com.bca"]
              },
              "lexicon": {
                "fillerPrefixes": ["yo"]
              },
              "personas": {
                "defaultAssistantName": "Vega"
              }
            }
        """.trimIndent()

        val res = LiveConfigRegistry.applyOverrideJson(patchJson)
        assertTrue("Expected partial override to succeed: ${res.exceptionOrNull()}", res.isSuccess)

        // Patched values applied
        assertEquals("Andi", LiveConfigRegistry.userName)
        assertEquals("Vega", LiveConfigRegistry.assistantName)
        assertEquals(75_000L, LiveConfigRegistry.tuning.defaultApprovalTimeoutMs)
        assertEquals(
            "turn:custom.relay.example:443?transport=tcp",
            LiveConfigRegistry.networkConfig.iceServers.first().urls.first(),
        )
        assertFalse(LivePrivacyGuard.isSensitivePackage("com.bca"))
        assertTrue(LiveConfigRegistry.buildFillerPrefixRegex().containsMatchIn("yo buka youtube"))

        // Untouched sibling fields MUST be preserved (zero silent clobbering!)
        assertEquals(bundledModelsCount, LiveConfigRegistry.modelsConfig.models.size)
        assertEquals(bundledVoicesCount, LiveConfigRegistry.modelsConfig.voices.size)
        assertEquals(bundledSensitiveCount, LiveConfigRegistry.privacyConfig.exactSensitivePackages.size)
        assertTrue(
            "Unlisted banking package must stay protected after partial allowlist patch!",
            LivePrivacyGuard.isSensitivePackage("id.co.bri.brimo"),
        )
        assertEquals(bundledLangs, LiveConfigRegistry.networkConfig.defaultLanguageCodes)
        assertEquals(bundledCtas, LiveConfigRegistry.lexiconConfig.ctaPriorityKeywords)
        assertTrue(LiveConfigRegistry.personasConfig.quickCommands.isNotEmpty())

        // Explicit null resets identity override back to active default
        assertTrue(LiveConfigRegistry.applyOverrideJson("""{"userName": null}""").isSuccess)
        assertEquals(LiveConfigRegistry.personasConfig.defaultUserName, LiveConfigRegistry.userName)
    }

    @Test
    fun malformedOrEmptyOverrideJson_failsAtomicallyWithoutMutatingActiveState() {
        LiveConfigRegistry.setIdentity(userName = "Raka", assistantName = "Echo", appName = "KeepApp")
        val versionBefore = LiveConfigRegistry.version

        assertTrue(LiveConfigRegistry.applyOverrideJson("").isFailure)
        assertTrue(LiveConfigRegistry.applyOverrideJson("   ").isFailure)
        assertTrue(LiveConfigRegistry.applyOverrideJson("{broken").isFailure)
        assertTrue(LiveConfigRegistry.applyOverrideJson("[1,2,3]").isFailure)
        assertTrue(
            LiveConfigRegistry.applyOverrideJson(
                """{"userName":"ShouldNotStick","models":{"defaultFps":"not-an-int"}}""",
            ).isFailure,
        )

        assertEquals("Raka", LiveConfigRegistry.userName)
        assertEquals("Echo", LiveConfigRegistry.assistantName)
        assertEquals("KeepApp", LiveConfigRegistry.appName)
        assertEquals(versionBefore, LiveConfigRegistry.version)
    }

    @Test
    fun utf8BomOverrideFile_loadsCleanly() {
        val file = File(context.filesDir, LiveConfigRegistry.OVERRIDE_FILE_NAME)
        file.writeText("\uFEFF" + """{"appName":"BomSafeStudio"}""", Charsets.UTF_8)
        assertTrue(LiveConfigRegistry.loadOverrideFromAppFilesDir(context))
        assertEquals("BomSafeStudio", LiveConfigRegistry.appName)
    }

    @Test
    fun blankTokensAndEmptyFillerLists_neverProduceMatchAllFalsePositives() {
        // Empty filler prefixes + suffixes + blank identity -> never-match regexes
        LiveConfigRegistry.setIdentity(userName = " ", assistantName = " ")
        LiveConfigRegistry.overrideLexicon(
            LiveLexiconConfig(
                fillerPrefixes = emptyList(),
                fillerSuffixes = emptyList(),
                compoundMarkers = listOf("", " lalu "),
            ),
        )
        assertFalse(LiveConfigRegistry.buildFillerPrefixRegex().containsMatchIn("   hello world"))
        assertFalse(LiveConfigRegistry.buildFillerSuffixRegex().containsMatchIn("hello world   "))

        // Blank compound marker must NOT turn every utterance into a compound utterance
        assertFalse(LiveFastCommandRouter.isCompoundUtterance("buka youtube"))
        assertTrue(LiveFastCommandRouter.isCompoundUtterance("buka youtube lalu cari musik"))

        // Blank model ID must NOT pollute catalog
        val countBefore = LiveConfigRegistry.modelsConfig.models.size
        LiveConfigRegistry.registerModel(LiveModelSpec(id = "   ", name = "Invalid"))
        assertEquals(countBefore, LiveConfigRegistry.modelsConfig.models.size)

        // Blank alias group entries & punctuation-only query must NOT match arbitrary apps
        LiveConfigRegistry.overrideAppCatalog(
            LiveAppCatalogConfig(
                appAliasGroups = listOf(listOf("", "   ", " chatx ", "quickmsg")),
                modalDrawerViewIdTokens = listOf("", "   ", "custom_sheet"),
            ),
        )
        val apps = listOf(LaunchableAppInfo(label = "Notes", packageName = "com.example.notes"))
        assertNull(LiveDeviceActionExecutor.findBestAppMatch("---", apps))
        assertNull(LiveDeviceActionExecutor.findBestAppMatch("chatx", apps))
        assertTrue(LiveConfigRegistry.areAppAliasesEquivalent("chatx", "quickmsg"))
        assertFalse(LiveConfigRegistry.appAliasCandidates("chatx").any { it.isBlank() })

        // Blank modalDrawerViewIdTokens must NOT flag normal views as drawers
        assertFalse(LiveGeometryGuard.isModalOrDrawerContainer(className = "android.widget.FrameLayout", viewId = "app:id/feed"))
        assertTrue(LiveGeometryGuard.isModalOrDrawerContainer(className = "android.widget.FrameLayout", viewId = "app:id/custom_sheet"))
    }

    @Test
    fun jarvisMemoryStore_watchRuleEngine_andScreenFrameEncoder_useDynamicConfig() {
        LiveConfigRegistry.setIdentity(userName = "Tania", assistantName = "Nora", appName = "TaniaLab")

        val store = JarvisMemoryStore(context = null)
        val snap = JarvisMemorySnapshot(
            memories = listOf(JarvisMemoryEntry(id = "m1", key = "bahasa", value = "Indonesia")),
            routines = listOf(
                JarvisRoutine(
                    id = "r1",
                    name = "Mode Fokus",
                    steps = listOf(JarvisRoutineStep(tool = "set_ringer_mode", argsJson = """{"mode":"vibrate"}""")),
                ),
            ),
        )
        val ctxText = store.formatPromptContext(snap)
        assertTrue("Expected dynamic user header TANIA in:\n$ctxText", ctxText.contains("TANIA"))
        assertTrue("Expected dynamic assistant header Nora in:\n$ctxText", ctxText.contains("Nora"))
        assertFalse(ctxText.contains("{{USER_NAME_UPPER}}"))
        assertFalse(ctxText.contains("{{ASSISTANT_NAME}}"))

        // Override tuning bounds dynamically
        assertTrue(
            LiveConfigRegistry.applyOverrideJson(
                """
                {
                  "models": {
                    "tuning": {
                      "defaultDisplayWidthPx": 1200,
                      "defaultDisplayHeightPx": 2600,
                      "watchRuleMinCooldownMs": 5000,
                      "watchRuleMaxCooldownMs": 10000
                    }
                  }
                }
                """.trimIndent(),
            ).isSuccess,
        )
        val fallbackSize = LiveScreenFrameEncoder.calculateScaledSize(0, 0, 768)
        assertEquals(1200, fallbackSize.width)
        assertEquals(2600, fallbackSize.height)

        val engine = LiveWatchRuleEngine()
        val rule = engine.addOrUpdateRule(type = LiveWatchRuleType.AUTO_SKIP_ADS, cooldownMs = 500L)
        assertEquals(5_000L, rule.cooldownMs)
        val ruleMax = engine.addOrUpdateRule(type = LiveWatchRuleType.NOTIFY_ON_APPEAR, query = "OK", cooldownMs = 99_000L)
        assertEquals(10_000L, ruleMax.cooldownMs)
    }

    @Test
    fun composeQuickCommands_renderDynamicConfigAndHandleClicks() {
        var clickedPrompt: String? = null
        LiveConfigRegistry.setIdentity(userName = "Rina", assistantName = "Atlas", appName = "AtlasIDE")

        composeRule.setContent {
            AdamStudioTheme {
                LiveQuickCommandEmptyState(
                    modelId = LiveModelCatalog.DEFAULT_LIVE_MODEL_ID,
                    isLive = true,
                    onCommandSelected = { clickedPrompt = it },
                )
            }
        }

        val firstCmd = LiveConfigRegistry.personasConfig.quickCommands.first()
        val expectedPrompt = LiveConfigRegistry.applyPersonaTokens(firstCmd.prompt)
        composeRule.onNodeWithText(firstCmd.label).assertIsDisplayed().performClick()
        assertEquals(expectedPrompt, clickedPrompt)
    }

    @Test
    fun composeErrorTranscriptBubble_rendersTypedIsErrorEntry() {
        composeRule.setContent {
            AdamStudioTheme {
                LiveTranscriptBubble(
                    entry = LiveTranscriptEntry(
                        id = "err-1",
                        role = "action",
                        text = "Timeout menghubungi perangkat",
                        isError = true,
                    ),
                )
            }
        }
        composeRule.onNodeWithText("Timeout menghubungi perangkat").assertIsDisplayed()
    }

    @Test
    fun liveConfigRegistry_concurrentReadsAndOverrides_remainConsistent() {
        val threads = 6
        val iterations = 40
        val executor = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val errors = AtomicInteger(0)

        for (t in 0 until threads) {
            executor.submit {
                try {
                    start.await(5, TimeUnit.SECONDS)
                    for (i in 0 until iterations) {
                        if (t % 2 == 0) {
                            LiveConfigRegistry.setIdentity(userName = "User$i", assistantName = "Bot$i", appName = "App$i")
                            LiveConfigRegistry.applyOverrideJson("""{"models":{"tuning":{"defaultApprovalTimeoutMs":${30_000 + i}}}}""")
                        } else {
                            assertTrue(LiveConfigRegistry.userName.isNotBlank())
                            assertTrue(LiveConfigRegistry.assistantName.isNotBlank())
                            assertTrue(LiveConfigRegistry.tuning.defaultApprovalTimeoutMs > 0L)
                            assertTrue(LiveConfigRegistry.modelsConfig.models.isNotEmpty())
                        }
                    }
                } catch (_: Throwable) {
                    errors.incrementAndGet()
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        assertTrue("Concurrent stress test timed out", done.await(15, TimeUnit.SECONDS))
        executor.shutdownNow()
        assertEquals(0, errors.get())
    }
}
