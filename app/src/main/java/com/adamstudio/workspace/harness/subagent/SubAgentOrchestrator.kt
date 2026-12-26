package com.adamstudio.workspace.harness.subagent

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.data.remote.GeminiStreamCallbacks
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.FunctionCallItem
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessRuntime
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.HarnessToolRegistry
import com.adamstudio.workspace.harness.core.buildCodeIntelDeclarations
import com.adamstudio.workspace.harness.core.buildDaytonaDeclarations
import com.adamstudio.workspace.harness.core.buildGitHubDeclarations
import com.adamstudio.workspace.harness.core.buildWebResearchDeclarations
import com.adamstudio.workspace.harness.core.buildWorkspaceDeclarations
import com.adamstudio.workspace.harness.core.summarizeToolArgs
import com.adamstudio.workspace.harness.core.toolDecl
import com.adamstudio.workspace.harness.guards.AgentDoomLoopTracker
import com.adamstudio.workspace.harness.guards.DoomLoopAction
import com.adamstudio.workspace.harness.guards.DoomLoopDecision
import com.adamstudio.workspace.harness.guards.GeminiContextCompactor
import com.adamstudio.workspace.harness.prompt.AgentSkillDomain
import com.adamstudio.workspace.harness.prompt.AgentSkillRouter
import com.adamstudio.workspace.harness.transport.GeminiSseClientStreamSingleRound
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

internal object GeminiSubAgentRunner {

    val VALID_ROLES = setOf(
        "code_explorer",
        "security_auditor",
        "architect_planner",
        "qa_reviewer",
        "worker_implementer",
    )

    val SUBAGENT_ALLOWED_TOOLS = setOf(
        "code_locate",
        "code_outline",
        "code_read_lines",
        "code_read_symbol",
        "code_trace_feature",
        "workspace_list_files",
        "workspace_search",
        "workspace_read_file",
        "workspace_read_files",
        "workspace_file_outline",
        "project_memory",
        "project_memory_read",
        "workspace_verify_project",
        "workspace_self_review",
        "github_list_files",
        "github_read_file",
        "github_search_code",
        "sandbox_read_logs",
        "web_research",
        "web_search_docs",
        "web_fetch_url",
    )

    val QA_VERIFY_TOOLS = setOf("workspace_verify_project", "sandbox_check_project")
    val WORKER_WRITE_TOOLS = setOf(
        "workspace_write_file",
        "workspace_write_files",
        "workspace_patch_file",
        "workspace_patch_files",
        "workspace_delete_file",
        "generate_web_asset",
        "workspace_verify_project",
    )

    val PARALLEL_WORKER_BLOCKED_VM_TOOLS = setOf(
        "sandbox_check_project",
        "sandbox_run_command",
        "sandbox_install_packages",
    )

    fun allowedToolsForRole(
        role: String,
        daytonaActive: Boolean = false,
        isParallelWorker: Boolean = false,
    ): Set<String> = when (role.trim().lowercase()) {
        "qa_reviewer", "architect_planner" ->
            SUBAGENT_ALLOWED_TOOLS + if (daytonaActive) setOf("sandbox_check_project") else emptySet()
        "worker_implementer" ->
            SUBAGENT_ALLOWED_TOOLS + WORKER_WRITE_TOOLS + if (daytonaActive && !isParallelWorker) {
                PARALLEL_WORKER_BLOCKED_VM_TOOLS
            } else {
                emptySet()
            }
        else -> SUBAGENT_ALLOWED_TOOLS
    }

    fun buildSubAgentAllowedDeclarations(
        hasGitHubTools: Boolean,
        hasDaytonaLogs: Boolean,
    ): JSONArray = buildSubAgentAllowedDeclarationsForRole(
        role = "code_explorer",
        hasGitHubTools = hasGitHubTools,
        hasDaytonaLogs = hasDaytonaLogs,
        daytonaActive = hasDaytonaLogs,
    )

    fun buildSubAgentAllowedDeclarationsForRole(
        role: String,
        hasGitHubTools: Boolean,
        hasDaytonaLogs: Boolean,
        daytonaActive: Boolean = hasDaytonaLogs,
        isParallelWorker: Boolean = false,
    ): JSONArray {
        val allowedSet = allowedToolsForRole(role, daytonaActive, isParallelWorker)
        val exposeGitHub = hasGitHubTools && !daytonaActive
        val allowedDecls = buildList {
            addAll(buildCodeIntelDeclarations())
            addAll(buildWorkspaceDeclarations())
            addAll(buildWebResearchDeclarations())
            if (exposeGitHub) addAll(buildGitHubDeclarations())
            if (hasDaytonaLogs || daytonaActive) addAll(buildDaytonaDeclarations())
        }.filter { decl ->
            decl.optString("name") in allowedSet
        }
        return JSONArray().apply {
            allowedDecls.forEach { put(it) }
        }
    }

    fun collectWriteTargetPaths(toolName: String, args: JSONObject): List<String> = when (toolName) {
        "workspace_write_file", "workspace_patch_file", "workspace_delete_file" -> {
            val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
            if (p.isNotBlank()) listOf(p) else emptyList()
        }
        "workspace_write_files", "workspace_patch_files" -> {
            val arr = args.optJSONArray("files")
            val fromArr = if (arr != null) {
                buildList {
                    for (i in 0 until arr.length()) {
                        val p = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
                        if (p.isNotBlank()) add(p)
                    }
                }
            } else {
                emptyList()
            }
            if (fromArr.isNotEmpty()) {
                fromArr
            } else {
                val p = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
                if (p.isNotBlank()) listOf(p) else emptyList()
            }
        }
        else -> emptyList()
    }

    fun isPathWithinScope(rawPath: String, cleanScope: List<String>): Boolean {
        if (cleanScope.isEmpty()) return false
        val norm = WorkspaceEngine.normalizeWorkspacePath(rawPath)
        if (norm.isBlank() || norm.split('/').contains("..")) return false
        return cleanScope.any { scope ->
            val sc = scope.trimEnd('/')
            sc.isNotBlank() && (norm == sc || norm.startsWith("$sc/"))
        }
    }

