package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildClipCutNormalizeScript
import com.adamstudio.workspace.data.remote.buildExportGifScript
import com.adamstudio.workspace.data.remote.buildExtractFramesScript
import com.adamstudio.workspace.data.remote.buildStabilizeClipScript
import com.adamstudio.workspace.data.remote.exportGifInSandbox
import com.adamstudio.workspace.data.remote.extractFramesInSandbox
import com.adamstudio.workspace.data.remote.parseClipCutOutput
import com.adamstudio.workspace.data.remote.parseExportGifOutput
import com.adamstudio.workspace.data.remote.parseExtractFramesOutput
import com.adamstudio.workspace.data.remote.parseStabilizeClipOutput
import com.adamstudio.workspace.data.remote.stabilizeClipInSandbox
import com.adamstudio.workspace.domain.RemotionAudioGenerator
import com.adamstudio.workspace.domain.RemotionLutCatalog
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.tools.GenerateRemotionAudioTool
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
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class ReanimateProComprehensiveVerificationTest {

    private fun isBinaryAvailable(cmd: String): Boolean = runCatching {
        val p = ProcessBuilder("which", cmd).start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    }.getOrDefault(false)

    private fun runCmd(
        vararg cmd: String,
        env: Map<String, String> = emptyMap(),
        timeoutSec: Long = 90,
    ): Pair<Int, String> {
        val pb = ProcessBuilder(*cmd).redirectErrorStream(true)
        if (env.isNotEmpty()) pb.environment().putAll(env)
        val p = pb.start()
        val out = p.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            p.destroyForcibly()
            return -1 to "TIMEOUT: $out"
        }
        return p.exitValue() to out
    }

    private fun b64(s: String): String =
        Base64.getEncoder().encodeToString(s.toByteArray(StandardCharsets.UTF_8))

    private fun jsonArrayToList(arr: JSONArray): List<String> =
        List(arr.length()) { arr.getString(it) }

    private fun createSyntheticMp4(
        dir: File,
        name: String,
        w: Int = 320,
        h: Int = 180,
        durSec: String = "0.6",
        withAudio: Boolean = true,
        sourceFilter: String = "testsrc=size=${w}x${h}:rate=30:duration=$durSec",
    ): File {
        val out = File(dir, name)
        val cmd = buildList {
            addAll(listOf("ffmpeg", "-y", "-v", "error", "-f", "lavfi", "-i", sourceFilter))
            if (withAudio) {
                addAll(listOf("-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=$durSec"))
            }
            addAll(listOf("-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p"))
            if (withAudio) {
                addAll(listOf("-c:a", "aac", "-shortest"))
            } else {
                add("-an")
            }
            add(out.absolutePath)
        }
        val (code, log) = runCmd(*cmd.toTypedArray())
        assertEquals("Failed creating synthetic video $name: $log", 0, code)
        assertTrue(out.exists() && out.length() > 500L)
        return out
    }

    private fun sampleRgb(videoFile: File, x: Int, y: Int, seekSec: String = "0.1"): Triple<Int, Int, Int> {
        val p = ProcessBuilder(
            "ffmpeg", "-v", "error", "-ss", seekSec, "-i", videoFile.absolutePath,
            "-frames:v", "1", "-vf", "format=rgb24,crop=1:1:$x:$y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-",
        ).start()
        val bytes = p.inputStream.readBytes()
        val code = p.waitFor()
        assertEquals("Failed sampling RGB from ${videoFile.name}", 0, code)
        assertEquals(3, bytes.size)
        return Triple(bytes[0].toInt() and 0xFF, bytes[1].toInt() and 0xFF, bytes[2].toInt() and 0xFF)
    }

    @Test
    fun declarationEnumsAndTemplates_haveFull1to1ParityAcrossAllCatalogs() {
        val (ws, _) = WorkspaceEngine.initProjectTemplate(
            ws = WorkspaceEngine.createEmptyWorkspace(),
            template = "remotion",
            projectTitle = "Parity Check",
            port = 5173,
        )
        val caps = HarnessCapabilities(
            workspace = ws,
            isEmergent = true,
            daytonaActive = true,
            githubProject = null,
            hasGitHubTools = false,
            hasLargeAttachment = false,
            isPureBackendTask = false,
            latestUserPrompt = "Edit video reels",
            isReanimate = true,
        )

        val clipperProps = SandboxVideoClipperTool.declaration(caps)
            .getJSONObject("parameters")
            .getJSONObject("properties")
        val actions = jsonArrayToList(clipperProps.getJSONObject("action").getJSONArray("enum"))
        assertEquals(14, actions.size)
        assertTrue(actions.containsAll(listOf("extract_frame", "export_gif", "stabilize_clip", "cut_clip")))

        assertEquals(
            RemotionLutCatalog.SUPPORTED_LUT_IDS,
            jsonArrayToList(clipperProps.getJSONObject("lutPreset").getJSONArray("enum")),
        )
        assertEquals(24, RemotionLutCatalog.SUPPORTED_LUT_IDS.size)

        assertEquals(
            RemotionLutCatalog.SUPPORTED_VIDEO_FILTER_PRESETS,
            jsonArrayToList(clipperProps.getJSONObject("videoFilterPreset").getJSONArray("enum")),
        )
        assertEquals(21, RemotionLutCatalog.SUPPORTED_VIDEO_FILTER_PRESETS.size) // 20 + "none"

        assertEquals(
            RemotionLutCatalog.SUPPORTED_LOOK_PRESETS,
            jsonArrayToList(clipperProps.getJSONObject("lookPreset").getJSONArray("enum")),
        )
        assertEquals(17, RemotionLutCatalog.SUPPORTED_LOOK_PRESETS.size) // 16 + "none"

        assertEquals(
            RemotionLutCatalog.SUPPORTED_AUDIO_FX_PRESETS,
            jsonArrayToList(clipperProps.getJSONObject("audioFx").getJSONArray("enum")),
        )
        assertEquals(17, RemotionLutCatalog.SUPPORTED_AUDIO_FX_PRESETS.size) // 16 + "none"

        val audioStyles = jsonArrayToList(
            GenerateRemotionAudioTool.declaration(caps)
                .getJSONObject("parameters")
                .getJSONObject("properties")
                .getJSONObject("style")
                .getJSONArray("enum"),
        )
        assertEquals(
            RemotionAudioGenerator.SUPPORTED_BGM_STYLES +
                RemotionAudioGenerator.SUPPORTED_SFX_STYLES +
                RemotionAudioGenerator.SUPPORTED_AMBIENCE_STYLES,
            audioStyles,
        )
        assertEquals(58, audioStyles.size)

        val lutTs = ws.files.getValue("src/remotion/lutCatalog.ts").content
        for (id in RemotionLutCatalog.SUPPORTED_LUT_IDS) {
            assertTrue("lutCatalog.ts missing LUT '$id'", lutTs.contains("'$id'"))
        }
        for (vfx in RemotionLutCatalog.SUPPORTED_VIDEO_FILTER_PRESETS.filter { it != "none" }) {
            assertTrue("lutCatalog.ts missing videoFilter '$vfx'", lutTs.contains("'$vfx'"))
        }
        for (look in RemotionLutCatalog.SUPPORTED_LOOK_PRESETS.filter { it != "none" }) {
            assertTrue("lutCatalog.ts missing look '$look'", lutTs.contains("'$look'"))
        }
        for (afx in RemotionLutCatalog.SUPPORTED_AUDIO_FX_PRESETS.filter { it != "none" }) {
            assertTrue("lutCatalog.ts missing audioFx '$afx'", lutTs.contains("'$afx'"))
        }
    }

    @Test
    fun realFfmpeg_all24LutsAndAllLegacyFiltersLooksAudioFxExecuteCleanly() {
        assumeTrue("ffmpeg required", isBinaryAvailable("ffmpeg"))
        assumeTrue("python3 required", isBinaryAvailable("python3"))
        assumeTrue("bash required", isBinaryAvailable("bash"))

        val tmpHome = Files.createTempDirectory("adam_all_presets_").toFile()
        try {
            val mediaDir = File(tmpHome, ".adam-media").apply { mkdirs() }
            val src = createSyntheticMp4(mediaDir, "tiny.mp4", w = 160, h = 90, durSec = "0.4")
            val env = mapOf("HOME" to tmpHome.absolutePath)

            // All 24 built-in 3D LUTs (run monochrome fuji-acros-bw at full 1.0 intensity to verify pure B&W output)
            for (lutId in RemotionLutCatalog.SUPPORTED_LUT_IDS) {
                val outRel = "public/clips/lut_$lutId.mp4"
                val intensity = if (lutId == "fuji-acros-bw") 1.0 else 0.85
                val script = buildClipCutNormalizeScript(
                    remotePathB64 = b64(src.absolutePath),
                    outputRelPathB64 = b64(outRel),
                    proxyRelPathB64 = null,
                    segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.3}]"""),
                    lutPreset = lutId,
                    lutIntensity = intensity,
                    normalizeLoudness = false,
                )
                val (code, out) = runCmd("bash", "-c", script, env = env)
                assertEquals("LUT '$lutId' failed: $out", 0, code)
                val parsed = parseClipCutOutput(out).getOrThrow()
                assertTrue("LUT '$lutId' must report lutApplied=true", parsed.lutApplied)
                assertTrue(File(tmpHome, "adam-app/$outRel").length() > 300L)
            }

            // Monochrome LUT sanity check (fuji-acros-bw must produce near-neutral RGB)
            val (r, g, b) = sampleRgb(File(tmpHome, "adam-app/public/clips/lut_fuji-acros-bw.mp4"), 20, 45)
            assertTrue("fuji-acros-bw should be monochrome (got R=$r G=$g B=$b)", abs(r - g) <= 10 && abs(g - b) <= 10)

            // Remaining 10 legacy videoFilterPresets (the 10 new ones are tested in ReanimateProToolkitTest)
            val legacyVfx = listOf(
                "bw-dramatic", "sepia-vintage", "high-contrast-news", "rgb-split",
                "film-grain", "vhs-retro", "crisp-sharpen", "duotone-cobalt",
                "duotone-crimson", "dreamy-soft",
            )
            for (preset in legacyVfx) {
                val script = buildClipCutNormalizeScript(
                    remotePathB64 = b64(src.absolutePath),
                    outputRelPathB64 = b64("public/clips/lvfx_$preset.mp4"),
                    proxyRelPathB64 = null,
                    segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.3}]"""),
                    videoFilterPreset = preset,
                    normalizeLoudness = false,
                )
                val (code, out) = runCmd("bash", "-c", script, env = env)
                assertEquals("legacy videoFilter '$preset' failed: $out", 0, code)
            }

            // Remaining 8 legacy lookPresets & 8 legacy audioFx (incl. pitch modes deep-voice & chipmunk)
            val legacyLooks = listOf(
                "teal-orange-subtle", "clean-editorial-warm", "crisp-tech-cool", "film-matte",
                "golden-hour-glow", "moody-emerald", "warm-sepia-matte", "high-fashion-bw",
            )
            val legacyAfx = listOf(
                "radio-eq", "dramatic-echo", "podcast-warm", "megaphone",
                "hall-reverb", "underwater-muffled", "deep-voice", "chipmunk",
            )
            for (i in legacyLooks.indices) {
                val script = buildClipCutNormalizeScript(
                    remotePathB64 = b64(src.absolutePath),
                    outputRelPathB64 = b64("public/clips/lcombo_$i.mp4"),
                    proxyRelPathB64 = null,
                    segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.3}]"""),
                    lookPreset = legacyLooks[i],
                    audioFx = legacyAfx[i],
                    normalizeLoudness = false,
                )
                val (code, out) = runCmd("bash", "-c", script, env = env)
                assertEquals("legacy combo ${legacyLooks[i]} + ${legacyAfx[i]} failed: $out", 0, code)
            }
        } finally {
            tmpHome.deleteRecursively()
        }
    }

    @Test
    fun realFfmpeg_transformEdgeCasesSilentVideoAndBlurBackdropCombo() {
        assumeTrue("ffmpeg required", isBinaryAvailable("ffmpeg"))
        assumeTrue("ffprobe required", isBinaryAvailable("ffprobe"))
        assumeTrue("python3 required", isBinaryAvailable("python3"))
        assumeTrue("bash required", isBinaryAvailable("bash"))

        val tmpHome = Files.createTempDirectory("adam_edge_tx_").toFile()
        try {
            val mediaDir = File(tmpHome, ".adam-media").apply { mkdirs() }
            // Red top half, blue bottom half to prove flipV / rotate180 genuinely transform pixels
            val splitColorSrc = createSyntheticMp4(
                mediaDir,
                "split.mp4",
                w = 320,
                h = 180,
                durSec = "0.6",
                withAudio = true,
                sourceFilter = "color=c=red:s=320x90:r=30:d=0.6[top];color=c=blue:s=320x90:r=30:d=0.6[bot];[top][bot]vstack",
            )
            val silentSrc = createSyntheticMp4(mediaDir, "silent.mp4", w = 320, h = 180, durSec = "0.6", withAudio = false)
            val env = mapOf("HOME" to tmpHome.absolutePath)

            // flipV swaps top (red) and bottom (blue)
            val flipVScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(splitColorSrc.absolutePath),
                outputRelPathB64 = b64("public/clips/flipv.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.5}]"""),
                flipV = true,
                normalizeLoudness = false,
            )
            assertEquals(0, runCmd("bash", "-c", flipVScript, env = env).first)
            val flipTop = sampleRgb(File(tmpHome, "adam-app/public/clips/flipv.mp4"), 160, 20)
            assertTrue("flipV top pixel must be blue-dominant, got $flipTop", flipTop.third > flipTop.first + 80)

            // rotateDeg=180 preserves 320x180 and moves blue to top
            val rot180Script = buildClipCutNormalizeScript(
                remotePathB64 = b64(splitColorSrc.absolutePath),
                outputRelPathB64 = b64("public/clips/rot180.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.5}]"""),
                rotateDeg = 180,
                normalizeLoudness = false,
            )
            val (rot180Code, rot180Out) = runCmd("bash", "-c", rot180Script, env = env)
            assertEquals("rotateDeg=180 failed: $rot180Out", 0, rot180Code)
            val rot180Parsed = parseClipCutOutput(rot180Out).getOrThrow()
            assertEquals(320, rot180Parsed.width)
            assertEquals(180, rot180Parsed.height)
            val rot180Top = sampleRgb(File(tmpHome, "adam-app/public/clips/rot180.mp4"), 160, 20)
            assertTrue("rotateDeg=180 top pixel must be blue-dominant, got $rot180Top", rot180Top.third > rot180Top.first + 80)

            // rotateDeg=270 & -90 swap dimensions to 180x320
            for (deg in listOf(270, -90)) {
                val sc = buildClipCutNormalizeScript(
                    remotePathB64 = b64(silentSrc.absolutePath),
                    outputRelPathB64 = b64("public/clips/rot_$deg.mp4"),
                    proxyRelPathB64 = null,
                    segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.4}]"""),
                    rotateDeg = deg,
                    normalizeLoudness = false,
                )
                val (c, o) = runCmd("bash", "-c", sc, env = env)
                assertEquals("rotateDeg=$deg failed: $o", 0, c)
                val res = parseClipCutOutput(o).getOrThrow()
                assertEquals(180, res.width)
                assertEquals(320, res.height)
            }

            // Combined blurBackdropFill + speedFactor + rotateDeg=90 + fadeIn/Out + reverse + loudnorm
            val comboScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(splitColorSrc.absolutePath),
                outputRelPathB64 = b64("public/clips/blur_combo.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.6}]"""),
                speedFactor = 1.5,
                rotateDeg = 90,
                fadeInSec = 0.15,
                fadeOutSec = 0.15,
                reverse = true,
                blurBackdropFill = true,
                targetWidth = 360,
                targetHeight = 640,
                normalizeLoudness = true,
            )
            val (comboCode, comboOut) = runCmd("bash", "-c", comboScript, env = env)
            assertEquals("blurBackdropFill combo failed: $comboOut", 0, comboCode)
            val comboRes = parseClipCutOutput(comboOut).getOrThrow()
            assertEquals(360, comboRes.width)
            assertEquals(640, comboRes.height)
            assertTrue(comboRes.hasAudio)

            // Silent video through cut_clip (with audioFx + fade + reverse + loudnorm) and stabilize_clip (makeProxy=false)
            val silCutScript = buildClipCutNormalizeScript(
                remotePathB64 = b64(silentSrc.absolutePath),
                outputRelPathB64 = b64("public/clips/silent_cut.mp4"),
                proxyRelPathB64 = null,
                segmentsJsonB64 = b64("""[{"startSec":0.0,"endSec":0.5}]"""),
                audioFx = "radio-eq",
                fadeInSec = 0.1,
                fadeOutSec = 0.1,
                reverse = true,
                normalizeLoudness = true,
            )
            val (scCode, scOut) = runCmd("bash", "-c", silCutScript, env = env)
            assertEquals("silent cut_clip failed: $scOut", 0, scCode)
            assertFalse(parseClipCutOutput(scOut).getOrThrow().hasAudio)

            val silStabScript = buildStabilizeClipScript(
                remotePathB64 = b64(silentSrc.absolutePath),
                outputRelPathB64 = b64("public/clips/silent_stab.mp4"),
                proxyRelPathB64 = null,
                fps = 30,
                makeProxy = false,
            )
            val (ssCode, ssOut) = runCmd("bash", "-c", silStabScript, env = env)
            assertEquals("silent stabilize_clip failed: $ssOut", 0, ssCode)
            val ssRes = parseStabilizeClipOutput(ssOut).getOrThrow()
            assertFalse(ssRes.hasAudio)
            assertEquals(null, ssRes.proxyRelPath)
        } finally {
            tmpHome.deleteRecursively()
        }
    }

    @Test
    fun realFfmpeg_singlePngFrameDefaultGifAndMissingSourceFailures() {
        assumeTrue("ffmpeg required", isBinaryAvailable("ffmpeg"))
        assumeTrue("python3 required", isBinaryAvailable("python3"))
        assumeTrue("bash required", isBinaryAvailable("bash"))

        val tmpHome = Files.createTempDirectory("adam_pro_edges_").toFile()
        try {
            val mediaDir = File(tmpHome, ".adam-media").apply { mkdirs() }
            val src = createSyntheticMp4(mediaDir, "edge.mp4", w = 320, h = 180, durSec = "0.7")
            val env = mapOf("HOME" to tmpHome.absolutePath)

            // Single PNG frame without maxWidth -> no _01 suffix, native width preserved
            val pngScript = buildExtractFramesScript(
                remotePathB64 = b64(src.absolutePath),
                prefixB64 = b64("hero_thumb"),
                timesJsonB64 = b64("[0.2]"),
                imageFormat = "png",
                maxWidth = null,
            )
            val (pCode, pOut) = runCmd("bash", "-c", pngScript, env = env)
            assertEquals("Single PNG extract_frame failed: $pOut", 0, pCode)
            val pRes = parseExtractFramesOutput(pOut).getOrThrow()
            assertEquals(1, pRes.frames.size)
            assertEquals("public/assets/hero_thumb.png", pRes.frames.single().relPath)
            assertEquals(320, pRes.frames.single().width)
            assertTrue(File(tmpHome, "adam-app/public/assets/hero_thumb.png").length() > 500L)

            // export_gif with endSec=null (default duration cap)
            val gifScript = buildExportGifScript(
                remotePathB64 = b64(src.absolutePath),
                outputRelPathB64 = b64("public/clips/default_loop.gif"),
                startSec = 0.0,
                endSec = null,
                width = 200,
                fps = 8,
            )
            val (gCode, gOut) = runCmd("bash", "-c", gifScript, env = env)
            assertEquals("Default export_gif failed: $gOut", 0, gCode)
            val gRes = parseExportGifOutput(gOut).getOrThrow()
            assertEquals(200, gRes.width)
            assertEquals(8, gRes.fps)

            // Missing source must exit non-zero with ERROR:
            val missingPath = b64(File(mediaDir, "does_not_exist.mp4").absolutePath)
            val missFrame = runCmd(
                "bash", "-c",
                buildExtractFramesScript(missingPath, b64("miss"), b64("[0.1]")),
                env = env,
            )
            assertTrue("Missing frame source must fail", missFrame.first != 0 && missFrame.second.contains("ERROR:"))

            val missGif = runCmd(
                "bash", "-c",
                buildExportGifScript(missingPath, b64("public/clips/miss.gif")),
                env = env,
            )
            assertTrue("Missing gif source must fail", missGif.first != 0 && missGif.second.contains("ERROR:"))

            val missStab = runCmd(
                "bash", "-c",
                buildStabilizeClipScript(missingPath, b64("public/clips/miss.mp4"), null, makeProxy = false),
                env = env,
            )
            assertTrue("Missing stabilize source must fail", missStab.first != 0 && missStab.second.contains("ERROR:"))
        } finally {
            tmpHome.deleteRecursively()
        }
    }

    @Test
    fun sandboxVideoClipperTool_endToEndHttpContractsForProActionsAndCutTransforms() = runBlocking {
        var simulateFailure = false
        val capturedCmds = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val path = req.url.encodedPath
            val body = when {
                path.endsWith("/state") || (path.contains("/sandbox/") && req.method == "GET") ->
                    """{"id":"sb-pro-1","state":"started"}"""
                path.endsWith("/execute") -> {
                    val buf = Buffer()
                    req.body?.writeTo(buf)
                    val cmd = runCatching { JSONObject(buf.readUtf8()).optString("command") }.getOrDefault("")
                    capturedCmds += cmd
                    val exitCode = if (simulateFailure && !cmd.contains("__ADAM_HOME__")) 1 else 0
                    val out = when {
                        cmd.contains("__ADAM_FRAMES_START__") -> if (simulateFailure) {
                            "ERROR: simulated frame failure"
                        } else {
                            """
                            __ADAM_FRAMES_START__
                            {"frames":[{"relPath":"public/assets/snap_01.jpg","timeSec":0.5,"sizeBytes":12345,"width":640,"height":360}]}
                            __ADAM_FRAMES_END__
                            """.trimIndent()
                        }
                        cmd.contains("__ADAM_GIF_START__") -> if (simulateFailure) {
                            "ERROR: simulated gif failure"
                        } else {
                            """
                            __ADAM_GIF_START__
                            {"outputRelPath":"public/clips/loop.gif","outputSizeBytes":23456,"durationSec":1.5,"width":480,"height":270,"fps":12}
                            __ADAM_GIF_END__
                            """.trimIndent()
                        }
                        cmd.contains("__ADAM_STABILIZE_START__") -> if (simulateFailure) {
                            "ERROR: simulated stabilize failure"
                        } else {
                            """
                            __ADAM_STABILIZE_START__
                            {"outputRelPath":"public/clips/stab.mp4","outputSizeBytes":34567,"durationSec":2.0,"width":1080,"height":1920,"fps":30,"hasAudio":true,"proxyRelPath":"public/clips/stab_proxy.mp4","proxySizeBytes":4567}
                            __ADAM_STABILIZE_END__
                            """.trimIndent()
                        }
                        cmd.contains("__ADAM_CLIP_START__") -> if (simulateFailure) {
                            "ERROR: simulated cut failure"
                        } else {
                            """
                            __ADAM_CLIP_START__
                            {"outputRelPath":"public/clips/pro_cut.mp4","outputSizeBytes":55555,"durationSec":2.0,"width":1080,"height":1920,"fps":30,"hasAudio":true,"colorGradeBaked":true,"lutApplied":false}
                            __ADAM_CLIP_END__
                            """.trimIndent()
                        }
                        else -> "__ADAM_HOME__/home/daytona__ADAM_HOME__"
                    }
                    JSONObject().put("exitCode", exitCode).put("result", out).toString()
                }
                else -> """{"ok":true}"""
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val daytona = DaytonaClient(http)
        val runtime = HarnessRuntime(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, http),
            gitHubClient = GitHubClient(http),
            daytonaClient = daytona,
            streamClient = http,
            quickClient = http,
            activeCalls = mutableSetOf(),
        )
        var currentWs = WorkspaceEngine.createEmptyWorkspace().copy(daytonaSandboxId = "sb-pro-1", vmBacked = true)
        fun ctx() = HarnessToolContext(
            runtime = runtime,
            workspace = currentWs,
            githubProject = null,
            attachmentFiles = emptyMap(),
            settings = AppSettings(daytonaApiKey = "test-key"),
            builderMode = BuilderMode.REANIMATE,
            onWorkspaceUpdate = { currentWs = it },
        )

        // 1) Unsupported imageFormat must fail honestly (no silent jpg coercion)
        val badFmt = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "extract_frame")
                .put("remotePath", "/home/daytona/.adam-media/src.mp4")
                .put("imageFormat", "webp"),
            ctx(),
        )
        assertFalse(badFmt.ok)
        assertTrue(badFmt.json.optString("error").contains("webp"))

        // 2) "jpeg" alias normalizes to "jpg" and updates vmFileTree
        capturedCmds.clear()
        val frameOk = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "extract_frame")
                .put("remotePath", "/home/daytona/.adam-media/src.mp4")
                .put("outputName", "snap")
                .put("imageFormat", "jpeg")
                .put("timesSec", JSONArray().put(0.5)),
            ctx(),
        )
        assertTrue(frameOk.ok)
        assertTrue(frameOk.json.optString("summary").contains("(jpg)"))
        assertTrue(currentWs.vmFileTree.contains("public/assets/snap_01.jpg"))
        val unescapedCmds = { capturedCmds.map { it.replace("'\\''", "'") } }
        assertTrue(
            "Expected ADAM_FRAME_FMT='jpg' in launched script",
            unescapedCmds().any { it.contains("ADAM_FRAME_FMT='jpg'") },
        )

        // 3) export_gif happy path + vmFileTree
        val gifOk = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "export_gif")
                .put("remotePath", "/home/daytona/.adam-media/src.mp4")
                .put("outputName", "loop.gif")
                .put("startSec", 0.5)
                .put("endSec", 2.0),
            ctx(),
        )
        assertTrue(gifOk.ok)
        assertTrue(currentWs.vmFileTree.contains("public/clips/loop.gif"))

        // 4) stabilize_clip happy path + proxy in vmFileTree
        val stabOk = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "stabilize_clip")
                .put("remotePath", "/home/daytona/.adam-media/src.mp4")
                .put("outputName", "stab.mp4"),
            ctx(),
        )
        assertTrue(stabOk.ok)
        assertTrue(currentWs.vmFileTree.contains("public/clips/stab.mp4"))
        assertTrue(currentWs.vmFileTree.contains("public/clips/stab_proxy.mp4"))

        // 5) cut_clip with all pro transforms echoes flags & bakes 1080x1920 blurBackdropFill default
        val cutOk = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "cut_clip")
                .put("remotePath", "/home/daytona/.adam-media/src.mp4")
                .put("outputName", "pro_cut.mp4")
                .put("startSec", 0.0)
                .put("endSec", 2.0)
                .put("flipH", true)
                .put("flipV", true)
                .put("rotateDeg", 270)
                .put("vignette", 0.6)
                .put("denoiseVideo", true)
                .put("fadeInSec", 0.2)
                .put("fadeOutSec", 0.3)
                .put("reverse", true)
                .put("blurBackdropFill", true),
            ctx(),
        )
        assertTrue(cutOk.ok)
        assertTrue(cutOk.json.optBoolean("flipH"))
        assertTrue(cutOk.json.optBoolean("flipV"))
        assertEquals(270, cutOk.json.optInt("rotateDeg"))
        assertEquals(0.6, cutOk.json.optDouble("vignette"), 0.001)
        assertTrue(cutOk.json.optBoolean("denoiseVideo"))
        assertEquals(0.2, cutOk.json.optDouble("fadeInSec"), 0.001)
        assertEquals(0.3, cutOk.json.optDouble("fadeOutSec"), 0.001)
        assertTrue(cutOk.json.optBoolean("reverse"))
        assertTrue(cutOk.json.optBoolean("blurBackdropFill"))
        val cutCmd = unescapedCmds().firstOrNull { it.contains("ADAM_BLUR_FILL=") }.orEmpty()
        assertTrue("Expected ADAM_BLUR_FILL='1' in launched cut script", cutCmd.contains("ADAM_BLUR_FILL='1'"))
        assertTrue("Expected ADAM_TARGET_W='1080' in launched cut script", cutCmd.contains("ADAM_TARGET_W='1080'"))
        assertTrue("Expected ADAM_TARGET_H='1920' in launched cut script", cutCmd.contains("ADAM_TARGET_H='1920'"))

        val invalidRotate = SandboxVideoClipperTool.execute(
            "sandbox_video_clipper",
            JSONObject()
                .put("action", "cut_clip")
                .put("remotePath", "/home/daytona/.adam-media/src.mp4")
                .put("outputName", "bad_rot.mp4")
                .put("startSec", 0.0)
                .put("endSec", 2.0)
                .put("rotateDeg", 45),
            ctx(),
        )
        assertFalse("Unsupported rotateDeg=45 must return ok=false", invalidRotate.ok)
        assertTrue(invalidRotate.json.optString("error").contains("rotateDeg"))

        // 6) Failure exit codes surface honestly across all 3 new actions
        simulateFailure = true
        for (act in listOf("extract_frame", "export_gif", "stabilize_clip")) {
            val failRes = SandboxVideoClipperTool.execute(
                "sandbox_video_clipper",
                JSONObject().put("action", act).put("remotePath", "/home/daytona/.adam-media/src.mp4"),
                ctx(),
            )
            assertFalse("$act failure must return ok=false", failRes.ok)
            assertTrue(failRes.json.optString("error").contains("simulated"))
        }

        // 7) Path traversal rejections directly on DaytonaClient pro ops
        val badGifPath = daytona.exportGifInSandbox(
            sandboxId = "sb-pro-1",
            remotePath = "/home/daytona/.adam-media/src.mp4",
            outputRelPath = "public/clips/../evil.gif",
            apiKey = "test-key",
        )
        assertTrue(badGifPath.isFailure)

        val badStabPath = daytona.stabilizeClipInSandbox(
            sandboxId = "sb-pro-1",
            remotePath = "/home/daytona/.adam-media/src.mp4",
            outputRelPath = "src/remotion/evil.mp4",
            apiKey = "test-key",
        )
        assertTrue(badStabPath.isFailure)

        val badTimes = daytona.extractFramesInSandbox(
            sandboxId = "sb-pro-1",
            remotePath = "/home/daytona/.adam-media/src.mp4",
            outputPrefix = "snap",
            timesSec = emptyList(),
            apiKey = "test-key",
        )
        assertTrue(badTimes.isFailure)
        assertNotNull(badTimes.exceptionOrNull())
    }
}
