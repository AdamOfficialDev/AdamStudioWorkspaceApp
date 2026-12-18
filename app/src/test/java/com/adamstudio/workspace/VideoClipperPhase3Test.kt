package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.FaceTrackSample
import com.adamstudio.workspace.data.remote.GeminiSystemPrompts
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildFaceTrackScript
import com.adamstudio.workspace.data.remote.buildSceneDetectScript
import com.adamstudio.workspace.data.remote.parseFaceTrackOutput
import com.adamstudio.workspace.data.remote.parseSceneDetectOutput
import com.adamstudio.workspace.data.remote.smoothFaceTrackKeyframes
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.guards.isActionAwareMutatingToolCall
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.tools.SandboxVideoClipperTool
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
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64

class VideoClipperPhase3Test {

    private fun jsonResp(req: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun makeRuntime(http: OkHttpClient): HarnessRuntime = HarnessRuntime(
        keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
        gitHubClient = GitHubClient(http),
        daytonaClient = DaytonaClient(http),
        streamClient = http,
        quickClient = http,
        activeCalls = mutableSetOf(),
    )

    private fun remotionWorkspace(sandboxId: String? = "sb-p3-1"): VirtualWorkspace {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Clipper Phase 3 Test",
            port = 5173,
        )
        return ws.copy(projectId = "proj-p3-1", daytonaSandboxId = sandboxId)
    }

    private fun sample(
        t: Double,
        x: Double,
        y: Double = 0.35,
        conf: Double = 0.9,
        detected: Boolean = true,
    ) = FaceTrackSample(
        timeSec = t,
        focusX = x,
        focusY = y,
        faceWidthNorm = if (detected) 0.18 else 0.0,
        confidence = conf,
        faceCount = if (detected) 1 else 0,
        detected = detected,
    )

    @Test
    fun smoothFaceTrackKeyframes_appliesEmaDeadzoneHoldsMissedAndSnapsOnSceneCuts() {
        val samples = listOf(
            sample(0.0, 0.25, 0.35),
            sample(0.5, 0.27, 0.36), // inside deadzone -> ignored
            sample(1.0, 0.55, 0.35), // outside deadzone -> EMA: 0.25 + 0.25 * 0.30 = 0.325
            sample(1.5, 0.90, 0.90, detected = false), // missed -> hold
            sample(2.0, 0.80, 0.40, conf = 0.10), // low confidence -> hold
            sample(5.0, 0.78, 0.36), // crosses cut at 4.8 -> 1ms hold/snap at 4.799 / 4.800
            sample(5.5, 0.78, 0.36), // tail
        )

        val kfs = smoothFaceTrackKeyframes(
            samples = samples,
            emaAlpha = 0.25,
            deadzoneX = 0.045,
            deadzoneY = 0.06,
            sceneCutTimesSec = listOf(4.8),
            minKeyframeDelta = 0.015,
            minConfidence = 0.35,
        )

        assertTrue("Expected at least 5 keyframes, got $kfs", kfs.size >= 5)
        for (i in 1 until kfs.size) {
            assertTrue("Keyframes must be strictly monotonic: $kfs", kfs[i].timeSec > kfs[i - 1].timeSec)
        }

        // Deadzone filtered t=0.5
        assertFalse(kfs.any { kotlin.math.abs(it.timeSec - 0.5) < 0.001 })
        // Missed and low-confidence frames held without jumping
        assertFalse(kfs.any { kotlin.math.abs(it.timeSec - 1.5) < 0.001 })
        assertFalse(kfs.any { kotlin.math.abs(it.timeSec - 2.0) < 0.001 })

        val at1 = kfs.first { kotlin.math.abs(it.timeSec - 1.0) < 0.001 }
        assertEquals(0.325, at1.focusX, 0.002)
        assertEquals(0.35, at1.focusY, 0.002)

        val hold = kfs.first { kotlin.math.abs(it.timeSec - 4.799) < 0.0001 }
        val snap = kfs.first { kotlin.math.abs(it.timeSec - 4.800) < 0.0001 }
        assertEquals(0.325, hold.focusX, 0.002)
        assertEquals(0.78, snap.focusX, 0.002)
        assertEquals(0.36, snap.focusY, 0.002)
        assertTrue("Snap gap must be in (0, 5ms]", snap.timeSec - hold.timeSec in 0.0005..0.005)
    }