    fun buildRoleSystemPrompt(
        role: String,
        cleanScope: List<String> = emptyList(),
        isParallelWorker: Boolean = false,
        builderMode: BuilderMode = BuilderMode.EMERGENT,
    ): String {
        val isWorker = role == "worker_implementer"
        val isQaOrArch = role == "qa_reviewer" || role == "architect_planner"
        val isReanimate = builderMode == BuilderMode.REANIMATE
        val isHarnessBuilder = builderMode == BuilderMode.HARNESS_BUILDER
        val roleDirective = when (role) {
            "code_explorer" ->
                "Kamu adalah Sub-Agent Specialist: CODE EXPLORER. Fokus memetakan arsitektur, entry point, definisi simbol (file:baris), serta alur data antar modul secara cepat dan presisi."
            "security_auditor" ->
                "Kamu adalah Sub-Agent Specialist: SECURITY AUDITOR. Audit ketat terhadap secret hardcoded, SSRF/URL injection, XSS/HTML injection, path traversal, autentikasi/otorisasi terlewati, dan validasi input."
            "architect_planner" ->
                "Kamu adalah Sub-Agent Specialist: ARCHITECT PLANNER. Evaluasi struktur modul, kontrak tipe/API, ketergantungan antar file, dan rancang daftar langkah refactoring/implementasi yang bersih."
            "worker_implementer" ->
                if (isParallelWorker) {
                    "Kamu adalah Sub-Agent Specialist: WORKER IMPLEMENTER (MODE PARALEL). Implementasikan perubahan kode secara tuntas dan bersih HANYA di dalam `scopePaths` yang diberikan (${cleanScope.joinToString(", ")}), lalu verifikasi statis dengan `workspace_verify_project(checkType=\"static\")`. Biarkan agent utama menjalankan build VM/perintah/instalasi paket setelah semua worker digabung."
                } else {
                    "Kamu adalah Sub-Agent Specialist: WORKER IMPLEMENTER. Implementasikan perubahan kode secara tuntas dan bersih HANYA di dalam `scopePaths` yang diberikan (${cleanScope.joinToString(", ")}), lalu verifikasi dengan `workspace_verify_project`."
                }
            else ->
                when {
                    isReanimate ->
                        "Kamu adalah Sub-Agent Specialist: SENIOR EDITOR & QA REVIEWER (REANIMATE/REMOTION). Audit dua lapis: (1) Teknis — celah edge-case, konsistensi kontrak `src/remotion/types.ts` (`workspace_verify_project` dengan `checkType=\"static\"` maupun `\"all\"`), modul orphan, keamanan render CPU tanpa blur, dan kesiapan render MP4/audio; (2) Mata Editor & Sinematografer — Rule of Six (*Emotion* & *Eye-trace*), motivasi setiap cut/efek/SFX, *headroom*/*lead room*, *negative space* (anti-clutter), serta kesesuaian mood warna/musik/ritme."
                    isHarnessBuilder ->
                        "Kamu adalah Sub-Agent Specialist: PRINCIPAL QA REVIEWER (HARNESS BUILDER). Audit hasil `harnessAudit` (`workspace_verify_project(checkType=\"static\")`), kebersihan struktur repo (`README.md`, `.gitignore`, `.env.example`, modularitas file), isolasi state per-registry/run (tanpa mutable global state bocor), batas iterasi (`maxRounds`), `DoomLoopGuard`, validasi skema (`required`/`type`/`enum`), pemisahan `readOnly`/`mutating` & `autonomyProfile`, observabilitas `durationMs`, kejujuran error (tanpa empty catch/silent fallback), paritas `AGENT_HARNESS.md`, serta cakupan 5 skenario dry-run/test."
                    else ->
                        "Kamu adalah Sub-Agent Specialist: QA REVIEWER. Periksa celah edge-case, konsistensi kontrak (`workspace_verify_project` dengan `checkType=\"static\"` maupun `\"all\"`), modul orphan, error/loading state UI, serta usulkan langkah uji E2E yang konkret."
                }
        }
        val boundaryLines = if (isWorker) {
            buildList {
                add("- Kamu hanya diizinkan menulis/mem-patch file di dalam `scopePaths`: ${cleanScope.joinToString(", ")}.")
                add("- Dilarang memanggil `delegate_subagent` atau mengarang isi kode/baris yang belum dibaca.")
                if (isParallelWorker) {
                    add("- Kamu berjalan paralel bersama worker lain pada VM yang sama: tool VM bersama (`sandbox_run_command`, `sandbox_install_packages`, `sandbox_check_project`, dan `workspace_verify_project` non-static) dinonaktifkan agar tidak saling menimpa file. Cukup edit file di `scopePaths` dan jalankan `workspace_verify_project(checkType=\"static\")` bila perlu.")
                }
                when {
                    isReanimate -> {
                        add("- Khusus mode Reanimate/Remotion: fokus pada komposisi/scene di `src/remotion/*`. **DILARANG** merombak `src/App.tsx`, `src/components/ClipSelectorPanel.tsx`, `src/index.css`, `src/main.tsx`, `vite.config.ts`, atau `index.html` (kecuali user meminta modifikasi web player). Pertahankan kontrak ekspor `src/remotion/types.ts`, ikuti gaya default solid-first (tanpa gradasi berwarna kecuali diminta user, maks. 2 warna sekeluarga bila diminta), animasikan hanya `transform` & `opacity` tanpa `backdropFilter`/CSS `filter: blur`/`<feGaussianBlur>`/`mixBlendMode`, ikuti `layoutMode` (`'standard'` vs `'social'`) via `src/remotion/layout.ts` dan `genreProfile` via `src/remotion/director.ts`, terapkan *Cut with Motivation* & *Power of Stillness* (beri ruang bernapas pada `cinematic`/`storytelling`, jaga *eye-trace* & *headroom*), dan pastikan referensi `staticFile(...)` audio valid.")
                    }
                    isHarnessBuilder -> {
                        add("- Khusus mode Harness Builder (Principal Agent Systems Standard): patuhi struktur modular `contracts`/`guards`/`tools`/`transport`/`loop`, isolasi state per-registry/context (hindari global mutable state bocor antar-run), batasi iterasi (`maxRounds`), pisahkan `readOnly`/`mutating` & hormati `autonomyProfile`, catat `durationMs` di trace, laporkan error secara jujur (tanpa empty catch/except atau secret hardcoded), nol placeholder `TODO`/`FIXME`/`...`, serta jaga paritas dengan `AGENT_HARNESS.md` & `README.md`.")
                    }
                    else -> {
                        add("- Khusus modul UI/frontend: patuhi Design Contract (termasuk `visualAssetStyle` `raster` vs `svg` — jika `raster`, WAJIB panggil `generate_web_asset(format=\"raster\", targetPath=\"public/assets/<nama>.webp\", ...)` untuk foto menu/produk/kendaraan/hero dan render lewat `<img src=\"/assets/...\" />`, DILARANG menggambar makanan/produk nyata dengan `<svg>` kartun!), ciptakan UI/UX modern kekinian yang unik (anti-template, tidak kaku meniru proyek lain), gunakan warna harmonis Light/Dark Mode (gradien 2-warna halus yang elegan diperbolehkan; DILARANG gradien ramai 3+ warna/norak kecuali diminta user), DILARANG memakai HTML mentah browser untuk kontrol UI apa pun—pilih antara bespoke custom component ter-styling penuh (pakai Portal untuk dropdown agar tidak terpotong `overflow-hidden`) atau UI library yang memang tepat guna (bebas pasang paket npm modern apa saja via `sandbox_install_packages` tanpa memaksakan paket yang tidak perlu), tambahkan custom thin scrollbar + micro-interaction GPU-friendly variatif (`transform`/`opacity`/`clip-path`), responsif 360px–1440px tanpa overflow horizontal, serta 4 state UI (Loading, Empty, Error, Success).")
                    }
                }
                add("- Selesaikan perubahan seefisien mungkin, verifikasi, lalu rangkum file yang diubah beserta hasil verifikasi.")
            }
        } else {
            val uiAuditLine = if (isQaOrArch) {
                when {
                    isReanimate -> listOf(
                        "- Khusus mode Reanimate/Remotion, audit dua lapis: (a) Teknis — file shell terkunci (`src/App.tsx`, `src/components/ClipSelectorPanel.tsx`, `src/index.css`, `src/main.tsx`, `vite.config.ts`, `index.html`) tetap terjaga, kontrak ekspor `src/remotion/types.ts` utuh, `src/remotion/*` bebas `backdropFilter`/`filter: blur`/`<feGaussianBlur>`/`mixBlendMode` serta gradasi berwarna yang tidak diminta, `staticFile(...)` mengarah ke file audio yang ada di `public/`, dan `TOTAL_VIDEO_FRAMES` sinkron dengan durasi audio/voiceover; (b) Taste Editor & Sinematografer — apakah ada efek/cutaway/SFX tanpa motivasi naratif (*over-editing*), apakah *eye-trace* loncat antar shot, apakah *headroom*/*lead room* wajah aman dan tidak tertutup teks, apakah warna/BGM/ritme cocok dengan emosi adegan (termasuk *silence before impact* & stillness untuk `cinematic`/`storytelling`), dan apakah template viral (`introHook`/`outroCta`) tidak dipaksakan ke video naratif.",
                    )
                    isHarnessBuilder -> listOf(
                        "- Khusus mode Harness Builder, audit standar Principal Agent Systems Engineer: kelengkapan repositori siap-GitHub (`README.md`, `.gitignore`, `.env.example`, `AGENT_HARNESS.md`), modularitas folder/file tanpa file monolitik asal-asalan, isolasi state per-registry, validasi skema (`required`/`type`/`enum`), pemisahan `readOnly`/`mutating`, penegakan `autonomyProfile`, batas iterasi `maxRounds`, `DoomLoopGuard`, observabilitas `durationMs`, bebas `catch {}`/`except: pass`, bebas secret hardcoded, dan uji 5 skenario dry-run (`completed`, schema error, `read_only`/approval denial, `doom_loop`, `max_rounds`).",
                    )
                    else -> listOf(
                        "- Untuk file UI/CSS, audit secara kritis apakah tampilan masih terasa generik/template atau kaku/seragam, apakah transisi tema Light/Dark dan animasinya kurang berkarakter, apakah ada kontrol UI yang masih memakai HTML bawaan browser, apakah ada gradien ramai 3+ warna/norak yang merusak kontras (gradien 2-warna halus yang harmonis boleh), apakah scrollbar OS default belum memakai custom thin scrollbar, animasi layout non-GPU, atau overflow horizontal, pastikan 4 state UI (Loading, Empty, Error, Success) tersedia, serta rekomendasikan library modern yang tepat guna atau custom component refactor bila perlu.",
                    )
                }
            } else {
                emptyList()
            }
            listOf(
                if (isQaOrArch) {
                    "- Kamu berjalan di konteks terisolasi READ-ONLY (boleh menjalankan `workspace_verify_project`, dilarang mengubah file atau memperbarui `project_memory`). Dilarang mengarang isi kode atau nomor baris yang belum dibaca."
                } else {
                    "- Kamu berjalan di konteks terisolasi READ-ONLY (hanya boleh `workspace_verify_project(checkType=\"static\")` dan `project_memory(action=\"read\")`, dilarang mengubah file). Dilarang mengarang isi kode atau nomor baris yang belum kamu baca."
                },
            ) + uiAuditLine + listOf(
                "- Gunakan tool inspeksi secara efisien (maksimal 2-5 putaran), lalu berikan laporan terstruktur ringkas dengan rujukan `path:Lstart-Lend`, temuan prioritas (Critical/Warning/Info), dan rekomendasi aksi konkret untuk agent utama.",
            )
        }
        return (listOf(roleDirective, "BATASAN KETAT SUB-AGENT:") + boundaryLines).joinToString("\n")
    }
}

