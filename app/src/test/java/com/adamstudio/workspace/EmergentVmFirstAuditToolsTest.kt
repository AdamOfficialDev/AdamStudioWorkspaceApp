package com.adamstudio.workspace

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.model.WorkspaceFile
import com.adamstudio.workspace.data.remote.AgentToolResult
import com.adamstudio.workspace.data.remote.BehavioralVerificationTracker
import com.adamstudio.workspace.data.remote.DAYTONA_PATH_BOOTSTRAP
import com.adamstudio.workspace.data.remote.DaytonaClient
import com.adamstudio.workspace.data.remote.GeminiEngine
import com.adamstudio.workspace.data.remote.GeminiSubAgentRunner
import com.adamstudio.workspace.data.remote.GitHubClient
import com.adamstudio.workspace.data.remote.KeyPoolCooldownManager
import com.adamstudio.workspace.data.remote.VM_PATH_BOOTSTRAP
import com.adamstudio.workspace.data.remote.buildCodeIntelDeclarations
import com.adamstudio.workspace.data.remote.buildDaytonaDeclarations
import com.adamstudio.workspace.data.remote.buildLocalHttpProbe
import com.adamstudio.workspace.data.remote.buildPlaywrightExecCommand
import com.adamstudio.workspace.data.remote.buildPolyglotVmCheckCommand
import com.adamstudio.workspace.data.remote.buildResilientBgLaunchCommand
import com.adamstudio.workspace.data.remote.buildResilientBgPollCommand
import com.adamstudio.workspace.data.remote.buildSafeEnvLoaderSnippet
import com.adamstudio.workspace.data.remote.buildStartQuickTunnelShellScript
import com.adamstudio.workspace.data.remote.buildStreamingPollCommand
import com.adamstudio.workspace.data.remote.buildVmNpmSyncSnippet
import com.adamstudio.workspace.data.remote.buildVmTreeFindCommand
import com.adamstudio.workspace.data.remote.buildWorkspaceDeclarations
import com.adamstudio.workspace.data.remote.executeAgentTool
import com.adamstudio.workspace.data.remote.gunzipFromBase64
import com.adamstudio.workspace.data.remote.isActionAwareMutatingToolCall
import com.adamstudio.workspace.data.remote.isValidEnvKey
import com.adamstudio.workspace.data.remote.maskEnvValue
import com.adamstudio.workspace.data.remote.readSymbolUnified
import com.adamstudio.workspace.data.remote.resolveEmergentToolExposure
import com.adamstudio.workspace.data.remote.sanitizeSafeEnvTarget
import com.adamstudio.workspace.data.remote.sanitizeSecretOutput
import com.adamstudio.workspace.data.remote.sanitizeSqliteRelPath
import com.adamstudio.workspace.data.remote.touchesBackendOrServerConfig
import com.adamstudio.workspace.data.remote.traceFeatureUnified
import com.adamstudio.workspace.data.remote.validateGitBranch
import com.adamstudio.workspace.data.remote.validateGitRelPaths
import com.adamstudio.workspace.data.remote.validatePackageSpecs
import com.adamstudio.workspace.data.remote.validateReadOnlySqliteQuery
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceSelfReviewEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPOutputStream

class EmergentVmFirstAuditToolsTest {

    private fun unquoteShell(cmd: String): String = cmd.replace("'\\''", "'")

    private fun decodeBase64Snippets(cmd: String): List<String> =
        Regex("printf '%s' '([A-Za-z0-9+/=]+)'").findAll(unquoteShell(cmd))
            .mapNotNull { m ->
                runCatching {
                    String(Base64.getDecoder().decode(m.groupValues[1]), StandardCharsets.UTF_8)
                }.getOrNull()
            }
            .toList()

