package com.adamstudio.workspace

import com.adamstudio.workspace.data.remote.buildRemotionToolboxDownloadUrls
import com.adamstudio.workspace.data.remote.buildWhisperTranscribeScript
import com.adamstudio.workspace.data.remote.extractRemotionErrorSummary
import com.adamstudio.workspace.data.remote.extractScriptErrorSummary
import com.adamstudio.workspace.data.remote.formatRemotionScale
import com.adamstudio.workspace.data.remote.parseWhisperOutput
import com.adamstudio.workspace.data.remote.resolveSafeRemotionScale
import com.adamstudio.workspace.domain.remotionTemplateFilesMap
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class RemotionAndWhisperDiagnosticsTest {

    @Test
    fun remotionTemplate_pinsOverridesAndDedupeToPreventMultipleVersions() {
        val files = remotionTemplateFilesMap(projectTitle = "Clipper Test", port = 5173)
        val pkg = JSONObject(files.getValue("package.json"))
        val deps = pkg.getJSONObject("dependencies")
        val overrides = pkg.getJSONObject("overrides")
        val remotionVersion = deps.getString("remotion")

        assertEquals(remotionVersion, overrides.getString("remotion"))
        assertEquals(remotionVersion, overrides.getString("@remotion/cli"))
        assertEquals(remotionVersion, overrides.getString("@remotion/player"))
        assertEquals(remotionVersion, overrides.getString("@remotion/bundler"))
        assertEquals(remotionVersion, overrides.getString("@remotion/renderer"))
        assertEquals(remotionVersion, overrides.getString("@remotion/studio"))

        deps.keys().forEach { key ->
            if (key == "remotion" || key.startsWith("@remotion/")) {
                assertEquals("Override must match dep version for $key", remotionVersion, deps.getString(key))
                assertEquals("Override must exist for $key", remotionVersion, overrides.getString(key))
            }
        }

        val viteConfig = files.getValue("vite.config.ts")
        assertTrue(
            "vite.config.ts must dedupe remotion/react/react-dom",
            viteConfig.contains("dedupe: ['remotion', 'react', 'react-dom']"),
        )
    }

    @Test
    fun remotionTemplate_configuresSwangleAndConditionalChromium() {
        val files = remotionTemplateFilesMap(projectTitle = "Clipper Test", port = 5173)
        val config = files.getValue("remotion.config.ts")
        assertTrue(config.contains("Config.setVideoImageFormat('jpeg')"))
        assertTrue(config.contains("Config.setOverwriteOutput(true)"))
        assertTrue(config.contains("Config.setChromeMode('chrome-for-testing')"))
        assertTrue(config.contains("Config.setChromiumOpenGlRenderer('swangle')"))
        assertTrue(config.contains("Config.setOffthreadVideoCacheSizeInBytes(512 * 1024 * 1024)"))
        assertTrue(config.contains("fs.existsSync(bin)"))
        assertTrue(config.contains("Config.setBrowserExecutable(systemChromium)"))
    }

    @Test
    fun remotionTemplate_typesAndClipCompositorMatchRemotion4TypeContract() {
        val files = remotionTemplateFilesMap(projectTitle = "Clipper Test", port = 5173)
        val typesTs = files.getValue("src/remotion/types.ts")
        assertTrue("MainVideoProps must be a type alias for Record<string, unknown> compatibility", typesTs.contains("export type MainVideoProps = {"))
        assertFalse(typesTs.contains("export interface MainVideoProps"))

        val compositor = files.getValue("src/remotion/ClipCompositor.tsx")
        val offthreadIdx = compositor.indexOf("<OffthreadVideo")
        assertTrue(offthreadIdx >= 0)
        val offthreadEnd = compositor.indexOf("/>", startIndex = offthreadIdx)
        val offthreadBlock = compositor.substring(offthreadIdx, offthreadEnd)
        assertFalse(
            "OffthreadVideo must not receive durationInFrames prop inside Sequence",
            offthreadBlock.contains("durationInFrames="),
        )
    }

    @Test
    fun extractRemotionErrorSummary_surfacesRealErrorAboveNodeStack() {
        val log = """
            Bundling Remotion composition...
            Error: No browser executable found at /tmp/missing
                at launchChrome (/home/daytona/adam-app/node_modules/@remotion/renderer/dist/browser.js:42:11)
                at async render (/home/daytona/adam-app/node_modules/@remotion/cli/dist/render.js:169:5)

            Node.js v24.22.1
        """.trimIndent()

        val summary = extractRemotionErrorSummary(log)
        assertNotNull(summary)
        assertTrue(summary!!.contains("Error: No browser executable found"))
        assertFalse(summary.contains("Node.js v24.22.1"))
    }

    @Test
    fun extractRemotionErrorSummary_detectsMultipleVersionsAndHandlesBlank() {
        val dupLog = """
            Uncaught TypeError: Multiple versions of Remotion detected: 4.0.449 and 4.0.450.
                at checkVersion (/home/daytona/adam-app/node_modules/remotion/dist/cjs/index.js:10:5)
            Node.js v24.22.1
        """.trimIndent()
        val dupSummary = extractRemotionErrorSummary(dupLog)
        assertNotNull(dupSummary)
        assertTrue(dupSummary!!.contains("Multiple versions of Remotion detected: 4.0.449 and 4.0.450"))
        assertNull(extractRemotionErrorSummary("   \n  "))
    }

    @Test
    fun whisperScriptAndErrorSummary_preservePipAndTracebackDiagnostics() {
        val script = buildWhisperTranscribeScript(
            remotePathB64 = "L2hvbWUvZGF5dG9uYS8uYWRhbS1tZWRpYS90ZXN0Lm1wNA==",
            modelName = "base",
        )
        assertTrue(script.contains("_PIP_LOG="))
        assertTrue(script.contains("tail -n 25"))

        val traceback = """
            Installing faster-whisper into sandbox venv...
            Traceback (most recent call last):
              File "/home/daytona/.adam-whisper-venv/lib/python3.11/site-packages/faster_whisper/transcribe.py", line 12, in <module>
            ModuleNotFoundError: No module named 'ctranslate2'
        """.trimIndent()
        val summary = extractScriptErrorSummary(traceback)
        assertTrue(summary.startsWith("ModuleNotFoundError: No module named 'ctranslate2'"))
        assertTrue(summary.contains("Traceback (most recent call last):"))
        assertTrue(script.contains("\"av<14\""))
        assertTrue(script.contains("load_pcm_wav_input"))
        assertTrue(script.contains("wave.open"))
        assertTrue(script.contains("model.transcribe(audio_input"))

        val markerErr = parseWhisperOutput(traceback).exceptionOrNull()?.message.orEmpty()
        assertTrue(markerErr.contains("Marker whisper tidak ditemukan"))
        assertTrue(markerErr.contains("ModuleNotFoundError"))
    }

    @Test
    fun resolveSafeRemotionScale_snapsNonIntegerDimensionsToEvenIntegers() {
        val snappedPortrait = resolveSafeRemotionScale(0.67, 1080, 1920)
        assertEquals(0.65, snappedPortrait, 1e-6)
        assertEquals("0.65", formatRemotionScale(snappedPortrait))
        assertEquals(0, (1080 * snappedPortrait).roundToInt() % 2)
        assertEquals(0, (1920 * snappedPortrait).roundToInt() % 2)
        assertTrue(abs(1080 * snappedPortrait - (1080 * snappedPortrait).roundToInt()) < 1e-6)
        assertTrue(abs(1920 * snappedPortrait - (1920 * snappedPortrait).roundToInt()) < 1e-6)

        assertEquals(0.5, resolveSafeRemotionScale(0.5, 1080, 1920), 1e-6)
        assertEquals(0.75, resolveSafeRemotionScale(0.75, 1920, 1080), 1e-6)
        assertEquals("0.5", formatRemotionScale(0.5))

        val snapped4x5 = resolveSafeRemotionScale(0.5, 1080, 1350)
        assertEquals(0, (1080 * snapped4x5).roundToInt() % 2)
        assertEquals(0, (1350 * snapped4x5).roundToInt() % 2)
        assertEquals(1.0, resolveSafeRemotionScale(Double.NaN, 1080, 1920), 1e-6)
    }

    @Test
    fun buildRemotionToolboxDownloadUrls_buildsEncodedDirectStreamingCandidates() {
        val urls = buildRemotionToolboxDownloadUrls(
            toolboxBaseUrl = "https://tb.daytona.local/toolbox/",
            apiUrl = "https://api.daytona.local/api/",
            sandboxId = "sb-123",
            absVmPath = "/home/daytona/adam-app/out/reel.mp4",
        )
        assertEquals(3, urls.size)
        assertTrue(urls[0].startsWith("https://tb.daytona.local/toolbox/files/download?path="))
        assertTrue(urls[0].contains("%2Fhome%2Fdaytona%2Fadam-app%2Fout%2Freel.mp4"))
        assertTrue(urls[1].contains("/files/download-v2?path="))
        assertTrue(urls[2].contains("https://api.daytona.local/api/toolbox/sb-123/toolbox/files/download?path="))
    }
}
