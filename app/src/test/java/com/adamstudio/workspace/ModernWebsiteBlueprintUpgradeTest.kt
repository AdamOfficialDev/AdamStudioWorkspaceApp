package com.adamstudio.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.adamstudio.workspace.data.model.ArtifactItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.JS_DOM_CONTRAST_AND_PLACEHOLDER
import com.adamstudio.workspace.data.remote.buildSmartScreenshotRunnerJs
import com.adamstudio.workspace.domain.ArtifactEngine
import com.adamstudio.workspace.domain.WebAssetGenerator
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.domain.resolveDesignArchetypePreset
import com.adamstudio.workspace.domain.resolveHtmlLang
import com.adamstudio.workspace.ui.sheets.workspace.IdeViewport
import com.adamstudio.workspace.ui.sheets.workspace.WORKSPACE_INSPECTOR_BOOTSTRAP_JS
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
        composeTestRule.onNodeWithTag("workspace_preview_inspector_toggle").assertIsDisplayed()
    }

    @Test
    fun auditPassFixes_verifyTokensDepsUiKitLangLightSvgScrimAndPreview() {
        val (viteWs, _) = WorkspaceEngine.initProjectTemplate(
            WorkspaceEngine.createEmptyWorkspace(),
            "vite-react-ts",
            "Atelier",
            htmlLang = "en",
        )
        val viteCss = viteWs.files["src/index.css"]?.content.orEmpty()
        assertTrue(viteCss.contains("@theme inline"))
        assertTrue(viteCss.contains("--color-accent:"))
        assertTrue(viteCss.contains("--color-surface:"))
        val vitePkg = JSONObject(viteWs.files["package.json"]?.content.orEmpty())
        assertEquals("^3.0.1", vitePkg.getJSONObject("dependencies").getString("tailwind-merge"))
        assertTrue(viteWs.files["index.html"]?.content.orEmpty().contains("lang=\"en\""))
        assertTrue(viteWs.files["index.html"]?.content.orEmpty().contains("data-theme"))
        assertTrue(viteWs.files.containsKey("src/hooks/useTheme.ts"))
        assertTrue(viteWs.files.containsKey("src/components/ui/Textarea.tsx"))
        assertTrue(viteWs.files.containsKey("src/components/ui/Switch.tsx"))
        assertTrue(viteWs.files.containsKey("src/components/ui/Skeleton.tsx"))
        assertTrue(viteWs.files.containsKey("src/components/ui/Dialog.tsx"))

        val (nextWs, _) = WorkspaceEngine.initProjectTemplate(WorkspaceEngine.createEmptyWorkspace(), "nextjs-app", "NextAtelier")
        assertTrue(nextWs.files.containsKey("postcss.config.mjs"))
        assertFalse(nextWs.files.containsKey("postcss.config.js"))
        assertTrue(nextWs.files["src/app/layout.tsx"]?.content.orEmpty().contains("suppressHydrationWarning"))

        val (fsWs, _) = WorkspaceEngine.initProjectTemplate(WorkspaceEngine.createEmptyWorkspace(), "fullstack-vite-express", "ApiApp")
        val fsDev = JSONObject(fsWs.files["package.json"]?.content.orEmpty()).getJSONObject("devDependencies")
        assertEquals("^4.17.21", fsDev.getString("@types/express"))

        assertEquals("id", resolveHtmlLang("", "Buatkan website toko kopi modern"))
        assertEquals("en", resolveHtmlLang("", "Build a modern SaaS landing page for analytics"))
        assertEquals("ja", resolveHtmlLang("ja", "Buatkan website"))

        val lightSvg = WebAssetGenerator.buildBespokeSvg(kind = "hero", prompt = "Coffee studio", bgColor = "#FFFFFF")
        assertTrue("Light-bg SVG should use white/light card fill", lightSvg.contains("fill=\"#FFFFFF\"") || lightSvg.contains("fill=\"#F1F5F9\""))
        assertFalse("Light-bg SVG should not use dark-only card fill", lightSvg.contains("fill=\"#0F172A\" fill-opacity=\"0.9"))
        assertFalse("Light-bg SVG should not use dark-only #1E293B", lightSvg.contains("#1E293B"))
        val darkSvg = WebAssetGenerator.buildBespokeSvg(kind = "hero", prompt = "Coffee studio", bgColor = "#0B1120")
        assertTrue(darkSvg.contains("fill=\"#0F172A\" fill-opacity=\"0.9") || darkSvg.contains("#1E293B"))
        assertTrue(lightSvg != darkSvg)

        val scrimCss = ".hero{background:linear-gradient(to bottom, rgba(0,0,0,0), rgba(0,0,0,0.45), rgba(0,0,0,0.85));}"
        assertEquals(0, WorkspaceToolHelpers.countGarishMultiStopGradients(scrimCss))
        val rainbowCss = ".hero{background:linear-gradient(90deg, #ff0000, #00ff00, #0000ff);}"
        assertTrue(WorkspaceToolHelpers.countGarishMultiStopGradients(rainbowCss) >= 1)

        val tabletJs = buildViewportScaleJs(IdeViewport.TABLET, 400f)
        assertTrue(tabletJs.contains("width=768"))
        assertTrue(tabletJs.contains("0.5208"))

        val rasterData = "data:image/png;base64,iVBORw0KGgo="
        val staticWithImg = buildLocalStaticPreviewHtml(
            mapOf(
                "index.html" to WorkspaceFile("index.html", "<html><body><img src=\"/hero.png\" /></body></html>", "html"),
                "public/hero.png" to WorkspaceFile("public/hero.png", rasterData, "png"),
            ),
        )
        assertTrue(staticWithImg.orEmpty().contains(rasterData))

        val fullArtifact = ArtifactItem("a1", "Demo", "html", "<!doctype html><html><head><title>Hi</title></head><body>Ok</body></html>", "html")
        val darkHtml = ArtifactEngine.buildPreviewHtml(fullArtifact, isDarkBg = true)
        assertTrue(darkHtml.contains("classList.toggle('dark',dark)"))
        assertTrue(darkHtml.contains("dark=true"))

        assertTrue(WORKSPACE_INSPECTOR_BOOTSTRAP_JS.contains("pointermove"))
        assertTrue(WORKSPACE_INSPECTOR_BOOTSTRAP_JS.contains("data-testid"))
    }
}
