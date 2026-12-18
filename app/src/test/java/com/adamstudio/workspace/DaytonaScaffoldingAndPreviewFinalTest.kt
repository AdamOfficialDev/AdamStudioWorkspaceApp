package com.adamstudio.workspace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.buildVmNpmSyncSnippet
import com.adamstudio.workspace.data.remote.detectWorkspaceTopology
import com.adamstudio.workspace.data.remote.installDependenciesForTopology
import com.adamstudio.workspace.ui.sheets.workspace.WorkspacePreviewTab
import com.adamstudio.workspace.ui.sheets.workspace.shouldAttachPreviewTokenHeader
import com.adamstudio.workspace.ui.theme.AdamStudioTheme
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-xxhdpi")
class DaytonaScaffoldingAndPreviewFinalTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun unquoteCommand(cmd: String): String {
        val raw = if (cmd.startsWith("bash -lc '") && cmd.endsWith("'")) {
            cmd.removePrefix("bash -lc '").removeSuffix("'")
        } else {
            cmd
        }
        return raw.replace("'\\''", "'")
    }

    private fun mockDaytonaClient(
        capturedCommands: MutableList<String>,
        treePaths: List<String> = listOf("package.json", "index.html", "src/App.tsx"),
        execResultOverride: (String) -> Pair<Int, String> = { 0 to "ok" },
    ): DaytonaClient {
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-final" ->
                        """{"id":"sb-final","state":"started","public":true,"autoStopInterval":15}"""
                    req.method == "GET" && path == "/api/sandbox/sb-final/toolbox-proxy-url" ->
                        """{"url":"https://tb.daytona.local/sb-final"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-final/ports/5173/preview-url" ->
                        """{"url":"https://5173-sb-final.daytona.app","token":"tok-final"}"""
                    req.method == "POST" && path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        capturedCommands.add(cmd)
                        val (ec, out) = when {
                            cmd.contains("find ") && cmd.contains(" | sort") -> 0 to treePaths.joinToString("\n")
                            cmd.contains("__ADAM_VM_CRITICAL_MISSING__") -> 0 to "__ADAM_VM_CRITICAL_OK__"
                            else -> execResultOverride(cmd)
                        }
                        JSONObject().put("exitCode", ec).put("result", out).toString()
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
            }
            .build()
        return DaytonaClient(http)
    }

    private fun isUnixLike(): Boolean =
        System.getProperty("os.name")?.lowercase()?.contains("win") != true

    private fun findNodeBinary(): String? {
        if (!isUnixLike()) return null
        val proc = runCatching {
            ProcessBuilder("sh", "-c", "command -v node").redirectErrorStream(true).start()
        }.getOrNull() ?: return null
        val path = proc.inputStream.bufferedReader().readText().trim()
        return if (proc.waitFor() == 0 && path.isNotBlank()) path else null
    }

    @Test
    fun finalizeStage_nodeCopyPreservesBinViteSymlinkAndResolvesRelativeCliImport() = runBlocking {
        val captured = mutableListOf<String>()
        val client = mockDaytonaClient(captured)
        val res = client.initTemplateInSandbox(
            sandboxId = "sb-final",
            projectId = "proj-final",
            template = "vite-react-ts",
            projectTitle = "Final Test App",
            port = 5173,
            installDeps = false,
            overwrite = false,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(res.ok)

        val scaffoldCmd = unquoteCommand(captured.first { it.contains("create-vite@6") })
        val nodeCopyMatch = Regex("""node --input-type=commonjs -e "([^"]+)" "\$\{?STAGE_DIR\}?" "\$\{?APP_DIR\}?"""")
            .find(scaffoldCmd)
        assertTrue("Expected symlink-preserving Node copy snippet in finalizeStage", nodeCopyMatch != null)
        assertTrue(
            "Expected atomic node_modules mv guard before Node merge in finalizeStage",
            scaffoldCmd.contains("mv \"\$STAGE_DIR/node_modules\" \"\$APP_DIR/node_modules\""),
        )
        val nodeCopyCode = nodeCopyMatch!!.groupValues[1]

        val nodeBin = findNodeBinary()
        if (nodeBin != null) {
            val tmpRoot: Path = Files.createTempDirectory("adam_symlink_copy_test_")
            try {
                val stageDir = Files.createDirectories(tmpRoot.resolve("stage"))
                val appDir = Files.createDirectories(tmpRoot.resolve("app"))

                stageDir.resolve("package.json").toFile().writeText("""{"name":"test","type":"module"}""")
                val viteDistDir = Files.createDirectories(stageDir.resolve("node_modules/vite/dist/node"))
                val viteBinDir = Files.createDirectories(stageDir.resolve("node_modules/vite/bin"))
                val dotBinDir = Files.createDirectories(stageDir.resolve("node_modules/.bin"))

                viteDistDir.resolve("cli.js").toFile().writeText("console.log('__CLI_OK__');\n")
                viteBinDir.resolve("vite.js").toFile().writeText("import '../dist/node/cli.js';\n")
                val stageSymlink = dotBinDir.resolve("vite")
                Files.createSymbolicLink(stageSymlink, Paths.get("../vite/bin/vite.js"))

                // Also verify Node merge preserves symlinks for non-node_modules entries
                stageDir.resolve("src").toFile().mkdirs()
                stageDir.resolve("src/real.txt").toFile().writeText("ok")
                Files.createSymbolicLink(stageDir.resolve("src/link.txt"), Paths.get("real.txt"))

                val finalizeBlock = """