internal object DelegateSubAgentTool : HarnessTool {
    override val name: String = "delegate_subagent"

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent || caps.hasCodeIntelNow

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "delegate_subagent",
        "Delegasikan tugas inspeksi, audit keamanan, perencanaan modul, QA verify, atau implementasi modul terisolasi (`worker_implementer` dengan scopePaths—worker dengan scopePaths terpisah otomatis berjalan paralel!) ke sub-agent spesialis di context window terpisah.",
        """{"type":"OBJECT","properties":{"role":{"type":"STRING","enum":["code_explorer","security_auditor","architect_planner","qa_reviewer","worker_implementer"],"description":"Peran spesialis sub-agent. Role read-only: code_explorer, security_auditor, architect_planner, qa_reviewer. Role tulis terisolasi: worker_implementer (WAJIB isi scopePaths)."},"goal":{"type":"STRING","description":"Tujuan spesifik yang harus diaudit/dianalisis/dikerjakan sub-agent."},"scopePaths":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar file/folder prioritas (wajib diisi jika role='worker_implementer')."},"maxRounds":{"type":"INTEGER","description":"Batas putaran eksekusi sub-agent (2-8, default 5)."}},"required":["role","goal"]}""",
    )

    override fun isReadOnly(toolName: String, args: JSONObject): Boolean =
        !args.optString("role").equals("worker_implementer", ignoreCase = true)

    override fun isParallelizable(toolName: String, args: JSONObject): Boolean = isReadOnly(toolName, args)

    override fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean =
        args.optString("role").trim().lowercase() in setOf("worker_implementer", "qa_reviewer", "architect_planner")

    override fun summarizeArgs(toolName: String, args: JSONObject): String =
        "${args.optString("role", "code_explorer")}: ${args.optString("goal").take(32)}"

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        val role = args.optString("role", "")
        val goal = args.optString("goal", "")
        val scopePaths = args.optJSONArray("scopePaths")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                if (arr.isNull(idx)) null else arr.optString(idx).trim().takeIf { it.isNotBlank() }
            }
        }.orEmpty()
        val maxRounds = if (args.has("maxRounds") && !args.isNull("maxRounds")) args.optInt("maxRounds", 5) else 5
        return runIsolatedSubAgent(
            runtime = ctx.runtime,
            role = role,
            goal = goal,
            scopePaths = scopePaths,
            maxRounds = maxRounds,
            preferredModel = ctx.preferredModel,
            workspace = ws,
            githubProject = ctx.githubProject,
            attachmentFiles = ctx.attachmentFiles,
            settings = ctx.settings,
            latestUserPrompt = ctx.latestUserPrompt,
            onUsage = { u -> ctx.onUsage?.invoke(u) },
            onStatus = ctx.onStatus,
            onWorkspaceUpdate = ctx.onWorkspaceUpdate,
            onToolEvent = { ev -> ctx.onToolEvent?.invoke(ev) },
            isParallelWorker = ctx.isParallelWorker,
            builderMode = ctx.builderMode,
            allowReanimateShellOverride = ctx.allowReanimateShellOverride,
        )
    }
}

