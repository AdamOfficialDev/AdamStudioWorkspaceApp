package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.remote.DAYTONA_PATH_BOOTSTRAP
import com.adamstudio.workspace.data.remote.isBinaryMediaDataUri
import com.adamstudio.workspace.data.remote.isReadOnlySandboxCommand
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.automation.sanitizeVmSubdir
import com.adamstudio.workspace.harness.automation.syncWorkspaceWriteThroughToVm
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.toolDecl
import org.json.JSONArray
import org.json.JSONObject

internal object SandboxCloneGithubTool : HarnessTool {
    override val name: String = "sandbox_clone_github"

    override fun isExposed(caps: HarnessCapabilities): Boolean {
        if (!caps.isEmergent || !caps.daytonaActive) return false
        val alreadyCloned = caps.githubProject != null &&
            caps.workspace?.vmBacked == true &&
            (caps.workspace.files.isNotEmpty() || caps.workspace.vmFileTree.isNotEmpty())
        return !alreadyCloned
    }

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_clone_github",
        "Clone repository GitHub ke Daytona VM + otomatis membangun indeks simbol & baris.",
        """{"type":"OBJECT","properties":{"owner":{"type":"STRING"},"repo":{"type":"STRING"},"branch":{"type":"STRING"},"forceReset":{"type":"BOOLEAN","description":"Set true hanya jika sengaja ingin menghapus & meng-clone ulang repo yang sudah ada di VM."}}}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String =
        args.optString("command").ifBlank { toolName }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
        }
        val forceReset = args.optBoolean("forceReset", false)
        if (!forceReset && ws.vmBacked && (ws.files.isNotEmpty() || ws.vmFileTree.isNotEmpty())) {
            val existingTotal = maxOf(ws.vmTotalFiles, ws.vmFileTree.size, ws.files.size)
            return AgentToolResult(
                true,
                JSONObject()
                    .put("ok", true)
                    .put("skipped", true)
                    .put("sandboxId", ws.daytonaSandboxId.orEmpty())
                    .put("totalFiles", existingTotal)
                    .put("summary", "Repo sudah tersinkron di Daytona VM ($existingTotal file). Gunakan forceReset=true hanya jika ingin clone ulang."),
            )
        }
        val owner = args.optString("owner").ifBlank { ctx.githubProject?.owner.orEmpty() }
        val repo = args.optString("repo").ifBlank { ctx.githubProject?.repo.orEmpty() }
        val branch = args.optString("branch").ifBlank { ctx.githubProject?.branch ?: "main" }
        ctx.onStatus("Meng-clone $owner/$repo ke Daytona VM…")
        val out = ctx.runtime.daytonaClient.cloneGitHubIntoSandbox(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            owner = owner,
            repo = repo,
            branch = branch,
            githubToken = settings.githubToken,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        if (out.ok) {
            val baseWs = ws.copy(
                daytonaSandboxId = out.sandboxId,
                vmBacked = true,
                vmTotalFiles = out.totalFiles,
            )
            val nextWs = WorkspaceEngine.mergeWorkspaceFiles(
                workspace = baseWs,
                entries = out.files,
                clearDeletedPaths = true,
                replaceProjectFiles = true,
            ).copy(vmFileTree = out.allPaths)
            ctx.onWorkspaceUpdate(nextWs)
            ctx.checkpointStore?.saveCheckpoint("github-clone", nextWs, autoCreated = true)
        }
        return AgentToolResult(
            out.ok,
            JSONObject()
                .put("ok", out.ok)
                .put("sandboxId", out.sandboxId)
                .put("totalFiles", out.totalFiles)
                .put("summary", out.message ?: "Clone selesai"),
        )
    }
}

internal object SandboxRunCommandTool : HarnessTool {
    override val name: String = "sandbox_run_command"

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent && caps.daytonaActive

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_run_command",
        "Jalankan command bash di Daytona Cloud VM (otomatis mengaktifkan .venv/bin bila ada, mendukung cwd relatif & timeoutSec 10-300).",
        """{"type":"OBJECT","properties":{"command":{"type":"STRING"},"cwd":{"type":"STRING","description":"Opsional: subfolder relatif di dalam ~/adam-app (mis. 'backend' atau 'frontend')."},"timeoutSec":{"type":"INTEGER","description":"Opsional: timeout detik 10-300 (default 120)."}},"required":["command"]}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean {
        val cmd = args.optString("command", "")
        return cmd.isNotBlank() && !isReadOnlySandboxCommand(cmd)
    }

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String =
        args.optString("command").ifBlank { toolName }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
        }
        val cmd = args.optString("command")
        val rawCwd = args.optString("cwd", "").trim()
        val cleanCwd = sanitizeVmSubdir(rawCwd)
            ?: return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Path cwd tidak valid: '$rawCwd'. Gunakan path relatif di dalam ~/adam-app.")
                    .put("summary", "cwd tidak valid"),
            )
        val timeoutSec = args.optInt("timeoutSec", 120).coerceIn(10, 300)
        val readOnlyCmd = isReadOnlySandboxCommand(cmd)
        ctx.onStatus("Menjalankan di Daytona VM: ${cmd.take(50)}…")
        val dc = ctx.runtime.daytonaClient
        val sbId = dc.ensureSandbox(ws.daytonaSandboxId, ws.projectId.orEmpty(), settings.daytonaApiKey, settings.daytonaApiUrl).getOrThrow()
        val shouldSyncBeforeRun = !readOnlyCmd || !ws.vmBacked || ws.deletedPaths.isNotEmpty()
        val filesToSync = if (shouldSyncBeforeRun && ws.files.isNotEmpty()) {
            WorkspaceEngine.scaffoldRunnableProjectFiles(ws.files, ws.plan?.title)
        } else {
            emptyList()
        }
        val tb = if (shouldSyncBeforeRun && (filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty())) {
            dc.syncFiles(
                sandboxId = sbId,
                files = filesToSync,
                deletedPaths = ws.deletedPaths,
                allowEmpty = ws.deletedPaths.isNotEmpty(),
                projectId = ws.projectId.orEmpty(),
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            )
        } else {
            dc.resolveToolboxBaseUrl(sbId, settings.daytonaApiKey, settings.daytonaApiUrl)
        }
        val targetCwd = if (cleanCwd == ".") "\$HOME/adam-app" else "\$HOME/adam-app/$cleanCwd"
        val wrappedCmd = buildString {
            appendLine(DAYTONA_PATH_BOOTSTRAP)
            appendLine("[ -d \"\$HOME/adam-app/.venv/bin\" ] && export PATH=\"\$HOME/adam-app/.venv/bin:\$PATH\"")
            appendLine("[ -d .venv/bin ] && export PATH=\"\$PWD/.venv/bin:\$PATH\"")
            append(cmd)
        }
        val exec = dc.execCommand(
            sandboxId = sbId,
            toolboxBaseUrl = tb,
            command = wrappedCmd,
            cwd = targetCwd,
            timeoutSec = timeoutSec,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        val didSyncFiles = shouldSyncBeforeRun && (filesToSync.isNotEmpty() || ws.deletedPaths.isNotEmpty())
        var nextWs = ws.copy(
            daytonaSandboxId = sbId,
            vmBacked = if (didSyncFiles) true else ws.vmBacked,
            deletedPaths = if (shouldSyncBeforeRun) emptyList() else ws.deletedPaths,
        )
        var pulledCount = 0
        if (!readOnlyCmd) {
            val knownHashes = nextWs.files.entries
                .filter { (path, file) -> !isBinaryMediaDataUri(path, file.content) }
                .associate { (path, file) ->
                    WorkspaceEngine.normalizeWorkspacePath(path) to dc.contentSha256Hex(file.content)
                }
            dc.pullTreeAndFiles(
                sandboxId = sbId,
                toolboxBaseUrl = exec.toolboxBaseUrl,
                maxFiles = 500,
                knownFileHashes = knownHashes,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            ).onSuccess { (allPaths, pulledFiles) ->
                nextWs = nextWs.copy(vmFileTree = allPaths, vmTotalFiles = allPaths.size)
                for ((p, content) in pulledFiles) {
                    val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                    if (clean.isNotBlank() && nextWs.files[clean]?.content != content) {
                        nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                        dc.updateSyncedFileHash(sbId, nextWs.projectId.orEmpty(), clean, content)
                        pulledCount += 1
                    }
                }
            }
        }
        ctx.onWorkspaceUpdate(nextWs)
        return AgentToolResult(
            exec.exitCode == 0,
            JSONObject()
                .put("exitCode", exec.exitCode)
                .put("cwd", cleanCwd)
                .put("syncedFromVm", pulledCount)
                .put("output", exec.output.takeLast(6000))
                .put("summary", if (pulledCount > 0) "Exit ${exec.exitCode} (+$pulledCount file sync)" else "Exit ${exec.exitCode}"),
        )
    }
}