set -e
STAGE_DIR="$stageDir"
APP_DIR="$appDir"
if [ -d "${'$'}STAGE_DIR/node_modules" ] && [ ! -d "${'$'}APP_DIR/node_modules/.bin" ]; then
  rm -rf "${'$'}APP_DIR/node_modules"
  mv "${'$'}STAGE_DIR/node_modules" "${'$'}APP_DIR/node_modules"
fi
"$nodeBin" --input-type=commonjs -e "$nodeCopyCode" "${'$'}STAGE_DIR" "${'$'}APP_DIR"
""".trimIndent()
                val cpProc = ProcessBuilder("bash", "-c", finalizeBlock)
                    .redirectErrorStream(true)
                    .start()
                val cpOut = cpProc.inputStream.bufferedReader().readText()
                assertEquals("finalizeStage merge must exit 0: $cpOut", 0, cpProc.waitFor())

                assertTrue("Expected package.json merged into APP_DIR", Files.exists(appDir.resolve("package.json")))
                assertTrue("Expected src/link.txt to remain a symlink", Files.isSymbolicLink(appDir.resolve("src/link.txt")))
                val copiedBinVite = appDir.resolve("node_modules/.bin/vite")
                assertTrue("Moved node_modules/.bin/vite MUST remain a symlink", Files.isSymbolicLink(copiedBinVite))
                assertEquals(
                    "Symlink target must remain relative ../vite/bin/vite.js",
                    Paths.get("../vite/bin/vite.js"),
                    Files.readSymbolicLink(copiedBinVite),
                )

                val runViteProc = ProcessBuilder(nodeBin, copiedBinVite.toString())
                    .directory(appDir.toFile())
                    .redirectErrorStream(true)
                    .start()
                val runOut = runViteProc.inputStream.bufferedReader().readText()
                assertEquals("Executing symlinked node_modules/.bin/vite must succeed: $runOut", 0, runViteProc.waitFor())
                assertTrue("Expected __CLI_OK__ from ../dist/node/cli.js, got: $runOut", runOut.contains("__CLI_OK__"))
            } finally {
                tmpRoot.toFile().deleteRecursively()
            }
        }
    }

    @Test
    fun installDependenciesAndNpmSync_detectAndHealCorruptedNonSymlinkBinVite() = runBlocking {
        val captured = mutableListOf<String>()
        val client = mockDaytonaClient(captured)
        val files = listOf(
            "package.json" to """{"name":"app","scripts":{"dev":"vite","build":"vite build"},"devDependencies":{"vite":"^6.2.0"}}""",
            "index.html" to "<div id='root'></div>",
            "src/App.tsx" to "export default function App(){return null}",
        )
        val spec = detectWorkspaceTopology(files)
        val (ok, _) = client.installDependenciesForTopology(
            sandboxId = "sb-final",
            toolboxBaseUrl = "https://tb.daytona.local/sb-final",
            spec = spec,
            files = files,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(ok)
        val installCmd = unquoteCommand(captured.single())

        if (isUnixLike()) {
            val syntaxProc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            syntaxProc.outputStream.bufferedWriter().use { it.write(installCmd) }
            val syntaxOut = syntaxProc.inputStream.bufferedReader().readText()
            assertEquals("installDependenciesForTopology bash syntax must be valid: $syntaxOut", 0, syntaxProc.waitFor())

            val tmpDir = Files.createTempDirectory("adam_heal_bin_test_")
            try {
                val dotBin = Files.createDirectories(tmpDir.resolve("node_modules/.bin"))
                val viteBin = Files.createDirectories(tmpDir.resolve("node_modules/vite/bin"))
                viteBin.resolve("vite.js").toFile().writeText("import '../dist/node/cli.js';\n")
                // Simulate previously dereferenced broken regular file in node_modules/.bin/vite
                dotBin.resolve("vite").toFile().writeText("import '../dist/node/cli.js';\n")

                val healScript = """
                    set -e
                    cd "${tmpDir}"
                    NEED_INSTALL=0
                    if [ -d node_modules/.bin ]; then
                      for _bin in node_modules/.bin/*; do
                        if [ -e "${'$'}_bin" ] && [ ! -L "${'$'}_bin" ] && grep -qE "\.\./(dist|lib|bin|cli|src|build)/" "${'$'}_bin" 2>/dev/null; then
                          rm -rf node_modules/.bin
                          NEED_INSTALL=1
                          break
                        fi
                      done
                    fi
                    echo "NEED_INSTALL=${'$'}NEED_INSTALL"
                """.trimIndent()
                val healProc = ProcessBuilder("bash", "-c", healScript).redirectErrorStream(true).start()
                val healOut = healProc.inputStream.bufferedReader().readText()
                assertEquals("Heal check failed: $healOut", 0, healProc.waitFor())
                assertTrue("Corrupted non-symlink .bin/vite must trigger NEED_INSTALL=1: $healOut", healOut.contains("NEED_INSTALL=1"))
                assertFalse("Corrupted node_modules/.bin must be wiped before reinstall", Files.exists(dotBin))
            } finally {
                tmpDir.toFile().deleteRecursively()
            }
        }

        val vmSyncSnippet = buildVmNpmSyncSnippet()
        assertTrue(vmSyncSnippet.contains("rm -rf node_modules/.bin"))
    }

    @Test
    fun initTemplateInSandbox_remotionAndOverwritePreserveSymlinks() = runBlocking {
        val captured = mutableListOf<String>()
        val client = mockDaytonaClient(
            capturedCommands = captured,
            treePaths = listOf("package.json", "remotion.config.ts", "src/App.tsx", "src/remotion/Root.tsx"),
        )
        val remotionRes = client.initTemplateInSandbox(
            sandboxId = "sb-final",
            projectId = "proj-remotion",
            template = "remotion",
            projectTitle = "Reel Test",
            port = 5173,
            installDeps = false,
            overwrite = false,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(remotionRes.ok)
        val remotionCmd = unquoteCommand(captured.first { it.contains("remotion.config.ts") })
        assertTrue("Remotion template must preserve symlinks on finalizeStage", remotionCmd.contains("e.isSymbolicLink()"))
        assertTrue("Remotion template must write .adam-pkg-hash", remotionCmd.contains(".adam-pkg-hash"))

        val overwriteCaptured = mutableListOf<String>()
        val overwriteClient = mockDaytonaClient(overwriteCaptured)
        val overwriteRes = overwriteClient.initTemplateInSandbox(
            sandboxId = "sb-final",
            projectId = "proj-ow",
            template = "vite-react-ts",
            projectTitle = "Overwrite Test",
            installDeps = false,
            overwrite = true,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(overwriteRes.ok)
        val owCmd = unquoteCommand(overwriteCaptured.first { it.contains("create-vite@6") })
        assertTrue("Overwrite finalizeStage must use cp -af to preserve symlinks", owCmd.contains("cp -af"))
    }

    @Test
    fun workspacePreviewTab_hasNoLocalHtmlShellUiOrLocalModeLeftover() {
        assertTrue(shouldAttachPreviewTokenHeader("5173-sb.daytona.app", "5173-sb.daytona.app"))
        assertFalse(shouldAttachPreviewTokenHeader("other.daytona.app", "5173-sb.daytona.app"))

        val remotionWs = VirtualWorkspace(
            projectId = "proj-remotion-ui",
            daytonaSandboxId = "sb-final",
            daytonaPreviewUrl = null,
            files = linkedMapOf(
                "package.json" to WorkspaceFile(
                    "package.json",
                    """{"name":"reel","dependencies":{"remotion":"4.0.245","react":"^18.3.1"}}""",
                    "json",
                ),
                "remotion.config.ts" to WorkspaceFile("remotion.config.ts", "export default {};", "ts"),
            ),
        )
        composeTestRule.setContent {
            AdamStudioTheme {
                WorkspacePreviewTab(
                    workspace = remotionWs,
                    daytonaBusy = false,
                    hasDaytonaKey = true,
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

        composeTestRule.onNodeWithText("Daytona VM Preview Belum Aktif").assertIsDisplayed()
        composeTestRule.onNodeWithTag("workspace_run_daytona_empty_cta").assertIsDisplayed()
        composeTestRule.onNodeWithTag("workspace_render_mp4_empty_cta").assertIsDisplayed()
        composeTestRule.onNodeWithText("Preview Lokal (Shell HTML)").assertDoesNotExist()
        composeTestRule.onNodeWithTag("workspace_local_preview_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("workspace_local_preview_chip").assertDoesNotExist()
    }
}