    @Test
    fun smoothFaceTrackKeyframes_handlesEmptyOrAllMissedAndDecimates() {
        val empty = smoothFaceTrackKeyframes(emptyList())
        assertEquals(1, empty.size)
        assertEquals(0.5, empty[0].focusX, 0.001)
        assertEquals(0.38, empty[0].focusY, 0.001)

        val missed = smoothFaceTrackKeyframes(
            listOf(
                sample(1.2, 0.1, 0.1, detected = false),
                sample(2.0, 0.9, 0.9, conf = 0.05),
            ),
            defaultFocusX = 0.01, // clamped to 0.08
            defaultFocusY = 0.99, // clamped to 0.85
        )
        assertEquals(1, missed.size)
        assertEquals(1.2, missed[0].timeSec, 0.001)
        assertEquals(0.08, missed[0].focusX, 0.001)
        assertEquals(0.85, missed[0].focusY, 0.001)

        val steady = (0..19).map { i -> sample(i * 0.25, 0.42 + (i % 2) * 0.003, 0.34) }
        val decimated = smoothFaceTrackKeyframes(steady, minKeyframeDelta = 0.015)
        assertEquals("Steady samples should decimate to start + end only: $decimated", 2, decimated.size)
        assertEquals(0.0, decimated.first().timeSec, 0.001)
        assertEquals(4.75, decimated.last().timeSec, 0.001)
    }

    @Test
    fun generatedVisionScripts_passBashSyntaxAndPythonCompile() {
        val b64 = Base64.getEncoder().encodeToString("/home/daytona/.adam-media/clip.mp4".toByteArray(StandardCharsets.UTF_8))
        val scripts = mapOf(
            "scene_detect" to buildSceneDetectScript(b64, threshold = 27.0, minSceneLenSec = 0.6, startSec = 1.0, endSec = 20.0),
            "face_track" to buildFaceTrackScript(b64, sampleFps = 3.0, startSec = 0.0, endSec = 15.0, minConfidence = 0.5, maxWidth = 480),
        )

        val hasPython3 = try {
            ProcessBuilder("python3", "--version").start().waitFor() == 0
        } catch (_: Exception) {
            false
        }
        val pyBlockRegex = Regex("""<<'PYEOF'\n(.*?)\nPYEOF""", setOf(RegexOption.DOT_MATCHES_ALL))

        for ((name, script) in scripts) {
            val shFile = File.createTempFile("adam_${name}_", ".sh")
            try {
                shFile.writeText(script, StandardCharsets.UTF_8)
                val bashProc = ProcessBuilder("bash", "-n", shFile.absolutePath)
                    .redirectErrorStream(true)
                    .start()
                val bashOut = bashProc.inputStream.bufferedReader().readText()
                assertEquals("bash -n failed for $name:\n$bashOut", 0, bashProc.waitFor())

                val matches = pyBlockRegex.findAll(script).toList()
                assertTrue("Expected at least one PYEOF block in $name", matches.isNotEmpty())
                if (hasPython3) {
                    matches.forEachIndexed { idx, match ->
                        val pyFile = File.createTempFile("adam_${name}_${idx}_", ".py")
                        try {
                            pyFile.writeText(match.groupValues[1] + "\n", StandardCharsets.UTF_8)
                            val pyProc = ProcessBuilder("python3", "-m", "py_compile", pyFile.absolutePath)
                                .redirectErrorStream(true)
                                .start()
                            val pyOut = pyProc.inputStream.bufferedReader().readText()
                            assertEquals("py_compile failed for $name block $idx:\n$pyOut", 0, pyProc.waitFor())
                        } finally {
                            pyFile.delete()
                            File(pyFile.parentFile, "__pycache__").deleteRecursively()
                        }
                    }
                }
            } finally {
                shFile.delete()
            }
        }
    }

