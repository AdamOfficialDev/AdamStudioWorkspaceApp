package com.adamstudio.workspace

import android.util.Base64
import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.PersonaCatalog
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiSubAgentRunner
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.executeWave2HarnessTool
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.prompt.GeminiSystemPrompts
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VisualAssetChoiceAndRasterPipelineTest {

    private fun oneByOnePngBase64(): String =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII="

    @Test
    fun promptsAndPersonaRequireOneTimeVisualStyleClarificationForRasterVsSvg() {
        val emergentPersona = PersonaCatalog.PRESETS.first { it.id == "emergent" }
        assertTrue(emergentPersona.systemInstruction.contains("emergent_ask_clarification"))
        assertTrue(emergentPersona.systemInstruction.contains("Gambar Asli / Foto AI (Raster)"))
        assertTrue(emergentPersona.systemInstruction.contains("Ilustrasi Vektor (SVG)"))

        val emergentSkill = GeminiSystemPrompts.buildEmergentAgentSkill(includeUiDesignWorkflow = true)
        assertTrue(emergentSkill.contains("visual_asset_style"))
        assertTrue(emergentSkill.contains("Gambar Asli / Foto AI (Raster)"))
        assertTrue(emergentSkill.contains("Ilustrasi Vektor (SVG)"))
        assertTrue(emergentSkill.contains("repo yang sudah dikaitkan"))
        assertTrue(emergentSkill.contains("generate_web_asset(format=\"raster\""))

        val routeDebugRepo = AgentSkillRouter.route(
            builderMode = BuilderMode.EMERGENT,
            latestUserPrompt = "Perbaiki bug halaman menu dan tambahkan gambar bakso di repo",
            workspace = VirtualWorkspace(
                files = mapOf("src/App.tsx" to WorkspaceFile("src/App.tsx", "export default function App(){return null;}", "tsx")),
            ),
            githubProject = null,
        )
        assertTrue(routeDebugRepo.systemSection.contains("visual_asset_style"))
        assertTrue(routeDebugRepo.systemSection.contains("format=\"raster\""))
    }

    @Test
    fun generateWebAssetRasterFailure_returnsErrorHonestlyWithoutSilentSvgOverwrite() = runBlocking {
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(500)
                    .message("Internal Server Error")
                    .body("""{"error":{"message":"Image generation failed upstream"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
            gitHubClient = GitHubClient(http),
            daytonaClient = DaytonaClient(http),
            streamClient = http,
            quickClient = http,
        )
        var ws = WorkspaceEngine.createEmptyWorkspace().copy(
            plan = EmergentPlan(
                title = "Bakso Adam Mercon",
                summary = "UMKM Bakso",
                designContract = "visualAssetStyle: raster",
            ),
        )
        // Omitting format when designContract has visualAssetStyle: raster must still trigger raster and NOT silently create SVG on error
        val res = engine.executeWave2HarnessTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "illustration")
                .put("targetPath", "public/assets/bakso-mercon")
                .put("prompt", "Authentic bowl of Indonesian spicy Bakso Urat Mercon food photography"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaTestKey1", demoMode = false),
            latestUserPrompt = "Buatkan gambar bakso",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(res)
        assertFalse("Raster failure must return ok=false, never silent SVG", res!!.ok)
        assertFalse(res.json.optBoolean("ok", true))
        assertFalse(res.json.optBoolean("fallbackUsed", true))
        assertTrue(res.json.optString("error").contains("Image generation failed upstream"))
        assertTrue("No geometric SVG stub may be saved on raster failure", ws.files.isEmpty())

        // Passing format='photo' alias must also enter the raster branch (never fall through to SVG)
        val aliasRes = engine.executeWave2HarnessTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "illustration")
                .put("format", "photo")
                .put("prompt", "Indonesian beef meatball soup photo"),
            ws = WorkspaceEngine.createEmptyWorkspace(),
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(apiKey = "AIzaTestKey1", demoMode = false),
            latestUserPrompt = "Tambahkan foto bakso",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = {},
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(aliasRes)
        assertFalse("format='photo' alias must route to raster branch", aliasRes!!.ok)
        assertEquals("raster", aliasRes.json.optString("format"))
    }

    @Test
    fun generateRasterImage_triesBeyondTwoKeys_recordsCooldown_andSupportsImagenPredict() = runBlocking {
        val calledKeys = mutableListOf<String>()
        val requestedUrls = mutableListOf<String>()
        val requestedBodies = mutableListOf<String>()
        val pngB64 = oneByOnePngBase64()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                calledKeys.add(req.header("x-goog-api-key").orEmpty())
                requestedUrls.add(req.url.encodedPath)
                val buf = Buffer()
                req.body?.writeTo(buf)
                requestedBodies.add(buf.readUtf8())
                when {
                    calledKeys.size <= 2 -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .message("Too Many Requests")
                        .body("""{"error":{"message":"Quota exceeded for requestsPerMinute"}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    req.url.encodedPath.endsWith(":predict") -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            JSONObject().put(
                                "predictions",
                                JSONArray().put(
                                    JSONObject()
                                        .put("mimeType", "image/png")
                                        .put("bytesBase64Encoded", pngB64),
                                ),
                            ).toString().toResponseBody("application/json".toMediaType()),
                        )
                        .build()
                    else -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            JSONObject().put(
                                "candidates",
                                JSONArray().put(
                                    JSONObject().put(
                                        "content",
                                        JSONObject().put(
                                            "parts",
                                            JSONArray().put(
                                                JSONObject().put(
                                                    "inlineData",
                                                    JSONObject()
                                                        .put("mimeType", "image/png")
                                                        .put("data", pngB64),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ).toString().toResponseBody("application/json".toMediaType()),
                        )
                        .build()
                }
            }
            .build()

        val keyPool = KeyPoolCooldownManager({ null }, {}, http)
        val engine = GeminiEngine(
            keyPoolManager = keyPool,
            gitHubClient = GitHubClient(http),
            daytonaClient = DaytonaClient(http),
            streamClient = http,
            quickClient = http,
        )

        // 3 keys: first 2 return 429, 3rd must succeed and keys 1 & 2 must be cooled down
        var ws = WorkspaceEngine.createEmptyWorkspace()
        val res = engine.executeWave2HarnessTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "hero")
                .put("format", "raster")
                .put("aspectRatio", "4:3")
                .put("targetPath", "public/assets/bakso-bowl.webp")
                .put("prompt", "Indonesian bakso bowl food photo"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(
                apiKey = "AIzaKeyOne, AIzaKeyTwo, AIzaKeyThree",
                demoMode = false,
                imageModelId = "gemini-3.1-flash-lite-image",
            ),
            latestUserPrompt = "Buatkan foto bakso",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(res)
        assertTrue("3rd key must succeed instead of stopping at take(2): ${res?.json}", res!!.ok)
        assertEquals(listOf("AIzaKeyOne", "AIzaKeyTwo", "AIzaKeyThree"), calledKeys)
        assertTrue("Key 1 should be in cooldown", keyPool.getKeyState("AIzaKeyOne", "gemini-3.1-flash-lite-image").cooling)
        assertTrue("Key 2 should be in cooldown", keyPool.getKeyState("AIzaKeyTwo", "gemini-3.1-flash-lite-image").cooling)
        assertFalse("Key 3 should not be in cooldown", keyPool.getKeyState("AIzaKeyThree", "gemini-3.1-flash-lite-image").cooling)

        // Imagen custom model must call :predict with instances + parameters
        calledKeys.clear()
        requestedUrls.clear()
        requestedBodies.clear()
        val imagenRes = engine.executeWave2HarnessTool(
            name = "generate_web_asset",
            args = JSONObject()
                .put("kind", "hero")
                .put("format", "raster")
                .put("aspectRatio", "3:2")
                .put("targetPath", "public/assets/car.webp")
                .put("prompt", "Sports car photo"),
            ws = ws,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(
                apiKey = "AIzaKeyA, AIzaKeyB, AIzaKeyC",
                demoMode = false,
                imageModelId = "imagen-3.0-generate-002",
            ),
            latestUserPrompt = "Buatkan foto mobil",
            preferredModel = ModelCatalog.DEFAULT_MODEL_ID,
            checkpointStore = null,
            onWorkspaceUpdate = { ws = it },
            onUsage = {},
            onStatus = {},
        )
        assertNotNull(imagenRes)
        assertTrue("Imagen :predict should succeed: ${imagenRes?.json}", imagenRes!!.ok)
        assertTrue(requestedUrls.last().endsWith("/models/imagen-3.0-generate-002:predict"))
        val bodyJson = JSONObject(requestedBodies.last())
        assertEquals("Sports car photo", bodyJson.getJSONArray("instances").getJSONObject(0).getString("prompt"))
        assertEquals("4:3", bodyJson.getJSONObject("parameters").getString("aspectRatio"))
    }

    @Test
    fun workerImplementerSubAgentHasGenerateWebAssetAndStaticChecksCatchMissingRasterOrSvgSubstitutes() {
        val workerTools = GeminiSubAgentRunner.allowedToolsForRole("worker_implementer", daytonaActive = true)
        assertTrue("worker_implementer must have generate_web_asset", "generate_web_asset" in workerTools)
        val workerDecls = GeminiSubAgentRunner.buildSubAgentAllowedDeclarationsForRole(
            role = "worker_implementer",
            hasGitHubTools = false,
            hasDaytonaLogs = true,
            daytonaActive = true,
        )
        val declNames = (0 until workerDecls.length()).map { workerDecls.getJSONObject(it).getString("name") }
        assertTrue("generate_web_asset" in declNames)

        val mismatchWs = VirtualWorkspace(
            plan = EmergentPlan(
                title = "Bakso Adam Mercon",
                summary = "Web kuliner bakso",
                designContract = "visualAssetStyle: raster | Warm Organic Kuliner",
            ),
            files = mapOf(
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"bakso","dependencies":{"react":"18.3.1","react-dom":"18.3.1"}}""",
                    "json",
                ),
                "index.html" to WorkspaceFile(
                    "index.html",
                    "<!doctype html><html lang=\"id\"><head><meta name=\"description\" content=\"Bakso\"><title>Bakso Adam</title></head><body><div id=\"root\"></div></body></html>",
                    "html",
                ),
                "src/App.tsx" to WorkspaceFile(
                    "src/App.tsx",
                    """
                        export default function App() {
                          return (
                            <main>
                              <img src="/assets/bakso-mercon.png" alt="Bakso Mercon" className="w-64 aspect-video object-cover" />
                              <svg viewBox="0 0 200 120">
                                <rect x="0" y="0" width="200" height="120" />
                                <circle cx="100" cy="60" r="24" />
                                <circle cx="70" cy="60" r="10" />
                                <circle cx="130" cy="60" r="10" />
                                <path d="M40 70 Q100 110 160 70" />
                              </svg>
                            </main>
                          );
                        }
                    """.trimIndent(),
                    "tsx",
                ),
                "public/assets/bakso-mercon.webp" to WorkspaceFile(
                    "public/assets/bakso-mercon.webp",
                    "data:image/webp;base64," + Base64.encodeToString(byteArrayOf(1, 2, 3, 4), Base64.NO_WRAP),
                    "webp",
                ),
            ),
        )
        val (_, verifyMap) = WorkspaceToolHelpers.verifyWorkspaceProject(mismatchWs.files)
        @Suppress("UNCHECKED_CAST")
        val verifyWarnings = verifyMap["warnings"] as List<String>
        assertTrue(
            "Static verification must warn about missing /assets/bakso-mercon.png path mismatch",
            verifyWarnings.any { it.contains("/assets/bakso-mercon.png") && it.contains("public/assets/bakso-mercon.png") },
        )

        val review = WorkspaceSelfReviewEngine.analyze(mismatchWs)
        assertTrue(
            "Self review must flag large multi-shape inline SVG when visualAssetStyle: raster is active",
            review.warnings.any { it.contains("visualAssetStyle: raster") && it.contains("<svg>") },
        )

        // Small 24x24 UI icon SVGs with 5 paths must NOT trigger false-positive illustration warning
        val tinyIconWs = mismatchWs.copy(
            files = mismatchWs.files.toMutableMap().apply {
                put(
                    "src/App.tsx",
                    WorkspaceFile(
                        "src/App.tsx",
                        """
                            export default function App() {
                              return (
                                <main>
                                  <img src="/assets/bakso-mercon.webp" alt="Bakso Mercon" className="w-64 aspect-video object-cover" />
                                  <svg width="24" height="24" viewBox="0 0 24 24">
                                    <path d="M1 1L2 2" /><path d="M3 3L4 4" /><path d="M5 5L6 6" /><path d="M7 7L8 8" /><circle cx="12" cy="12" r="2" />
                                  </svg>
                                </main>
                              );
                            }
                        """.trimIndent(),
                        "tsx",
                    ),
                )
            },
        )
        val tinyIconReview = WorkspaceSelfReviewEngine.analyze(tinyIconWs)
        assertFalse(
            "Tiny 24x24 inline icon SVG must not trigger raster illustration warning",
            tinyIconReview.warnings.any { it.contains("visualAssetStyle: raster") },
        )
    }
}