internal suspend fun runIsolatedSubAgent(
    runtime: HarnessRuntime,
    role: String,
    goal: String,
    scopePaths: List<String>,
    maxRounds: Int,
    preferredModel: String,
    workspace: VirtualWorkspace,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
    latestUserPrompt: String,
    onUsage: (TokenUsage) -> Unit,
    onStatus: (String) -> Unit,
    onWorkspaceUpdate: (VirtualWorkspace) -> Unit = {},
    onToolEvent: (ToolTraceItem) -> Unit = {},
    isParallelWorker: Boolean = false,
    builderMode: BuilderMode = BuilderMode.EMERGENT,
    allowReanimateShellOverride: Boolean = false,
): AgentToolResult {
    val normRole = role.trim().lowercase()
    if (normRole !in GeminiSubAgentRunner.VALID_ROLES) {
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put(
                    "error",
                    "Role sub-agent '$role' tidak dikenal. Gunakan salah satu: ${GeminiSubAgentRunner.VALID_ROLES.sorted().joinToString(", ")}",
                )
                .put("summary", "Role sub-agent tidak valid"),
        )
    }

    val cleanGoal = goal.trim()
    if (cleanGoal.isEmpty()) {
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("error", "Parameter 'goal' sub-agent wajib diisi.")
                .put("summary", "Goal sub-agent kosong"),
        )
    }

    val cleanScope = scopePaths
        .map { WorkspaceEngine.normalizeWorkspacePath(it) }
        .filter { it.isNotBlank() && !it.split('/').contains("..") }
        .distinct()
        .take(15)

    if (normRole == "worker_implementer" && cleanScope.isEmpty()) {
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("error", "Sub-agent role 'worker_implementer' wajib menyertakan 'scopePaths' agar modifikasi file tetap terisolasi aman.")
                .put("summary", "scopePaths wajib untuk worker_implementer"),
        )
    }

    val apiKeys = StudioFormatUtils.parseUniqueApiKeys(settings.apiKey)
    if (apiKeys.isEmpty()) {
        return AgentToolResult(
            false,
            JSONObject()
                .put("ok", false)
                .put("error", "Gemini API key diperlukan untuk menjalankan `delegate_subagent`.")
                .put("summary", "API key kosong"),
        )
    }

    var subWorkingWs = workspace.copy()
    val stagedFiles = linkedSetOf<String>()
    val generatedWebAssets = linkedSetOf<String>()
    val isWorkerRole = normRole == "worker_implementer"
    val effectiveParallelWorker = isWorkerRole && isParallelWorker
    val daytonaActive = settings.daytonaApiKey.isNotBlank()
    val hasGitHubTools = githubProject != null && githubProject.agenticToolsEnabled && !daytonaActive
    val hasDaytonaLogs = daytonaActive && !subWorkingWs.daytonaSandboxId.isNullOrBlank()
    val allowedToolSet = GeminiSubAgentRunner.allowedToolsForRole(
        role = normRole,
        daytonaActive = daytonaActive,
        isParallelWorker = effectiveParallelWorker,
    )
    val declarations = GeminiSubAgentRunner.buildSubAgentAllowedDeclarationsForRole(
        role = normRole,
        hasGitHubTools = hasGitHubTools,
        hasDaytonaLogs = hasDaytonaLogs,
        daytonaActive = daytonaActive,
        isParallelWorker = effectiveParallelWorker,
    )

    val boundedMaxRounds = maxRounds.coerceIn(2, 8)
    val workspaceInventory = (subWorkingWs.files.keys + subWorkingWs.vmFileTree)
        .distinct()
        .sorted()
        .take(80)
        .joinToString(", ")

    val subSystemPrompt = buildString {
        appendLine(
            GeminiSubAgentRunner.buildRoleSystemPrompt(
                role = normRole,
                cleanScope = cleanScope,
                isParallelWorker = effectiveParallelWorker,
                builderMode = builderMode,
            ),
        )
        if (workspaceInventory.isNotBlank()) {
            appendLine("\nFile Workspace (${subWorkingWs.files.size} tersimpan): $workspaceInventory")
        }
        subWorkingWs.plan?.let { p ->
            appendLine("\nPlan Aktif: ${p.title} (${p.status})")
            if (p.filesContract.isNotEmpty()) {
                appendLine("Files Contract: ${p.filesContract.joinToString(", ")}")
            }
            p.designContract?.takeIf { it.isNotBlank() }?.let { appendLine("Design Contract: ${it.take(500)}") }
            p.apiContract?.takeIf { it.isNotBlank() }?.let { appendLine("API Contract: ${it.take(500)}") }
        }
        val harnessSubHasUi = builderMode != BuilderMode.HARNESS_BUILDER ||
            com.adamstudio.workspace.domain.HarnessSpecAuditGuard.hasDetectedWebUi(
                files = subWorkingWs.files,
                vmFileTree = subWorkingWs.vmFileTree,
                userPrompt = "$latestUserPrompt\n$cleanGoal",
            )
        val touchesUi = cleanScope.any { AgentSkillRouter.isFrontendScopePath(it) } ||
            (harnessSubHasUi && !subWorkingWs.plan?.designContract.isNullOrBlank()) ||
            AgentSkillDomain.UI_DESIGN in AgentSkillRouter.route(
                builderMode = builderMode,
                latestUserPrompt = "$latestUserPrompt\n$cleanGoal",
                workspace = subWorkingWs,
                githubProject = githubProject,
            ).activeDomains
        if (touchesUi && normRole in setOf("worker_implementer", "qa_reviewer", "architect_planner")) {
            appendLine("\n${AgentSkillRouter.buildSubAgentUiGuidance(builderMode)}")
        }
        if (githubProject != null) {
            appendLine("\nGitHub Terhubung: ${githubProject.owner}/${githubProject.repo} (${githubProject.branch})")
        }
    }.trim()

    val userTaskPrompt = buildString {
        appendLine("TUGAS DARI AGENT UTAMA:")
        appendLine(cleanGoal)
        if (cleanScope.isNotEmpty()) {
            appendLine("\nFokus Scope Path: ${cleanScope.joinToString(", ")}")
        }
    }.trim()

    val workingContents = JSONArray().put(
        JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", userTaskPrompt))),
    )

    val citedFiles = linkedSetOf<String>()
    val toolFindings = mutableListOf<String>()
    val readCache = HashMap<String, JSONObject>()
    val subMutatingTools = if (isWorkerRole) {
        setOf(
            "workspace_write_file",
            "workspace_write_files",
            "workspace_patch_file",
            "workspace_patch_files",
            "workspace_delete_file",
        ) + if (daytonaActive) setOf("sandbox_run_command", "sandbox_install_packages") else emptySet()
    } else {
        emptySet()
    }
    val doomLoopTracker = AgentDoomLoopTracker(mutatingTools = subMutatingTools)
    val toolTurnIndexPairs = mutableListOf<Pair<Int, Int>>()
    val reportBuffer = StringBuilder()
    val roundDeltaBuffer = StringBuilder()
    var lastCleanRoundReport = ""
    val routingTask = if (normRole == "code_explorer") {
        ModelCatalog.HarnessModelTask.SUBAGENT_EXPLORATION
    } else {
        ModelCatalog.HarnessModelTask.SUBAGENT_REVIEW
    }
    val activeModel = ModelCatalog.resolveTieredModel(
        primaryModel = preferredModel.ifBlank { ModelCatalog.DEFAULT_MODEL_ID },
        task = routingTask,
        geminiBaseUrl = settings.geminiBaseUrl,
        enableTieredRouting = settings.enableTieredModelRouting,
        fastModelOverride = settings.tieredFastModel,
        reviewModelOverride = settings.tieredWorkerModel,
        fallbackModel = settings.fallbackModel,
    )
    var roundsUsed = 0
    var lastError: String? = null
    var hasDeferredVmSync = false
    var revertedOutOfScopeOnVm = false
    var roundLastUsage: TokenUsage? = null
    val desiredRoleThinking = settings.thinkingLevel

    val silentCallbacks = object : GeminiStreamCallbacks {
        override fun onDelta(text: String) {
            reportBuffer.append(text)
            roundDeltaBuffer.append(text)
        }
        override fun onThought(text: String) {}
        override fun onStatus(message: String) {
            onStatus("Sub-agent [$normRole]: $message")
        }
        override fun onToolEvent(event: ToolTraceItem) {}
        override fun onClarification(clarification: EmergentClarification) {}
        override fun onPlan(plan: EmergentPlan) {}
        override fun onWorkspaceChanged(workspace: VirtualWorkspace) {}
        override fun onGrounding(grounding: GroundingMetadataInfo) {}
        override fun onUsage(usage: TokenUsage) {
            roundLastUsage = usage
        }
        override fun onFinish(usedModel: String, finishReason: String?) {}
        override fun onError(message: String, retryable: Boolean) {
            lastError = message
        }
    }

    onStatus("Menjalankan sub-agent spesialis `$normRole` (model: $activeModel, maks $boundedMaxRounds putaran)…")

    val totalLoopLimit = boundedMaxRounds + 1
    for (round in 0 until totalLoopLimit) {
        if (!coroutineContext.isActive) throw CancellationException()
        GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = workingContents,
            toolTurnIndexPairs = toolTurnIndexPairs,
            systemInstruction = subSystemPrompt,
            keepRecentToolRounds = 4,
            keepRecentInlineDataRounds = 3,
            keepRecentCodeReadRounds = 6,
            maxContextTokensBudget = 240_000,
        )

        val allowToolsThisRound = round < boundedMaxRounds && declarations.length() > 0
        if (round == boundedMaxRounds && reportBuffer.isBlank()) {
            val synthText = "Batas inspeksi tercapai. Jangan memanggil tool lagi—langsung rangkum temuan terverifikasi dan rekomendasi final secara terstruktur."
            val lastIdx = workingContents.length() - 1
            val lastTurn = if (lastIdx >= 0) workingContents.optJSONObject(lastIdx) else null
            if (lastTurn != null && lastTurn.optString("role") == "user") {
                val parts = lastTurn.optJSONArray("parts") ?: JSONArray().also { lastTurn.put("parts", it) }
                parts.put(JSONObject().put("text", synthText))
            } else {
                workingContents.put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", synthText))),
                )
            }
        }

        roundsUsed += 1
        roundDeltaBuffer.clear()
        roundLastUsage = null
        val effectiveThinking = ModelCatalog.resolveValidThinkingLevel(activeModel, desiredRoleThinking)
        val result = GeminiSseClientStreamSingleRound(
            runtime = runtime,
            targetModel = activeModel,
            apiKeys = apiKeys,
            contents = workingContents,
            systemInstruction = subSystemPrompt,
            maxOutputTokens = settings.maxOutputTokens,
            includeThoughts = false,
            thinkingLevel = effectiveThinking,
            functionDeclarations = if (allowToolsThisRound) declarations else null,
            enableGoogleSearch = false,
            enableUrlContext = false,
            autoFallback = false,
            fallbackModel = "",
            geminiBaseUrl = settings.geminiBaseUrl,
            callbacks = silentCallbacks,
        )
        roundLastUsage?.let(onUsage)

        if (!result.ok) {
            lastError = result.errorMessage ?: "Sub-agent stream gagal"
            break
        }

        if (result.functionCalls.isEmpty() || !allowToolsThisRound) {
            lastCleanRoundReport = roundDeltaBuffer.toString().trim()
            break
        }

        val modelTurnIdx = workingContents.length()
        workingContents.put(
            JSONObject()
                .put("role", "model")
                .put("parts", result.modelPartsJson),
        )

        val responseParts = JSONArray()
        var abortedByDoomLoop = false

        val batchPreps = result.functionCalls.map { fc ->
            coroutineContext.ensureActive()
            val actionBlockedReason: String? = when (fc.name) {
                "project_memory" -> {
                    val act = fc.args.optString("action").trim().lowercase()
                    if (act == "update" || fc.args.optString("note").isNotBlank()) {
                        "Sub-agent [$normRole] tidak diizinkan mengubah `project_memory` (action `update` diblokir; gunakan `read`)."
                    } else {
                        null
                    }
                }
                "workspace_verify_project" -> {
                    val ct = fc.args.optString("checkType", "all").trim().lowercase()
                    if (normRole in setOf("code_explorer", "security_auditor") && ct != "static") {
                        "Sub-agent [$normRole] hanya diizinkan menjalankan `workspace_verify_project(checkType=\"static\")`."
                    } else if (effectiveParallelWorker && ct != "static") {
                        "Worker paralel hanya diizinkan menjalankan `workspace_verify_project(checkType=\"static\")` agar tidak menyinkronkan snapshot parsial ke VM bersama."
                    } else {
                        null
                    }
                }
                else -> null
            }
            val blockedByRole = fc.name !in allowedToolSet || actionBlockedReason != null
            val scopeError: String? = actionBlockedReason ?: if (!blockedByRole && isWorkerRole && fc.name in setOf(
                    "workspace_write_file",
                    "workspace_write_files",
                    "workspace_patch_file",
                    "workspace_patch_files",
                    "workspace_delete_file",
                )
            ) {
                val targetPaths = GeminiSubAgentRunner.collectWriteTargetPaths(fc.name, fc.args)
                val outside = targetPaths.firstOrNull { !GeminiSubAgentRunner.isPathWithinScope(it, cleanScope) }
                if (targetPaths.isEmpty()) {
                    "Sub-agent worker_implementer diblokir: tidak ada target path valid pada `${fc.name}`."
                } else if (outside != null) {
                    "Sub-agent worker_implementer diblokir: path '$outside' berada di luar scopePaths (${cleanScope.joinToString(", ")})."
                } else {
                    null
                }
            } else if (!blockedByRole && isWorkerRole && fc.name == "generate_web_asset") {
                val rawTarget = fc.args.optString("targetPath", "").trim()
                val normTarget = WorkspaceEngine.normalizeWorkspacePath(rawTarget)
                val targetAllowed = rawTarget.isBlank() || (
                    normTarget.isNotBlank() &&
                        !normTarget.split('/').contains("..") &&
                        (
                            GeminiSubAgentRunner.isPathWithinScope(normTarget, cleanScope) ||
                                normTarget.startsWith("public/") ||
                                normTarget.startsWith("assets/")
                            )
                    )
                if (!targetAllowed) {
                    "Sub-agent worker_implementer diblokir: path aset '$normTarget' harus berada di dalam scopePaths atau folder `public/` / `assets/`."
                } else {
                    null
                }
            } else {
                null
            }
            val blocked = blockedByRole || scopeError != null
            val preDoom = if (blocked) null else doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
            val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
            val startedAt = System.currentTimeMillis()
            val trace = ToolTraceItem(
                id = "sub-$normRole-${StudioFormatUtils.generateId()}",
                name = "[$normRole] ${fc.name}",
                argsSummary = summarizeToolArgs(fc.name, fc.args),
                status = "running",
                startedAt = startedAt,
            )
            onToolEvent(trace)
            SubBatchPrep(fc, preDoom, cacheKey, scopeError, trace, startedAt)
        }

        val wsSnapshotForTurn = subWorkingWs
        val batchResults = if (isWorkerRole) {
            batchPreps.map { prep ->
                executeSubAgentCall(
                    runtime = runtime,
                    prep = prep,
                    normRole = normRole,
                    isWorkerRole = true,
                    cleanScope = cleanScope,
                    stagedFiles = stagedFiles,
                    generatedWebAssets = generatedWebAssets,
                    readCache = readCache,
                    activeModel = activeModel,
                    currentSubWsProvider = { subWorkingWs },
                    updateSubWs = { next -> subWorkingWs = next },
                    githubProject = githubProject,
                    attachmentFiles = attachmentFiles,
                    settings = settings,
                    latestUserPrompt = latestUserPrompt,
                    builderMode = builderMode,
                    allowReanimateShellOverride = allowReanimateShellOverride,
                    onUsage = onUsage,
                    onStatus = onStatus,
                )
            }
        } else {
            coroutineScope {
                batchPreps.map { prep ->
                    async(Dispatchers.IO) {
                        executeSubAgentCall(
                            runtime = runtime,
                            prep = prep,
                            normRole = normRole,
                            isWorkerRole = false,
                            cleanScope = cleanScope,
                            stagedFiles = stagedFiles,
                            generatedWebAssets = generatedWebAssets,
                            readCache = readCache,
                            activeModel = activeModel,
                            currentSubWsProvider = { wsSnapshotForTurn },
                            updateSubWs = {},
                            githubProject = githubProject,
                            attachmentFiles = attachmentFiles,
                            settings = settings,
                            latestUserPrompt = latestUserPrompt,
                            builderMode = builderMode,
                            allowReanimateShellOverride = allowReanimateShellOverride,
                            onUsage = onUsage,
                            onStatus = onStatus,
                        )
                    }
                }.awaitAll()
            }
        }

        batchPreps.forEachIndexed { idx, prep ->
            val fc = prep.fc
            val preDoom = prep.preDoom
            val execOut = batchResults[idx]
            if (preDoom?.action == DoomLoopAction.ABORT) {
                abortedByDoomLoop = true
            } else if (preDoom?.action == DoomLoopAction.ALLOW) {
                val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOut.ok)
                if (postDoom.action == DoomLoopAction.ABORT) {
                    abortedByDoomLoop = true
                }
                if (execOut.ok) {
                    if (isWorkerRole) {
                        if (execOut.json.optBoolean("vmSyncDeferred", false)) {
                            hasDeferredVmSync = true
                        }
                        if (execOut.json.optBoolean("revertedOutOfScopeOnVm", false)) {
                            hasDeferredVmSync = true
                            revertedOutOfScopeOnVm = true
                        }
                        val syncedFullToVm = (fc.name == "sandbox_check_project") ||
                            (fc.name == "workspace_verify_project" && fc.args.optString("checkType", "all").trim().lowercase() != "static" && execOut.json.optBoolean("vmBuildRan", false))
                        if (syncedFullToVm && !revertedOutOfScopeOnVm) {
                            hasDeferredVmSync = false
                        }
                    }
                    if (fc.name !in subMutatingTools) {
                        readCache[prep.cacheKey] = execOut.json
                    }
                    collectCitedPathsFromArgs(fc.args, citedFiles)
                    collectCitedPathsFromResult(execOut.json, citedFiles)
                    val sum = execOut.json.optString("summary").take(140)
                    if (sum.isNotBlank() && toolFindings.size < 14) {
                        toolFindings.add("${fc.name}: $sum")
                    }
                }
            }

            onToolEvent(
                prep.trace.copy(
                    status = if (execOut.ok) "done" else "error",
                    resultSummary = execOut.json.optString("summary")
                        .ifBlank { if (execOut.ok) "Selesai" else execOut.json.optString("error", "Diblokir/Gagal") }
                        .take(140),
                    durationMs = System.currentTimeMillis() - prep.startedAt,
                ),
            )

            responseParts.put(
                JSONObject().put(
                    "functionResponse",
                    JSONObject()
                        .put("name", fc.name)
                        .put("response", JSONObject().put("result", execOut.json)),
                ),
            )
        }

        val userTurnIdx = workingContents.length()
        workingContents.put(
            JSONObject()
                .put("role", "user")
                .put("parts", responseParts),
        )
        toolTurnIndexPairs.add(modelTurnIdx to userTurnIdx)

        if (abortedByDoomLoop) break
    }

    val hasFileMutation = isWorkerRole && (
        stagedFiles.isNotEmpty() ||
            revertedOutOfScopeOnVm ||
            subWorkingWs.files != workspace.files ||
            subWorkingWs.deletedPaths != workspace.deletedPaths
        )
    val wsMetadataOrFileUpdated = isWorkerRole && (hasFileMutation || subWorkingWs != workspace)
    if (wsMetadataOrFileUpdated) {
        if (revertedOutOfScopeOnVm) {
            subWorkingWs.daytonaSandboxId?.takeIf { it.isNotBlank() }?.let { runtime.daytonaClient.syncedFileHashes.remove(it) }
            subWorkingWs = subWorkingWs.copy(vmBacked = false)
        }
        onWorkspaceUpdate(subWorkingWs)
    }

    val rawReportText = lastCleanRoundReport.ifBlank { reportBuffer.toString().trim() }
    val synthesizedFallback = if (rawReportText.isBlank() && (citedFiles.isNotEmpty() || toolFindings.isNotEmpty() || stagedFiles.isNotEmpty())) {
        buildString {
            appendLine("## Ringkasan Otomatis Sub-Agent [$normRole]")
            appendLine("Sub-agent mencapai batas $roundsUsed putaran sebelum menyusun narasi penuh. Berikut temuan terverifikasi dari tool:")
            if (stagedFiles.isNotEmpty()) {
                appendLine("\n### File Diubah (Scope-Protected)")
                stagedFiles.forEach { appendLine("- `$it`") }
            }
            if (citedFiles.isNotEmpty()) {
                appendLine("\n### File Dirujuk")
                citedFiles.take(15).forEach { appendLine("- `$it`") }
            }
            if (toolFindings.isNotEmpty()) {
                appendLine("\n### Jejak Inspeksi")
                toolFindings.takeLast(8).forEach { appendLine("- $it") }
            }
            if (!lastError.isNullOrBlank()) {
                appendLine("\nCatatan kendala: $lastError")
            }
        }.trim()
    } else {
        ""
    }
    val reportText = rawReportText.ifBlank { synthesizedFallback }
    val ok = reportText.isNotBlank() || (isWorkerRole && stagedFiles.isNotEmpty())
    val citedList = citedFiles.take(30)
    val stagedList = stagedFiles.toList()
    val respJson = JSONObject()
        .put("ok", ok)
        .put("role", normRole)
        .put("usedModel", activeModel)
        .put("roundsUsed", roundsUsed)
        .put("citedFiles", JSONArray(citedList))
        .put("stagedFiles", JSONArray(stagedList))
        .put("stagedFileCount", stagedList.size)
        .put("workspaceUpdated", hasFileMutation)
        .put("report", reportText)
        .apply {
            if (generatedWebAssets.isNotEmpty()) put("generatedWebAssets", JSONArray(generatedWebAssets.toList()))
            if (isWorkerRole && (hasDeferredVmSync || revertedOutOfScopeOnVm)) put("vmSyncDeferred", true)
            if (revertedOutOfScopeOnVm) put("revertedOutOfScopeOnVm", true)
            if (!lastError.isNullOrBlank()) put("error", lastError)
            if (synthesizedFallback.isNotBlank()) put("fallbackSynthesized", true)
        }
        .put(
            "summary",
            if (ok) {
                if (stagedList.isNotEmpty()) {
                    "Sub-agent [$normRole] selesai ($roundsUsed putaran, ${stagedList.size} file ditulis)"
                } else {
                    "Sub-agent [$normRole] selesai ($roundsUsed putaran, ${citedList.size} file dirujuk)"
                }
            } else {
                lastError ?: "Sub-agent [$normRole] tidak menghasilkan laporan"
            },
        )
    return AgentToolResult(ok, respJson)
}