    @Test
    fun visionMarkerParsers_extractSceneAndFaceTrackJsonSafely() {
        val sceneRaw = """
            Installing vision packages...
            __ADAM_SCENES_START__
            {"remotePath":"/home/daytona/.adam-media/raw.mp4","detector":"ffmpeg-select-fallback","threshold":27.0,"durationSec":12.0,"scenes":[{"index":0,"startSec":0.0,"endSec":4.8,"durationSec":4.8,"startFrame":0,"endFrame":144},{"index":1,"startSec":4.8,"endSec":12.0,"durationSec":7.2,"startFrame":144,"endFrame":360}]}
            __ADAM_SCENES_END__
        """.trimIndent()
        val sceneRes = parseSceneDetectOutput(sceneRaw).getOrThrow()
        assertEquals("ffmpeg-select-fallback", sceneRes.detector)
        assertEquals(2, sceneRes.scenes.size)
        assertEquals(listOf(4.8), sceneRes.cutTimesSec)

        assertTrue(parseSceneDetectOutput("no markers here").isFailure)
        assertTrue(parseSceneDetectOutput("__ADAM_SCENES_START__\n{broken json\n__ADAM_SCENES_END__").isFailure)

        val faceRaw = """
            __ADAM_FACES_START__
            {"remotePath":"/home/daytona/.adam-media/raw.mp4","backend":"mediapipe-tasks-blazeface","sampleFps":3.0,"durationSec":6.0,"width":1920,"height":1080,"samples":[{"timeSec":0.0,"focusX":0.3,"focusY":0.35,"faceWidthNorm":0.2,"confidence":0.92,"faceCount":1,"detected":true}]}
            __ADAM_FACES_END__
        """.trimIndent()
        val faceRes = parseFaceTrackOutput(faceRaw).getOrThrow()
        assertEquals("mediapipe-tasks-blazeface", faceRes.backend)
        assertEquals(1, faceRes.samples.size)
        assertEquals(0.3, faceRes.samples[0].focusX, 0.001)

        assertTrue(parseFaceTrackOutput("missing markers").isFailure)
        assertTrue(parseFaceTrackOutput("__ADAM_FACES_START__\nnot-json\n__ADAM_FACES_END__").isFailure)
    }

