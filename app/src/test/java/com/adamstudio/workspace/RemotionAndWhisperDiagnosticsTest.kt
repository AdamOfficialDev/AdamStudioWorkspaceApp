package com.adamstudio.workspace

import com.adamstudio.workspace.data.remote.buildWhisperTranscribeScript
import com.adamstudio.workspace.data.remote.extractRemotionErrorSummary
import com.adamstudio.workspace.data.remote.extractScriptErrorSummary
import com.adamstudio.workspace.data.remote.parseWhisperOutput
import com.adamstudio.workspace.domain.remotionTemplateFilesMap
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
        assertTrue(summary.contains("Traceback (most recent call last):"))
        assertTrue(summary.contains("ModuleNotFoundError: No module named 'ctranslate2'"))

        val markerErr = parseWhisperOutput(traceback).exceptionOrNull()?.message.orEmpty()
        assertTrue(markerErr.contains("Marker whisper tidak ditemukan"))
        assertTrue(markerErr.contains("ModuleNotFoundError"))
    }
}
