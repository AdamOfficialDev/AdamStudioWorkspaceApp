package com.adamstudio.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.JS_DOM_CONTRAST_AND_PLACEHOLDER
import com.adamstudio.workspace.data.remote.buildSmartScreenshotRunnerJs
import com.adamstudio.workspace.domain.WebAssetGenerator
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.domain.resolveDesignArchetypePreset
import com.adamstudio.workspace.ui.sheets.workspace.IdeViewport
import com.adamstudio.workspace.ui.sheets.workspace.WorkspacePreviewTab
import com.adamstudio.workspace.ui.sheets.workspace.buildLocalStaticPreviewHtml
import com.adamstudio.workspace.ui.sheets.workspace.buildViewportScaleJs
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class ModernWebsiteBlueprintUpgradeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun designArchetypes_generateDistinctFontsTokensFaviconsAndMetadataAcrossTemplates() {
        val archetypes = listOf(
            "neutral" to "#18181b",
            "editorial-serif" to "Fraunces",
            "precision-saas" to "Space Grotesk",
            "warm-organic" to "Lora",
            "swiss-grid" to "Syne",
            "fintech-dark" to "Manrope",
            "playful-consumer" to "Bricolage Grotesque",
        )
        for ((archetype, marker) in archetypes) {
            val preset = resolveDesignArchetypePreset(archetype)
            assertEquals(archetype, preset.id)

            val (ws, _) = WorkspaceEngine.initProjectTemplate(
                WorkspaceEngine.createEmptyWorkspace(),
                "vite-react-ts",
                "Brand $archetype",
                designArchetype = archetype,
            )
            val css = ws.files["src/index.css"]?.content.orEmpty()
            val html = ws.files["index.html"]?.content.orEmpty()
            val favicon = ws.files["public/favicon.svg"]?.content.orEmpty()

            assertTrue("Missing marker '$marker' in $archetype CSS", css.contains(marker) || css.contains(marker.lowercase()))
            assertTrue("Missing og:title in $archetype", html.contains("property=\"og:title\""))
            assertTrue("Missing twitter:card in $archetype", html.contains("name=\"twitter:card\""))
            assertTrue("Missing favicon link in $archetype", html.contains("favicon.svg"))
            assertTrue("Missing SVG favicon file in $archetype", favicon.contains("<svg"))
        }

        val (nextWs, _) = WorkspaceEngine.initProjectTemplate(
            WorkspaceEngine.createEmptyWorkspace(),
            "nextjs-app",
            "Atelier Vogue",
            designArchetype = "editorial-serif",
        )
        val layout = nextWs.files["src/app/layout.tsx"]?.content.orEmpty()
        assertTrue(layout.contains("Fraunces"))
        assertTrue(layout.contains("openGraph"))
        assertTrue(layout.contains("twitter"))
        assertTrue(layout.contains("favicon.svg"))
        assertTrue(nextWs.files.containsKey("public/favicon.svg"))

        val (fsWs, _) = WorkspaceEngine.initProjectTemplate(
            WorkspaceEngine.createEmptyWorkspace(),
            "fullstack-vite-express",
            "LedgerFlow",
            designArchetype = "fintech-dark",
        )
        val fsPkg = JSONObject(fsWs.files["package.json"]?.content.orEmpty())
        assertEquals("node --import tsx server/index.ts", fsPkg.getJSONObject("scripts").getString("start"))
        assertFalse(fsWs.files["package.json"]?.content.orEmpty().contains("--loader tsx"))
    }

    @Test
    fun smartScreenshotAndContrastAudit_supportDualThemeLowerScrollAndModernCssColors() {
        val withVariants = buildSmartScreenshotRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            vpJson = """["desktop","mobile"]""",
            captureScope = "auto",
            selector = null,
            textTarget = null,
            scrollPercent = null,
            actionsJson = "[]",
            auditVariants = true,
        )
        assertTrue(withVariants.contains("desktop_alt_theme"))
        assertTrue(withVariants.contains("desktop_lower"))
        assertTrue(withVariants.contains("await page.evaluate((allowGradients) => {"))
        assertTrue(withVariants.contains("data-adam-theme-probe"))

        val withoutVariants = buildSmartScreenshotRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            vpJson = """["desktop","mobile"]""",
            captureScope = "auto",
            selector = null,
            textTarget = null,
            scrollPercent = null,
            actionsJson = "[]",
            auditVariants = false,
        )
        assertTrue(withoutVariants.contains("const auditVariants = false;"))

        assertTrue(JS_DOM_CONTRAST_AND_PLACEHOLDER.contains("getColorCtx"))
        assertTrue(JS_DOM_CONTRAST_AND_PLACEHOLDER.contains("oklch"))
        assertTrue(JS_DOM_CONTRAST_AND_PLACEHOLDER.contains("color-mix"))
        assertTrue(JS_DOM_CONTRAST_AND_PLACEHOLDER.contains("extractGradientColorStops"))

        val tracker = BehavioralVerificationTracker()
        val payload = JSONObject()
            .put("ok", true)
            .put("phase", "check")
            .put(
                "captures",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("viewport", "desktop")
                            .put("horizontalOverflowPx", 0)
                            .put("rootTextLength", 420)
                            .put("brokenImageCount", 0)
                            .put("clsScore", 0.01)
                            .put("rawHtmlControlCount", 0)
                            .put("hasCustomScrollbar", true),
                    )
                    .put(
                        JSONObject()
                            .put("viewport", "desktop_alt_theme")
                            .put("horizontalOverflowPx", 0)
                            .put("rootTextLength", 420)
                            .put("brokenImageCount", 0)
                            .put("clsScore", 0.0)
                            .put("rawHtmlControlCount", 0)
                            .put("hasCustomScrollbar", true),
                    ),
            )
        tracker.recordToolOutcome(
            "sandbox_capture_screenshot",
            JSONObject().put("phase", "check"),
            AgentToolResult(true, payload),
            setOf("workspace_write_file"),
        )
        assertFalse(tracker.visualIssuesPendingInRun)
        assertTrue(tracker.browserQaPassedInRun)
    }

    @Test
    fun webAssetGeneratorAndHygieneEngines_handleNewMotifsDataUriAndHeadWarnings() {
        val fintechSolid = WebAssetGenerator.buildBespokeSvg(
            kind = "hero",
            prompt = "Fintech treasury banking wallet analytics",
            title = "PayPulse",
            allowGradients = false,
        )
        assertFalse(fintechSolid.contains("linearGradient"))
        assertFalse(fintechSolid.contains("radialGradient"))

        val workflowGrad = WebAssetGenerator.buildBespokeSvg(
            kind = "hero",
            prompt = "AI workflow automation pipeline orchestration",
            title = "FlowGrid",
            allowGradients = true,
        )
        val commerceGrad = WebAssetGenerator.buildBespokeSvg(
            kind = "hero",
            prompt = "Modern streetwear commerce catalog checkout",
            title = "Karya",
            allowGradients = true,
        )
        assertTrue(workflowGrad.contains("linearGradient"))
        assertTrue(commerceGrad.contains("linearGradient"))

        val fakeBase64Png = "data:image/png;base64," + "A".repeat(80)
        assertTrue(WorkspaceToolHelpers.isBinaryDataUriAsset("public/assets/hero.png", fakeBase64Png))
        assertTrue(
            WorkspaceToolHelpers.extractSymbolSpans("public/assets/hero.png", fakeBase64Png).isEmpty(),
        )

        val noHeadMetaWs = VirtualWorkspace(
            files = mapOf(
                "index.html" to WorkspaceFile(
                    "index.html",
                    "<!doctype html><html lang=\"id\"><head><meta name=\"description\" content=\"Toko\"><title>Toko Kopi</title></head><body><h1>Halo</h1></body></html>",
                    "html",
                ),
                "public/assets/hero.png" to WorkspaceFile("public/assets/hero.png", fakeBase64Png, "png"),
            ),
        )
        val warnReview = WorkspaceSelfReviewEngine.analyze(noHeadMetaWs)
        assertTrue(warnReview.ok)
        assertTrue(warnReview.warnings.any { it.contains("favicon", ignoreCase = true) })
        assertTrue(warnReview.warnings.any { it.contains("Open Graph", ignoreCase = true) })

        val polishedWs = VirtualWorkspace(
            files = mapOf(
                "index.html" to WorkspaceFile(
                    "index.html",
                    "<!doctype html><html lang=\"id\"><head><link rel=\"icon\" href=\"/favicon.svg\" /><meta name=\"description\" content=\"Toko\"><meta property=\"og:title\" content=\"Toko Kopi\"><meta name=\"twitter:card\" content=\"summary_large_image\"><title>Toko Kopi</title></head><body><h1>Halo</h1></body></html>",
                    "html",
                ),
                "public/favicon.svg" to WorkspaceFile("public/favicon.svg", "<svg/>", "svg"),
            ),
        )
        val cleanReview = WorkspaceSelfReviewEngine.analyze(polishedWs)
        assertFalse(cleanReview.warnings.any { it.contains("favicon", ignoreCase = true) })
        assertFalse(cleanReview.warnings.any { it.contains("Open Graph", ignoreCase = true) })
    }

    @Test
    fun localStaticPreviewAndDesktopViewportScale_inlineAssetsAndComposeUiWorks() {
        val (staticWs, _) = WorkspaceEngine.initProjectTemplate(
            WorkspaceEngine.createEmptyWorkspace(),
            "static-html",
            "Kopi Atelier",
            designArchetype = "warm-organic",
        )
        val inlined = buildLocalStaticPreviewHtml(staticWs.files)
        assertNotNull(inlined)
        assertTrue(inlined!!.contains("<style>"))
        assertTrue(inlined.contains("<script>"))
        assertTrue(inlined.contains("data:image/svg+xml;utf8,"))

        val desktopScaleJs = buildViewportScaleJs(IdeViewport.DESKTOP, 400f)
        assertTrue(desktopScaleJs.contains("width=1280"))
        assertTrue(desktopScaleJs.contains("0.3125"))
        val resetScaleJs = buildViewportScaleJs(IdeViewport.MOBILE, 400f)
        assertTrue(resetScaleJs.contains("__adamOrigViewport"))

        composeTestRule.setContent {
            AdamStudioTheme {
                WorkspacePreviewTab(
                    workspace = staticWs,
                    daytonaBusy = false,
                    hasDaytonaKey = false,
                    selectedPort = 5173,
                    onSelectPort = {},
                    onDeployPreview = {},
                    onFetchDevLogsAndOpenTerminal = {},
                    onOpenVmTab = {},
                    onCloseSheet = {},
                    onFixWithAi = { _, _ -> },
                )
            }
        }

        composeTestRule.onNodeWithTag("workspace_vp_desktop").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("workspace_local_preview_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("workspace_local_preview_chip").assertIsDisplayed()
        composeTestRule.onNodeWithText("Local ON").assertIsDisplayed()
    }
}
