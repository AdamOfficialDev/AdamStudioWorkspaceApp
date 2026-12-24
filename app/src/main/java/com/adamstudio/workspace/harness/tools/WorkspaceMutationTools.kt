package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.hasRemotionProjectManifest
import com.adamstudio.workspace.domain.HarnessStarterTemplates
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceToolHelpers
import com.adamstudio.workspace.domain.resolveHtmlLang
import com.adamstudio.workspace.harness.automation.WorkspaceMutationResultHelper
import com.adamstudio.workspace.harness.automation.syncWorkspaceWriteThroughToVm
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.isLockedReanimateShellPath
import com.adamstudio.workspace.harness.core.toolDecl
import org.json.JSONArray
import org.json.JSONObject

internal object WorkspaceInitProjectTool : HarnessTool {
    override val name: String = "workspace_init_project"

    override fun isExposed(caps: HarnessCapabilities): Boolean {
        if (!caps.isEmergent) return false
        val hasProjectManifest = caps.allKnownPaths.any {
            it == "package.json" || it.endsWith("/package.json") ||
                it == "requirements.txt" || it.endsWith("/requirements.txt") ||
                it == "pyproject.toml" || it.endsWith("/pyproject.toml") ||
                it == "harness.schema.json" || it.endsWith("/harness.schema.json") ||
                it == "index.html"
        }
        return !hasProjectManifest || Regex(
            """\b(init|scaffold|template|reset|mulai\s+dari\s+(awal|nol)|nextjs|fastapi|sqlite|fullstack|harness)\b""",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(caps.effectivePrompt)
    }

    override fun declaration(caps: HarnessCapabilities): JSONObject {
        val initTemplateEnum = """["vite-react-ts","vite-vanilla-ts","remotion","nextjs-app","fullstack-vite-express","fullstack-vite-sqlite","node-express-api","python-fastapi","static-html","ts-agent-harness","python-agent-harness","spec-only-harness"]"""
        val initDesc = "Scaffold proyek baru sekaligus dalam 1 langkah via CLI resmi di Daytona VM (npm/pip) atau template lokal yang disinkronkan ke Daytona VM. Mendukung SPA (`vite-react-ts`, `vite-vanilla-ts`, `static-html`), Agent Harness (`ts-agent-harness`, `python-agent-harness`, `spec-only-harness` lengkap dengan dry-run stub & `AGENT_HARNESS.md`), Video Motion Graphics Remotion 4 (`remotion`), SSR (`nextjs-app`), fullstack (`fullstack-vite-express`, `fullstack-vite-sqlite`), dan backend API (`node-express-api`, `python-fastapi`)."
        return toolDecl(
            "workspace_init_project",
            initDesc,
            """{"type":"OBJECT","properties":{"template":{"type":"STRING","enum":$initTemplateEnum,"description":"Pilih template sesuai arsitektur proyek."},"projectTitle":{"type":"STRING","description":"Judul proyek untuk <title>, SEO, dan metadata."},"lang":{"type":"STRING","description":"Opsional: kode bahasa BCP-47 untuk <html lang> (mis. 'id', 'en'); otomatis terdeteksi dari bahasa prompt jika dikosongkan."},"designArchetype":{"type":"STRING","enum":["neutral","editorial-serif","precision-saas","warm-organic","swiss-grid","fintech-dark","playful-consumer"],"description":"Opsional: arketipe desain starter (font Google Fonts pairing, palet Light/Dark Mode, radius, dan favicon) yang langsung cocok dengan karakter domain proyek."},"extraDependencies":{"type":"ARRAY","items":{"type":"STRING"},"description":"Opsional & adaptif: daftar paket npm/pip modern APA SAJA (TIDAK ADA whitelist/blacklist) yang memang tepat guna untuk proyek ini—jangan pasang paket yang tidak dibutuhkan bila CSS modern & custom component lebih bersih."},"installDeps":{"type":"BOOLEAN","description":"Default true: jalankan npm/pip install di Daytona VM saat init."},"overwrite":{"type":"BOOLEAN","description":"Default false: hanya isi file yang belum ada. Set true untuk reset bersih file proyek saat ganti stack/template (mempertahankan ADAM.md/.adam)."}},"required":["template"]}""",
        )
    }

    override fun isMutating(toolName: String, args: JSONObject): Boolean = true
    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String =
        args.optString("template", "vite-react-ts").ifBlank { "vite-react-ts" }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        val settings = ctx.settings
        val rawTemplate = args.optString("template", "vite-react-ts").ifBlank { "vite-react-ts" }
        val template = WorkspaceEngine.normalizeTemplateId(rawTemplate)
        val projectTitle = args.optString("projectTitle").ifBlank { ws.plan?.title }
        val designArchetype = args.optString("designArchetype", "neutral").ifBlank { "neutral" }
        val htmlLang = resolveHtmlLang(args.optString("lang", ""), ctx.latestUserPrompt)
        val depsArr = args.optJSONArray("extraDependencies")
        val extraDeps = if (depsArr != null) {
            (0 until depsArr.length()).mapNotNull { depsArr.optString(it).trim().takeIf { s -> s.isNotBlank() } }
        } else {
            emptyList()
        }
        val depPattern = Regex("^[a-zA-Z0-9@/._^~>=<!-]+$")
        val invalidDeps = extraDeps.filterNot { depPattern.matches(it) }
        if (invalidDeps.isNotEmpty()) {
            return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Format extraDependencies tidak valid: ${invalidDeps.joinToString(", ")}")
                    .put("summary", "extraDependencies tidak valid"),
            )
        }
        val installDeps = args.optBoolean("installDeps", true)
        val overwrite = args.optBoolean("overwrite", false)
        val alreadyInitialized = ws.files.keys.any { k ->
            k == "package.json" || k.endsWith("/package.json") ||
                k == "requirements.txt" || k.endsWith("/requirements.txt") ||
                k == "pyproject.toml" || k.endsWith("/pyproject.toml") ||
                k == "harness.schema.json" || k.endsWith("/harness.schema.json")
        }
        if (settings.daytonaApiKey.isBlank()) {
            val modeLabel = when (ctx.builderMode) {
                BuilderMode.HARNESS_BUILDER -> "Mode Harness Builder (Daytona VM)"
                BuilderMode.REANIMATE -> "Mode Reanimate (Remotion VM)"
                else -> "Mode Emergent E1 (Daytona Only)"
            }
            return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("template", template)
                    .put("error", "DAYTONA_API_KEY wajib diisi di Settings > Koneksi untuk menjalankan $modeLabel.")
                    .put("summary", "DAYTONA_API_KEY belum diisi"),
            )
        }

        val useLocalTemplateSync = template == "static-html" || HarnessStarterTemplates.isHarnessTemplate(template)
        if (!useLocalTemplateSync) {
            ctx.onStatus("Scaffolding $template ($designArchetype) via CLI & package manager di Daytona VM…")
            val cliOut = ctx.runtime.daytonaClient.initTemplateInSandbox(
                sandboxId = ws.daytonaSandboxId,
                projectId = ws.projectId.orEmpty(),
                template = template,
                projectTitle = projectTitle,
                port = ws.selectedPort,
                extraDependencies = extraDeps,
                installDeps = installDeps,
                overwrite = overwrite,
                designArchetype = designArchetype,
                htmlLang = htmlLang,
                apiKey = settings.daytonaApiKey,
                apiUrl = settings.daytonaApiUrl,
                onProgress = { stage -> ctx.onStatus("Scaffolding $template: $stage") },
            )
            if (cliOut.ok && cliOut.files.isNotEmpty()) {
                val baseFiles = if (overwrite) {
                    ws.files.filterKeys { k -> k.startsWith(".adam/") || k == "ADAM.md" || k == ".cursorrules" }
                } else {
                    ws.files
                }
                var nextWs = ws.copy(
                    daytonaSandboxId = cliOut.sandboxId,
                    vmBacked = true,
                    vmFileTree = cliOut.allPaths,
                    vmTotalFiles = cliOut.totalFiles,
                    files = baseFiles,
                    deletedPaths = if (overwrite) emptyList() else ws.deletedPaths,
                )
                val syncedPaths = mutableListOf<String>()
                cliOut.files.forEach { (p, content) ->
                    val clean = WorkspaceEngine.normalizeWorkspacePath(p)
                    if (clean.isNotBlank() && (overwrite || !nextWs.files.containsKey(clean))) {
                        nextWs = WorkspaceEngine.upsertWorkspaceFile(nextWs, clean, content)
                        syncedPaths.add(clean)
                    }
                }
                ctx.onWorkspaceUpdate(nextWs)
                ctx.checkpointStore?.saveCheckpoint("init-$template", nextWs, autoCreated = true)
                val resp = JSONObject()
                    .put("ok", true)
                    .put("mode", "daytona-cli")
                    .put("template", template)
                    .put("designArchetype", designArchetype)
                    .put("installDeps", installDeps)
                    .put("overwrite", overwrite)
                    .put("vmSynced", true)
                    .put("files", JSONArray(syncedPaths))
                    .put("totalVmFiles", cliOut.totalFiles)
                    .put("summary", cliOut.message ?: "Scaffolded $template (${syncedPaths.size} file)")
                if (!overwrite && alreadyInitialized) {
                    resp.put("alreadyInitialized", true)
                    resp.put("hint", "Workspace sudah berisi proyek; hanya file yang belum ada yang ditambahkan (gunakan overwrite=true untuk reset).")
                }
                return AgentToolResult(true, resp)
            }
            val errOutput = cliOut.output.orEmpty().ifBlank { cliOut.message.orEmpty() }
            val errMsg = cliOut.message ?: "Scaffolding CLI di Daytona gagal"
            val isPackageSpecFailure = extraDeps.isNotEmpty() && Regex(
                """(E404|ETARGET|ERESOLVE|404 Not Found|No matching distribution|Could not find a version)""",
                RegexOption.IGNORE_CASE,
            ).containsMatchIn(errOutput + "\n" + errMsg)
            val shortReason = errMsg.replace(Regex("""\s+"""), " ").trim().take(90)
            return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("mode", "daytona-cli")
                    .put("template", template)
                    .put(
                        "error",
                        if (isPackageSpecFailure) {
                            "Gagal memasang paket saat scaffolding: $errMsg"
                        } else {
                            "Scaffolding proyek di Daytona VM gagal: $errMsg"
                        },
                    )
                    .put("output", errOutput.takeLast(1800))
                    .put(
                        "summary",
                        if (isPackageSpecFailure) {
                            "Paket extraDependencies gagal dipasang: $shortReason"
                        } else {
                            "Scaffolding Daytona VM gagal: $shortReason"
                        },
                    ),
            )
        }

        val baseWs = if (overwrite) {
            ws.daytonaSandboxId?.takeIf { it.isNotBlank() }?.let { sbId ->
                ctx.runtime.daytonaClient.syncedFileHashes.remove(sbId)
            }
            ws.copy(
                files = ws.files.filterKeys { k -> k.startsWith(".adam/") || k == "ADAM.md" || k == ".cursorrules" },
                deletedPaths = emptyList(),
                vmBacked = false,
            )
        } else {
            ws
        }
        val (nextWs, addedPaths) = WorkspaceEngine.initProjectTemplate(
            ws = baseWs,
            template = template,
            projectTitle = projectTitle,
            port = ws.selectedPort,
            extraDependencies = extraDeps,
            overwrite = overwrite,
            designArchetype = designArchetype,
            htmlLang = htmlLang,
        )
        val (syncedInitWs, initSyncWarn) = syncWorkspaceWriteThroughToVm(
            runtime = ctx.runtime,
            ws = nextWs,
            settings = settings,
            onStatus = ctx.onStatus,
            forceFull = overwrite || !baseWs.vmBacked,
        )
        if (initSyncWarn != null || !syncedInitWs.vmBacked) {
            return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("mode", "daytona-vm-sync")
                    .put("template", template)
                    .put("error", "Gagal menyinkronkan template $template ke Daytona VM: ${initSyncWarn ?: "VM tidak aktif"}")
                    .put("summary", "Sinkronisasi $template ke Daytona VM gagal"),
            )
        }
        ctx.onWorkspaceUpdate(syncedInitWs)
        val supportsDepsInstall = template == "ts-agent-harness" || template == "python-agent-harness"
        var depsInstalled = false
        var installAttempted = false
        if (supportsDepsInstall && installDeps && extraDeps.isNotEmpty()) {
            installAttempted = true
            val installCmd = if (template == "ts-agent-harness") {
                "NODE_ENV=development npm install --include=dev --no-audit --no-fund --no-progress"
            } else {
                "PY_BIN=\"\$([ -x .venv/bin/python ] && echo .venv/bin/python || command -v python3 || command -v python)\"; " +
                    "if [ -z \"\$PY_BIN\" ]; then echo 'Python binary tidak ditemukan di VM'; exit 127; fi; " +
                    "\"\$PY_BIN\" -m pip install -r requirements.txt"
            }
            ctx.onStatus("Memasang ${extraDeps.size} dependensi untuk $template di Daytona VM…")
            val installRes = runCatching {
                ctx.runtime.daytonaClient.execCommandResilient(
                    sandboxId = syncedInitWs.daytonaSandboxId.orEmpty(),
                    command = installCmd,
                    cwd = "\$HOME/adam-app",
                    timeoutSec = 240,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
            }
            val execOut = installRes.getOrNull()
            if (installRes.isFailure || execOut == null || execOut.exitCode != 0) {
                val errOutput = execOut?.output ?: installRes.exceptionOrNull()?.message.orEmpty()
                val errMsg = if (execOut != null) {
                    "Instalasi extraDependencies gagal (exit ${execOut.exitCode})"
                } else {
                    "Gagal menjalankan instalasi extraDependencies: ${errOutput.take(180)}"
                }
                return AgentToolResult(
                    false,
                    JSONObject()
                        .put("ok", false)
                        .put("mode", "daytona-vm-sync")
                        .put("template", template)
                        .put("vmSynced", true)
                        .put("installDeps", false)
                        .put("installAttempted", true)
                        .put("addedDependencies", JSONArray(extraDeps))
                        .put("files", JSONArray(addedPaths))
                        .put("error", errMsg)
                        .put("output", errOutput.takeLast(1800))
                        .put("summary", errMsg),
                )
            }
            depsInstalled = true
        }
        ctx.checkpointStore?.saveCheckpoint("init-$template", syncedInitWs, autoCreated = true)
        val resp = JSONObject()
            .put("ok", true)
            .put("mode", "daytona-vm-sync")
            .put("template", template)
            .put("installDeps", depsInstalled)
            .put("installAttempted", installAttempted)
            .put("overwrite", overwrite)
            .put("vmSynced", true)
            .put("files", JSONArray(addedPaths))
            .put("summary", "Init $template di Daytona VM (${addedPaths.size} file)")
        if (supportsDepsInstall && extraDeps.isNotEmpty()) {
            resp.put("addedDependencies", JSONArray(extraDeps))
            if (!depsInstalled) {
                resp.put("hint", "extraDependencies ditambahkan ke manifest tetapi belum di-install (installDeps=false).")
            }
        } else if (!supportsDepsInstall && extraDeps.isNotEmpty()) {
            resp.put("ignoredDependencies", JSONArray(extraDeps))
            resp.put("hint", "Template '$template' tidak memiliki package manager runtime; extraDependencies diabaikan.")
        }
        if (!overwrite && alreadyInitialized) {
            resp.put("alreadyInitialized", true)
        }
        return AgentToolResult(true, resp)
    }
}

