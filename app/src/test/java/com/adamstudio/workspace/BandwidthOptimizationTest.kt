package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiContextCompactor
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.buildGeminiContents
import com.adamstudio.workspace.data.remote.buildSmartScreenshotRunnerJs
import com.adamstudio.workspace.data.remote.buildStreamingPollCommand
import com.adamstudio.workspace.data.remote.execShellWithCwdStreamingImpl
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.gunzipFromBase64
import com.adamstudio.workspace.data.remote.gzipCompressToBase64
import com.adamstudio.workspace.data.remote.isReadOnlySandboxCommand
import com.adamstudio.workspace.data.remote.parseStreamingPollOutput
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

class BandwidthOptimizationTest {

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun unquoteShell(cmd: String): String = cmd.replace("'\\''", "'")

    private fun decodeEmbeddedBase64(cmd: String): String =
        Regex("printf '%s' '([A-Za-z0-9+/=]+)'").findAll(unquoteShell(cmd))
            .mapNotNull { m ->
                runCatching {
                    String(Base64.getDecoder().decode(m.groupValues[1]), StandardCharsets.UTF_8)
                }.getOrNull()
            }
            .joinToString("\n")

    @Test
    fun buildGeminiContents_stripsHistoricalInlineMediaWhileKeepingLatestUserAttachments() {
        val oldUserImg = Attachment(
            id = "att-u1",
            kind = "image",
            name = "old_ref.webp",
            mimeType = "image/webp",
            size = 40_960L,
            data = "OLD_USER_BASE64",
        )
        val oldAssistantQa = Attachment(
            id = "att-a1",
            kind = "image",
            name = "vm_desktop_after_1440x900.webp",
            mimeType = "image/webp",
            size = 128_000L,
            data = "ASSISTANT_QA_BASE64",
            badgeLabel = "After",
            viewport = "Desktop 1440x900",
        )
        val oldLongText = Attachment(
            id = "att-t1",
            kind = "text",
            name = "big_log.txt",
            mimeType = "text/plain",
            textContent = "L".repeat(2500),
        )
        val latestUserImg = Attachment(
            id = "att-u2",
            kind = "image",
            name = "current_bug.webp",
            mimeType = "image/webp",
            size = 32_768L,
            data = "LATEST_USER_BASE64",
        )

        val messages = listOf(
            ChatMessage(id = "m1", role = "user", content = "Turn 1", attachments = listOf(oldUserImg, oldLongText)),
            ChatMessage(id = "m2", role = "assistant", content = "Done QA", attachments = listOf(oldAssistantQa)),
            ChatMessage(id = "m3", role = "user", content = "Fix current screenshot", attachments = listOf(latestUserImg)),
        )

        val contents = buildGeminiContents(messages, continueFrom = null)
        assertEquals(3, contents.length())

        val serialized = contents.toString()
        assertFalse(serialized.contains("OLD_USER_BASE64"))
        assertFalse(serialized.contains("ASSISTANT_QA_BASE64"))
        assertTrue(serialized.contains("LATEST_USER_BASE64"))
        assertTrue(serialized.contains("Riwayat Media: old_ref.webp"))
        assertTrue(serialized.contains("Riwayat Media: vm_desktop_after_1440x900.webp"))
        assertTrue(serialized.contains("dari giliran sebelumnya diringkas"))
    }