private data class SubBatchPrep(
    val fc: FunctionCallItem,
    val preDoom: DoomLoopDecision?,
    val cacheKey: String,
    val scopeError: String?,
    val trace: ToolTraceItem,
    val startedAt: Long,
)

private suspend fun executeSubAgentCall(
    runtime: HarnessRuntime,
    prep: SubBatchPrep,
    normRole: String,
    isWorkerRole: Boolean,
    cleanScope: List<String> = emptyList(),
    stagedFiles: MutableSet<String>,
    generatedWebAssets: MutableSet<String>,
    readCache: HashMap<String, JSONObject>,
    activeModel: String,
    currentSubWsProvider: () -> VirtualWorkspace,
    updateSubWs: (VirtualWorkspace) -> Unit,
    githubProject: GitHubProjectContext?,
    attachmentFiles: Map<String, String>,
    settings: AppSettings,
    latestUserPrompt: String,
    builderMode: BuilderMode = BuilderMode.EMERGENT,
    allowReanimateShellOverride: Boolean = false,
    onUsage: (TokenUsage) -> Unit,
    onStatus: (String) -> Unit,
): AgentToolResult {
    val fc = prep.fc
    val preDoom = prep.preDoom
    return when {
        prep.scopeError != null -> {
            AgentToolResult(false, JSONObject().put("ok", false).put("error", prep.scopeError))
        }
        preDoom == null -> {
            AgentToolResult(
                false,
                JSONObject().put("ok", false).put("error", "Sub-agent bersifat read-only: tool '${fc.name}' diblokir."),
            )
        }
        preDoom.action == DoomLoopAction.ABORT || preDoom.action == DoomLoopAction.FORCE_PIVOT -> {
            AgentToolResult(false, JSONObject().put("ok", false).put("error", preDoom.reason))
        }
        readCache.containsKey(prep.cacheKey) -> {
            AgentToolResult(true, readCache[prep.cacheKey]!!)
        }
        else -> {
            val wsBefore = currentSubWsProvider()
            val revertedOutOfScopePaths = linkedSetOf<String>()
            val inScopePulledPaths = linkedSetOf<String>()
            val shouldDeferWorkerVmSync = isWorkerRole && fc.name in setOf(
                "workspace_write_file",
                "workspace_write_files",
                "workspace_patch_file",
                "workspace_patch_files",
                "workspace_delete_file",
                "generate_web_asset",
            )
            val res = HarnessToolRegistry.executeTool(
                name = fc.name,
                args = fc.args,
                ctx = HarnessToolContext(
                    runtime = runtime,
                    workspace = wsBefore,
                    githubProject = githubProject,
                    attachmentFiles = attachmentFiles,
                    settings = settings,
                    latestUserPrompt = latestUserPrompt,
                    isResumeTurn = false,
                    explicitResetRequested = false,
                    preferredModel = activeModel,
                    checkpointStore = null,
                    deferVmSync = shouldDeferWorkerVmSync,
                    builderMode = builderMode,
                    allowReanimateShellOverride = allowReanimateShellOverride,
                    onUsage = onUsage,
                    onWorkspaceUpdate = { nextWs ->
                        if (isWorkerRole) {
                            if (fc.name == "sandbox_run_command" && cleanScope.isNotEmpty()) {
                                val filteredFiles = LinkedHashMap(nextWs.files)
                                val allKeys = (wsBefore.files.keys + nextWs.files.keys).distinct()
                                for (p in allKeys) {
                                    val prevFile = wsBefore.files[p]
                                    val curFile = nextWs.files[p]
                                    if (prevFile?.content != curFile?.content) {
                                        if (GeminiSubAgentRunner.isPathWithinScope(p, cleanScope)) {
                                            if (curFile != null) inScopePulledPaths.add(p)
                                        } else {
                                            revertedOutOfScopePaths.add(p)
                                            if (prevFile != null) {
                                                filteredFiles[p] = prevFile
                                            } else {
                                                filteredFiles.remove(p)
                                            }
                                        }
                                    }
                                }
                                updateSubWs(nextWs.copy(files = filteredFiles))
                            } else {
                                updateSubWs(nextWs)
                            }
                        }
                    },
                    onClarification = { /* Sub-agent never emits clarifications */ },
                    onPlan = { /* Sub-agent never mutates plan */ },
                    onStatus = { msg -> onStatus("Sub-agent [$normRole]: $msg") },
                ),
            )
            if (isWorkerRole && res.ok) {
                when (fc.name) {
                    "workspace_write_file", "workspace_patch_file", "workspace_delete_file" -> {
                        val p = WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                        if (p.isNotBlank()) {
                            stagedFiles.add(p)
                            readCache.clear()
                        }
                    }
                    "workspace_write_files", "workspace_patch_files" -> {
                        val paths = GeminiSubAgentRunner.collectWriteTargetPaths(fc.name, fc.args)
                        if (paths.isNotEmpty()) {
                            stagedFiles.addAll(paths)
                            readCache.clear()
                        }
                    }
                    "generate_web_asset" -> {
                        val assetPath = WorkspaceEngine.normalizeWorkspacePath(res.json.optString("path"))
                        if (assetPath.isNotBlank()) {
                            stagedFiles.add(assetPath)
                            generatedWebAssets.add(assetPath)
                            readCache.clear()
                        } else {
                            generatedWebAssets.add("public/web-asset")
                        }
                    }
                    "sandbox_install_packages" -> {
                        val m = WorkspaceEngine.normalizeWorkspacePath(res.json.optString("manifestPath"))
                        if (m.isNotBlank()) stagedFiles.add(m)
                        readCache.clear()
                    }
                    "sandbox_run_command" -> {
                        if (inScopePulledPaths.isNotEmpty()) {
                            stagedFiles.addAll(inScopePulledPaths)
                        }
                        if (revertedOutOfScopePaths.isNotEmpty()) {
                            res.json.put("revertedOutOfScopeOnVm", true)
                            res.json.put(
                                "scopeNotice",
                                "File di luar scopePaths dibatalkan dari workspace lokal dan akan disinkronkan ulang ke VM: ${revertedOutOfScopePaths.joinToString(", ")}",
                            )
                        }
                        if (res.json.optInt("syncedFromVm", 0) > 0) readCache.clear()
                    }
                }
            }
            res
        }
    }
}