private fun reanimateLockedShellError(
    ws: VirtualWorkspace,
    ctx: HarnessToolContext,
    paths: List<String>,
): AgentToolResult? {
    if (ctx.builderMode != BuilderMode.REANIMATE || ctx.allowReanimateShellOverride) return null
    val hasRemotionShell = hasRemotionProjectManifest(ws.files, ws.vmFileTree)
    if (!hasRemotionShell) return null
    val knownPathsLower = buildSet {
        ws.files.keys.forEach { add(it.trim().replace('\\', '/').trimStart('/').lowercase()) }
        ws.vmFileTree.forEach { add(it.trim().replace('\\', '/').trimStart('/').lowercase()) }
    }
    val blocked = paths.filter { path ->
        val norm = path.trim().replace('\\', '/').trimStart('/').lowercase()
        isLockedReanimateShellPath(norm) && norm in knownPathsLower
    }
    if (blocked.isEmpty()) return null
    val msg = "File template Remotion Studio terkunci di Mode Reanimate: ${blocked.joinToString(", ")}. " +
        "Fokuskan perubahan ke 'src/remotion/*' (types.ts, MainVideo.tsx, scenes/*, captions.ts) atau minta user izin eksplisit untuk memodifikasi UI web player."
    return AgentToolResult(
        false,
        JSONObject()
            .put("ok", false)
            .put("lockedShellBlocked", true)
            .put("blockedPaths", JSONArray(blocked))
            .put("error", msg)
            .put("summary", "Shell Reanimate terkunci: ${blocked.first()}"),
    )
}