    @Test
    fun compactToolTurnsWithBudget_stripsScreenshotInlineDataAfterOneRoundWhileKeepingTwoJsonRounds() {
        val working = JSONArray()
        val pairs = mutableListOf<Pair<Int, Int>>()

        repeat(3) { idx ->
            val mIdx = working.length()
            working.put(
                JSONObject().put("role", "model").put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", "sandbox_capture_screenshot").put("args", JSONObject().put("route", "/r$idx")),
                        ),
                    ),
                ),
            )
            val uIdx = working.length()
            working.put(
                JSONObject().put("role", "user").put(
                    "parts",
                    JSONArray()
                        .put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject().put("name", "sandbox_capture_screenshot").put(
                                    "response",
                                    JSONObject().put("result", JSONObject().put("ok", true).put("output", "short-log-$idx")),
                                ),
                            ),
                        )
                        .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/webp").put("data", "IMG_$idx"))),
                ),
            )
            pairs.add(mIdx to uIdx)
        }

        GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = working,
            toolTurnIndexPairs = pairs,
            keepRecentToolRounds = 2,
            keepRecentInlineDataRounds = 1,
            maxContextTokensBudget = 120_000,
        )

        // Round 0 & Round 1 should have inlineData stripped
        val r0Parts = working.getJSONObject(pairs[0].second).getJSONArray("parts")
        val r1Parts = working.getJSONObject(pairs[1].second).getJSONArray("parts")
        val r2Parts = working.getJSONObject(pairs[2].second).getJSONArray("parts")

        assertFalse((0 until r0Parts.length()).any { r0Parts.getJSONObject(it).has("inlineData") })
        assertFalse((0 until r1Parts.length()).any { r1Parts.getJSONObject(it).has("inlineData") })
        assertTrue((0 until r2Parts.length()).any { r2Parts.getJSONObject(it).has("inlineData") })

        // Round 1 JSON output remains intact while only round 2 keeps image
        val r1Result = r1Parts.getJSONObject(0).getJSONObject("functionResponse").getJSONObject("response").getJSONObject("result")
        assertEquals("short-log-1", r1Result.getString("output"))
    }

    @Test
    fun pullTreeAndFiles_skipsUnchangedFilesAndDecodesGzipChangedBatch() = runBlocking {
        val unchangedContent = "export const theme = 'dark';"
        val changedContentVm = "export const v = 2;"
        val changedPayloadB64 = Base64.getEncoder().encodeToString(changedContentVm.toByteArray(StandardCharsets.UTF_8))
        val gzResponseB64 = gzipCompressToBase64(
            JSONArray()
                .put(JSONObject().put("p", "src/App.tsx").put("b", changedPayloadB64))
                .toString()
                .toByteArray(StandardCharsets.UTF_8),
        )

        val commandsSeen = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-pull/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val decodedScript = decodeEmbeddedBase64(cmd)
                        commandsSeen.add(cmd)
                        when {
                            cmd.contains("find ") ->
                                JSONObject().put("exitCode", 0).put("result", "src/App.tsx\nsrc/Theme.ts\n").toString()
                            decodedScript.contains("__ADAM_BATCH_GZ_START__") -> {
                                JSONObject().put(
                                    "exitCode",
                                    0,
                                ).put(
                                    "result",
                                    "__ADAM_BATCH_GZ_START__\n$gzResponseB64\n__ADAM_BATCH_GZ_END__",
                                ).toString()
                            }
                            else -> JSONObject().put("exitCode", 0).put("result", "").toString()
                        }
                    }
                    else -> """{}"""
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

        val client = DaytonaClient(mockHttp)
        val known = mapOf(
            "src/Theme.ts" to sha256(unchangedContent),
            "src/App.tsx" to sha256("export const v = 1;"),
        )
        val res = client.pullTreeAndFiles(
            sandboxId = "sb-pull",
            knownFileHashes = known,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        ).getOrThrow()

        assertEquals(listOf("src/App.tsx", "src/Theme.ts"), res.first)
        assertEquals(listOf("src/App.tsx" to changedContentVm), res.second)
        assertEquals(2, commandsSeen.size)
        // Verify SHA-256 known hashes were forwarded inside gzip specs payload
        assertTrue(decodeEmbeddedBase64(commandsSeen[1]).contains("__ADAM_BATCH_GZ_START__"))
    }

    @Test
    fun sandboxRunCommand_skipsPullForReadOnlyAndRunsHashDiffForMutatingCommands() = runBlocking {
        // 1. Unit checks for read-only command detector
        assertTrue(isReadOnlySandboxCommand("ls -la && git status"))
        assertTrue(isReadOnlySandboxCommand("npx tsc --noEmit 2>&1"))
        assertTrue(isReadOnlySandboxCommand("CI=true npm test"))
        assertTrue(isReadOnlySandboxCommand("ps aux | grep node"))
        assertFalse(isReadOnlySandboxCommand("npm install lodash"))
        assertFalse(isReadOnlySandboxCommand("echo hello > out.txt"))
        assertFalse(isReadOnlySandboxCommand("sed -i 's/a/b/' src/App.tsx"))
        assertFalse(isReadOnlySandboxCommand("node -e \"require('fs').writeFileSync('a','b')\""))

        // 2. Dispatch integration test: read-only command must NOT trigger find/pullTreeAndFiles
        val execCmds = mutableListOf<String>()
        val updatedJson = """{"name":"app","dependencies":{"zod":"^3.23.0"}}"""
        val updatedB64 = Base64.getEncoder().encodeToString(updatedJson.toByteArray(StandardCharsets.UTF_8))
        val gzPull = gzipCompressToBase64(
            JSONArray().put(JSONObject().put("p", "package.json").put("b", updatedB64)).toString().toByteArray(StandardCharsets.UTF_8),
        )

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-cmd" ->
                        """{"id":"sb-cmd","state":"started"}"""
                    req.method == "GET" && path == "/api/sandbox/sb-cmd/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val decodedScript = decodeEmbeddedBase64(cmd)
                        execCmds.add(cmd)
                        when {
                            decodedScript.contains("__ADAM_HASHES_START__") ->
                                JSONObject().put("exitCode", 0).put(
                                    "result",
                                    "__ADAM_HASHES_START__\n${gzipCompressToBase64("{}".toByteArray())}\n__ADAM_HASHES_END__",
                                ).toString()
                            cmd.contains("find ") ->
                                JSONObject().put("exitCode", 0).put("result", "package.json\nsrc/App.tsx\n").toString()
                            decodedScript.contains("__ADAM_BATCH_GZ_START__") ->
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_BATCH_GZ_START__\n$gzPull\n__ADAM_BATCH_GZ_END__").toString()
                            else -> JSONObject().put("exitCode", 0).put("result", "command-ok").toString()
                        }
                    }
                    else -> """{}"""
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

        val client = DaytonaClient(mockHttp)
        val initialPkg = """{"name":"app"}"""
        val ws = VirtualWorkspace(
            projectId = "proj-cmd",
            daytonaSandboxId = "sb-cmd",
            vmBacked = true,
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", initialPkg, "json"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", "export const App = () => null;", "tsx"),
            ),
        )
        client.markSyncedFiles("sb-cmd", "proj-cmd", listOf(
            "package.json" to initialPkg,
            "src/App.tsx" to "export const App = () => null;",
        ))

        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = client,
        )

        var latestWs = ws
        // Read-only command: git status
        val roRes = engine.executeAgentTool(
            name = "sandbox_run_command",
            args = JSONObject().put("command", "git status"),
            workspace = latestWs,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
            latestUserPrompt = "cek status",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { latestWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(roRes.ok)
        assertEquals(0, roRes.json.getInt("syncedFromVm"))
        assertFalse("Read-only command must skip VM tree pull", execCmds.any { it.contains("find ") })

        // Mutating command: npm install zod -> triggers incremental hash pull
        execCmds.clear()
        val mutRes = engine.executeAgentTool(
            name = "sandbox_run_command",
            args = JSONObject().put("command", "npm install zod"),
            workspace = latestWs,
            githubProject = null,
            settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api"),
            latestUserPrompt = "install zod",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { latestWs = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(mutRes.ok)
        assertEquals(1, mutRes.json.getInt("syncedFromVm"))
        assertTrue(latestWs.files["package.json"]?.content?.contains("zod") == true)
        assertTrue(execCmds.any { it.contains("find ") })
    }

    @Test
    fun syncFiles_warmsColdCacheFromVmHashesAndCompressesDeltaBundle() = runBlocking {
        val fileA = "export const A = 1;\n".repeat(40)
        val fileB = "export const B = 2;\n".repeat(40)
        val fileC = "export const C = 3;\n".repeat(120) // changed on local vs VM (>1200 chars -> compressed upload)

        val vmHashesJson = JSONObject()
            .put("src/A.ts", sha256(fileA))
            .put("src/B.ts", sha256(fileB))
            .put("src/C.ts", sha256("old-c"))
            .toString()
        val vmHashesGzB64 = gzipCompressToBase64(vmHashesJson.toByteArray(StandardCharsets.UTF_8))

        val uploadedCmds = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-cold/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val decodedScript = decodeEmbeddedBase64(cmd)
                        if (decodedScript.contains("__ADAM_HASHES_START__")) {
                            JSONObject().put("exitCode", 0).put(
                                "result",
                                "__ADAM_HASHES_START__\n$vmHashesGzB64\n__ADAM_HASHES_END__",
                            ).toString()
                        } else {
                            uploadedCmds.add(cmd)
                            JSONObject().put("exitCode", 0).put("result", "ok").toString()
                        }
                    }
                    else -> """{}"""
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

        // Fresh DaytonaClient instance = empty in-memory syncedFileHashes (cold cache after restart)
        val client = DaytonaClient(mockHttp)
        client.syncFiles(
            sandboxId = "sb-cold",
            projectId = "proj-cold",
            files = listOf(
                "src/A.ts" to fileA,
                "src/B.ts" to fileB,
                "src/C.ts" to fileC,
            ),
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        )

        val joinedUploads = unquoteShell(uploadedCmds.joinToString("\n"))
        // Verify adam-apply.py gzip upload ran (since fileC > 1200 chars), and gzip roundtrip works
        assertTrue(joinedUploads.contains("/tmp/adam-apply.py"))
        // Extract the gzip base64 payload from upload command and verify ONLY src/C.ts is inside!
        val gzPayloadMatch = Regex("&& printf '%s' '([^']+)' \\| python3 /tmp/adam-apply\\.py").find(joinedUploads)
        val gzPayload = gzPayloadMatch?.groupValues?.get(1) ?: ""
        assertTrue("Expected compressed bundle payload in upload command", gzPayload.isNotEmpty())
        val unpackedArr = JSONArray(String(gunzipFromBase64(gzPayload), StandardCharsets.UTF_8))
        assertEquals(1, unpackedArr.length())
        assertEquals("src/C.ts", unpackedArr.getJSONObject(0).getString("p"))
        assertEquals(fileC, unpackedArr.getJSONObject(0).getString("c"))
    }

    @Test
    fun parseStreamingPollOutput_handlesNoChangeDeltaResetAndCompletion() {
        val rolling = StringBuilder()

        // 1. First delta chunk
        val u1 = parseStreamingPollOutput(
            rawOut = "__ADAM_RUN__\n__ADAM_OFFSET__=12\n__ADAM_LOG_DELTA__\nline 1\nline ",
            currentOffset = 0L,
            rollingLog = rolling,
            fallbackCwd = "~/adam-app",
        )
        assertEquals(12L, u1.nextOffset)
        assertEquals("line 1\nline ", u1.visibleTail)
        assertNull(u1.doneExitCode)

        // 2. Idle NO_CHANGE poll preserves buffer without re-transferring lines
        val u2 = parseStreamingPollOutput(
            rawOut = "__ADAM_RUN__\n__ADAM_OFFSET__=12\n__ADAM_NO_CHANGE__",
            currentOffset = u1.nextOffset,
            rollingLog = rolling,
            fallbackCwd = "~/adam-app",
        )
        assertEquals(12L, u2.nextOffset)
        assertEquals("line 1\nline ", u2.visibleTail)
        assertNull(u2.doneExitCode)

        // 3. Final delta + DONE + PWD
        val u3 = parseStreamingPollOutput(
            rawOut = "__ADAM_DONE__=0\n__ADAM_PWD__=/home/daytona/adam-app/src\n__ADAM_OFFSET__=20\n__ADAM_LOG_DELTA__\n2 done\n",
            currentOffset = u2.nextOffset,
            rollingLog = rolling,
            fallbackCwd = "~/adam-app",
        )
        assertEquals(20L, u3.nextOffset)
        assertEquals(0, u3.doneExitCode)
        assertEquals("~/adam-app/src", u3.nextCwd)
        assertEquals("line 1\nline 2 done", u3.visibleTail)

        // 4. Truncation/reset keeps rolling log capped at 140 lines
        val manyLines = (1..200).joinToString("\n") { "row-$it" }
        val u4 = parseStreamingPollOutput(
            rawOut = "__ADAM_DONE__=1\n__ADAM_PWD__=/root/adam-app\n__ADAM_OFFSET__=900\n__ADAM_LOG_RESET__\n$manyLines",
            currentOffset = u3.nextOffset,
            rollingLog = rolling,
            fallbackCwd = "~/adam-app",
        )
        assertEquals(1, u4.doneExitCode)
        assertEquals("~/adam-app", u4.nextCwd)
        assertEquals(140, u4.visibleTail.lines().size)
        assertEquals("row-61", u4.visibleTail.lines().first())
        assertEquals("row-200", u4.visibleTail.lines().last())
    }

    @Test
    fun buildSmartScreenshotRunnerJs_usesMobile1xDprAndCompactJpegQuality() {
        val js = buildSmartScreenshotRunnerJs(
            targetUrl = "http://127.0.0.1:5173/",
            vpJson = """["desktop","mobile"]""",
            captureScope = "auto",
            selector = null,
            textTarget = null,
            scrollPercent = null,
            actionsJson = "[]",
        )

        assertTrue(js.contains("desktop: { width: 1440, height: 900, isMobile: false, hasTouch: false, deviceScaleFactor: 1.25 }"))
        assertTrue(js.contains("tablet: { width: 768, height: 1024, isMobile: true, hasTouch: true, deviceScaleFactor: 1.5 }"))
        assertTrue(js.contains("mobile: { width: 390, height: 844, isMobile: true, hasTouch: true, deviceScaleFactor: 2 }"))
        assertTrue(js.contains("quality: 80"))
        assertTrue(js.contains("quality: 82"))
        assertTrue(js.contains("quality: 84"))
        assertFalse(js.contains("quality: 88"))
        assertFalse(js.contains("quality: 90"))
    }

    @Test
    fun buildStreamingPollCommand_andMultiPollStreaming_advancesTailByteOffsetWithoutDuplication() = runBlocking {
        val poll0 = buildStreamingPollCommand("/tmp/a.ec", "/tmp/a.pwd", "/tmp/a.log", 0L)
        val poll128 = buildStreamingPollCommand("/tmp/a.ec", "/tmp/a.pwd", "/tmp/a.log", 128L)

        assertTrue(poll0.contains("tail -c +1 \"/tmp/a.log\""))
        assertTrue(poll128.contains("tail -c +129 \"/tmp/a.log\""))
        assertTrue(poll128.contains("DELTA_BYTES=\$((CUR_SIZE - 128))"))
        assertTrue(poll128.contains("NEXT_OFF=\$((128 + 24576))"))
        assertFalse(poll128.contains("lastByteOffset"))

        val seenTailStarts = mutableListOf<String>()
        var pollCount = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-stream/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        if (cmd.contains("nohup bash")) {
                            JSONObject().put("exitCode", 0).put("result", "1234").toString()
                        } else {
                            Regex("tail -c (\\+\\d+)").find(cmd)?.groupValues?.get(1)?.let { seenTailStarts.add(it) }
                            pollCount += 1
                            val out = when (pollCount) {
                                1 -> "__ADAM_RUN__\n__ADAM_OFFSET__=12\n__ADAM_LOG_DELTA__\nstep1\nstep2\n"
                                2 -> "__ADAM_RUN__\n__ADAM_OFFSET__=12\n__ADAM_NO_CHANGE__"
                                else -> "__ADAM_DONE__=0\n__ADAM_PWD__=/home/daytona/adam-app\n__ADAM_OFFSET__=22\n__ADAM_LOG_DELTA__\nstep3 done\n"
                            }
                            JSONObject().put("exitCode", 0).put("result", out).toString()
                        }
                    }
                    else -> """{}"""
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

        val client = DaytonaClient(mockHttp)
        val emitted = mutableListOf<String>()
        val (res, cwd) = client.execShellWithCwdStreamingImpl(
            sandboxId = "sb-stream",
            command = "npm run build",
            currentCwd = "~/adam-app",
            timeoutSec = 30,
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
            onProgressOutput = { emitted.add(it) },
        )

        assertEquals(0, res.exitCode)
        assertEquals("~/adam-app", cwd)
        assertEquals("step1\nstep2\nstep3 done", res.output)
        assertEquals(listOf("+1", "+13", "+13"), seenTailStarts)
        assertEquals(listOf("step1\nstep2", "step1\nstep2\nstep3 done"), emitted)
    }

    @Test
    fun syncFiles_protectsVmRuntimeFilesAndPullHandlesEmptyFilesAndRedirRegex() = runBlocking {
        // 1. Protected runtime files (.env, lockfiles) must never be auto-deleted by delta sync plan
        val client = DaytonaClient()
        client.markSyncedFiles(
            sandboxId = "sb-prot",
            projectId = "proj-prot",
            files = listOf(
                "src/App.tsx" to "old",
                ".env" to "SECRET=1",
                ".env.local" to "LOCAL=2",
                "package-lock.json" to "{}",
                "src/Obsolete.tsx" to "gone",
            ),
        )
        val (changed, deletes, _) = client.computeDeltaSyncPlan(
            sandboxId = "sb-prot",
            projectId = "proj-prot",
            files = listOf("src/App.tsx" to "old"),
            deletedPaths = emptyList(),
            forceFull = false,
        )
        assertTrue(changed.isEmpty())
        assertEquals(listOf("src/Obsolete.tsx"), deletes)

        // Explicit deletion still removes if explicitly requested
        val (_, explicitDeletes, _) = client.computeDeltaSyncPlan(
            sandboxId = "sb-prot",
            projectId = "proj-prot",
            files = listOf("src/App.tsx" to "old"),
            deletedPaths = listOf(".env"),
            forceFull = false,
        )
        assertTrue(explicitDeletes.contains(".env"))

        // 2. Cold-cache warming checks only candidatePaths (not VM .env/lockfiles)
        val emptyGz = gzipCompressToBase64(
            JSONArray()
                .put(JSONObject().put("p", "src/empty.ts").put("b", ""))
                .put(JSONObject().put("p", "src/ok.ts").put("b", Base64.getEncoder().encodeToString("ok".toByteArray())))
                .toString()
                .toByteArray(StandardCharsets.UTF_8),
        )
        val pullHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path.endsWith("/toolbox-proxy-url") ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        if (cmd.contains("find ")) {
                            JSONObject().put("exitCode", 0).put("result", "src/empty.ts\nsrc/ok.ts\n").toString()
                        } else {
                            JSONObject().put("exitCode", 0).put("result", "__ADAM_BATCH_GZ_START__\n$emptyGz\n__ADAM_BATCH_GZ_END__").toString()
                        }
                    }
                    else -> "{}"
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
        val pulled = DaytonaClient(pullHttp).pullTreeAndFiles(
            sandboxId = "sb-empty",
            apiKey = "dt-key",
            apiUrl = "https://mock.daytona.local/api",
        ).getOrThrow().second
        assertEquals(listOf("src/empty.ts" to "", "src/ok.ts" to "ok"), pulled)

        // 3. Redirection boundary edge cases
        assertTrue(isReadOnlySandboxCommand("ls -la >/dev/null 2>&1"))
        assertTrue(isReadOnlySandboxCommand("git status >&2"))
        assertFalse(isReadOnlySandboxCommand("echo hi >/dev/null2"))
    }
}