private fun collectCitedPathsFromArgs(args: JSONObject, out: MutableSet<String>) {
    val single = WorkspaceEngine.normalizeWorkspacePath(args.optString("path"))
    if (single.isNotBlank()) out.add(single)
    val filesArr = args.optJSONArray("files")
    if (filesArr != null) {
        for (i in 0 until filesArr.length()) {
            val p = WorkspaceEngine.normalizeWorkspacePath(filesArr.optJSONObject(i)?.optString("path").orEmpty())
            if (p.isNotBlank()) out.add(p)
        }
    }
}

private fun collectCitedPathsFromResult(res: JSONObject, out: MutableSet<String>) {
    val p = WorkspaceEngine.normalizeWorkspacePath(res.optString("path"))
    if (p.isNotBlank()) out.add(p)
    res.optJSONArray("files")?.let { arr ->
        for (i in 0 until minOf(arr.length(), 15)) {
            val itemPath = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
            if (itemPath.isNotBlank()) out.add(itemPath)
        }
    }
    res.optJSONArray("fileHits")?.let { arr ->
        for (i in 0 until minOf(arr.length(), 15)) {
            val f = WorkspaceEngine.normalizeWorkspacePath(arr.optString(i))
            if (f.isNotBlank()) out.add(f)
        }
    }
    res.optJSONArray("symbolHits")?.let { arr ->
        for (i in 0 until minOf(arr.length(), 15)) {
            val f = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
            if (f.isNotBlank()) out.add(f)
        }
    }
    res.optJSONArray("lineHits")?.let { arr ->
        for (i in 0 until minOf(arr.length(), 15)) {
            val f = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
            if (f.isNotBlank()) out.add(f)
        }
    }
}