    private fun mockHttpClient(
        sandboxId: String = "sb-audit",
        vmFiles: ConcurrentHashMap<String, String> = ConcurrentHashMap(),
        envStore: ConcurrentHashMap<String, LinkedHashMap<String, String>> = ConcurrentHashMap(),
        executedCmds: MutableList<String> = mutableListOf(),
        hostModeOnVm: String = "dev",
        devServerAlive: Boolean = true,
        onCustomExec: ((unquoted: String, decodedList: List<String>) -> Pair<Int, String>?)? = null,
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    req.method == "POST" && path == "/api/sandbox" ->
                        """{"id":"$sandboxId","state":"started"}"""
                    req.method == "GET" && path == "/api/sandbox/$sandboxId" ->
                        """{"id":"$sandboxId","state":"started","public":true,"autoStopInterval":0}"""
                    req.method == "GET" && path == "/api/sandbox/$sandboxId/toolbox-proxy-url" ->
                        """{"url":"https://proxy.daytona.local/toolbox"}"""
                    req.method == "GET" && path.contains("/preview-url") ->
                        """{"url":"https://preview-5173.daytona.local","token":"prev-tok"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        val unquoted = unquoteShell(cmd)
                        val decodedList = decodeBase64Snippets(cmd)
                        val decodedAll = decodedList.joinToString("\n")
                        executedCmds.add(unquoted)

                        val custom = onCustomExec?.invoke(unquoted, decodedList)
                        val gzMatch = Regex("&& printf '%s' '([^']+)' \\| python3 /tmp/adam-apply\\.py").find(unquoted)
                        val singleUploadMatches = Regex("printf '%s' '([A-Za-z0-9+/=]+)' \\| base64 -d > \"\\\$HOME/adam-app/\"'([^']+)'").findAll(unquoted).toList()
                        val rmMatches = Regex("rm -f \"\\\$HOME/adam-app/\"'([^']+)'").findAll(unquoted).toList()
                        when {
                            custom != null -> {
                                JSONObject().put("exitCode", custom.first).put("result", custom.second).toString()
                            }
                            gzMatch != null -> {
                                val arr = JSONArray(String(gunzipFromBase64(gzMatch.groupValues[1]), StandardCharsets.UTF_8))
                                for (i in 0 until arr.length()) {
                                    val obj = arr.getJSONObject(i)
                                    val p = obj.getString("p")
                                    if (obj.optBoolean("del", false)) vmFiles.remove(p) else vmFiles[p] = obj.optString("c")
                                }
                                JSONObject().put("exitCode", 0).put("result", "synced ${arr.length()}").toString()
                            }
                            singleUploadMatches.isNotEmpty() || rmMatches.isNotEmpty() -> {
                                rmMatches.forEach { m -> vmFiles.remove(m.groupValues[1]) }
                                singleUploadMatches.forEach { m ->
                                    val contentStr = String(Base64.getDecoder().decode(m.groupValues[1]), StandardCharsets.UTF_8)
                                    vmFiles[m.groupValues[2]] = contentStr
                                }
                                JSONObject().put("exitCode", 0).put("result", "ok").toString()
                            }
                            decodedAll.contains("__ADAM_HASHES_START__") -> {
                                val emptyGz = Base64.getEncoder().encodeToString(
                                    ByteArrayOutputStream().apply {
                                        GZIPOutputStream(this).use { it.write("{}".toByteArray()) }
                                    }.toByteArray(),
                                )
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_HASHES_START__\n$emptyGz\n__ADAM_HASHES_END__").toString()
                            }
                            decodedAll.contains("__ADAM_PULL_GZ__") || unquoted.contains("__ADAM_PULL_GZ__") -> {
                                val payloadJson = JSONObject().apply {
                                    vmFiles.forEach { (k, v) ->
                                        put(k, Base64.getEncoder().encodeToString(v.toByteArray(StandardCharsets.UTF_8)))
                                    }
                                }.toString()
                                val gzB64 = Base64.getEncoder().encodeToString(
                                    ByteArrayOutputStream().apply {
                                        GZIPOutputStream(this).use { it.write(payloadJson.toByteArray(StandardCharsets.UTF_8)) }
                                    }.toByteArray(),
                                )
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_PULL_GZ__\n$gzB64").toString()
                            }
                            unquoted.contains("__ADAM_SPLIT__") -> {
                                val targetMatch = Regex("\"\\\$HOME/adam-app/\"'([^']+)'").find(unquoted)
                                val rel = targetMatch?.groupValues?.get(1).orEmpty()
                                val content = vmFiles[rel]
                                if (content == null) {
                                    JSONObject().put("exitCode", 1).put("result", "__ADAM_NOT_FOUND__").toString()
                                } else {
                                    val lineCount = content.lines().size
                                    JSONObject().put("exitCode", 0).put("result", "$lineCount\n__ADAM_SPLIT__\n$content").toString()
                                }
                            }
                            unquoted.contains("find \$HOME/adam-app") -> {
                                val dirMatch = Regex("find \\\$HOME/adam-app/([^\\s]+)").find(unquoted)
                                val prefix = dirMatch?.groupValues?.get(1)?.trimEnd('/')
                                val filtered = vmFiles.keys
                                    .filter { prefix == null || it == prefix || it.startsWith("$prefix/") }
                                    .sorted()
                                    .joinToString("\n")
                                JSONObject().put("exitCode", 0).put("result", filtered).toString()
                            }
                            decodedAll.contains("__ADAM_ENV_JSON__") -> {
                                val cfgStr = decodedAll.lines()
                                    .firstNotNullOfOrNull { line ->
                                        Regex("base64\\.b64decode\\('([^']+)'\\)").find(line)?.groupValues?.get(1)
                                    }?.let { b64 ->
                                        String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8)
                                    } ?: "{}"
                                val cfg = JSONObject(cfgStr)
                                val act = cfg.optString("action")
                                val tf = cfg.optString("targetFile", ".env")
                                val map = envStore.getOrPut(tf) { linkedMapOf() }
                                val modified = mutableListOf<String>()
                                if (act == "set") {
                                    val vars = cfg.optJSONObject("vars") ?: JSONObject()
                                    val it = vars.keys()
                                    while (it.hasNext()) {
                                        val k = it.next()
                                        map[k] = vars.optString(k)
                                        modified.add(k)
                                    }
                                } else if (act == "unset") {
                                    val keys = cfg.optJSONArray("keys") ?: JSONArray()
                                    for (i in 0 until keys.length()) {
                                        val k = keys.getString(i)
                                        if (map.remove(k) != null) modified.add(k)
                                    }
                                }
                                val entries = JSONArray().apply {
                                    map.forEach { (k, v) ->
                                        put(JSONObject().put("key", k).put("maskedValue", maskEnvValue(v)))
                                    }
                                }
                                val payload = JSONObject()
                                    .put("ok", true)
                                    .put("action", act)
                                    .put("targetFile", tf)
                                    .put("exists", map.isNotEmpty() || act == "set")
                                    .put("count", map.size)
                                    .put("modifiedKeys", JSONArray(modified))
                                    .put("entries", entries)
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_ENV_JSON__$payload").toString()
                            }
                            decodedAll.contains("__ADAM_DB_JSON__") -> {
                                val payload = JSONObject()
                                    .put("ok", true)
                                    .put("dbPath", "backend/app.db")
                                    .put("columns", JSONArray().put("id").put("email"))
                                    .put("rows", JSONArray().put(JSONArray().put(1).put("demo@adam.dev")))
                                    .put("rowCount", 1)
                                    .put("truncated", false)
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_DB_JSON__$payload").toString()
                            }
                            unquoted.contains("__ADAM_MANIFEST_START__") -> {
                                val manifest = if (unquoted.contains("npm install")) {
                                    """{"name":"app","dependencies":{"zod":"^3.23.0"}}"""
                                } else {
                                    "fastapi==0.115.0\nuvicorn==0.32.0\n"
                                }
                                if (unquoted.contains("npm install")) {
                                    vmFiles["package.json"] = manifest
                                } else {
                                    vmFiles["backend/requirements.txt"] = manifest
                                }
                                val out = "added 1 package\n__ADAM_MANIFEST_START__\n$manifest\n__ADAM_MANIFEST_END__"
                                JSONObject().put("exitCode", 0).put("result", out).toString()
                            }
                            unquoted.contains("__HOST_MODE__=") -> {
                                val aliveMarker = if (devServerAlive) "__ALIVE__" else "__DOWN__"
                                JSONObject().put("exitCode", 0).put("result", "$aliveMarker\n__HOST_MODE__=$hostModeOnVm").toString()
                            }
                            unquoted.contains("NODE=") || unquoted.contains("HOST_SUP=") -> {
                                val result = """
                                    NODE=v22.12.0
                                    NPM=10.9.0
                                    PY=3.12.2
                                    GIT=2.45.0
                                    LOAD=0.12
                                    MEM=256:4096
                                    DISK=20
                                    DISKSUM=8G/40G
                                    FILES=${vmFiles.size}
                                    DEV=12345
                                    PORTS=5173
                                    BRANCH=main
                                    DIRTY=1
                                    HOST_MODE=dev
                                    HOST_SUP=0
                                    HOST_RESTARTS=0
                                    TUNNEL=
                                """.trimIndent()
                                JSONObject().put("exitCode", 0).put("result", result).toString()
                            }
                            unquoted.contains("__ADAM_HOST_STOPPED__=1") -> {
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_HOST_STOPPED__=1").toString()
                            }
                            unquoted.contains("__ADAM_TUNNEL_URL__=") -> {
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_TUNNEL_URL__=https://adam-test.trycloudflare.com").toString()
                            }
                            unquoted.contains("__NO_HOST_CONFIG__") -> {
                                JSONObject().put("exitCode", 0).put("result", "__NO_HOST_CONFIG__").toString()
                            }
                            unquoted.contains("__ADAM_VERIFY_BUILD_OK__") -> {
                                JSONObject().put("exitCode", 0).put("result", "verified\n__ADAM_VERIFY_BUILD_OK__\n").toString()
                            }
                            unquoted.contains("__ADAM_CHECK_OK__") -> {
                                JSONObject().put("exitCode", 0).put("result", "check ok\n__ADAM_CHECK_OK__\n").toString()
                            }
                            else -> JSONObject().put("exitCode", 0).put("result", "ok").toString()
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
    }

    @Test
    fun cleanupAndGating_legacyAliasesRemoved_alreadyClonedOmitted_andSixNewToolsDeclared() {
        val ciDecls = buildCodeIntelDeclarations().map { it.getString("name") }.toSet()
        val wsDecls = buildWorkspaceDeclarations().map { it.getString("name") }.toSet()
        assertFalse("Legacy workspace_file_outline must not be declared", wsDecls.contains("workspace_file_outline") || ciDecls.contains("workspace_file_outline"))
        assertFalse("Legacy workspace_read_file must not be declared", wsDecls.contains("workspace_read_file") || ciDecls.contains("workspace_read_file"))
        assertFalse("Legacy workspace_search must not be declared", wsDecls.contains("workspace_search") || ciDecls.contains("workspace_search"))
        assertTrue("workspace_read_files must be in Code Intel declarations", ciDecls.contains("workspace_read_files"))

        val notCloned = buildDaytonaDeclarations(alreadyCloned = false).map { it.getString("name") }.toSet()
        assertTrue(notCloned.contains("sandbox_clone_github"))

        val alreadyCloned = buildDaytonaDeclarations(
            alreadyCloned = true,
            includeGit = true,
            includeDb = true,
            includeSyncVm = true,
        ).map { it.getString("name") }.toSet()
        assertFalse("sandbox_clone_github should be hidden once repo is already cloned in VM", alreadyCloned.contains("sandbox_clone_github"))
        val expectedConsolidatedDaytona = setOf(
            "sandbox_env",
            "sandbox_server",
            "sandbox_install_packages",
            "sandbox_git",
            "sandbox_db_inspect",
            "sandbox_sync_vm",
        )
        assertTrue("Consolidated VM tools must be declared: $alreadyCloned", alreadyCloned.containsAll(expectedConsolidatedDaytona))

        assertTrue(isActionAwareMutatingToolCall("sandbox_sync_vm", JSONObject().put("direction", "pull")))
        assertFalse(isActionAwareMutatingToolCall("sandbox_sync_vm", JSONObject().put("direction", "push")))
        assertTrue(isActionAwareMutatingToolCall("sandbox_env", JSONObject().put("action", "set")))
        assertFalse(isActionAwareMutatingToolCall("sandbox_env", JSONObject().put("action", "list")))
        assertTrue(isActionAwareMutatingToolCall("sandbox_git", JSONObject().put("action", "checkout")))
        assertFalse(isActionAwareMutatingToolCall("sandbox_git", JSONObject().put("action", "status")))
    }

    @Test
    fun pureValidators_enforceStrictEnvPackagesGitSecretAndReadOnlySqliteSafety() {
        assertEquals(".env", sanitizeSafeEnvTarget(""))
        assertEquals("backend/.env.local", sanitizeSafeEnvTarget("backend/.env.local"))
        assertNull(sanitizeSafeEnvTarget("../secret.env"))
        assertNull(sanitizeSafeEnvTarget("/etc/passwd"))
        assertNull(sanitizeSafeEnvTarget("src/App.tsx"))

        assertTrue(isValidEnvKey("DATABASE_URL"))
        assertFalse(isValidEnvKey("1INVALID"))
        assertFalse(isValidEnvKey("BAD;KEY"))

        assertEquals("(empty)", maskEnvValue(""))
        assertEquals("****", maskEnvValue("1234"))
        assertEquals("sk****", maskEnvValue("sk-live-secret-123"))

        assertTrue(validatePackageSpecs(listOf("react", "zod@^3.23.0", "fastapi[standard]==0.115.0")).isSuccess)
        assertTrue(validatePackageSpecs(emptyList()).isFailure)
        assertTrue(validatePackageSpecs(listOf("--registry=http://evil.com")).isFailure)
        assertTrue(validatePackageSpecs(listOf("react; rm -rf /")).isFailure)

        assertEquals("feat/vm-first", validateGitBranch("feat/vm-first"))
        assertNull(validateGitBranch("-c"))
        assertNull(validateGitBranch("../bad"))
        assertNull(validateGitBranch("bad..branch"))

        assertTrue(validateGitRelPaths(listOf("src/App.tsx", "backend/main.py")).isSuccess)
        assertTrue(validateGitRelPaths(listOf("-f")).isFailure)
        assertTrue(validateGitRelPaths(listOf("../../etc/passwd")).isFailure)

        val token = "ghp_SuperSecretToken98765"
        val b64 = Base64.getEncoder().encodeToString("x-access-token:$token".toByteArray(StandardCharsets.UTF_8))
        val scrubbed = sanitizeSecretOutput("AUTHORIZATION: basic $b64 error token=$token", token)
        assertFalse(scrubbed.contains(token))
        assertFalse(scrubbed.contains(b64))
        assertTrue(scrubbed.contains("AUTHORIZATION: basic ***"))

        assertEquals("data/app.db", sanitizeSqliteRelPath("data/app.db"))
        assertEquals("", sanitizeSqliteRelPath(""))
        assertNull(sanitizeSqliteRelPath("/tmp/root.db"))
        assertNull(sanitizeSqliteRelPath("../outside.sqlite"))

        assertTrue(validateReadOnlySqliteQuery("SELECT id, email FROM users LIMIT 10;").isSuccess)
        assertTrue(validateReadOnlySqliteQuery("WITH c AS (SELECT * FROM items) SELECT * FROM c").isSuccess)
        assertTrue(validateReadOnlySqliteQuery("PRAGMA table_info(users)").isSuccess)
        assertTrue(validateReadOnlySqliteQuery("DROP TABLE users").isFailure)
        assertTrue(validateReadOnlySqliteQuery("INSERT INTO users VALUES (1)").isFailure)
        assertTrue(validateReadOnlySqliteQuery("UPDATE users SET role='admin'").isFailure)
        assertTrue(validateReadOnlySqliteQuery("DELETE FROM users").isFailure)
        assertTrue(validateReadOnlySqliteQuery("SELECT 1; DROP TABLE users").isFailure)
        assertTrue(validateReadOnlySqliteQuery("SELECT 1 -- comment").isFailure)
    }

    @Test
    fun polyglotMultiRootAndSelfReview_detectsFrontendAndBackendRoots() {
        val monoFiles = mapOf(
            "frontend/package.json" to WorkspaceFile(
                "frontend/package.json",
                """{"name":"fe","scripts":{"build":"vite build"},"dependencies":{"react":"^18.3.1","axios":"^1.7.0"}}""",
                "json",
            ),
            "frontend/index.html" to WorkspaceFile("frontend/index.html", "<!doctype html><html><head><meta name='description' content='App'></head><body><div id='root'></div></body></html>", "html"),
            "frontend/src/App.tsx" to WorkspaceFile(
                "frontend/src/App.tsx",
                "import axios from 'axios';\nimport { TopNav } from './components/TopNav';\nexport default function App(){return <TopNav />;}\n",
                "tsx",
            ),
            "backend/requirements.txt" to WorkspaceFile("backend/requirements.txt", "fastapi==0.115.0\nuvicorn==0.32.0\n", "text"),
            "backend/app/main.py" to WorkspaceFile("backend/app/main.py", "from fastapi import FastAPI\napp = FastAPI()\n", "python"),
        )
        val vmTree = monoFiles.keys.toList() + "frontend/src/components/TopNav.tsx"

        val nodeRoots = WorkspaceEngine.detectAllNodeRootDirs(monoFiles, vmTree)
        val pyRoots = WorkspaceEngine.detectAllPythonRootDirs(monoFiles, vmTree)
        assertEquals(listOf("frontend"), nodeRoots)
        assertEquals(listOf("backend"), pyRoots)

        val fullCmd = buildPolyglotVmCheckCommand(nodeRoots, pyRoots, checkType = "all")
        assertTrue(fullCmd.contains("NODE CHECK [frontend]"))
        assertTrue(fullCmd.contains("PYTHON CHECK [backend]"))

        val backendOnlyCmd = buildPolyglotVmCheckCommand(nodeRoots, pyRoots, checkType = "all", subdirFilter = "backend")
        assertFalse(backendOnlyCmd.contains("NODE CHECK [frontend]"))
        assertTrue(backendOnlyCmd.contains("PYTHON CHECK [backend]"))

        val review = WorkspaceSelfReviewEngine.analyze(
            VirtualWorkspace(
                files = monoFiles,
                vmFileTree = vmTree,
                plan = EmergentPlan(
                    title = "Polyglot App",
                    summary = "Fe + Be",
                    filesContract = listOf("frontend/src/App.tsx", "frontend/src/components/TopNav.tsx"),
                ),
            ),
        )
        assertFalse("TopNav exists in vmFileTree so must not flag missing contract file: ${review.missingContractFiles}", review.missingContractFiles.contains("frontend/src/components/TopNav.tsx"))
        assertFalse("axios is in frontend/package.json so must not flag missing dependency: ${review.missingPackageDeps}", review.missingPackageDeps.contains("axios"))
        assertFalse("fastapi is in backend/requirements.txt so must not flag missing dependency: ${review.missingPackageDeps}", review.missingPackageDeps.contains("fastapi"))
        assertFalse("No missing dependency issues expected: ${review.blockers}", review.blockers.any { it.contains("axios") || it.contains("fastapi") })
    }

    @Test
    fun upgrades_vmFirstCodeIntelPatchVerifySubagentAndWriteThrough() = runBlocking {
        val vmFiles = ConcurrentHashMap<String, String>().apply {
            put("package.json", """{"name":"app","scripts":{"build":"vite build"},"dependencies":{"react":"^18.3.1"}}""")
            put("index.html", "<!doctype html><html><head><meta name='description' content='Test'></head><body><div id='root'></div></body></html>")
            put("src/App.tsx", "import { Widget } from './Widget';\nexport default function App(){return <Widget />;}")
            put("src/VmOnlyWidget.tsx", "export function VmOnlyWidget() {\n  return <div>Original VM</div>;\n}")
        }
        val mockHttp = mockHttpClient(
            sandboxId = "sb-up",
            vmFiles = vmFiles,
            onCustomExec = { unquoted, _ ->
                if (unquoted.contains(".adam_code_intel.py read_symbol") || unquoted.contains(".adam_ts_intel.cjs read_symbol")) {
                    0 to JSONObject()
                        .put("ok", true)
                        .put("path", "src/VmOnlyWidget.tsx")
                        .put("symbol", "VmOnlyWidget")
                        .put("kind", "function")
                        .put("symbolStartLine", 1)
                        .put("symbolEndLine", 3)
                        .put("startLine", 1)
                        .put("endLine", 3)
                        .put("totalLines", 3)
                        .put("content", vmFiles["src/VmOnlyWidget.tsx"])
                        .toString()
                } else if (unquoted.contains(".adam_code_intel.py trace") || unquoted.contains(".adam_ts_intel.cjs trace")) {
                    0 to JSONObject()
                        .put("ok", true)
                        .put("apiLinks", JSONArray().put("/api/orders"))
                        .put(
                            "nodes",
                            JSONArray().put(
                                JSONObject()
                                    .put("path", "src/VmOnlyWidget.tsx")
                                    .put("apiEndpoints", JSONArray().put("/api/orders")),
                            ),
                        )
                        .toString()
                } else {
                    null
                }
            },
        )
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api")
        var ws = VirtualWorkspace(
            projectId = "proj-up",
            daytonaSandboxId = "sb-up",
            vmBacked = true,
            vmFileTree = vmFiles.keys.sorted(),
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", vmFiles["package.json"]!!, "json"),
                "index.html" to WorkspaceFile("index.html", vmFiles["index.html"]!!, "html"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", vmFiles["src/App.tsx"]!!, "tsx"),
            ),
        )

        // 1. readSymbolUnified uses VM priority when file isn't in local ws.files (and githubProject would fail)
        val (symOk, symJson) = engine.readSymbolUnified(
            rawPath = "src/VmOnlyWidget.tsx",
            symbolName = "VmOnlyWidget",
            contextLines = 6,
            ws = ws,
            attachmentFiles = emptyMap(),
            githubProject = GitHubProjectContext("acme", "repo", "main"),
            settings = settings,
        )
        assertTrue("readSymbolUnified failed: $symJson", symOk)
        assertTrue(symJson.optString("content").contains("Original VM"))

        // 2. traceFeatureUnified attaches apiLinks + VM code bundle when includeCode=true
        val (traceOk, traceJson) = engine.traceFeatureUnified(
            query = "orders",
            entryPath = null,
            depth = 2,
            includeCode = true,
            ws = ws,
            attachmentFiles = emptyMap(),
            githubProject = null,
            settings = settings,
        )
        assertTrue("traceFeatureUnified failed: $traceJson", traceOk)
        assertTrue(traceJson.optJSONArray("apiLinks")?.toString()?.contains("/api/orders") == true)
        assertTrue(traceJson.optJSONArray("bundledFiles")?.toString()?.contains("Original VM") == true)

        // 3. workspace_patch_file reads missing VM-only file cleanly and writes patched content back
        val patchRes = engine.executeAgentTool(
            name = "workspace_patch_file",
            args = JSONObject()
                .put("path", "src/VmOnlyWidget.tsx")
                .put("search", "Original VM")
                .put("replace", "Patched VM"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "patch widget",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("Patch should succeed via VM read fallback: ${patchRes.json}", patchRes.ok)
        assertTrue(vmFiles["src/VmOnlyWidget.tsx"].orEmpty().contains("Patched VM"))

        // 4. workspace_verify_project downgrades missing local import ('./Widget') when VM build succeeds
        val verifyRes = engine.executeAgentTool(
            name = "workspace_verify_project",
            args = JSONObject(),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "verify",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("Verify must succeed when VM compiler passes despite unpulled ./Widget: ${verifyRes.json}", verifyRes.ok)
        assertTrue(verifyRes.json.optJSONArray("warnings")?.toString()?.contains("terverifikasi lolos compiler VM") == true)

        // 5. Sub-agent declarations omit github_* when daytonaActive=true, allow batch/delete + collectWriteTargetPaths
        val workerDecls = GeminiSubAgentRunner.buildSubAgentAllowedDeclarationsForRole(
            role = "worker_implementer",
            hasGitHubTools = true,
            hasDaytonaLogs = true,
            daytonaActive = true,
        )
        val workerNames = (0 until workerDecls.length()).map { workerDecls.getJSONObject(it).getString("name") }.toSet()
        assertFalse(workerNames.contains("github_read_file"))
        assertTrue(workerNames.contains("workspace_write_files"))
        assertTrue(workerNames.contains("workspace_patch_files"))
        assertFalse("Legacy standalone workspace_delete_file should be consolidated into workspace_write_files(delete=true)", workerNames.contains("workspace_delete_file"))
        assertTrue(workerNames.contains("sandbox_install_packages"))

        val batchTargets = GeminiSubAgentRunner.collectWriteTargetPaths(
            "workspace_write_files",
            JSONObject().put(
                "files",
                JSONArray()
                    .put(JSONObject().put("path", "src/a.ts"))
                    .put(JSONObject().put("path", "src/b.ts")),
            ),
        )
        assertEquals(listOf("src/a.ts", "src/b.ts"), batchTargets)

        // 6. project_memory_update & generate_web_asset sync straight to VM
        val memRes = engine.executeAgentTool(
            name = "project_memory_update",
            args = JSONObject().put("category", "architecture").put("note", "Gunakan VM-first"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "save memory",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(memRes.ok)
        assertTrue(memRes.json.getBoolean("vmSynced"))
        assertTrue(vmFiles.containsKey("ADAM.md"))

        val assetRes = engine.executeAgentTool(
            name = "generate_web_asset",
            args = JSONObject().put("kind", "logo").put("prompt", "Coffee mark").put("targetPath", "public/logo.svg"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "buat logo",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(assetRes.ok)
        assertTrue(assetRes.json.getBoolean("vmSynced"))
        val actualAssetPath = assetRes.json.getString("path")
        assertTrue("Expected $actualAssetPath in vmFiles keys=${vmFiles.keys}", vmFiles.containsKey(actualAssetPath))
    }

    @Test
    fun staleServerDetection_touchesBackendOrProductionModeDetection() {
        assertTrue(touchesBackendOrServerConfig(listOf("server/index.js"), emptyList()))
        assertTrue(touchesBackendOrServerConfig(listOf("backend/app/routes.py"), emptyList()))
        assertTrue(touchesBackendOrServerConfig(listOf(".env"), emptyList()))
        assertTrue(touchesBackendOrServerConfig(listOf("vite.config.ts"), emptyList()))
        assertTrue(touchesBackendOrServerConfig(emptyList(), listOf("api/orders.ts")))
        assertFalse(touchesBackendOrServerConfig(listOf("src/components/Button.tsx", "src/styles.css"), emptyList()))
    }

    @Test
    fun allSixNewDaytonaToolsAndRunCommandEnhancements_workEndToEnd() = runBlocking {
        val vmFiles = ConcurrentHashMap<String, String>().apply {
            put("package.json", """{"name":"app"}""")
            put("src/App.tsx", "export default function App(){return <h1>Hello</h1>;}")
            put("bigrepo/deep/extra.ts", "export const EXTRA = 42;")
        }
        val envStore = ConcurrentHashMap<String, LinkedHashMap<String, String>>()
        val executedCmds = mutableListOf<String>()
        val mockHttp = mockHttpClient(
            sandboxId = "sb-tools",
            vmFiles = vmFiles,
            envStore = envStore,
            executedCmds = executedCmds,
        )
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = DaytonaClient(mockHttp),
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val settings = AppSettings(
            daytonaApiKey = "dt-key",
            daytonaApiUrl = "https://mock.daytona.local/api",
            githubToken = "ghp_MyPrivateSecretToken555",
        )
        var ws = VirtualWorkspace(
            projectId = "proj-tools",
            daytonaSandboxId = "sb-tools",
            vmBacked = true,
            vmFileTree = vmFiles.keys.sorted(),
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", vmFiles["package.json"]!!, "json"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", vmFiles["src/App.tsx"]!!, "tsx"),
            ),
        )

        // 0. sandbox_clone_github skips duplicate clone unless forceReset=true
        val cloneSkipped = engine.executeAgentTool(
            name = "sandbox_clone_github",
            args = JSONObject().put("owner", "acme").put("repo", "app"),
            workspace = ws,
            githubProject = GitHubProjectContext("acme", "app", "main"),
            settings = settings,
            latestUserPrompt = "clone",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(cloneSkipped.ok)
        assertTrue(cloneSkipped.json.optBoolean("skipped", false))

        // 0b. sandbox_run_command with cwd='backend', timeoutSec=180, readOnly avoids sync roundtrip
        val roRes = engine.executeAgentTool(
            name = "sandbox_run_command",
            args = JSONObject().put("command", "ls -la").put("cwd", "backend").put("timeoutSec", 180),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "ls",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(roRes.ok)
        assertEquals("backend", roRes.json.optString("cwd"))

        // 1. sandbox_env set & list NEVER leaks plaintext secret
        val envSet = engine.executeAgentTool(
            name = "sandbox_env",
            args = JSONObject()
                .put("action", "set")
                .put("targetFile", "backend/.env")
                .put("vars", JSONObject().put("STRIPE_SECRET", "sk_live_verysecret123")),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "set env",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("sandbox_env set failed: ${envSet.json}", envSet.ok)
        assertFalse("Plaintext secret MUST NEVER appear in tool output!", envSet.json.toString().contains("sk_live_verysecret123"))
        assertTrue(envSet.json.toString().contains("sk****"))

        // 2. sandbox_process_control status -> tunnel -> stop
        val procStatus = engine.executeAgentTool(
            name = "sandbox_process_control",
            args = JSONObject().put("action", "status"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "status",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(procStatus.ok)
        assertTrue(procStatus.json.getBoolean("devServerRunning"))

        val procTunnel = engine.executeAgentTool(
            name = "sandbox_process_control",
            args = JSONObject().put("action", "tunnel"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "tunnel",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(procTunnel.ok)
        assertEquals("https://adam-test.trycloudflare.com", ws.hostingTunnelUrl)

        val procStop = engine.executeAgentTool(
            name = "sandbox_process_control",
            args = JSONObject().put("action", "stop"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "stop",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(procStop.ok)
        assertEquals("stopped", ws.hostingMode)

        // 3. sandbox_install_packages (npm & pip) syncs manifests to workspace
        val pkgRes = engine.executeAgentTool(
            name = "sandbox_install_packages",
            args = JSONObject()
                .put("manager", "npm")
                .put("packages", JSONArray().put("zod")),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "install zod",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("npm install failed: ${pkgRes.json}", pkgRes.ok)
        assertTrue(ws.files["package.json"]?.content.orEmpty().contains("zod"))

        val badPkgRes = engine.executeAgentTool(
            name = "sandbox_install_packages",
            args = JSONObject()
                .put("manager", "npm")
                .put("packages", JSONArray().put("--malicious-flag")),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "install bad",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse("Flag injection must be rejected", badPkgRes.ok)

        // 4. sandbox_git status & checkout updates workspace
        val gitRes = engine.executeAgentTool(
            name = "sandbox_git",
            args = JSONObject().put("action", "status"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "git status",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(gitRes.ok)

        // 5. sandbox_db_inspect allows SELECT and rejects DROP TABLE BEFORE any VM call
        val cmdsBeforeBadSql = executedCmds.size
        val badSqlRes = engine.executeAgentTool(
            name = "sandbox_db_inspect",
            args = JSONObject().put("action", "query").put("sql", "DROP TABLE users"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "drop table",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(badSqlRes.ok)
        assertEquals("Mutating SQL must be rejected in Kotlin before contacting VM", cmdsBeforeBadSql, executedCmds.size)

        val goodSqlRes = engine.executeAgentTool(
            name = "sandbox_db_inspect",
            args = JSONObject().put("action", "query").put("sql", "SELECT id, email FROM users"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "select users",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(goodSqlRes.ok)
        assertEquals(1, goodSqlRes.json.getInt("rowCount"))

        // 6. sandbox_sync_vm explicit pull fetches files not yet in ws.files
        val syncPullRes = engine.executeAgentTool(
            name = "sandbox_sync_vm",
            args = JSONObject()
                .put("direction", "pull")
                .put("paths", JSONArray().put("bigrepo/deep/extra.ts")),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "pull extra file",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("sandbox_sync_vm pull failed: ${syncPullRes.json}", syncPullRes.ok)
        assertEquals(1, syncPullRes.json.getInt("pulledCount"))
        assertTrue(ws.files["bigrepo/deep/extra.ts"]?.content.orEmpty().contains("EXTRA = 42"))
    }

    @Test
    fun additionalEdgeCases_nonZeroMutatingCommandPull_pipInstall_gitCheckout_andStaleServerRebuild() = runBlocking {
        val vmFiles = ConcurrentHashMap<String, String>().apply {
            put("package.json", """{"name":"app"}""")
            put("src/App.tsx", "export default function App(){return <h1>V1</h1>;}")
            put("backend/main.py", "from fastapi import FastAPI\napp = FastAPI()\n")
        }
        val executedCmds = mutableListOf<String>()
        var hostMode = "dev"
        val mockHttp = mockHttpClient(
            sandboxId = "sb-edge",
            vmFiles = vmFiles,
            executedCmds = executedCmds,
            onCustomExec = { unquoted, _ ->
                when {
                    unquoted.contains("npx prisma generate") -> {
                        vmFiles["prisma/schema.prisma"] = "model User { id Int @id }"
                        1 to "partial schema generated before failure"
                    }
                    unquoted.contains("git checkout") -> {
                        vmFiles["src/App.tsx"] = "export default function App(){return <h1>Branch Feature</h1>;}"
                        vmFiles["src/BranchOnly.tsx"] = "export const BranchOnly = true;"
                        0 to "Switched to branch 'feat/ui'"
                    }
                    unquoted.contains("adam-shot") || unquoted.contains("playwright") -> {
                        0 to "__ADAM_SHOT_JSON__{\"ok\":true,\"captures\":[]}"
                    }
                    else -> null
                }
            },
        )
        val daytona = DaytonaClient(mockHttp)
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttp),
            gitHubClient = GitHubClient(mockHttp),
            daytonaClient = daytona,
            streamClient = mockHttp,
            quickClient = mockHttp,
        )
        val settings = AppSettings(daytonaApiKey = "dt-key", daytonaApiUrl = "https://mock.daytona.local/api")
        var ws = VirtualWorkspace(
            projectId = "proj-edge",
            daytonaSandboxId = "sb-edge",
            vmBacked = true,
            vmFileTree = vmFiles.keys.sorted(),
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", vmFiles["package.json"]!!, "json"),
                "src/App.tsx" to WorkspaceFile("src/App.tsx", vmFiles["src/App.tsx"]!!, "tsx"),
                "backend/main.py" to WorkspaceFile("backend/main.py", vmFiles["backend/main.py"]!!, "python"),
            ),
        )

        // 1. Mutating command exiting non-zero still syncs generated files back from VM
        val failCmdRes = engine.executeAgentTool(
            name = "sandbox_run_command",
            args = JSONObject().put("command", "npx prisma generate"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "run prisma",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(failCmdRes.ok)
        assertTrue(failCmdRes.json.getInt("syncedFromVm") >= 1)
        assertTrue(ws.files.containsKey("prisma/schema.prisma"))

        // 2. pip install into backend subdir updates backend/requirements.txt in ws
        val pipRes = engine.executeAgentTool(
            name = "sandbox_install_packages",
            args = JSONObject()
                .put("manager", "pip")
                .put("subdir", "backend")
                .put("packages", JSONArray().put("fastapi").put("uvicorn")),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "install fastapi",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue("pip install failed: ${pipRes.json}", pipRes.ok)
        assertTrue(ws.files["backend/requirements.txt"]?.content.orEmpty().contains("fastapi"))

        // 3. sandbox_git checkout syncs switched branch files into workspace
        val checkoutRes = engine.executeAgentTool(
            name = "sandbox_git",
            args = JSONObject().put("action", "checkout").put("branch", "feat/ui"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "checkout branch",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(checkoutRes.ok)
        assertTrue(ws.files["src/App.tsx"]?.content.orEmpty().contains("Branch Feature"))
        assertTrue(ws.files.containsKey("src/BranchOnly.tsx"))

        // 4. Stale server rebuild detection in DaytonaScreenshotOps
        daytona.markSyncedFiles("sb-edge", "proj-edge", listOf("src/App.tsx" to "old", "server/index.js" to "v1"))
        executedCmds.clear()
        runCatching {
            daytona.capturePreviewScreenshots(
                sandboxId = "sb-edge",
                projectId = "proj-edge",
                files = listOf("src/App.tsx" to "old", "server/index.js" to "v2"),
                apiKey = "dt-key",
                apiUrl = "https://mock.daytona.local/api",
            )
        }
        assertTrue(
            "Backend server/index.js edit while alive in dev mode must trigger server restart/deploy: ${executedCmds.size} cmds",
            executedCmds.any { it.contains("adam-dev.pid") || it.contains("npm run") || it.contains("PORT=") },
        )
        assertEquals("dev", hostMode)
    }

    @Test
    fun finalAudit_sqliteTimestampCols_toolExposureGating_scopeBoundaries_gitPushScrub_envUnset_andProdVsDevRebuild() = runBlocking {
        // 1. Word-boundary SQLite validator must allow timestamp/plural column names
        assertTrue(
            validateReadOnlySqliteQuery("SELECT id, created_at, updated_at, deleted_at FROM updates ORDER BY updated_at DESC").isSuccess,
        )

        // 2. resolveEmergentToolExposure suppresses github_* when Emergent + Daytona active, enables when inactive or Chat
        val wsEmpty = VirtualWorkspace(projectId = "p1", vmBacked = false)
        val wsCloned = VirtualWorkspace(
            projectId = "p1",
            vmBacked = true,
            vmFileTree = listOf("package.json", "src/App.tsx"),
            files = linkedMapOf("package.json" to WorkspaceFile("package.json", "{}", "json")),
        )
        val (cloned1, exposeGh1) = resolveEmergentToolExposure(
            isEmergent = true,
            daytonaActive = true,
            hasGitHubProject = true,
            hasGitHubTools = true,
            workspace = wsCloned,
        )
        assertTrue(cloned1)
        assertFalse("github_* must be hidden when Emergent + Daytona VM active", exposeGh1)

        val (cloned2, exposeGh2) = resolveEmergentToolExposure(
            isEmergent = true,
            daytonaActive = false,
            hasGitHubProject = true,
            hasGitHubTools = true,
            workspace = wsEmpty,
        )
        assertFalse(cloned2)
        assertTrue(exposeGh2)

        // 3. Sub-agent scope boundary checks for batch tools
        val scope = listOf("src/features/billing")
        val batchPatchTargets = GeminiSubAgentRunner.collectWriteTargetPaths(
            "workspace_patch_files",
            JSONObject().put(
                "files",
                JSONArray()
                    .put(JSONObject().put("path", "src/features/billing/Invoice.tsx"))
                    .put(JSONObject().put("path", "src/features/auth/Login.tsx")),
            ),
        )
        assertTrue(GeminiSubAgentRunner.isPathWithinScope(batchPatchTargets[0], scope))
        assertFalse(GeminiSubAgentRunner.isPathWithinScope(batchPatchTargets[1], scope))
        assertFalse(GeminiSubAgentRunner.isPathWithinScope("../etc/passwd", scope))

        // 4. git push scrubs token and Base64 header + sandbox_env unset removes key cleanly
        val vmFiles = ConcurrentHashMap<String, String>().apply {
            put("package.json", """{"name":"app"}""")
            put("src/styles.css", "body { color: #111; }")
        }
        val envStore = ConcurrentHashMap<String, LinkedHashMap<String, String>>().apply {
            put(".env", linkedMapOf("API_SECRET" to "secret_9999", "APP_PORT" to "5173"))
        }
        val ghToken = "ghp_TopSecretPushToken42"
        val authB64 = Base64.getEncoder().encodeToString("x-access-token:$ghToken".toByteArray(StandardCharsets.UTF_8))
        val executedCmdsDev = mutableListOf<String>()
        val mockHttpDev = mockHttpClient(
            sandboxId = "sb-dev-css",
            vmFiles = vmFiles,
            envStore = envStore,
            executedCmds = executedCmdsDev,
            hostModeOnVm = "dev",
            devServerAlive = true,
            onCustomExec = { unquoted, _ ->
                if (unquoted.contains("git -c http.https://github.com/.extraheader=")) {
                    1 to "fatal: remote error AUTHORIZATION: basic $authB64 with token $ghToken"
                } else {
                    null
                }
            },
        )
        val engine = GeminiEngine(
            keyPoolManager = KeyPoolCooldownManager({ null }, {}, mockHttpDev),
            gitHubClient = GitHubClient(mockHttpDev),
            daytonaClient = DaytonaClient(mockHttpDev),
            streamClient = mockHttpDev,
            quickClient = mockHttpDev,
        )
        var ws = VirtualWorkspace(
            projectId = "proj-sec",
            daytonaSandboxId = "sb-dev-css",
            vmBacked = true,
            vmFileTree = vmFiles.keys.sorted(),
            files = linkedMapOf(
                "package.json" to WorkspaceFile("package.json", vmFiles["package.json"]!!, "json"),
                "src/styles.css" to WorkspaceFile("src/styles.css", vmFiles["src/styles.css"]!!, "css"),
            ),
        )
        val settings = AppSettings(
            daytonaApiKey = "dt-key",
            daytonaApiUrl = "https://mock.daytona.local/api",
            githubToken = ghToken,
        )

        val pushFailRes = engine.executeAgentTool(
            name = "sandbox_git",
            args = JSONObject().put("action", "push").put("branch", "main"),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "push",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertFalse(pushFailRes.ok)
        val pushStr = pushFailRes.json.toString()
        assertFalse("GitHub token must be scrubbed on git push", pushStr.contains(ghToken))
        assertFalse("Base64 auth header must be scrubbed on git push", pushStr.contains(authB64))
        assertTrue(pushStr.contains("AUTHORIZATION: basic ***"))

        val envUnsetRes = engine.executeAgentTool(
            name = "sandbox_env",
            args = JSONObject()
                .put("action", "unset")
                .put("targetFile", ".env")
                .put("keys", JSONArray().put("API_SECRET")),
            workspace = ws,
            githubProject = null,
            settings = settings,
            latestUserPrompt = "unset env",
            isResumeTurn = false,
            explicitResetRequested = false,
            onWorkspaceUpdate = { ws = it },
            onClarification = {},
            onPlan = {},
            onStatus = {},
        )
        assertTrue(envUnsetRes.ok)
        assertEquals(1, envUnsetRes.json.getInt("count"))
        assertFalse(envUnsetRes.json.toString().contains("secret_9999"))

        // 5. Dev mode with only frontend CSS edit skips unnecessary server restart; Prod mode DOES rebuild!
        val daytonaDev = DaytonaClient(mockHttpDev).apply {
            markSyncedFiles("sb-dev-css", "proj-css", listOf("src/styles.css" to "v1"))
        }
        executedCmdsDev.clear()
        runCatching {
            daytonaDev.capturePreviewScreenshots(
                sandboxId = "sb-dev-css",
                projectId = "proj-css",
                files = listOf("src/styles.css" to "v2"),
                apiKey = "dt-key",
                apiUrl = "https://mock.daytona.local/api",
            )
        }
        assertFalse(
            "Dev mode HMR should NOT restart server on pure frontend CSS edit",
            executedCmdsDev.any { it.contains("adam-dev.pid") || it.contains("PORT=5173") },
        )

        val executedCmdsProd = mutableListOf<String>()
        val mockHttpProd = mockHttpClient(
            sandboxId = "sb-prod-css",
            vmFiles = vmFiles,
            executedCmds = executedCmdsProd,
            hostModeOnVm = "production",
            devServerAlive = true,
        )
        val daytonaProd = DaytonaClient(mockHttpProd).apply {
            markSyncedFiles("sb-prod-css", "proj-css", listOf("src/styles.css" to "v1"))
        }
        runCatching {
            daytonaProd.capturePreviewScreenshots(
                sandboxId = "sb-prod-css",
                projectId = "proj-css",
                files = listOf("src/styles.css" to "v2"),
                apiKey = "dt-key",
                apiUrl = "https://mock.daytona.local/api",
            )
        }
        assertTrue(
            "Production mode MUST rebuild/restart when frontend CSS changes: $executedCmdsProd",
            executedCmdsProd.any { it.contains("adam-dev.pid") || it.contains("npm run") || it.contains("PORT=") },
        )
    }

    @Test
    fun verifyWorkspaceProject_monorepoAtAliasVmTreeAndVmBuildSoftDowngrade() {
        val monoAtAliasFiles = linkedMapOf(
            "frontend/package.json" to WorkspaceFile(
                "frontend/package.json",
                """{"name":"fe","dependencies":{"react":"^18.3.1"}}""",
                "json",
            ),
            "frontend/src/App.tsx" to WorkspaceFile(
                "frontend/src/App.tsx",
                "import { Hero } from '@/components/Hero';\nimport { Sidebar } from './components/Sidebar';\nexport default function App() { return <div><Hero /><Sidebar /></div>; }\n",
                "tsx",
            ),
            "frontend/src/components/Hero.tsx" to WorkspaceFile(
                "frontend/src/components/Hero.tsx",
                "export function Hero() { return <section>Hero</section>; }\n",
                "tsx",
            ),
        )
        val vmTree = monoAtAliasFiles.keys.toList() + "frontend/src/components/Sidebar.tsx"

        // Without vmFileTree extraKnownPaths, Sidebar.tsx is missing locally
        val (withoutTreeOk, withoutTreeMap) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = monoAtAliasFiles,
        )
        assertFalse(withoutTreeOk)
        @Suppress("UNCHECKED_CAST")
        val withoutTreeIssues = withoutTreeMap["issues"] as List<String>
        assertFalse("Monorepo @/components/Hero MUST resolve to frontend/src/components/Hero.tsx: $withoutTreeIssues", withoutTreeIssues.any { it.contains("@/components/Hero") })
        assertTrue(withoutTreeIssues.any { it.contains("./components/Sidebar") })

        // With vmFileTree extraKnownPaths, both @/components/Hero and vm-only Sidebar.tsx pass cleanly
        val (withTreeOk, withTreeMap) = WorkspaceToolHelpers.verifyWorkspaceProject(
            files = monoAtAliasFiles,
            extraKnownPaths = vmTree,
        )
        assertTrue("Monorepo @/ + vmFileTree should pass cleanly: $withTreeMap", withTreeOk)

        val selfReviewClean = WorkspaceSelfReviewEngine.analyze(
            ws = VirtualWorkspace(
                files = monoAtAliasFiles,
                vmFileTree = vmTree,
                plan = EmergentPlan(
                    title = "Monorepo",
                    summary = "Fe",
                    filesContract = listOf("frontend/src/App.tsx", "frontend/src/components/Sidebar.tsx"),
                ),
            ),
            vmBuildPassed = false,
        )
        assertTrue("SelfReview should pass when vmFileTree satisfies imports & contract: ${selfReviewClean.blockers}", selfReviewClean.ok)

        // When a non-standard relative path or tsconfig alias isn't matched statically, vmBuildPassed=false blocks, vmBuildPassed=true downgrades to warning
        val customRelativeMissFiles = linkedMapOf(
            "package.json" to WorkspaceFile("package.json", """{"name":"app","dependencies":{"react":"^18.3.1"}}""", "json"),
            "src/App.tsx" to WorkspaceFile(
                "src/App.tsx",
                "import { Custom } from './generated/Custom';\nexport default function App() { return <Custom />; }\n",
                "tsx",
            ),
        )
        val customWs = VirtualWorkspace(files = customRelativeMissFiles)
        val failReview = WorkspaceSelfReviewEngine.analyze(customWs, vmBuildPassed = false)
        assertFalse(failReview.ok)
        assertTrue(failReview.blockers.any { it.contains("./generated/Custom") })

        val passedReview = WorkspaceSelfReviewEngine.analyze(customWs, vmBuildPassed = true)
        assertTrue("vmBuildPassed=true should downgrade soft import miss to warning: ${passedReview.blockers}", passedReview.ok)
        assertTrue(passedReview.warnings.any { it.contains("./generated/Custom") && it.contains("compiler VM") })
    }

    @Test
    fun verifyProjectOptimizations_noRedosAndValidBashAndAvoidsRedundantSentinelProbe() {
        // 1. Nested CSS functions inside linear-gradient(...) must finish in milliseconds (no ReDoS)
        val nestedGradientCss = buildString {
            append(".hero { background: linear-gradient(135deg, hsl(var(--primary) / 0.15), color-mix(in oklch, var(--accent), transparent 30%), rgba(12, 34, 56, 0.8), #abcdef); }\n")
            append(".unclosed { background: linear-gradient(135deg, hsl(var(--a) / 0.2), rgba(1,2,3,0.4), some-very-long-css-property-token-list-without-closing-paren;\n")
        }
        val t0 = System.nanoTime()
        val garish = WorkspaceToolHelpers.countGarishMultiStopGradients(nestedGradientCss)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("countGarishMultiStopGradients must be O(N) (<250ms), took ${elapsedMs}ms", elapsedMs < 250L)
        assertEquals(1, garish)

        // 2. @keyframes scanner must not bleed into subsequent CSS rules
        val safeCss = """
            @keyframes fadeSlide {
              from { opacity: 0; transform: translateY(8px); }
              to { opacity: 1; transform: translateY(0); }
            }
            .card { width: 100%; height: 200px; }
        """.trimIndent()
        assertFalse(WorkspaceToolHelpers.hasLayoutKeyframeInCss(safeCss))
        val badCss = """
            @keyframes expandBox {
              from { width: 10px; }
              to { width: 100px; }
            }
        """.trimIndent()
        assertTrue(WorkspaceToolHelpers.hasLayoutKeyframeInCss(badCss))

        // 3. buildPolyglotVmCheckCommand must produce valid bash and not corrupt $ variables
        val cmdAll = buildPolyglotVmCheckCommand(listOf("."), listOf("."), checkType = "all", okMarker = "__OK__")
        assertFalse("Must not emit literal {'$'}", cmdAll.contains("{'$'}"))
        assertTrue(cmdAll.contains("BUILD_TAIL="))
        if (System.getProperty("os.name")?.lowercase()?.contains("win") != true) {
            val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            proc.outputStream.bufferedWriter().use { it.write(cmdAll) }
            val out = proc.inputStream.bufferedReader().readText()
            assertEquals("buildPolyglotVmCheckCommand must pass bash -n: $out\n$cmdAll", 0, proc.waitFor())
        }
    }

    @Test
    fun allShellScriptGenerators_passBashSyntaxValidation() {
        if (System.getProperty("os.name")?.lowercase()?.contains("win") == true) return
        val scripts = linkedMapOf(
            "DAYTONA_PATH_BOOTSTRAP" to DAYTONA_PATH_BOOTSTRAP,
            "VM_PATH_BOOTSTRAP" to VM_PATH_BOOTSTRAP,
            "buildVmNpmSyncSnippet" to buildVmNpmSyncSnippet(),
            "buildVmTreeFindCommand" to buildVmTreeFindCommand("\$HOME/adam-app", "\$HOME/adam-app"),
            "buildSafeEnvLoaderSnippet" to buildSafeEnvLoaderSnippet("backend"),
            "buildLocalHttpProbe" to buildLocalHttpProbe(5173),
            "buildStartQuickTunnelShellScript" to buildStartQuickTunnelShellScript(port = 5173),
            "buildPlaywrightExecCommand" to buildPlaywrightExecCommand("/tmp/adam-runner.cjs", "Y29uc29sZS5sb2coMSk="),
            "buildStreamingPollCommand" to buildStreamingPollCommand("/tmp/a.ec", "/tmp/a.pwd", "/tmp/a.log", 0L),
            "buildResilientBgLaunchCommand_small" to buildResilientBgLaunchCommand("r1", "echo 'hi' && npm run build", "\$HOME/adam-app"),
            "buildResilientBgLaunchCommand_large" to buildResilientBgLaunchCommand("r2", "x".repeat(120_000), "\$HOME/adam-app"),
            "buildResilientBgPollCommand" to buildResilientBgPollCommand("/tmp/a.ec", "/tmp/a.log", 128L),
        )
        scripts.forEach { (name, script) ->
            assertFalse("$name must not emit literal {'$'}", script.contains("{'$'}"))
            val proc = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            proc.outputStream.bufferedWriter().use { it.write(script) }
            val errOut = proc.inputStream.bufferedReader().readText()
            assertEquals("$name failed bash -n: $errOut\n$script", 0, proc.waitFor())
        }
    }

    @Test
    fun execCommandResilient_handlesChunkedDrainAndTransientPollErrors_andPreservesSyncMock() = runBlocking {
        val hugeChunk1 = "A".repeat(131_072)
        val hugeChunk2 = "B".repeat(5_000) + "\n__ADAM_VERIFY_BUILD_OK__"
        var pollCall = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    path.endsWith("/toolbox-proxy-url") -> """{"url":"https://proxy.daytona.local/toolbox"}"""
                    path.endsWith("/process/execute") -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val cmd = JSONObject(buf.readUtf8()).optString("command")
                        when {
                            cmd.contains("__ADAM_BG_LAUNCHED__=") -> {
                                JSONObject().put("exitCode", 0).put("result", "__ADAM_BG_LAUNCHED__=1_1234:999").toString()
                            }
                            cmd.contains("__ADAM_LOG_DELTA__") -> {
                                pollCall += 1
                                when (pollCall) {
                                    1 -> throw java.io.IOException("Transient gateway blip")
                                    2 -> JSONObject().put("exitCode", 0).put(
                                        "result",
                                        "__ADAM_RUN__\n__ADAM_TOTAL__=131072\n__ADAM_OFFSET__=131072\n__ADAM_LOG_DELTA__\n$hugeChunk1",
                                    ).toString()
                                    else -> JSONObject().put("exitCode", 0).put(
                                        "result",
                                        "__ADAM_DONE__=0\n__ADAM_TOTAL__=${131_072 + hugeChunk2.length}\n__ADAM_OFFSET__=${131_072 + hugeChunk2.length}\n__ADAM_LOG_DELTA__\n$hugeChunk2",
                                    ).toString()
                                }
                            }
                            cmd.contains("rm -f") -> JSONObject().put("exitCode", 0).put("result", "").toString()
                            else -> JSONObject().put("exitCode", 0).put("result", "__SYNC_MOCK_OK__").toString()
                        }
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

        val client = DaytonaClient(mockHttp)
        val progressSnapshots = mutableListOf<Int>()
        val res = client.execCommandResilient(
            sandboxId = "sb-resilient",
            command = "npm run build",
            cwd = "\$HOME/adam-app",
            timeoutSec = 60,
            apiKey = "dt-key",
            onProgressOutput = { progressSnapshots.add(it.length) },
        )
        assertEquals(0, res.exitCode)
        assertTrue("Full output must preserve both huge chunks without truncation", res.output.startsWith("AAAA"))
        assertTrue(res.output.endsWith("__ADAM_VERIFY_BUILD_OK__"))
        assertEquals(hugeChunk1.length + hugeChunk2.length, res.output.length)
        assertTrue(progressSnapshots.isNotEmpty())
    }

    @Test
    fun behavioralVerificationTracker_tieredGateSkipsScreenshotForMinorTextPatchOnly() {
        val tracker = BehavioralVerificationTracker()
        val mutating = setOf("workspace_write_file", "workspace_patch_file", "workspace_patch_files")

        // Pure copy/text patch on 1 TSX file (no JSX tags, className, style, CSS, HTML, or interactive flow)
        tracker.recordToolOutcome(
            "workspace_patch_file",
            JSONObject()
                .put("path", "src/App.tsx")
                .put("search", "const CTA_LABEL = 'Get Started';")
                .put("replace", "const CTA_LABEL = 'Mulai Sekarang';"),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )
        assertTrue(tracker.wroteUiFilesInRun)
        assertTrue(tracker.minorNonLayoutUiOnlyInRun)

        // Build/verify still strictly required, but no Playwright screenshot gate for pure copy patch
        val beforeVerify = tracker.missingGateRequirements(daytonaActive = true, workspace = null)
        assertTrue(beforeVerify.any { it.contains("workspace_verify_project") })
        assertFalse(beforeVerify.any { it.contains("sandbox_capture_screenshot") })

        tracker.recordToolOutcome(
            "workspace_verify_project",
            JSONObject(),
            AgentToolResult(true, JSONObject().put("ok", true).put("vmBuildRan", true)),
            mutating,
        )
        assertTrue(tracker.missingGateRequirements(daytonaActive = true, workspace = null).isEmpty())

        // As soon as a layout/className/CSS/structural patch arrives, full browser QA gate arms again
        tracker.recordToolOutcome(
            "workspace_patch_file",
            JSONObject()
                .put("path", "src/App.tsx")
                .put("search", "className=\"p-4\"")
                .put("replace", "className=\"p-8 grid gap-4\""),
            AgentToolResult(true, JSONObject().put("ok", true)),
            mutating,
        )
        assertFalse(tracker.minorNonLayoutUiOnlyInRun)
        val afterStylePatch = tracker.missingGateRequirements(daytonaActive = true, workspace = null)
        assertTrue(afterStylePatch.any { it.contains("workspace_verify_project") })
        assertTrue(afterStylePatch.any { it.contains("sandbox_capture_screenshot") })
    }
}
