package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.executeCancellable
import com.adamstudio.workspace.data.remote.isStreamingShellCommand
import com.adamstudio.workspace.data.remote.parseFastExecMetaOutput
import com.adamstudio.workspace.data.remote.suspendRunCatching
import com.adamstudio.workspace.domain.WorkspaceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StopAndCloneRegressionTest {

    @Test
    fun suspendRunCatching_rethrowsCancellationException() {
        var caughtCancellation = false
        try {
            suspendRunCatching<String> {
                throw CancellationException("stopped by user")
            }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("suspendRunCatching must rethrow CancellationException", caughtCancellation)
    }

    @Test
    fun executeCancellable_abortsBlockedSocketImmediately() = runBlocking {
        ServerSocket(0).use { server ->
            val port = server.localPort
            val acceptThread = Thread {
                runCatching {
                    server.accept().use { sock ->
                        // Hold socket open without sending headers to simulate hung SSE/VM call
                        Thread.sleep(5_000)
                        sock.getOutputStream()
                    }
                }
            }.apply { isDaemon = true; start() }

            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
            val activeCalls = ConcurrentHashMap.newKeySet<Call>()
            var cancelledImmediately = false

            val job = launch(Dispatchers.IO) {
                try {
                    val req = Request.Builder().url("http://127.0.0.1:$port/stream").get().build()
                    client.newCall(req).executeCancellable(activeCalls) { resp ->
                        resp.body?.string()
                    }
                } catch (_: CancellationException) {
                    cancelledImmediately = true
                }
            }

            delay(150)
            val stopAt = System.currentTimeMillis()
            activeCalls.toList().forEach { runCatching { it.cancel() } }
            job.cancel()
            job.join()
            val elapsedMs = System.currentTimeMillis() - stopAt

            assertTrue("Cancelled call should propagate CancellationException", cancelledImmediately)
            assertTrue("Stop cancellation should finish well under 1s, took ${elapsedMs}ms", elapsedMs < 1_000)
            assertTrue("activeCalls set should be cleaned up", activeCalls.isEmpty())
            acceptThread.interrupt()
        }
    }

    @Test
    fun extractCloneableEntriesFromZipBytes_keepsFullRepoBeyond45Files() {
        val baos = ByteArrayOutputStream()
        val expectedPaths = mutableListOf<String>()
        ZipOutputStream(baos).use { zos ->
            val rootPrefix = "adam-repo-deadbeef1234/"
            fun putText(rel: String, text: String, track: Boolean = true) {
                zos.putNextEntry(ZipEntry(rootPrefix + rel))
                zos.write(text.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
                if (track) expectedPaths.add(rel)
            }

            putText("package.json", "{\"name\":\"demo\"}")
            putText("vite.config.mts", "export default {}")
            putText("src/App.tsx", "export default function App(){return null}")
            for (i in 1..20) {
                putText("src/components/ui/comp-$i.tsx", "export const Comp$i = () => null;")
            }
            for (i in 1..25) {
                putText("src/lib/util-$i.ts", "export const util$i = $i;")
            }
            for (i in 1..10) {
                putText("src/hooks/useHook$i.ts", "export function useHook$i(){return $i}")
            }
            // Should be skipped
            putText("node_modules/react/index.js", "ignored", track = false)
            putText("package-lock.json", "{}", track = false)
            putText(".git/HEAD", "ref: refs/heads/main", track = false)
        }

        val client = GitHubClient()
        val extracted = client.extractCloneableEntriesFromZipBytes(baos.toByteArray(), maxFiles = 1500)
        val extractedPaths = extracted.map { it.first }.toSet()

        assertEquals(expectedPaths.size, extracted.size)
        assertTrue("Expected > 55 files, got ${extracted.size}", extracted.size >= 58)
        assertTrue(extractedPaths.contains("src/components/ui/comp-20.tsx"))
        assertTrue(extractedPaths.contains("src/lib/util-25.ts"))
        assertTrue(extractedPaths.contains("src/hooks/useHook10.ts"))
        assertFalse(extractedPaths.any { it.startsWith("node_modules/") || it.startsWith(".git/") || it == "package-lock.json" })
    }

    @Test
    fun scaffoldRunnableProjectFiles_preservesMtsMjsCjsConfigsAndAllModules() {
        val wsFiles = linkedMapOf(
            "package.json" to WorkspaceFile("package.json", "{\"name\":\"demo\",\"dependencies\":{\"vite\":\"^5.0.0\"}}", "json"),
            "vite.config.mts" to WorkspaceFile("vite.config.mts", "// custom mts config", "typescript"),
            "tailwind.config.mjs" to WorkspaceFile("tailwind.config.mjs", "// custom mjs config", "javascript"),
            "postcss.config.mjs" to WorkspaceFile("postcss.config.mjs", "// custom postcss mjs", "javascript"),
            "src/components/ui/button.tsx" to WorkspaceFile("src/components/ui/button.tsx", "export const Button = () => null;", "tsx"),
            "src/lib/utils.ts" to WorkspaceFile("src/lib/utils.ts", "export const cn = () => '';", "typescript"),
        )
        val scaffolded = WorkspaceEngine.scaffoldRunnableProjectFiles(wsFiles, "Demo").toMap()

        assertFalse("Should not generate duplicate vite.config.ts when vite.config.mts exists", scaffolded.containsKey("vite.config.ts"))
        assertFalse("Should not generate duplicate tailwind.config.js when tailwind.config.mjs exists", scaffolded.containsKey("tailwind.config.js"))
        assertFalse("Should not generate duplicate postcss.config.js when postcss.config.mjs exists", scaffolded.containsKey("postcss.config.js"))
        assertTrue(scaffolded.containsKey("src/components/ui/button.tsx"))
        assertTrue(scaffolded.containsKey("src/lib/utils.ts"))
    }

    @Test
    fun ensureSandbox_reusesExistingSandboxMatchingProjectLabel() = runBlocking {
        var postCreateCalled = false
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "POST" && path == "/api/sandbox" -> {
                        postCreateCalled = true
                        """{"id":"sb-new","state":"started"}"""
                    }
                    req.method == "GET" && path == "/api/sandbox" -> {
                        """[
                            {"id":"sb-dead","state":"error","labels":{"adamProjectId":"ws-123"}},
                            {"id":"sb-existing","state":"started","snapshot":"daytona-large","labels":{"adamProjectId":"ws-123"}}
                        ]"""
                    }
                    req.method == "GET" && path == "/api/sandbox/sb-existing" -> {
                        """{"id":"sb-existing","state":"started"}"""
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
        val res = client.ensureSandbox(
            sandboxId = null,
            projectId = "ws-123",
            apiKey = "test-key",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(res.isSuccess)
        assertEquals("sb-existing", res.getOrNull())
        assertFalse("Should reuse existing sandbox instead of creating duplicate", postCreateCalled)
    }

    @Test
    fun ensureSandbox_createsDaytonaLargeSnapshotWithProjectLabel() = runBlocking {
        var capturedCreatePayload = ""
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox" -> "[]"
                    req.method == "POST" && path == "/api/sandbox" -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        capturedCreatePayload = buf.readUtf8()
                        """{"id":"sb-large-1","state":"started"}"""
                    }
                    req.method == "GET" && path == "/api/sandbox/sb-large-1" -> {
                        """{"id":"sb-large-1","state":"started"}"""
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
        val res = client.ensureSandbox(
            sandboxId = null,
            projectId = "ws-999",
            apiKey = "test-key",
            apiUrl = "https://mock.daytona.local/api",
        )
        assertTrue(res.isSuccess)
        assertEquals("sb-large-1", res.getOrNull())
        assertTrue("Expected daytona-large snapshot in payload: $capturedCreatePayload", capturedCreatePayload.contains("\"snapshot\":\"daytona-large\""))
        assertTrue("Expected adamProjectId label in payload: $capturedCreatePayload", capturedCreatePayload.contains("\"adamProjectId\":\"ws-999\""))
    }

    @Test
    fun computeDeltaSyncPlan_skipsUnchangedFilesAndDetectsChangesAndDeletes() {
        val client = DaytonaClient()
        val initialFiles = listOf(
            "package.json" to "{\"name\":\"demo\"}",
            "src/App.tsx" to "export default function App(){return 1}",
        )
        val (up1, del1, hashes1) = client.computeDeltaSyncPlan("sb-1", "proj-1", initialFiles, emptyList(), forceFull = false)
        assertEquals(2, up1.size)
        assertTrue(del1.isEmpty())
        client.markSyncedFiles("sb-1", "proj-1", initialFiles)
        assertEquals(2, hashes1.size)

        // Identical files -> 0 uploads, 0 deletes
        val (up2, del2, _) = client.computeDeltaSyncPlan("sb-1", "proj-1", initialFiles, emptyList(), forceFull = false)
        assertTrue("Expected 0 uploads for unchanged files", up2.isEmpty())
        assertTrue(del2.isEmpty())

        // Modify 1 file and remove 1 file
        val updatedFiles = listOf("src/App.tsx" to "export default function App(){return 2}")
        val (up3, del3, _) = client.computeDeltaSyncPlan("sb-1", "proj-1", updatedFiles, emptyList(), forceFull = false)
        assertEquals(listOf("src/App.tsx"), up3.map { it.first })
        assertEquals(listOf("package.json"), del3)

        // forceFull uploads all current files
        val (up4, _, _) = client.computeDeltaSyncPlan("sb-1", "proj-1", initialFiles, emptyList(), forceFull = true)
        assertEquals(2, up4.size)
    }

    @Test
    fun ensureSandboxAndToolboxCache_reusesFastAndInvalidatesOnStop() = runBlocking {
        var getSandboxCalls = 0
        var toolboxLookupCalls = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "GET" && path == "/api/sandbox/sb-cached" -> {
                        getSandboxCalls += 1
                        """{"id":"sb-cached","state":"started"}"""
                    }
                    req.method == "GET" && path == "/api/sandbox/sb-cached/toolbox-proxy-url" -> {
                        toolboxLookupCalls += 1
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    }
                    req.method == "POST" && path == "/api/sandbox/sb-cached/stop" -> """{"ok":true}"""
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
        assertEquals("sb-cached", client.ensureSandbox("sb-cached", "proj-1", "key", "https://mock.daytona.local/api").getOrNull())
        assertEquals("sb-cached", client.ensureSandbox("sb-cached", "proj-1", "key", "https://mock.daytona.local/api").getOrNull())
        assertEquals("Second ensureSandbox within TTL should hit local cache", 1, getSandboxCalls)

        val tb1 = client.resolveToolboxBaseUrl("sb-cached", "key", "https://mock.daytona.local/api")
        val tb2 = client.resolveToolboxBaseUrl("sb-cached", "key", "https://mock.daytona.local/api")
        assertEquals("https://proxy.daytona.local/toolbox/sb-cached", tb1)
        assertEquals(tb1, tb2)
        assertEquals("Toolbox URL should be cached per sandbox", 1, toolboxLookupCalls)

        client.stopSandbox("sb-cached", "key", "https://mock.daytona.local/api")
        client.ensureSandbox("sb-cached", "proj-1", "key", "https://mock.daytona.local/api")
        client.resolveToolboxBaseUrl("sb-cached", "key", "https://mock.daytona.local/api")
        assertEquals(2, getSandboxCalls)
        assertEquals(2, toolboxLookupCalls)
    }

    @Test
    fun isStreamingShellCommand_classifiesQuickVsHeavyCommandsAccurately() {
        assertFalse(isStreamingShellCommand("ls -la"))
        assertFalse(isStreamingShellCommand("pwd"))
        assertFalse(isStreamingShellCommand("git status"))
        assertFalse(isStreamingShellCommand("node -v && npm --version"))
        assertFalse(isStreamingShellCommand("df -h && free -m"))
        assertFalse(isStreamingShellCommand("cd src/components && ls"))

        assertTrue(isStreamingShellCommand("npm install"))
        assertTrue(isStreamingShellCommand("cd web && npm run build"))
        assertTrue(isStreamingShellCommand("npx vite --host 0.0.0.0"))
        assertTrue(isStreamingShellCommand("python3 script.py"))
        assertTrue(isStreamingShellCommand("git pull origin main"))
        assertTrue(isStreamingShellCommand("./gradlew test"))
    }

    @Test
    fun parseFastExecMetaOutput_extractsOutputExitCodeAndNormalizedCwd() {
        val raw = "src/App.tsx\nsrc/main.tsx\n__ADAM_META__=0|/home/daytona/adam-app/src\n"
        val (res, cwd) = parseFastExecMetaOutput(raw, fallbackExitCode = 1, currentCwd = "~/adam-app")
        assertEquals(0, res.exitCode)
        assertEquals("src/App.tsx\nsrc/main.tsx", res.output)
        assertEquals("~/adam-app/src", cwd)

        val errRaw = "cat: missing.txt: No such file\n__ADAM_META__=2|/root/adam-app\n"
        val (errRes, rootCwd) = parseFastExecMetaOutput(errRaw, fallbackExitCode = 0, currentCwd = "~/adam-app/src")
        assertEquals(2, errRes.exitCode)
        assertEquals("cat: missing.txt: No such file", errRes.output)
        assertEquals("~/adam-app", rootCwd)
    }

    @Test
    fun mergeWorkspaceFiles_mergesLargeCloneBatchCleanlyAndClearsDeletedPaths() {
        val base = WorkspaceEngine.createEmptyWorkspace().copy(
            deletedPaths = listOf("stale.ts", "src/App.tsx"),
            vmFileTree = listOf("README.md", "stale.ts"),
        )
        val entries = (1..1200).map { idx ->
            "./src/mod_$idx.ts" to "export const mod$idx = $idx;"
        } + listOf(
            "package.json" to """{"name":"cloned"}""",
            "src/App.tsx" to "export default function App(){return null}",
        )

        val merged = WorkspaceEngine.mergeWorkspaceFiles(base, entries, clearDeletedPaths = true)

        assertEquals(1202, merged.files.size)
        assertTrue(merged.deletedPaths.isEmpty())
        assertEquals("src/App.tsx", merged.entryPath)
        assertEquals("src/App.tsx", merged.activePath)
        assertTrue(merged.vmFileTree.contains("src/mod_1200.ts"))
        assertTrue(merged.vmFileTree.contains("README.md"))
    }

    @Test
    fun concurrentHashMapTelemetryCaches_useRemoveInsteadOfNullPut() {
        val telemetryErrorMap = ConcurrentHashMap<String, String>()
        telemetryErrorMap["conv-1"] = "Previous error"
        telemetryErrorMap.remove("conv-1")
        assertFalse(telemetryErrorMap.containsKey("conv-1"))
        assertEquals(null, telemetryErrorMap["conv-1"])
    }

    @Test
    fun listRepos_paginatesAcrossPagesBeyond40AndDeduplicates() = runBlocking {
        val requestedUrls = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val urlStr = req.url.toString()
                requestedUrls.add(urlStr)
                val page = req.url.queryParameter("page")?.toIntOrNull() ?: 1
                val perPage = req.url.queryParameter("per_page")?.toIntOrNull() ?: 30
                assertEquals(100, perPage)

                val jsonBody = when (page) {
                    1 -> (1..100).joinToString(prefix = "[", postfix = "]") { idx ->
                        """{"full_name":"AdamOfficialDev/repo-$idx","name":"repo-$idx","owner":{"login":"AdamOfficialDev"},"default_branch":"main","private":${idx % 2 == 0}}"""
                    }
                    2 -> ((100..135)).joinToString(prefix = "[", postfix = "]") { idx ->
                        // Intentionally overlap repo-100 to verify deduplication
                        """{"full_name":"AdamOfficialDev/repo-$idx","name":"repo-$idx","owner":{"login":"AdamOfficialDev"},"default_branch":"dev","private":false}"""
                    }
                    else -> "[]"
                }

                val builder = Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jsonBody.toResponseBody("application/json".toMediaType()))
                if (page == 1) {
                    builder.header(
                        "Link",
                        """<https://api.github.com/user/repos?sort=updated&affiliation=owner,collaborator,organization_member&per_page=100&page=2>; rel="next", <https://api.github.com/user/repos?page=2>; rel="last"""",
                    )
                }
                builder.build()
            }
            .build()

        val client = GitHubClient(mockHttp)
        val res = client.listRepos("ghp_test_token")
        assertTrue(res.isSuccess)
        val repos = res.getOrThrow()
        assertEquals(135, repos.size)
        assertEquals(2, requestedUrls.size)
        assertEquals("AdamOfficialDev/repo-1", repos.first().fullName)
        assertEquals("AdamOfficialDev/repo-135", repos.last().fullName)
        assertEquals("dev", repos.last().defaultBranch)
    }
}