internal object SandboxEnvTool : HarnessTool {
    override val name: String = "sandbox_env"

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent && caps.daytonaActive

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_env",
        "Kelola environment variables `.env` langsung di Daytona VM (`list` menampilkan key & nilai termasking aman; `set` memperbarui/menambah key; `unset` menghapus key).",
        """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["list","set","unset"],"description":"Aksi: 'list' (nilai selalu dimasking), 'set', atau 'unset'."},"vars":{"type":"OBJECT","description":"Objek pasangan key-value string untuk action='set'."},"keys":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar nama variabel untuk action='unset'."},"targetFile":{"type":"STRING","description":"File env tujuan relatif terhadap ~/adam-app (default '.env', mis. 'backend/.env')."}},"required":["action"]}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean =
        args.optString("action", "list").trim().lowercase() in setOf("set", "unset")

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val act = args.optString("action", "list").ifBlank { "list" }
        val tgt = args.optString("targetFile", ".env").ifBlank { ".env" }
        return "$act ($tgt)"
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
        }
        val action = args.optString("action", "list").trim().lowercase()
        val targetFile = args.optString("targetFile", ".env").ifBlank { ".env" }
        val varsMap = buildMap<String, String> {
            val obj = args.optJSONObject("vars")
            if (obj != null) {
                val keysIter = obj.keys()
                while (keysIter.hasNext()) {
                    val k = keysIter.next()
                    if (!obj.isNull(k)) put(k, obj.optString(k, ""))
                }
            }
        }
        val keysList = buildList<String> {
            val arr = args.optJSONArray("keys")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
        ctx.onStatus("Mengelola $targetFile ($action) di Daytona VM…")
        val res = ctx.runtime.daytonaClient.manageSandboxEnv(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            action = action,
            targetFile = targetFile,
            vars = varsMap,
            keys = keysList,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        return res.fold(
            onSuccess = { json ->
                val sbId = json.optString("sandboxId").takeIf { it.isNotBlank() }
                if (sbId != null && ws.daytonaSandboxId != sbId) {
                    ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = sbId))
                }
                AgentToolResult(json.optBoolean("ok", true), json)
            },
            onFailure = { e ->
                AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", e.message ?: "Gagal mengelola .env di VM")
                        .put("summary", e.message?.take(80) ?: "Env gagal"),
                )
            },
        )
    }
}

internal object SandboxInstallPackagesTool : HarnessTool {
    override val name: String = "sandbox_install_packages"

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent && caps.daytonaActive

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_install_packages",
        "Pasang library/dependency npm atau pip APA SAJA di Daytona VM secara adaptif sesuai kebutuhan nyata proyek — tanpa whitelist kaku & tanpa blacklist (semua paket di ekosistem npm/pip bebas 100%, seperti motion, gsap, lenis, react-aria-components, @base-ui/react, @radix-ui/*, @phosphor-icons/react, recharts, echarts, @tanstack/react-table, three, tiptap, atau paket lain apa pun; jangan memaksakan paket yang tidak perlu) lalu otomatis sinkronkan package.json / requirements.txt dan tree VM ke workspace.",
        """{"type":"OBJECT","properties":{"manager":{"type":"STRING","enum":["npm","pip"]},"packages":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar nama/versi paket npm atau pip APA SAJA yang relevan dengan kebutuhan proyek (maks 25 per panggilan)."},"dev":{"type":"BOOLEAN","description":"Untuk manager='npm', pasang sebagai devDependencies (--save-dev)."},"subdir":{"type":"STRING","description":"Opsional: subfolder relatif proyek (mis. 'frontend' atau 'backend')."}},"required":["manager","packages"]}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean = true
    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val mgr = args.optString("manager", "npm").ifBlank { "npm" }
        val cnt = args.optJSONArray("packages")?.length() ?: 0
        return "$mgr ($cnt pkg)"
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
        }
        val manager = args.optString("manager", "npm").trim().lowercase()
        val dev = args.optBoolean("dev", false)
        val subdir = args.optString("subdir", "").trim()
        val pkgs = buildList {
            val arr = args.optJSONArray("packages")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
        ctx.onStatus("Menginstal ${pkgs.size} paket ($manager) di Daytona VM…")
        val dc = ctx.runtime.daytonaClient
        val res = dc.installPackagesInSandbox(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            manager = manager,
            packages = pkgs,
            dev = dev,
            subdir = subdir,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        return res.fold(
            onSuccess = { json ->
                val sbId = json.optString("sandboxId").takeIf { it.isNotBlank() } ?: ws.daytonaSandboxId
                val manifestPath = WorkspaceEngine.normalizeWorkspacePath(json.optString("manifestPath"))
                val manifestContent = json.optString("manifestContent")
                var nextWs = ws.copy(daytonaSandboxId = sbId)
                if (json.optBoolean("ok", false) && manifestPath.isNotBlank() && manifestContent.isNotBlank()) {
                    nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, manifestPath, manifestContent)
                    if (sbId != null) {
                        dc.updateSyncedFileHash(sbId, nextWs.projectId.orEmpty(), manifestPath, manifestContent)
                    }
                }
                if (sbId != null && nextWs.vmFileTree.isEmpty()) {
                    runCatching {
                        val (treePaths, _) = dc.listTree(
                            sandboxId = sbId,
                            apiKey = settings.daytonaApiKey,
                            apiUrl = settings.daytonaApiUrl,
                        )
                        if (treePaths.isNotEmpty()) {
                            nextWs = nextWs.copy(vmFileTree = treePaths, vmTotalFiles = treePaths.size)
                        }
                    }
                } else if (manifestPath.isNotBlank() && manifestPath !in nextWs.vmFileTree) {
                    val updatedTree = (nextWs.vmFileTree + manifestPath).distinct().sorted()
                    nextWs = nextWs.copy(vmFileTree = updatedTree, vmTotalFiles = maxOf(updatedTree.size, nextWs.vmTotalFiles))
                }
                ctx.onWorkspaceUpdate(nextWs)
                AgentToolResult(json.optBoolean("ok", false), json)
            },
            onFailure = { e ->
                AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", e.message ?: "Gagal install paket")
                        .put("summary", e.message?.take(80) ?: "Install paket gagal"),
                )
            },
        )
    }
}