internal object WorkspaceWriteFilesTool : HarnessTool {
    override val name: String = "workspace_write_files"
    override val aliases: Set<String> = setOf("workspace_write_file", "workspace_delete_file")

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "workspace_write_files",
        "Buat, timpa lengkap (tanpa placeholder), atau hapus (`delete=true`) hingga 16 file sekaligus dalam 1 putaran dan langsung tersinkron ke Daytona VM.",
        """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"content":{"type":"STRING","description":"Isi file lengkap; abaikan jika delete=true."},"delete":{"type":"BOOLEAN","description":"Set true untuk menghapus file ini dari workspace & Daytona VM."}},"required":["path"]}}},"required":["files"]}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean = true
    override fun isDeferrableVmSync(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String = when (toolName) {
        "workspace_write_file", "workspace_delete_file" ->
            WorkspaceEngine.normalizeWorkspacePath(args.optString("path")).ifBlank { toolName }
        else -> {
            val arr = args.optJSONArray("files")
            if (arr != null && arr.length() > 0) {
                if (arr.length() == 1) {
                    val item = arr.optJSONObject(0)
                    val p = WorkspaceEngine.normalizeWorkspacePath(item?.optString("path").orEmpty()).ifBlank { toolName }
                    if (item?.optBoolean("delete", false) == true) "del $p" else p
                } else {
                    "${arr.length()} file (batch)"
                }
            } else {
                WorkspaceEngine.normalizeWorkspacePath(args.optString("path")).ifBlank { "0 file (batch)" }
            }
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return when (toolName) {
            "workspace_write_file" -> executeSingleWrite(args, ws, ctx)
            "workspace_delete_file" -> executeSingleDelete(args, ws, ctx)
            else -> executeBatchWrite(args, ws, ctx)
        }
    }

    private suspend fun executeSingleWrite(
        args: JSONObject,
        ws: VirtualWorkspace,
        ctx: HarnessToolContext,
    ): AgentToolResult {
        val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
        val content = args.optString("content")
        if (p.isBlank()) {
            return AgentToolResult(false, JSONObject().put("error", "Path file wajib diisi dan tidak boleh memakai segmen `..` atau `.git`."))
        }
        reanimateLockedShellError(ws, ctx, listOf(p))?.let { return it }
        val isManualConfigBeforeInit = !ws.files.containsKey("package.json") && !ws.files.containsKey("requirements.txt") &&
            p in setOf("package.json", "vite.config.ts", "vite.config.js", "tsconfig.json", "tailwind.config.js", "postcss.config.js")
        val rawNextWs = WorkspaceEngine.upsertWorkspaceFile(ws, p, content)
        val (nextWs, vmSyncWarn) = WorkspaceMutationResultHelper.syncAndCommit(
            runtime = ctx.runtime,
            rawNextWs = rawNextWs,
            settings = ctx.settings,
            deferVmSync = ctx.deferVmSync,
            onStatus = ctx.onStatus,
            onWorkspaceUpdate = ctx.onWorkspaceUpdate,
        )
        val inlineIssues = WorkspaceToolHelpers.checkSingleFileInlineSanity(p, content)
        val resp = JSONObject()
            .put("ok", true)
            .put("path", p)
            .put("bytes", content.length)
            .put("vmSynced", if (ctx.deferVmSync) false else nextWs.vmBacked)
            .put("syntaxCheckOk", inlineIssues.isEmpty())
            .put("summary", if (inlineIssues.isEmpty()) "Write $p" else "Write $p (${inlineIssues.size} catatan sintaks/keamanan)")
        WorkspaceMutationResultHelper.attachImpactMetadata(
            resp = resp,
            ws = nextWs,
            writtenPaths = listOf(p),
            inlineWarnings = inlineIssues,
            deferVmSync = ctx.deferVmSync,
            vmSyncWarn = vmSyncWarn,
        )
        if (isManualConfigBeforeInit) {
            resp.put("scaffoldHint", "Untuk proyek baru, gunakan `workspace_init_project` sekali di awal agar seluruh konfigurasi & dependensi tersinkron otomatis.")
        }
        return AgentToolResult(true, resp)
    }

    private suspend fun executeSingleDelete(
        args: JSONObject,
        ws: VirtualWorkspace,
        ctx: HarnessToolContext,
    ): AgentToolResult {
        val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
        reanimateLockedShellError(ws, ctx, listOf(p))?.let { return it }
        val impactedBeforeDelete = WorkspaceToolHelpers.findFileDependents(ws.files, listOf(p))[p].orEmpty()
        val rawNextWs = WorkspaceEngine.removeWorkspaceFile(ws, p)
        val (nextWs, vmSyncWarn) = WorkspaceMutationResultHelper.syncAndCommit(
            runtime = ctx.runtime,
            rawNextWs = rawNextWs,
            settings = ctx.settings,
            deferVmSync = ctx.deferVmSync,
            onStatus = ctx.onStatus,
            onWorkspaceUpdate = ctx.onWorkspaceUpdate,
        )
        val resp = JSONObject()
            .put("ok", true)
            .put("path", p)
            .put("vmSynced", if (ctx.deferVmSync) false else nextWs.vmBacked)
            .put("summary", "Deleted $p")
        if (ctx.deferVmSync) resp.put("vmSyncDeferred", true)
        if (vmSyncWarn != null) resp.put("vmSyncWarning", vmSyncWarn)
        if (impactedBeforeDelete.isNotEmpty()) resp.put("impactedFiles", JSONArray(impactedBeforeDelete))
        return AgentToolResult(true, resp)
    }

    private suspend fun executeBatchWrite(
        args: JSONObject,
        ws: VirtualWorkspace,
        ctx: HarnessToolContext,
    ): AgentToolResult {
        val arr = args.optJSONArray("files")?.takeIf { it.length() > 0 } ?: JSONArray().apply {
            if (args.optString("path").isNotBlank()) put(args)
        }
        if (arr.length() == 0) {
            return AgentToolResult(false, JSONObject().put("error", "Parameter 'files' tidak boleh kosong."))
        }
        val wasUninitialized = !ws.files.containsKey("package.json") && !ws.files.containsKey("requirements.txt")
        var rawNextWs = ws
        val writtenPaths = mutableListOf<String>()
        val deletedPathsList = mutableListOf<String>()
        val touchedPaths = mutableListOf<String>()
        val skippedPaths = mutableListOf<String>()
        val inlineWarnings = mutableListOf<String>()
        val impactedBeforeDelete = linkedSetOf<String>()
        val detailsArr = JSONArray()
        val maxWriteBatch = 16
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val p = WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
            if (p.isBlank()) continue
            if (touchedPaths.size >= maxWriteBatch) {
                skippedPaths.add(p)
                continue
            }
            val isDelete = item.optBoolean("delete", false)
            if (isDelete) {
                impactedBeforeDelete.addAll(WorkspaceToolHelpers.findFileDependents(rawNextWs.files, listOf(p))[p].orEmpty())
                rawNextWs = WorkspaceEngine.removeWorkspaceFile(rawNextWs, p)
                deletedPathsList.add(p)
                touchedPaths.add(p)
                detailsArr.put(JSONObject().put("path", p).put("deleted", true))
            } else {
                if (!item.has("content") || item.isNull("content")) {
                    return AgentToolResult(
                        false,
                        JSONObject()
                            .put("ok", false)
                            .put("error", "Parameter 'content' wajib diisi untuk menulis '$p' (atau setel delete=true jika ingin menghapus). Tidak ada file yang diubah.")
                            .put("summary", "content kosong/hilang pada $p"),
                    )
                }
                val content = item.optString("content")
                rawNextWs = WorkspaceEngine.upsertWorkspaceFile(rawNextWs, p, content)
                writtenPaths.add(p)
                touchedPaths.add(p)
                inlineWarnings.addAll(WorkspaceToolHelpers.checkSingleFileInlineSanity(p, content))
                detailsArr.put(
                    JSONObject()
                        .put("path", p)
                        .put("bytes", content.length)
                        .put("lines", content.count { it == '\n' } + 1),
                )
            }
        }
        if (touchedPaths.isEmpty()) {
            return AgentToolResult(false, JSONObject().put("error", "Tidak ada path file yang valid di 'files'."))
        }
        reanimateLockedShellError(ws, ctx, touchedPaths)?.let { return it }
        val (nextWs, vmSyncWarn) = WorkspaceMutationResultHelper.syncAndCommit(
            runtime = ctx.runtime,
            rawNextWs = rawNextWs,
            settings = ctx.settings,
            deferVmSync = ctx.deferVmSync,
            onStatus = ctx.onStatus,
            onWorkspaceUpdate = ctx.onWorkspaceUpdate,
        )
        val batchDesc = when {
            writtenPaths.isNotEmpty() && deletedPathsList.isNotEmpty() ->
                "Batch write ${writtenPaths.size} + delete ${deletedPathsList.size} file"
            deletedPathsList.isNotEmpty() ->
                "Deleted ${deletedPathsList.size} file (${deletedPathsList.joinToString(", ").take(70)})"
            else ->
                "Batch write ${writtenPaths.size} file (${writtenPaths.joinToString(", ").take(70)})"
        }
        val resp = JSONObject()
            .put("ok", true)
            .put("written", detailsArr)
            .put("count", touchedPaths.size)
            .put("vmSynced", if (ctx.deferVmSync) false else nextWs.vmBacked)
            .put("syntaxCheckOk", inlineWarnings.isEmpty())
            .put(
                "summary",
                if (skippedPaths.isEmpty()) batchDesc else "$batchDesc (${skippedPaths.size} dilewati >$maxWriteBatch)",
            )
        if (deletedPathsList.isNotEmpty()) resp.put("deletedPaths", JSONArray(deletedPathsList))
        WorkspaceMutationResultHelper.attachImpactMetadata(
            resp = resp,
            ws = nextWs,
            writtenPaths = writtenPaths,
            precomputedImpacted = impactedBeforeDelete,
            inlineWarnings = inlineWarnings,
            deferVmSync = ctx.deferVmSync,
            vmSyncWarn = vmSyncWarn,
        )
        if (wasUninitialized && writtenPaths.any { it in setOf("package.json", "vite.config.ts", "vite.config.js", "tsconfig.json", "tailwind.config.js", "postcss.config.js") }) {
            resp.put("scaffoldHint", "Untuk proyek baru, gunakan `workspace_init_project` sekali di awal agar seluruh konfigurasi & dependensi tersinkron otomatis.")
        }
        if (skippedPaths.isNotEmpty()) {
            resp.put("truncated", true)
            resp.put("skippedPaths", JSONArray(skippedPaths))
            resp.put("warning", "Hanya $maxWriteBatch file pertama yang diproses. WAJIB panggil `workspace_write_files` lagi untuk file tersisa: ${skippedPaths.joinToString(", ")}")
        }
        return AgentToolResult(true, resp)
    }
}

internal object WorkspacePatchFilesTool : HarnessTool {
    override val name: String = "workspace_patch_files"
    override val aliases: Set<String> = setOf("workspace_patch_file")

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "workspace_patch_files",
        "Terapkan edit bedah (hunk `search`/`replace` atau `startLine`/`endLine` atau `patches[]`) ke 1 hingga 16 file secara atomik (fallback baca otomatis dari Daytona VM bila belum tersinkron ke IDE).",
        """{"type":"OBJECT","properties":{"files":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"path":{"type":"STRING"},"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"},"patches":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"startLine":{"type":"INTEGER"},"endLine":{"type":"INTEGER"},"search":{"type":"STRING"},"replace":{"type":"STRING"}},"required":["replace"]}}},"required":["path"]}}},"required":["files"]}""",
    )

    override fun isMutating(toolName: String, args: JSONObject): Boolean = true
    override fun isDeferrableVmSync(toolName: String, args: JSONObject): Boolean = true

    override fun summarizeArgs(toolName: String, args: JSONObject): String = when (toolName) {
        "workspace_patch_file" -> WorkspaceEngine.normalizeWorkspacePath(args.optString("path")).ifBlank { toolName }
        else -> {
            val arr = args.optJSONArray("files")
            if (arr != null && arr.length() > 0) {
                if (arr.length() == 1) {
                    WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(0)?.optString("path").orEmpty()).ifBlank { toolName }
                } else {
                    "${arr.length()} file (batch patch)"
                }
            } else {
                WorkspaceEngine.normalizeWorkspacePath(args.optString("path")).ifBlank { "0 file (batch patch)" }
            }
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return if (toolName == "workspace_patch_file") {
            executeSinglePatch(args, ws, ctx)
        } else {
            executeBatchPatch(args, ws, ctx)
        }
    }

    private suspend fun resolveFileContent(
        ws: VirtualWorkspace,
        path: String,
        ctx: HarnessToolContext,
        stagedFallback: String? = null,
    ): String? {
        var existing = stagedFallback ?: ws.files[path]?.content
        if (existing == null && ctx.settings.daytonaApiKey.isNotBlank() && !ws.daytonaSandboxId.isNullOrBlank()) {
            existing = ctx.runtime.daytonaClient.readFile(
                sandboxId = ws.daytonaSandboxId,
                filePath = path,
                startLine = 1,
                endLine = null,
                apiKey = ctx.settings.daytonaApiKey,
                apiUrl = ctx.settings.daytonaApiUrl,
            ).getOrNull()?.first
        }
        return existing
    }

    private suspend fun executeSinglePatch(
        args: JSONObject,
        ws: VirtualWorkspace,
        ctx: HarnessToolContext,
    ): AgentToolResult {
        val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
        reanimateLockedShellError(ws, ctx, listOf(p))?.let { return it }
        val existing = resolveFileContent(ws, p, ctx)
            ?: return AgentToolResult(false, JSONObject().put("error", "File $p tidak ditemukan di workspace maupun Daytona VM."))
        val patchesArr = args.optJSONArray("patches")
        val res = if (patchesArr != null && patchesArr.length() > 0) {
            val hunks = (0 until patchesArr.length()).mapNotNull { idx ->
                val h = patchesArr.optJSONObject(idx) ?: return@mapNotNull null
                WorkspaceToolHelpers.PatchHunk(
                    startLine = if (h.has("startLine") && !h.isNull("startLine")) h.optInt("startLine") else null,
                    endLine = if (h.has("endLine") && !h.isNull("endLine")) h.optInt("endLine") else null,
                    search = if (h.has("search") && !h.isNull("search")) h.optString("search") else null,
                    replace = h.optString("replace"),
                )
            }
            WorkspaceToolHelpers.applyMultiPatch(existing, hunks)
        } else {
            WorkspaceToolHelpers.applyPatch(
                original = existing,
                startLine = if (args.has("startLine") && !args.isNull("startLine")) args.optInt("startLine") else null,
                endLine = if (args.has("endLine") && !args.isNull("endLine")) args.optInt("endLine") else null,
                search = if (args.has("search") && !args.isNull("search")) args.optString("search") else null,
                replace = args.optString("replace"),
            )
        }
        return res.fold(
            onSuccess = { nextContent ->
                val rawNextWs = WorkspaceEngine.upsertWorkspaceFile(ws, p, nextContent)
                val (nextWs, vmSyncWarn) = WorkspaceMutationResultHelper.syncAndCommit(
                    runtime = ctx.runtime,
                    rawNextWs = rawNextWs,
                    settings = ctx.settings,
                    deferVmSync = ctx.deferVmSync,
                    onStatus = ctx.onStatus,
                    onWorkspaceUpdate = ctx.onWorkspaceUpdate,
                )
                val inlineIssues = WorkspaceToolHelpers.checkSingleFileInlineSanity(p, nextContent)
                val hunkLabel = if (patchesArr != null && patchesArr.length() > 1) " (${patchesArr.length()} hunks)" else ""
                val resp = JSONObject()
                    .put("ok", true)
                    .put("path", p)
                    .put("vmSynced", if (ctx.deferVmSync) false else nextWs.vmBacked)
                    .put("syntaxCheckOk", inlineIssues.isEmpty())
                    .put("summary", if (inlineIssues.isEmpty()) "Patched $p$hunkLabel" else "Patched $p$hunkLabel (${inlineIssues.size} catatan sintaks)")
                WorkspaceMutationResultHelper.attachImpactMetadata(
                    resp = resp,
                    ws = nextWs,
                    writtenPaths = listOf(p),
                    inlineWarnings = inlineIssues,
                    deferVmSync = ctx.deferVmSync,
                    vmSyncWarn = vmSyncWarn,
                )
                AgentToolResult(true, resp)
            },
            onFailure = { err ->
                AgentToolResult(false, JSONObject().put("error", err.message ?: "Patch gagal"))
            },
        )
    }

    private suspend fun executeBatchPatch(
        args: JSONObject,
        ws: VirtualWorkspace,
        ctx: HarnessToolContext,
    ): AgentToolResult {
        val arr = args.optJSONArray("files")?.takeIf { it.length() > 0 } ?: JSONArray().apply {
            if (args.optString("path").isNotBlank()) put(args)
        }
        if (arr.length() == 0) {
            return AgentToolResult(false, JSONObject().put("error", "Parameter 'files' tidak boleh kosong."))
        }
        val maxPatchBatch = 16
        val stagedEntries = mutableListOf<Pair<String, String>>()
        val skippedPaths = mutableListOf<String>()
        val patchFailures = mutableListOf<String>()
        val inlineWarnings = mutableListOf<String>()
        val detailsArr = JSONArray()

        val requestedPatchPaths = (0 until arr.length()).mapNotNull { i ->
            WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty()).takeIf { it.isNotBlank() }
        }
        reanimateLockedShellError(ws, ctx, requestedPatchPaths)?.let { return it }

        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val p = WorkspaceEngine.normalizeWorkspacePath(item.optString("path"))
            if (p.isBlank()) continue
            if (stagedEntries.size >= maxPatchBatch) {
                skippedPaths.add(p)
                continue
            }
            val existing = resolveFileContent(ws, p, ctx, stagedEntries.lastOrNull { it.first == p }?.second)
            if (existing == null) {
                patchFailures.add("$p: file tidak ditemukan di workspace maupun Daytona VM")
                continue
            }
            val patchesArr = item.optJSONArray("patches")
            val res = if (patchesArr != null && patchesArr.length() > 0) {
                val hunks = (0 until patchesArr.length()).mapNotNull { idx ->
                    val h = patchesArr.optJSONObject(idx) ?: return@mapNotNull null
                    WorkspaceToolHelpers.PatchHunk(
                        startLine = if (h.has("startLine") && !h.isNull("startLine")) h.optInt("startLine") else null,
                        endLine = if (h.has("endLine") && !h.isNull("endLine")) h.optInt("endLine") else null,
                        search = if (h.has("search") && !h.isNull("search")) h.optString("search") else null,
                        replace = h.optString("replace"),
                    )
                }
                WorkspaceToolHelpers.applyMultiPatch(existing, hunks)
            } else {
                WorkspaceToolHelpers.applyPatch(
                    original = existing,
                    startLine = if (item.has("startLine") && !item.isNull("startLine")) item.optInt("startLine") else null,
                    endLine = if (item.has("endLine") && !item.isNull("endLine")) item.optInt("endLine") else null,
                    search = if (item.has("search") && !item.isNull("search")) item.optString("search") else null,
                    replace = item.optString("replace"),
                )
            }
            res.fold(
                onSuccess = { nextContent ->
                    stagedEntries.add(p to nextContent)
                    inlineWarnings.addAll(WorkspaceToolHelpers.checkSingleFileInlineSanity(p, nextContent))
                    detailsArr.put(
                        JSONObject()
                            .put("path", p)
                            .put("lines", nextContent.count { it == '\n' } + 1)
                            .put("hunks", maxOf(1, patchesArr?.length() ?: 1)),
                    )
                },
                onFailure = { err ->
                    patchFailures.add("$p -> ${err.message ?: "Patch gagal"}")
                },
            )
        }

        if (patchFailures.isNotEmpty()) {
            return AgentToolResult(
                false,
                JSONObject()
                    .put("ok", false)
                    .put("error", "Batch patch dibatalkan (atomik — 0 file berubah) karena ${patchFailures.size} file gagal:\n${patchFailures.joinToString("\n")}")
                    .put("failedFiles", JSONArray(patchFailures))
                    .put("summary", "Batch patch gagal pada ${patchFailures.size} file"),
            )
        }
        if (stagedEntries.isEmpty()) {
            return AgentToolResult(false, JSONObject().put("error", "Tidak ada patch valid untuk diterapkan."))
        }

        val rawNextWs = WorkspaceEngine.mergeWorkspaceFiles(ws, stagedEntries)
        val (nextWs, vmSyncWarn) = WorkspaceMutationResultHelper.syncAndCommit(
            runtime = ctx.runtime,
            rawNextWs = rawNextWs,
            settings = ctx.settings,
            deferVmSync = ctx.deferVmSync,
            onStatus = ctx.onStatus,
            onWorkspaceUpdate = ctx.onWorkspaceUpdate,
        )
        val patchedPaths = stagedEntries.map { it.first }.distinct()
        val resp = JSONObject()
            .put("ok", true)
            .put("patched", detailsArr)
            .put("count", patchedPaths.size)
            .put("vmSynced", if (ctx.deferVmSync) false else nextWs.vmBacked)
            .put("syntaxCheckOk", inlineWarnings.isEmpty())
            .put(
                "summary",
                if (skippedPaths.isEmpty()) {
                    "Batch patch ${patchedPaths.size} file (${patchedPaths.joinToString(", ").take(70)})"
                } else {
                    "Batch patch ${patchedPaths.size} file (${skippedPaths.size} dilewati >$maxPatchBatch)"
                },
            )
        WorkspaceMutationResultHelper.attachImpactMetadata(
            resp = resp,
            ws = nextWs,
            writtenPaths = patchedPaths,
            inlineWarnings = inlineWarnings,
            deferVmSync = ctx.deferVmSync,
            vmSyncWarn = vmSyncWarn,
        )
        if (skippedPaths.isNotEmpty()) {
            resp.put("truncated", true)
            resp.put("skippedPaths", JSONArray(skippedPaths))
            resp.put("warning", "Maksimal $maxPatchBatch file per pemanggilan `workspace_patch_files`. Panggil lagi untuk: ${skippedPaths.joinToString(", ")}")
        }
        return AgentToolResult(true, resp)
    }
}