    @Test
    fun sandboxVideoClipperTool_detectScenesAndTrackFacesReadOnlyAndE2e() = runBlocking {
        for (action in listOf("detect_scenes", "track_faces")) {
            val args = JSONObject().put("action", action)
            assertTrue("$action must be read-only", SandboxVideoClipperTool.isReadOnly("sandbox_video_clipper", args))
            assertFalse("$action must not be mutating", SandboxVideoClipperTool.isMutating("sandbox_video_clipper", args))
            assertFalse("$action must not be parallelizable", SandboxVideoClipperTool.isParallelizable("sandbox_video_clipper", args))
            assertFalse("$action must not be action-aware mutating", isActionAwareMutatingToolCall("sandbox_video_clipper", args))
        }

        val remotePath = "/home/daytona/.adam-media/raw_p3.mp4"
        var failFaces = false
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    path.endsWith("/sandbox/sb-p3-1") ->
                        jsonResp(req, 200, """{"id":"sb-p3-1","state":"started"}""")
                    path.endsWith("/toolbox-proxy-url") ->
                        jsonResp(req, 200, """{"url":"https://proxy.daytona.local/toolbox"}""")
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val out = when {
                            cmd.contains("__ADAM_HOME__") -> "__ADAM_HOME__/home/daytona__ADAM_HOME__"
                            cmd.contains("__ADAM_SCENES_START__") -> "__ADAM_SCENES_START__\n" +
                                """{"remotePath":"$remotePath","detector":"pyscenedetect","threshold":27.0,"durationSec":10.0,"scenes":[{"index":0,"startSec":0.0,"endSec":4.8,"durationSec":4.8,"startFrame":0,"endFrame":144},{"index":1,"startSec":4.8,"endSec":10.0,"durationSec":5.2,"startFrame":144,"endFrame":300}]}""" +
                                "\n__ADAM_SCENES_END__"
                            cmd.contains("__ADAM_FACES_START__") -> if (failFaces) {
                                "ERROR: MediaPipe FaceDetector gagal diinisialisasi"
                            } else {
                                "__ADAM_FACES_START__\n" +
                                    """{"remotePath":"$remotePath","backend":"mediapipe-tasks-blazeface","sampleFps":3.0,"durationSec":10.0,"width":1920,"height":1080,"samples":[{"timeSec":0.0,"focusX":0.25,"focusY":0.36,"faceWidthNorm":0.16,"confidence":0.94,"faceCount":1,"detected":true},{"timeSec":2.0,"focusX":0.26,"focusY":0.36,"faceWidthNorm":0.16,"confidence":0.91,"faceCount":1,"detected":true},{"timeSec":5.0,"focusX":0.76,"focusY":0.38,"faceWidthNorm":0.18,"confidence":0.95,"faceCount":1,"detected":true},{"timeSec":6.0,"focusX":0.76,"focusY":0.38,"faceWidthNorm":0.18,"confidence":0.92,"faceCount":1,"detected":true}]}""" +
                                    "\n__ADAM_FACES_END__"
                            }
                            else -> ""
                        }
                        jsonResp(req, 200, JSONObject().put("exitCode", if (failFaces && cmd.contains("__ADAM_FACES_START__")) 1 else 0).put("result", out).toString())
                    }
                    else -> jsonResp(req, 404, """{"message":"unexpected $path"}""")
                }
            }
            .build()

        val ctx = HarnessToolContext(
            runtime = makeRuntime(http),
            workspace = remotionWorkspace("sb-p3-1"),
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
            builderMode = BuilderMode.REANIMATE,
        )

        val missingPath = SandboxVideoClipperTool.execute("sandbox_video_clipper", JSONObject().put("action", "detect_scenes"), ctx)
        assertFalse(missingPath.ok)

        val scenes = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject().put("action", "detect_scenes").put("remotePath", remotePath),
            ctx,
        )
        assertTrue("detect_scenes failed: ${scenes.json}", scenes.ok)
        assertEquals("pyscenedetect", scenes.json.getString("detector"))
        assertEquals(2, scenes.json.getInt("sceneCount"))
        val cuts = scenes.json.getJSONArray("cutTimesSec")
        assertEquals(1, cuts.length())
        assertEquals(4.8, cuts.getDouble(0), 0.001)

        val faces = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "track_faces")
                .put("remotePath", remotePath)
                .put("sceneCutTimesSec", JSONArray().put(4.8)),
            ctx,
        )
        assertTrue("track_faces failed: ${faces.json}", faces.ok)
        assertEquals("mediapipe-tasks-blazeface", faces.json.getString("backend"))
        assertEquals(4, faces.json.getInt("sampleCount"))
        assertEquals(4, faces.json.getInt("detectedCount"))
        val reframe = faces.json.getJSONObject("reframe")
        assertEquals("cover", reframe.getString("objectFit"))
        val kfs = reframe.getJSONArray("keyframes")
        assertTrue("Expected smoothed keyframes, got $kfs", kfs.length() >= 3)

        failFaces = true
        val facesErr = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject().put("action", "track_faces").put("remotePath", remotePath),
            ctx,
        )
        assertFalse(facesErr.ok)
        assertTrue(facesErr.json.getString("error").contains("Pelacakan wajah gagal"))
    }

    @Test
    fun remotionTemplate_includesPhase3PackagesAndGenreOverlaysWithoutBlur() {
        val ws = remotionWorkspace()
        val pkg = JSONObject(ws.files["package.json"]!!.content)
        val deps = pkg.getJSONObject("dependencies")
        assertEquals(deps.getString("remotion"), deps.getString("@remotion/lottie"))
        assertTrue(deps.has("lottie-web"))
        assertTrue(deps.has("roughjs"))

        val edlTs = ws.files["src/remotion/edl.ts"]?.content
        val overlaysTsx = ws.files["src/remotion/GenreOverlays.tsx"]?.content
        val compTsx = ws.files["src/remotion/ClipCompositor.tsx"]?.content
        assertNotNull(edlTs)
        assertNotNull("src/remotion/GenreOverlays.tsx must be scaffolded", overlaysTsx)
        assertNotNull(compTsx)

        assertTrue(edlTs!!.contains("export interface EdlReframeKeyframe"))
        assertTrue(edlTs.contains("export interface EdlAnnotationEvent"))
        assertTrue(edlTs.contains("export interface EdlStickerEvent"))
        assertTrue(edlTs.contains("export interface EdlGenreEffects"))
        assertTrue(edlTs.contains("export function resolveEdlReframeFocus"))

        assertTrue(overlaysTsx!!.contains("export const RoughAnnotationOverlay"))
        assertTrue(overlaysTsx.contains("export const LottieOrPresetStickerOverlay"))
        assertTrue(overlaysTsx.contains("delayRender"))
        assertTrue(overlaysTsx.contains("continueRender"))
        assertTrue(overlaysTsx.contains("evolvePath"))
        assertTrue(overlaysTsx.contains("rough.generator()"))
        assertFalse("Must not call cancelRender on remote sticker fetch failure", overlaysTsx.contains("cancelRender"))

        assertTrue(compTsx!!.contains("resolveEdlReframeFocus"))
        assertTrue(compTsx.contains("RoughAnnotationOverlay"))
        assertTrue(compTsx.contains("LottieOrPresetStickerOverlay"))
        assertTrue(compTsx.contains("flashOnZoom"))
        assertTrue(compTsx.contains("letterbox"))
        assertFalse(compTsx.contains("startFrom="))
        assertFalse(compTsx.contains("endAt="))
        assertFalse(compTsx.contains("trimAfter="))

        val unresolved = Regex("""\{\{[A-Z0-9_]+\}\}""")
        for ((label, content) in listOf("edl.ts" to edlTs, "GenreOverlays.tsx" to overlaysTsx, "ClipCompositor.tsx" to compTsx)) {
            assertFalse("$label has unresolved placeholder", unresolved.containsMatchIn(content))
            assertFalse("$label must not use backdropFilter", content.contains("backdropFilter"))
            assertFalse("$label must not use filter: blur", content.contains("filter: 'blur") || content.contains("filter: \"blur"))
            assertFalse("$label must not use feGaussianBlur", content.contains("feGaussianBlur"))
            assertFalse("$label must not use mixBlendMode", content.contains("mixBlendMode"))
            assertEquals("$label must have 0 garish multi-stop gradients", 0, WorkspaceToolHelpers.countGarishMultiStopGradients(content))
        }

        val (ok, report) = WorkspaceToolHelpers.verifyWorkspaceProject(ws.files)
        assertTrue("verifyWorkspaceProject failed: $report", ok)
    }

    @Test
    fun reanimatePrompt_documentsSmartFramingAndGenreOverlays() {
        val skill = GeminiSystemPrompts.buildReanimateSkill()
        for (token in listOf("detect_scenes", "track_faces", "PySceneDetect", "MediaPipe", "sceneCutTimesSec", "GenreOverlays.tsx", "roughjs", "@remotion/lottie")) {
            assertTrue("Reanimate skill missing '$token'", skill.contains(token))
        }

        val routed = AgentSkillRouter.route(
            builderMode = BuilderMode.REANIMATE,
            latestUserPrompt = "buatkan video klip edukasi 9:16 dengan anotasi",
            workspace = remotionWorkspace(),
            githubProject = null,
        )
        assertTrue("Routed REANIMATE skill must reference src/remotion/GenreOverlays.tsx", routed.systemSection.contains("src/remotion/GenreOverlays.tsx"))
    }
}