internal object SandboxGitTool : HarnessTool {
    override val name: String = "sandbox_git"

    override fun isExposed(caps: HarnessCapabilities): Boolean {
        if (!caps.isEmergent || !caps.daytonaActive) return false
        return caps.githubProject != null || caps.allKnownPaths.any { it.startsWith(".git/") || it == ".gitignore" } ||
            Regex("""\b(git|commit|push|branch|checkout|pull\s+request|pr|diff)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(caps.effectivePrompt)
    }

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_git",
        "Operasi Git langsung di repositori Daytona VM (`status`, `diff`, `log`, `branch`, `checkout`, `commit`, `push` dengan token sementara aman tanpa menyimpan token ke .git/config).",
        """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["status","diff","log","branch","checkout","commit","push"]},"message":{"type":"STRING","description":"Pesan commit untuk action='commit'."},"branch":{"type":"STRING","description":"Nama branch untuk 'branch' atau 'checkout'."},"create":{"type":"BOOLEAN","description":"Untuk 'checkout' atau 'branch': buat branch baru."},"paths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Opsional: daftar path relatif untuk 'diff' atau 'commit'."},"limit":{"type":"INTEGER","description":"Jumlah entri untuk 'log' (default 10)."}},"required":["action"]}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean =
        args.optString("action", "status").trim().lowercase() == "checkout"

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val act = args.optString("action", "status").ifBlank { "status" }
        val br = args.optString("branch").trim()
        return if (br.isNotBlank()) "$act ($br)" else act
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
        }
        val action = args.optString("action", "status").trim().lowercase()
        val branch = args.optString("branch", "").trim()
        val create = args.optBoolean("create", false)
        val message = args.optString("message", "").trim()
        val requestedRemote = if (args.has("remote") && !args.isNull("remote")) {
            args.optString("remote", "origin").trim().ifBlank { "origin" }
        } else {
            "origin"
        }
        if (requestedRemote != "origin") {
            return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Remote '$requestedRemote' tidak diizinkan pada sandbox_git; hanya remote 'origin' yang didukung.")
                    .put("summary", "Remote tidak didukung"),
            )
        }
        val limit = args.optInt("limit", 10).coerceIn(1, 50)
        val paths = buildList {
            val arr = args.optJSONArray("paths")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
        ctx.onStatus("Menjalankan git $action di Daytona VM…")
        val dc = ctx.runtime.daytonaClient
        val res = dc.runSandboxGit(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            action = action,
            branch = branch,
            create = create,
            message = message,
            paths = paths,
            remote = "origin",
            limit = limit,
            githubToken = settings.githubToken,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        return res.fold(
            onSuccess = { json ->
                val sbId = json.optString("sandboxId").takeIf { it.isNotBlank() } ?: ws.daytonaSandboxId
                var nextWs = ws.copy(daytonaSandboxId = sbId)
                if (json.optBoolean("ok", false) && action == "checkout" && sbId != null) {
                    var syncedCount = 0
                    dc.pullTreeAndFiles(
                        sandboxId = sbId,
                        maxFiles = 500,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    ).onSuccess { (allPaths, pulledFiles) ->
                        nextWs = WorkspaceEngine.mergeWorkspaceFiles(
                            workspace = nextWs,
                            entries = pulledFiles,
                            clearDeletedPaths = true,
                            replaceProjectFiles = true,
                        ).copy(vmBacked = true, vmFileTree = allPaths, vmTotalFiles = allPaths.size)
                        dc.markSyncedFiles(sbId, nextWs.projectId.orEmpty(), pulledFiles)
                        syncedCount = pulledFiles.size
                    }
                    json.put("syncedFromVm", syncedCount)
                }
                ctx.onWorkspaceUpdate(nextWs)
                AgentToolResult(json.optBoolean("ok", false), json)
            },
            onFailure = { e ->
                AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", e.message ?: "Gagal menjalankan git $action")
                        .put("summary", e.message?.take(80) ?: "Git gagal"),
                )
            },
        )
    }
}

internal object SandboxDbInspectTool : HarnessTool {
    override val name: String = "sandbox_db_inspect"

    private val dbManifestContentRegex = Regex(
        """(better-sqlite3|sqlite3|@libsql|drizzle-orm|prisma|@prisma/client|typeorm|sequelize|sqlalchemy|aiosqlite|psycopg|\.sqlite|\.db\b)""",
        RegexOption.IGNORE_CASE,
    )

    override fun isExposed(caps: HarnessCapabilities): Boolean {
        if (!caps.isEmergent || !caps.daytonaActive) return false
        val hasManifestDbDep = caps.workspace?.files?.entries?.any { (path, file) ->
            val lower = path.lowercase()
            (lower.endsWith("package.json") || lower.endsWith("requirements.txt") || lower.endsWith("pyproject.toml")) &&
                dbManifestContentRegex.containsMatchIn(file.content)
        } == true
        return hasManifestDbDep || caps.allKnownPaths.any {
            it.endsWith(".db") || it.endsWith(".sqlite") || it.endsWith(".sqlite3") || it.contains("sqlite") || it.contains("prisma")
        } || Regex("""\b(sqlite|database|db|sql|tabel|table|schema|query|migrasi|seed)\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(caps.effectivePrompt)
    }

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_db_inspect",
        "Inspeksi database SQLite di Daytona VM secara READ-ONLY mutlak (`tables`, `schema`, atau `query` SELECT/WITH/PRAGMA table_info/EXPLAIN saja; otomatis mendeteksi *.db/*.sqlite/*.sqlite3).",
        """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["tables","schema","query"]},"dbPath":{"type":"STRING","description":"Opsional: path relatif file SQLite di ~/adam-app (otomatis terdeteksi jika kosong)."},"sql":{"type":"STRING","description":"Kueri SQL read-only (hanya SELECT / WITH ... SELECT / PRAGMA table_info / EXPLAIN) untuk action='query'."}},"required":["action"]}""",
    )

    override fun isReadOnly(toolName: String, args: JSONObject): Boolean = true
    override fun isParallelizable(toolName: String, args: JSONObject): Boolean = true
    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val act = args.optString("action", "tables").ifBlank { "tables" }
        val db = args.optString("dbPath").trim()
        return if (db.isNotBlank()) "$act ($db)" else act
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
        }
        val action = args.optString("action", "tables").trim().lowercase()
        val dbPath = args.optString("dbPath", "").trim()
        val sql = args.optString("sql", "").trim()
        val maxRows = args.optInt("maxRows", 50).coerceIn(1, 200)
        ctx.onStatus("Menginspeksi SQLite ($action) read-only di Daytona VM…")
        val res = ctx.runtime.daytonaClient.inspectSqliteDb(
            sandboxId = ws.daytonaSandboxId,
            projectId = ws.projectId.orEmpty(),
            action = action,
            dbPath = dbPath,
            sql = sql,
            maxRows = maxRows,
            apiKey = settings.daytonaApiKey,
            apiUrl = settings.daytonaApiUrl,
        )
        return res.fold(
            onSuccess = { json ->
                val sbId = json.optString("sandboxId").takeIf { it.isNotBlank() }
                if (sbId != null && ws.daytonaSandboxId != sbId) {
                    ctx.onWorkspaceUpdate(ws.copy(daytonaSandboxId = sbId))
                }
                AgentToolResult(json.optBoolean("ok", false), json)
            },
            onFailure = { e ->
                AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("error", e.message ?: "Gagal menginspeksi SQLite")
                        .put("summary", e.message?.take(80) ?: "DB inspect gagal"),
                )
            },
        )
    }
}

internal object SandboxSyncVmTool : HarnessTool {
    override val name: String = "sandbox_sync_vm"

    override fun isExposed(caps: HarnessCapabilities): Boolean {
        if (!caps.isEmergent || !caps.daytonaActive) return false
        return !caps.workspace?.daytonaSandboxId.isNullOrBlank() ||
            caps.allKnownPaths.isNotEmpty() ||
            Regex("""\b(sync|sinkron|tarik|pull|vm)\b""", RegexOption.IGNORE_CASE).containsMatchIn(caps.effectivePrompt)
    }

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "sandbox_sync_vm",
        "Sinkronisasi dua arah eksplisit antara Daytona VM dan Virtual Workspace (`pull` menarik tree VM + path tertentu yang melampaui batas 500 file; `push` mengirim perubahan lokal ke VM).",
        """{"type":"OBJECT","properties":{"direction":{"type":"STRING","enum":["pull","push"]},"paths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Opsional untuk 'pull': daftar path spesifik di VM untuk ditarik langsung bahkan jika repo >500 file."},"dir":{"type":"STRING","description":"Opsional: filter subfolder saat pull."},"force":{"type":"BOOLEAN","description":"Untuk 'push': paksa sinkronisasi penuh."}},"required":["direction"]}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean =
        args.optString("direction", "pull").trim().lowercase() == "pull"

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String {
        val dir = args.optString("direction", "pull").ifBlank { "pull" }
        val cnt = args.optJSONArray("paths")?.length() ?: 0
        return if (cnt > 0) "$dir ($cnt path)" else dir
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val settings = ctx.settings
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        if (settings.daytonaApiKey.isBlank()) {
            return AgentToolResult(false, JSONObject().put("error", "DAYTONA_API_KEY belum diisi."))
        }
        val direction = args.optString("direction", "pull").trim().lowercase()
        val dir = args.optString("dir", "").trim()
        val force = args.optBoolean("force", false)
        val explicitPaths = buildList {
            val arr = args.optJSONArray("paths")
            if (arr != null) {
                for (i in 0 until minOf(arr.length(), 30)) {
                    val norm = WorkspaceEngine.normalizeWorkspacePath(arr.optString(i))
                    if (norm.isNotBlank() && !norm.contains("..")) add(norm)
                }
            }
        }.distinct()
        val dc = ctx.runtime.daytonaClient

        if (direction == "push") {
            ctx.onStatus("Menyinkronkan perubahan workspace ke Daytona VM…")
            if (explicitPaths.isNotEmpty()) {
                val sbId = dc.ensureSandbox(
                    sandboxId = ws.daytonaSandboxId,
                    projectId = ws.projectId.orEmpty(),
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                ).getOrElse { e ->
                    return AgentToolResult(false, JSONObject().put("ok", false).put("error", e.message ?: "Sandbox error"))
                }
                val selectedFiles = explicitPaths.mapNotNull { p -> ws.files[p]?.let { p to it.content } }
                val selectedDeletes = explicitPaths.filter { it in ws.deletedPaths && it !in ws.files }
                val skippedMissing = explicitPaths.filter { it !in ws.files && it !in ws.deletedPaths }
                if (selectedFiles.isEmpty() && selectedDeletes.isEmpty()) {
                    return AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("direction", "push")
                            .put("sandboxId", sbId)
                            .put("skippedMissingPaths", JSONArray(skippedMissing))
                            .put(
                                "error",
                                "Path tidak ditemukan di cache workspace lokal dan tidak ditandai hapus (tidak ada file VM yang dihapus): ${skippedMissing.joinToString(", ")}",
                            )
                            .put("summary", "Tidak ada file valid untuk di-push"),
                    )
                }
                dc.syncFiles(
                    sandboxId = sbId,
                    files = selectedFiles,
                    deletedPaths = selectedDeletes,
                    allowEmpty = selectedDeletes.isNotEmpty(),
                    projectId = ws.projectId.orEmpty(),
                    forceFull = force,
                    partialSync = true,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                val updatedTree = ((ws.vmFileTree - selectedDeletes.toSet()) + selectedFiles.map { it.first }).distinct().sorted()
                ctx.onWorkspaceUpdate(
                    ws.copy(
                        daytonaSandboxId = sbId,
                        vmBacked = ws.vmBacked,
                        deletedPaths = ws.deletedPaths - selectedDeletes.toSet(),
                        vmFileTree = updatedTree,
                        vmTotalFiles = maxOf(updatedTree.size, ws.vmTotalFiles),
                    ),
                )
                val respJson = JSONObject()
                    .put("ok", true)
                    .put("direction", "push")
                    .put("sandboxId", sbId)
                    .put("pushedCount", selectedFiles.size)
                    .put("deletedCount", selectedDeletes.size)
                    .put("pulledCount", 0)
                    .put("summary", "Push ${selectedFiles.size} file ke VM selesai")
                if (skippedMissing.isNotEmpty()) {
                    respJson.put("skippedMissingPaths", JSONArray(skippedMissing))
                    respJson.put("warning", "Path tidak ada di cache lokal dilewati tanpa menghapus file di VM: ${skippedMissing.joinToString(", ")}")
                }
                return AgentToolResult(true, respJson)
            } else {
                val (syncedWs, warn) = syncWorkspaceWriteThroughToVm(
                    runtime = ctx.runtime,
                    ws = ws,
                    settings = settings,
                    onStatus = ctx.onStatus,
                    forceFull = force,
                )
                ctx.onWorkspaceUpdate(syncedWs)
                return AgentToolResult(
                    warn == null,
                    JSONObject()
                        .put("ok", warn == null)
                        .put("direction", "push")
                        .put("sandboxId", syncedWs.daytonaSandboxId.orEmpty())
                        .put("pushedCount", syncedWs.files.size)
                        .put("pulledCount", 0)
                        .put("summary", warn ?: "Push workspace (${syncedWs.files.size} file) ke VM selesai"),
                )
            }
        } else if (direction == "pull") {
            val cleanDir = if (dir.isNotBlank()) {
                sanitizeVmSubdir(dir)?.takeIf { it != "." } ?: if (dir == ".") {
                    ""
                } else {
                    return AgentToolResult(
                        false,
                        JSONObject().put("ok", false).put("error", "Path dir tidak valid: '$dir'.").put("summary", "dir tidak valid"),
                    )
                }
            } else {
                ""
            }
            ctx.onStatus("Menarik file & tree terbaru dari Daytona VM…")
            val sbId = dc.ensureSandbox(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
            ).getOrElse { e ->
                return AgentToolResult(false, JSONObject().put("ok", false).put("error", e.message ?: "Sandbox error"))
            }
            var nextWs = ws.copy(daytonaSandboxId = sbId, vmBacked = true)
            var pulledCount = 0
            val pulledPathsList = mutableListOf<String>()
            val failedPathsList = mutableListOf<String>()

            if (explicitPaths.isNotEmpty()) {
                val tb = dc.resolveToolboxBaseUrl(sbId, settings.daytonaApiKey, settings.daytonaApiUrl)
                for (p in explicitPaths) {
                    val readRes = dc.readFile(
                        sandboxId = sbId,
                        toolboxBaseUrl = tb,
                        filePath = p,
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    )
                    readRes.onSuccess { (content, _) ->
                        nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, p, content)
                        dc.updateSyncedFileHash(sbId, nextWs.projectId.orEmpty(), p, content)
                        pulledCount += 1
                        pulledPathsList.add(p)
                    }.onFailure {
                        failedPathsList.add(p)
                    }
                }
                runCatching {
                    val (allTree, _) = dc.listTree(sbId, tb, dir = cleanDir, apiKey = settings.daytonaApiKey, apiUrl = settings.daytonaApiUrl)
                    if (allTree.isNotEmpty()) {
                        val mergedTree = (nextWs.vmFileTree + allTree + pulledPathsList).distinct().sorted()
                        nextWs = nextWs.copy(vmFileTree = mergedTree, vmTotalFiles = maxOf(mergedTree.size, nextWs.vmTotalFiles))
                    }
                }
            } else {
                val knownHashes = nextWs.files.entries.associate { (path, file) ->
                    WorkspaceEngine.normalizeWorkspacePath(path) to dc.contentSha256Hex(file.content)
                }
                val pullRes = dc.pullTreeAndFiles(
                    sandboxId = sbId,
                    maxFiles = 500,
                    knownFileHashes = knownHashes,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                pullRes.onFailure { e ->
                    return AgentToolResult(
                        false,
                        JSONObject().put("ok", false).put("error", e.message ?: "Gagal pull dari VM").put("summary", "Pull gagal"),
                    )
                }
                val (allPaths, pulledFiles) = pullRes.getOrThrow()
                val filteredPulled = if (cleanDir.isNotBlank()) {
                    pulledFiles.filter { (p, _) -> p == cleanDir || p.startsWith("$cleanDir/") }
                } else {
                    pulledFiles
                }
                nextWs = nextWs.copy(vmFileTree = allPaths, vmTotalFiles = allPaths.size)
                for ((p, content) in filteredPulled) {
                    val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                    if (clean.isNotBlank() && nextWs.files[clean]?.content != content) {
                        nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                        dc.updateSyncedFileHash(sbId, nextWs.projectId.orEmpty(), clean, content)
                        pulledCount += 1
                        pulledPathsList.add(clean)
                    }
                }
            }
            ctx.onWorkspaceUpdate(nextWs)
            val ok = explicitPaths.isEmpty() || pulledCount > 0 || failedPathsList.isEmpty()
            return AgentToolResult(
                ok,
                JSONObject()
                    .put("ok", ok)
                    .put("direction", "pull")
                    .put("sandboxId", sbId)
                    .put("pulledCount", pulledCount)
                    .put("pulledPaths", JSONArray(pulledPathsList.take(40)))
                    .put("failedPaths", JSONArray(failedPathsList))
                    .put("totalVmFiles", nextWs.vmTotalFiles)
                    .put("summary", "Pull VM selesai (+$pulledCount file, ${nextWs.vmTotalFiles} total tree)"),
            )
        } else {
            return AgentToolResult(
                false,
                JSONObject().put("ok", false).put("error", "Direction sandbox_sync_vm tidak valid: '$direction'. Gunakan 'pull' atau 'push'."),
            )
        }
    }
}
