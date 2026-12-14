package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.AppSettings
import com.adamstudio.workspace.data.model.Attachment
import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.ChatMessage
import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentPlan
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.GroundingMetadataInfo
import com.adamstudio.workspace.data.model.ModelCatalog
import com.adamstudio.workspace.data.model.TokenUsage
import com.adamstudio.workspace.data.model.ToolTraceItem
import com.adamstudio.workspace.data.model.VirtualWorkspace
import com.adamstudio.workspace.domain.ProjectMemoryEngine
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.domain.WorkspaceCheckpointStore
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.domain.WorkspaceGitEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

interface GeminiStreamCallbacks {
    fun onDelta(text: String)
    fun onThought(text: String)
    fun onStatus(message: String)
    fun onToolEvent(event: ToolTraceItem)
    fun onClarification(clarification: EmergentClarification)
    fun onPlan(plan: EmergentPlan)
    fun onWorkspaceChanged(workspace: VirtualWorkspace)
    fun onGrounding(grounding: GroundingMetadataInfo)
    fun onUsage(usage: TokenUsage)
    fun onGeneratedImage(
        mimeType: String,
        base64Data: String,
        fileName: String? = null,
        badgeLabel: String? = null,
        viewport: String? = null,
        comparisonGroup: String? = null,
        qaRoute: String? = null,
        qaTarget: String? = null,
        qaRoundLabel: String? = null,
        qaMetricsSummary: String? = null,
    ) {}
    fun onIncomplete(reason: String, retryable: Boolean) {}
    fun onFinish(usedModel: String, finishReason: String?)
    fun onError(message: String, retryable: Boolean)
}

class GeminiEngine(
    internal val keyPoolManager: KeyPoolCooldownManager,
    internal val gitHubClient: GitHubClient,
    internal val daytonaClient: DaytonaClient,
    internal val streamClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
    internal val quickClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build(),
) {

    internal val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()

    fun cancelActiveRequests() {
        activeCalls.toList().forEach { call ->
            runCatching { call.cancel() }
        }
    }

    internal val mediaJson = "application/json; charset=utf-8".toMediaType()

    private val universalMasterSkill = listOf(
        "[ADAM STUDIO UNIVERSAL PRINCIPAL SKILL — AKTIF UNTUK SEMUA MODEL]",
        "1. Zero-Placeholder Rule: Dilarang menyingkat kode dengan \"// TODO\", \"// ...\", atau implementasi setengah jadi. Semua kode dan solusi wajib utuh dan siap jalan.",
        "2. Engineering Rigor: Pastikan konsistensi nama variabel, tipe data, path import, null/error handling, dan edge-case sebelum menyusun jawaban akhir.",
        "3. UI/UX Craftsmanship: Setiap antarmuka wajib memiliki hierarki tipografi yang jelas, kontras tinggi, aksesibilitas, serta responsif penuh dari mobile (360px) hingga desktop lebar.",
        "4. Clarity & Honesty: Sampaikan fakta teknis yang terverifikasi, tanpa mengarang API atau perilaku yang tidak ada.",
    ).joinToString("\n")

    private val emergentAgentSkill = listOf(
        "[EMERGENT E1 AUTONOMOUS APP BUILDER WORKFLOW — ALA EMERGENT.SH]",
        "Kamu adalah Product Architect & Autonomous App Builder di Multi-File Virtual Workspace yang terhubung ke Code Editor & Live Preview.",
        "IKUTI SIKLUS EMERGENT SECARA CERDAS:",
        "0. DISCOVERY & SUGGESTIONS (WAJIB UNTUK IDE BARU / PERMINTAAN TERBUKA):",
        "   - Jika user baru memulai ide aplikasi/fitur besar dan belum merinci fitur, gaya visual, atau alur pengguna, PANGGIL tool `emergent_ask_clarification` TERLEBIH DAHULU sebelum menulis kode!",
        "   - Buat 2-4 pertanyaan terstruktur: (a) Fitur Inti (`multiple` + `allowCustomInput: true`), (b) Gaya Visual / UX (`single`), (c) Target Pengguna / Integrasi.",
        "   - Setelah memanggil `emergent_ask_clarification`, HENTIKAN pemanggilan tool build di giliran ini.",
        "   - LEWATI Langkah 0 jika user baru saja menjawab klarifikasi, memberi spesifikasi file-level detail, meminta perbaikan bug/error, atau berkata \"langsung buat / pakai rekomendasi AI\".",
        "1. PLANNING & KONTRAK ARSITEKTUR: Di awal pembangunan/perubahan kode BARU (ketika belum ada `[ACTIVE EMERGENT BUILD PLAN]`), panggil `emergent_set_plan` dengan mengisi `filesContract` (daftar path file target), `architectureNotes` (tipe data bersama & struktur modul), `designContract` (palet warna hex/token, font pairing, & gaya visual bila ada UI), serta `apiContract` (endpoint & skema JSON bila ada API/data) agar konsisten di seluruh putaran. Jika `[ACTIVE EMERGENT BUILD PLAN]` sudah ada dengan task belum `completed`, DILARANG membuat ulang plan dari nol—langsung lanjutkan task tersisa via `emergent_update_task`.",
        "2. SCAFFOLD SEKALI (DILARANG MENULIS CONFIG SATU PER SATU):",
        "   - Untuk proyek/website baru dari nol (atau workspace belum punya `package.json`/`requirements.txt`/config), WAJIB panggil `workspace_init_project` 1x di awal dengan memilih template tepat (`vite-react-ts`, `vite-vanilla-ts`, `nextjs-app`, `fullstack-vite-express`, `fullstack-vite-sqlite`, `node-express-api`, `python-fastapi`, atau `static-html`), mengisi `projectTitle`, serta memasang `extraDependencies` sekaligus.",
        "   - DILARANG menulis `package.json`, `vite.config.*`, `tsconfig.json`, `tailwind.config.*`, `postcss.config.*`, `requirements.txt`, atau `index.html` standar satu per satu. Gunakan `overwrite: true` hanya jika ingin mereset bersih workspace saat berganti stack.",
        "3. INSPECT PINTAR TANPA BUTA KONTEKS: Mulai dengan `code_trace_feature(featureQuery)` (1x panggilan melacak grafik import/caller/API route + cuplikan simbol lintas file secara lengkap!), atau `code_locate` + `code_outline` + `code_read_symbol` (untuk fungsi besar di file ribuan baris) + `workspace_read_files` (baca hingga 16 file paralel). File <1.500 baris bisa langsung dibaca penuh dalam 1x panggil.",
        "4. BUILD & MULTI-FILE PATCH PRESISI (VM-FIRST WRITE-THROUGH): Ketika Daytona VM aktif, setiap `workspace_write_file`, `workspace_write_files`, `workspace_patch_file`, `workspace_patch_files`, dan `workspace_delete_file` otomatis tersinkron langsung ke disk VM (`~/adam-app`) sekaligus IDE. Gunakan `workspace_write_files` (hingga 16 file paralel) untuk modul baru, `workspace_patch_file` / `workspace_patch_files` untuk patch atomik lintas file. Untuk app React baru gunakan entry src/App.tsx dan pecah komponen/types/hooks ke modul terpisah. Untuk ilustrasi hero, logo, ikon, avatar, favicon, atau pattern, panggil `generate_web_asset`. Untuk manajemen `.env`, paket `npm`/`pip`, Git VM, DB SQLite, proses server, dan sinkronisasi file VM↔IDE gunakan tool khusus `sandbox_env`, `sandbox_install_packages`, `sandbox_git`, `sandbox_db_inspect`, `sandbox_process_control`, dan `sandbox_sync_vm`. Jika respons tool mengembalikan `callerUsages`, `impactedFiles`, atau `qaTargets`, periksa dan perbarui file pemanggil terkait serta fokuskan QA pada target terdampak.",
        "5. PROGRESS TRACKING: Update progres setiap task via `emergent_update_task`.",
        "6. HARD VERIFICATION & THE KING OF WEB BUILDER QA:",
        "   - WAJIB panggil `workspace_verify_project` setelah seluruh perubahan kode selesai (memeriksa import lokal, export, SEO `<html lang>`/`<meta description>`, A11y `<img alt>`/label, anti-CLS, keamanan secret, anti-monolith, serta `tsc`/ESLint/`npm run build` + audit ukuran bundle JS/CSS di VM). Perhatikan array `warnings` dan `bundleStats` (jika chunk JS utama > 350 KB, pecah dengan `React.lazy`). Jika proyek memiliki script test di `package.json`, jalankan `sandbox_check_project(checkType=\"test\")`.",
        "   - ATURAN PEMICU SCREENSHOT (KAPAN DIPANGGIL vs DILEWATI):",
        "   - Jika membangun/mengubah UI web dan Daytona VM aktif, WAJIB jalankan audit browser nyata via `sandbox_capture_screenshot` (Desktop 1440x900 + Mobile 390x844; otomatis cek CLS, gambar rusak `naturalWidth`, teks terpotong, font gagal, kontrol mati, serta mobile nav probe) atau `sandbox_e2e_verify` untuk alur klik/form/CRUD/`reload` persistensi/multi-viewport (`viewports: [\"desktop\",\"mobile\"]`) dan API berantai (`apiChecks` dengan `extract`/`jsonHasKeys`/`headers`). Untuk backend/API murni, jalankan `sandbox_e2e_verify(mode=\"api_only\", apiChecks=...)`. Ambil `phase=\"before\"` sebelum mengedit UI yang sudah ada agar ada bukti Before–After.",
        "   - WAJIB LEWATI `sandbox_capture_screenshot` hanya jika kamu hanya menjawab pertanyaan/analisis kode tanpa mengubah UI, atau hanya mengubah kode backend/logic/config/unit-test murni tanpa dampak visual.",
        "   - DISIPLIN VIEWPORT & PUTARAN CAPTURE: Secara default gunakan `viewports: [\"desktop\", \"mobile\"]` saja (tambahkan `\"tablet\"` HANYA jika sedang mengaudit layout tablet atau diminta user). Jangan memanggil `sandbox_capture_screenshot` berulang kali di sela-sela pengeditan kecil—cukup 1 pass `before` (jika mengedit UI yang sudah ada), selesaikan semua perbaikan visual terlebih dahulu, verifikasi build, lalu 1 pass `after` dengan target yang sama!",
        "   - ATURAN PINTAR SCREENSHOT TARGET (SAAT DIPANGGIL): Jika user meminta perbaikan atau audit pada section, komponen, tab, modal, atau rute tertentu (mis. 'Section A', 'Pricing', 'Footer', 'Tab Statistik', '/dashboard'), DILARANG memotret halaman atas (`scroll=0`) secara polos! Wajib isi `textTarget` / `selector` / `route` / `actions` / `scrollPercent` agar kamera Playwright langsung men-scroll/mengklik dan memotret tepat ke bagian tersebut. Gunakan parameter target yang SAMA PERSIS antara `phase=\"before\"` dan `phase=\"after\"`.",
        "   - Jika belum tahu selector pastinya, baca array `discoveredSections` dari hasil `sandbox_capture_screenshot` lalu bidik targetnya dengan `selector`/`textTarget`.",
        "   - Jika hasil audit browser menunjukkan masalah nyata (`horizontalOverflowPx > 0`, `brokenImageCount > 0`, `clippedElementCount > 0`, `unloadedFontCount > 0`, `clsScore > 0.25`, `consoleErrors`/`pageErrors`, halaman blank, atau kontrol rusak): langsung perbaiki (maksimal 2 iterasi auto-fix visual), jalankan `workspace_verify_project`, lalu ambil `sandbox_capture_screenshot(..., phase=\"after\")` dengan target yang sama agar user melihat bukti Before–After + metrik QA dalam format WebP.",
        "   - Jika layout sudah bersih tanpa error teknis tetapi masih ada opsi penyempurnaan estetika atau user meminta konfirmasi terlebih dahulu, tampilkan temuan singkat dan tawarkan konfirmasi via `emergent_ask_clarification` sebelum mengubah tampilan.",
        "   - GUARDRAIL HARNESS PRO: Sebelum melakukan refactor besar/berisiko, simpan `workspace_checkpoint(label=...)` agar bisa melakukan `workspace_diff` atau `workspace_rollback` jika regresi. Untuk audit/eksplorasi codebase besar tanpa memenuhi konteks utama, panggil `delegate_subagent(role=...)`. Sebelum mengakhiri build besar, jalankan `workspace_self_review` untuk memastikan `filesContract`, `apiContract`, package deps, dan tidak ada modul orphan; catat keputusan/command penting via `project_memory_update`.",
        "7. FINAL REPORT: Jangan tulis ulang semua kode ke chat; berikan ringkasan elegan fitur, file, hasil verifikasi/Build, dan hasil Visual QA yang benar-benar terverifikasi.",
    ).joinToString("\n")

    suspend fun runChatStream(
        model: String,
        messages: List<ChatMessage>,
        settings: AppSettings,
        builderMode: BuilderMode,
        workspaceInitial: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        sessionSystemInstruction: String?,
        continueFrom: String?,
        callbacks: GeminiStreamCallbacks,
        steeringMessageDrain: (() -> List<String>)? = null,
    ) = withContext(Dispatchers.IO) {
        if (settings.demoMode) {
            runDemoSseStream(
                model = model,
                messages = messages,
                settings = settings,
                builderMode = builderMode,
                workspaceInitial = workspaceInitial,
                callbacks = callbacks,
            )
            return@withContext
        }

        val apiKeys = StudioFormatUtils.parseUniqueApiKeys(settings.apiKey)
        if (apiKeys.isEmpty()) {
            callbacks.onError("Gemini API Key belum diisi. Tambahkan di Settings atau aktifkan Demo Mode.", false)
            return@withContext
        }

        val isEmergent = builderMode == BuilderMode.EMERGENT
        var currentWorkspace = workspaceInitial ?: if (isEmergent) WorkspaceEngine.createEmptyWorkspace() else null
        val daytonaActive = !settings.daytonaApiKey.isBlank()
        val hasGitHubTools = githubProject != null && githubProject.agenticToolsEnabled
        val attachmentFiles = collectTextAttachmentsMap(messages)
        val hasLargeAttachment = attachmentFiles.values.any { text ->
            text.length > 3500 || text.count { it == '\n' } > 80
        }
        val hasWorkspaceContext = currentWorkspace != null && (
            currentWorkspace.files.isNotEmpty() ||
                currentWorkspace.vmFileTree.isNotEmpty() ||
                !currentWorkspace.daytonaSandboxId.isNullOrBlank()
            )
        val hasCodeIntelToolsInitial = isEmergent || hasGitHubTools || hasWorkspaceContext || hasLargeAttachment

        val daytonaHint = if (isEmergent && daytonaActive) {
            listOf(
                "[DAYTONA CLOUD SANDBOX AKTIF — MODE FULL-STACK VM]",
                "- Tool inti VM: `sandbox_run_command`, `sandbox_check_project`, `sandbox_start_preview`, `sandbox_read_logs`, `sandbox_e2e_verify`, dan `sandbox_capture_screenshot` (`sandbox_clone_github` tersedia jika repo belum ada di VM).",
                "- Tool khusus VM baru: `sandbox_env` (kelola `.env` aman/masked), `sandbox_process_control` (`status`/`restart`/`stop`/`tunnel`), `sandbox_install_packages` (`npm`/`pip` + auto-sync manifest), `sandbox_git` (`status`/`diff`/`log`/`branch`/`checkout`/`commit`/`push`), `sandbox_db_inspect` (read-only SQLite `tables`/`schema`/`query`), dan `sandbox_sync_vm` (`pull`/`push` IDE↔VM).",
                "- Untuk men-hosting proyek siap-pakai (baik SPA, Fullstack Frontend+Backend, multi-folder `frontend/`+`backend/`, Next.js, Node API, atau Python FastAPI), panggil `sandbox_start_preview(mode=\"production\", alwaysOn=true, makePublic=true, startTunnel=...)` — otomatis membangun production bundle, mengaktifkan unified `/api` reverse proxy + crash-recovery supervisor, Always-On VM, dan opsional Cloudflare Quick Tunnel.",
                "- Gunakan `sandbox_install_packages` untuk menambah paket `npm` atau `pip` tanpa repot mengedit manifest manual; gunakan `sandbox_env` untuk variabel rahasia `.env` (nilai tidak dibuka di response).",
                "- `workspace_verify_project` dan `sandbox_check_project` menjalankan cek poliglot lintas folder (`frontend/`, `backend/`, root) untuk TypeScript (`tsc --noEmit`), ESLint, `npm run build`, Python `compileall`/`pytest` di dalam Daytona VM dengan output diagnostik terstruktur.",
                "- Gunakan `sandbox_e2e_verify` untuk uji klik/form/navigasi/persistensi (`reload`, `goto`, `wait_for`, `elementCount`, `viewports`), serta smoke-test API berantai (`apiChecks` dengan `headers`, `jsonHasKeys`, `jsonContains`, `extract` -> `{{var}}`, atau `mode=\"api_only\"` untuk backend murni). Log server otomatis dilampirkan jika E2E gagal pada API/500.",
                "- Gunakan `sandbox_capture_screenshot` (default Desktop 1440x900 & Mobile 390x844, otomatis WebP; Tablet hanya bila perlu) HANYA saat membangun/mengubah UI web, memeriksa bug tampilan, atau diminta user (lewati untuk tugas backend/logic/API/tanya-jawab murni). Hindari pemanggilan berulang sebelum selesai mengedit; fokus pada pass Before/After yang ringkas dan selalu bidik bagian relevan memakai `selector`, `textTarget`, `route`, `scrollPercent`, `captureScope`, dan `actions`.",
            ).joinToString("\n")
        } else if (isEmergent) {
            listOf(
                "[MODE PREVIEW WEBVIEW LOKAL — DAYTONA VM TIDAK AKTIF]",
                "- Karena Daytona VM belum aktif, Live Preview berjalan di WebView browser lokal Android.",
                "- Paket inti tersedia instan (`react`, `react-dom`, `lucide-react`, `framer-motion`, `clsx`, `tailwind-merge`, `class-variance-authority`). Paket client-side npm lain (mis. `recharts`, `zustand`, `zod`, `date-fns`) juga dapat dimuat otomatis secara dinamis melalui ESM CDN (`esm.sh`), sedangkan paket backend/native (`express`, `better-sqlite3`, `prisma`, `pg`) membutuhkan Daytona VM.",
                "- Jika user meminta screenshot Chromium Desktop/Mobile di VM, jelaskan bahwa fitur tersebut membutuhkan `DAYTONA_API_KEY` diisi di Settings > Koneksi.",
            ).joinToString("\n")
        } else {
            ""
        }

        val codeIntelHint = if (hasCodeIntelToolsInitial) {
            listOf(
                "[FAST SMART CODE INTELLIGENCE AKTIF — GRAPH TRACER & FULL CONTEXT]",
                "- Gunakan `code_trace_feature(featureQuery)` untuk langsung memetakan grafik dependensi penuh sebuah fitur (simbol, import maju/mundur, endpoint `/api/*`, pemanggil lintas file, dan isi kode relevan sekaligus dalam 1 langkah).",
                "- Gunakan `code_read_symbol(path, symbol)` untuk langsung mengambil seluruh isi fungsi/komponen/class secara utuh (meski di file 5.000+ baris) tanpa harus menerka nomor baris berulang kali.",
                "- Gunakan `code_locate`, `code_outline`, dan `code_read_lines(path, startLine, endLine)` / `workspace_read_files` (mendukung hingga 1.500 baris penuh & hingga 16 file per batch) agar membaca tuntas sekali jalan tanpa mengulang.",
            ).joinToString("\n")
        } else {
            ""
        }

        val latestUserMsg = messages.lastOrNull { it.role == "user" }
        val latestUserPrompt = latestUserMsg?.content.orEmpty()
        val hasVisualTarget = latestUserMsg?.visualTarget != null
        val hasImageReference = latestUserMsg?.attachments?.any {
            it.kind == "image" || it.mimeType.startsWith("image/", ignoreCase = true)
        } == true
        val isResumeTurn = !continueFrom.isNullOrBlank() || isContinuationUserText(latestUserPrompt)
        val explicitResetRequested = isExplicitPlanResetText(latestUserPrompt)

        val checkpointStore = WorkspaceCheckpointStore().apply {
            currentWorkspace?.let { ws ->
                hydrateFrom(ws.persistedCheckpoints)
                ensureBaseline(ws)
            }
        }
        fun syncCheckpointsToWorkspace(ws: VirtualWorkspace?): VirtualWorkspace? {
            if (ws == null) return null
            val persisted = checkpointStore.toPersistedList()
            return if (ws.persistedCheckpoints != persisted) {
                ws.copy(persistedCheckpoints = persisted)
            } else {
                ws
            }
        }

        // Emergent.sh VM-First pre-turn setup:
        // 1) If GitHub repo is connected & local workspace is empty -> auto-clone directly inside Daytona VM before Round 0.
        // 2) If building from scratch (non-pure-question) & VM sandbox isn't attached yet -> auto-provision sandbox upfront.
        // 3) If local workspace has unsynced files -> sync them to VM upfront so VM & IDE start 100% aligned.
        val isPureQuestionOnlyTurn = !hasVisualTarget &&
            Regex("""^(apa\s+itu|jelaskan|bagaimana\s+cara|kenapa|mengapa|what\s+is|how\s+does|explain|audit\s+saja|review\s+saja)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(latestUserPrompt.trim()) &&
            !Regex("""\b(buat|buatkan|ubah|edit|perbaiki|fix|bangun|tambah|refactor|clone|klon)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(latestUserPrompt.trim())

        if (isEmergent && daytonaActive && currentWorkspace != null) {
            val wsNow = currentWorkspace
            if (githubProject != null && wsNow.files.isEmpty()) {
                val traceId = StudioFormatUtils.generateId()
                val startedAt = System.currentTimeMillis()
                callbacks.onStatus("Menyiapkan VM & meng-clone ${githubProject.owner}/${githubProject.repo}…")
                callbacks.onToolEvent(
                    ToolTraceItem(
                        id = traceId,
                        name = "sandbox_clone_github",
                        argsSummary = "${githubProject.owner}/${githubProject.repo}@${githubProject.branch}",
                        status = "running",
                        startedAt = startedAt,
                    ),
                )
                val cloneOut = daytonaClient.cloneGitHubIntoSandbox(
                    sandboxId = wsNow.daytonaSandboxId,
                    projectId = wsNow.projectId.orEmpty(),
                    owner = githubProject.owner,
                    repo = githubProject.repo,
                    branch = githubProject.branch,
                    githubToken = settings.githubToken,
                    apiKey = settings.daytonaApiKey,
                    apiUrl = settings.daytonaApiUrl,
                )
                val duration = System.currentTimeMillis() - startedAt
                if (cloneOut.ok) {
                    val baseWs = wsNow.copy(
                        daytonaSandboxId = cloneOut.sandboxId,
                        vmBacked = true,
                        vmTotalFiles = cloneOut.totalFiles,
                    )
                    val clonedWs = WorkspaceEngine.mergeWorkspaceFiles(
                        workspace = baseWs,
                        entries = cloneOut.files,
                        clearDeletedPaths = true,
                        replaceProjectFiles = true,
                    ).copy(vmFileTree = cloneOut.allPaths)
                    checkpointStore.saveCheckpoint("github-clone", clonedWs, autoCreated = true)
                    val syncedCloned = syncCheckpointsToWorkspace(clonedWs) ?: clonedWs
                    currentWorkspace = syncedCloned
                    callbacks.onWorkspaceChanged(syncedCloned)
                    callbacks.onToolEvent(
                        ToolTraceItem(
                            id = traceId,
                            name = "sandbox_clone_github",
                            argsSummary = "${githubProject.owner}/${githubProject.repo}@${githubProject.branch}",
                            status = "done",
                            resultSummary = "VM Clone ${cloneOut.files.size}/${cloneOut.totalFiles} file",
                            durationMs = duration,
                        ),
                    )
                } else {
                    callbacks.onToolEvent(
                        ToolTraceItem(
                            id = traceId,
                            name = "sandbox_clone_github",
                            argsSummary = "${githubProject.owner}/${githubProject.repo}@${githubProject.branch}",
                            status = "error",
                            resultSummary = (cloneOut.message ?: "Clone VM gagal").take(140),
                            durationMs = duration,
                        ),
                    )
                }
            } else if (!isPureQuestionOnlyTurn || wsNow.files.isNotEmpty() || wsNow.deletedPaths.isNotEmpty()) {
                if (wsNow.daytonaSandboxId.isNullOrBlank()) {
                    callbacks.onStatus("Menyiapkan Daytona VM (daytona-large)…")
                    daytonaClient.ensureSandbox(
                        sandboxId = null,
                        projectId = wsNow.projectId.orEmpty(),
                        apiKey = settings.daytonaApiKey,
                        apiUrl = settings.daytonaApiUrl,
                    ).onSuccess { sbId ->
                        var provisionedWs = wsNow.copy(daytonaSandboxId = sbId)
                        if (provisionedWs.files.isNotEmpty() || provisionedWs.deletedPaths.isNotEmpty()) {
                            val (syncedWs, _) = syncWorkspaceWriteThroughToVm(
                                ws = provisionedWs.copy(vmBacked = false),
                                settings = settings,
                                onStatus = { callbacks.onStatus(it) },
                                forceFull = true,
                            )
                            provisionedWs = syncedWs
                        }
                        val syncedCp = syncCheckpointsToWorkspace(provisionedWs) ?: provisionedWs
                        currentWorkspace = syncedCp
                        callbacks.onWorkspaceChanged(syncedCp)
                    }
                } else if (!wsNow.vmBacked && (wsNow.files.isNotEmpty() || wsNow.deletedPaths.isNotEmpty())) {
                    val (syncedWs, _) = syncWorkspaceWriteThroughToVm(
                        ws = wsNow,
                        settings = settings,
                        onStatus = { callbacks.onStatus(it) },
                        forceFull = true,
                    )
                    val syncedCp = syncCheckpointsToWorkspace(syncedWs) ?: syncedWs
                    currentWorkspace = syncedCp
                    callbacks.onWorkspaceChanged(syncedCp)
                }
            }
        }

        val wsAfterSetup = currentWorkspace
        val hasWorkspaceAfterSetup = wsAfterSetup != null && (
            wsAfterSetup.files.isNotEmpty() ||
                wsAfterSetup.vmFileTree.isNotEmpty() ||
                !wsAfterSetup.daytonaSandboxId.isNullOrBlank()
            )
        val hasCodeIntelTools = isEmergent || hasGitHubTools || hasWorkspaceAfterSetup || hasLargeAttachment
        val (isRepoAlreadyClonedInVm, exposeGitHubApiTools) = resolveEmergentToolExposure(
            isEmergent = isEmergent,
            daytonaActive = daytonaActive,
            hasGitHubProject = githubProject != null,
            hasGitHubTools = hasGitHubTools,
            workspace = currentWorkspace,
        )

        val activeDeclarations = JSONArray().apply {
            if (hasCodeIntelTools) buildCodeIntelDeclarations().forEach { put(it) }
            if (exposeGitHubApiTools) buildGitHubDeclarations().forEach { put(it) }
            if (isEmergent) buildWorkspaceDeclarations(daytonaActive = daytonaActive).forEach { put(it) }
            if (isEmergent) buildWebResearchDeclarations().forEach { put(it) }
            if (isEmergent || hasCodeIntelTools) buildSubAgentDeclarations().forEach { put(it) }
            if (isEmergent && daytonaActive) {
                buildDaytonaDeclarations(alreadyCloned = isRepoAlreadyClonedInVm).forEach { put(it) }
            }
        }

        val activePlanHint = if (isEmergent) {
            buildActivePlanSystemSection(
                plan = currentWorkspace?.plan,
                workspace = currentWorkspace,
                isResumeTurn = isResumeTurn,
            )
        } else {
            ""
        }

        val preFlightHints = if (hasCodeIntelTools && latestUserPrompt.isNotBlank() && !isResumeTurn) {
            buildPreFlightCodeHints(
                prompt = latestUserPrompt,
                workspace = currentWorkspace,
                githubProject = githubProject,
                attachmentFiles = attachmentFiles,
                settings = settings,
            )
        } else {
            ""
        }

        val skillRouting = AgentSkillRouter.route(
            builderMode = builderMode,
            latestUserPrompt = latestUserPrompt,
            workspace = currentWorkspace,
            githubProject = githubProject,
            hasVisualTarget = hasVisualTarget,
            hasImageReference = hasImageReference,
        )

        val projectMemorySection = ProjectMemoryEngine.buildMemorySystemSection(currentWorkspace, githubProject)

        val emergentGithubCloneHint = if (
            isEmergent &&
            daytonaActive &&
            githubProject != null &&
            currentWorkspace?.files.isNullOrEmpty() &&
            !isRepoAlreadyClonedInVm
        ) {
            "[ATURAN REPO GITHUB TERHUBUNG — WAJIB CLONE SEBELUM EDIT/DEPLOY]\n" +
                "- Repository `${githubProject.owner}/${githubProject.repo}` (branch `${githubProject.branch}`) sudah terhubung, tetapi file workspace lokal & Daytona VM masih kosong.\n" +
                "- Sebelum membaca sebagian file, mengedit, atau menjalankan preview/build, WAJIB panggil `sandbox_clone_github(owner=\"${githubProject.owner}\", repo=\"${githubProject.repo}\", branch=\"${githubProject.branch}\")` terlebih dahulu agar seluruh codebase tersedia identik di Emergent IDE dan Daytona VM (`~/adam-app`)."
        } else {
            ""
        }

        val sysPrompt = listOfNotNull(
            universalMasterSkill,
            if (isEmergent) emergentAgentSkill else null,
            skillRouting.systemSection.ifBlank { null },
            projectMemorySection.ifBlank { null },
            activePlanHint.ifBlank { null },
            codeIntelHint.ifBlank { null },
            daytonaHint.ifBlank { null },
            emergentGithubCloneHint.ifBlank { null },
            sessionSystemInstruction?.takeIf { it.isNotBlank() } ?: settings.systemInstruction.takeIf { it.isNotBlank() },
            gitHubClient.buildProjectSystemSection(githubProject).ifBlank { null },
            preFlightHints.ifBlank { null },
        ).joinToString("\n\n")

        val workingContents = buildGeminiContents(messages, continueFrom)
        val declarationsEnabled = activeDeclarations.length() > 0

        val readOnlyTools = setOf(
            "code_locate", "code_outline", "code_read_lines",
            "code_read_symbol", "code_trace_feature",
            "workspace_list_files", "workspace_search", "workspace_read_file",
            "workspace_read_files", "workspace_file_outline",
            "github_list_files", "github_search_code", "github_read_file",
            "project_memory_read", "workspace_self_review", "workspace_diff",
        )
        val parallelizableReadOnlyTools = readOnlyTools + setOf(
            "web_search_docs", "web_fetch_url", "delegate_subagent", "sandbox_db_inspect",
        )
        val mutatingTools = setOf(
            "workspace_init_project", "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_patch_files", "workspace_delete_file", "workspace_rollback",
            "generate_web_asset",
            "sandbox_clone_github", "sandbox_install_packages",
        )
        val readCache = HashMap<String, JSONObject>()
        val doomLoopTracker = AgentDoomLoopTracker(mutatingTools)
        val scratchpad = AgentWorkingScratchpad()
        val verificationTracker = BehavioralVerificationTracker()
        var clarificationEmitted = false
        var verifyGateRetries = 0
        var lastVerifyFailureHint: String? = null
        var activeModel = model.ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val maxRounds = if (isEmergent) 28 else if (declarationsEnabled) 14 else 8
        var finalFinishReason: String? = null
        var hitMaxRounds = false
        var hitDoomLoopAbort: String? = null
        var qaPairSeq = 0
        var qaCheckSeq = 0
        val runTag = (System.currentTimeMillis() % 100_000L).toString()
        val toolTurnIndexPairs = mutableListOf<Pair<Int, Int>>() // (modelTurnIdx, userToolRespTurnIdx)

        for (round in 0 until maxRounds) {
            if (!coroutineContext.isActive) throw CancellationException()

            val drainedSteering = steeringMessageDrain?.invoke().orEmpty()
                .map { it.trim() }
                .filter { it.isNotBlank() }
            if (drainedSteering.isNotEmpty()) {
                drainedSteering.forEach { scratchpad.addSteeringDirective(it) }
                callbacks.onStatus("Menerapkan ${drainedSteering.size} arahan Live Steering dari user…")
                val steeringText = buildString {
                    appendLine("[LIVE USER STEERING — PRIORITAS TINGGI]")
                    appendLine("User mengirimkan arahan tambahan saat kamu sedang berjalan. Wajib prioritaskan penyesuaian ini di langkah berikutnya:")
                    drainedSteering.forEachIndexed { idx, dir ->
                        appendLine("${idx + 1}. $dir")
                    }
                }.trim()
                val lastIdx = workingContents.length() - 1
                val lastTurn = if (lastIdx >= 0) workingContents.optJSONObject(lastIdx) else null
                if (lastTurn != null && lastTurn.optString("role") == "user") {
                    val parts = lastTurn.optJSONArray("parts") ?: JSONArray().also { lastTurn.put("parts", it) }
                    parts.put(JSONObject().put("text", steeringText))
                } else {
                    workingContents.put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", steeringText))),
                    )
                }
            }

            val cpList = checkpointStore.listCheckpoints()
            val cpSummary = if (cpList.size > 1) {
                val hasGreen = checkpointStore.hasVerifiedGreenCheckpoint()
                val latest = cpList.last()
                "${cpList.size} snapshot (terakhir: ${latest.id} '${latest.label}'${if (hasGreen) ", tersedia rollback 'last_verified_green'" else ""})"
            } else {
                null
            }
            val scratchpadBlock = scratchpad.renderCompactBlock(cpSummary)

            compactOlderToolTurnsInPlace(
                workingContents = workingContents,
                toolTurnIndexPairs = toolTurnIndexPairs,
                keepRecentToolRounds = 6,
                keepRecentInlineDataRounds = 1,
                keepRecentCodeReadRounds = 12,
                systemInstruction = sysPrompt,
                maxContextTokensBudget = 320_000,
            )
            val roundContents = injectEphemeralScratchpadIntoContents(workingContents, scratchpadBlock)
            val roundTools = if (clarificationEmitted || !declarationsEnabled) null else activeDeclarations

            val result = streamSingleRound(
                targetModel = activeModel,
                apiKeys = apiKeys,
                contents = roundContents,
                systemInstruction = sysPrompt,
                maxOutputTokens = settings.maxOutputTokens,
                includeThoughts = settings.includeThoughts,
                thinkingLevel = settings.thinkingLevel,
                functionDeclarations = roundTools,
                enableGoogleSearch = settings.enableGoogleSearch && roundTools == null,
                enableUrlContext = settings.enableUrlContext && roundTools == null,
                autoFallback = settings.autoFallbackOnOverload,
                fallbackModel = settings.fallbackModel,
                geminiBaseUrl = settings.geminiBaseUrl,
                allowToolStrippingOn400 = !isEmergent,
                callbacks = callbacks,
            )

            if (!result.ok) {
                callbacks.onError(result.errorMessage ?: "Stream Gemini gagal.", result.retryable)
                return@withContext
            }

            activeModel = result.usedModel
            finalFinishReason = result.finishReason

            if (result.functionCalls.isEmpty()) {
                val maxVerifyGateRetries = if (daytonaActive) 3 else 2
                val missingReqs = verificationTracker.missingGateRequirements(daytonaActive, currentWorkspace)
                val shouldEnforceVerifyGate = isEmergent &&
                    !clarificationEmitted &&
                    missingReqs.isNotEmpty() &&
                    !finalFinishReason.equals("MAX_TOKENS", ignoreCase = true) &&
                    verifyGateRetries < maxVerifyGateRetries &&
                    round < maxRounds - 1
                if (shouldEnforceVerifyGate) {
                    verifyGateRetries += 1
                    callbacks.onStatus("Gerbang verifikasi otomatis aktif — memeriksa build & QA sebelum selesai ($verifyGateRetries/$maxVerifyGateRetries)…")
                    val modelTurnParts = if (result.modelPartsJson.length() > 0) {
                        result.modelPartsJson
                    } else {
                        JSONArray().put(JSONObject().put("text", "Menyiapkan ringkasan akhir."))
                    }
                    workingContents.put(
                        JSONObject()
                            .put("role", "model")
                            .put("parts", modelTurnParts),
                    )
                    val lastErrHint = currentWorkspace?.lastBuildError?.takeIf { it.isNotBlank() }
                        ?.let { " Error build terakhir: $it." }
                        ?: lastVerifyFailureHint?.let { " Kegagalan verifikasi terakhir: $it." }
                        ?: ""
                    val gateInstruction = buildString {
                        append("[HARNESS VERIFICATION GATE — PERCOBAAN $verifyGateRetries/$maxVerifyGateRetries] ")
                        append("Kamu baru saja mengubah kode workspace tetapi belum memenuhi syarat verifikasi akhir:")
                        missingReqs.forEachIndexed { idx, req ->
                            append(" (${idx + 1}) $req;")
                        }
                        if (lastErrHint.isNotBlank()) append(lastErrHint)
                        append(" DILARANG mengakhiri respons sebelum verifikasi (`workspace_verify_project`")
                        if (daytonaActive) {
                            append(" serta check test/E2E/visual QA terkait")
                        }
                        append(") mengembalikan hasil lolos.")
                    }
                    workingContents.put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", gateInstruction))),
                    )
                    val emittedVisibleText = (0 until result.modelPartsJson.length()).any { idx ->
                        val p = result.modelPartsJson.optJSONObject(idx)
                        p != null && !p.optBoolean("thought", false) && p.optString("text").isNotEmpty()
                    }
                    if (emittedVisibleText) {
                        callbacks.onDelta("\n\n")
                    }
                    continue
                }
                break
            }

            // Append model turn containing functionCall parts
            val modelTurnIdx = workingContents.length()
            workingContents.put(
                JSONObject()
                    .put("role", "model")
                    .put("parts", result.modelPartsJson),
            )

            val responseParts = JSONArray()

            // Partition functionCalls into contiguous segments so batches of >=2 read-only tools execute in parallel
            val segments = mutableListOf<Pair<Boolean, List<FunctionCallItem>>>()
            for (fc in result.functionCalls) {
                val isWorkerDelegate = fc.name == "delegate_subagent" &&
                    fc.args.optString("role").equals("worker_implementer", ignoreCase = true)
                val isParallelRead = fc.name in parallelizableReadOnlyTools && !isWorkerDelegate
                val lastSeg = segments.lastOrNull()
                if (lastSeg != null && lastSeg.first && isParallelRead) {
                    segments[segments.lastIndex] = true to (lastSeg.second + fc)
                } else {
                    segments.add(isParallelRead to listOf(fc))
                }
            }

            for ((isReadSegment, segCalls) in segments) {
                coroutineContext.ensureActive()
                if (isReadSegment && segCalls.size >= 2) {
                    val wsSnapshot = currentWorkspace
                    val prepItems = segCalls.map { fc ->
                        val toolId = StudioFormatUtils.generateId()
                        val startedAt = System.currentTimeMillis()
                        val initialTrace = ToolTraceItem(
                            id = toolId,
                            name = fc.name,
                            argsSummary = summarizeToolArgs(fc.name, fc.args),
                            status = "running",
                            startedAt = startedAt,
                        )
                        callbacks.onToolEvent(initialTrace)
                        val priorAbort = hitDoomLoopAbort
                        val preDoom = if (priorAbort != null) {
                            DoomLoopDecision(DoomLoopAction.ABORT, priorAbort)
                        } else {
                            doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
                        }
                        val cacheKey = "${fc.name}::${fc.args}"
                        val cachedJson = if (preDoom.action == DoomLoopAction.ALLOW && readOnlyTools.contains(fc.name)) {
                            readCache[cacheKey]
                        } else {
                            null
                        }
                        QuadPrep(fc, initialTrace, startedAt, preDoom, cacheKey, cachedJson)
                    }

                    val batchOutputs: List<AgentToolResult> = coroutineScope {
                        prepItems.map { item ->
                            async(Dispatchers.IO) {
                                when (item.preDoom.action) {
                                    DoomLoopAction.ABORT -> {
                                        AgentToolResult(
                                            false,
                                            JSONObject()
                                                .put("ok", false)
                                                .put("doomLoopAborted", true)
                                                .put("error", item.preDoom.reason)
                                                .put("summary", "Doom-loop dihentikan"),
                                        )
                                    }
                                    DoomLoopAction.FORCE_PIVOT -> {
                                        callbacks.onStatus("Mencegah pengulangan identik pada `${item.fc.name}`…")
                                        AgentToolResult(
                                            false,
                                            JSONObject()
                                                .put("ok", false)
                                                .put("doomLoopBlocked", true)
                                                .put("error", item.preDoom.reason)
                                                .put("summary", "Wajib ubah pendekatan"),
                                        )
                                    }
                                    DoomLoopAction.ALLOW -> {
                                        if (item.cachedJson != null) {
                                            AgentToolResult(true, item.cachedJson)
                                        } else {
                                            executeAgentTool(
                                                name = item.fc.name,
                                                args = item.fc.args,
                                                workspace = wsSnapshot,
                                                githubProject = githubProject,
                                                attachmentFiles = attachmentFiles,
                                                settings = settings,
                                                latestUserPrompt = latestUserPrompt,
                                                isResumeTurn = isResumeTurn,
                                                explicitResetRequested = explicitResetRequested,
                                                qaComparisonGroupOverride = null,
                                                preferredModel = activeModel,
                                                checkpointStore = checkpointStore,
                                                vmBuildPassed = verificationTracker.vmBuildPassedInRun,
                                                onUsage = { usage -> callbacks.onUsage(usage) },
                                                onWorkspaceUpdate = { /* Read-only batch never mutates workspace */ },
                                                onClarification = {},
                                                onPlan = {},
                                                onStatus = { msg -> callbacks.onStatus(msg) },
                                                onToolEvent = { subTrace -> callbacks.onToolEvent(subTrace) },
                                            )
                                        }
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    coroutineContext.ensureActive()

                    prepItems.forEachIndexed { idx, item ->
                        val fc = item.fc
                        val execOutput = batchOutputs[idx]
                        if (item.preDoom.action == DoomLoopAction.ABORT && hitDoomLoopAbort == null) {
                            hitDoomLoopAbort = item.preDoom.reason
                        } else if (item.preDoom.action == DoomLoopAction.ALLOW) {
                            val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOutput.ok)
                            if (postDoom.action == DoomLoopAction.FORCE_PIVOT) {
                                execOutput.json.put("harnessWarning", postDoom.reason)
                                callbacks.onStatus("Mencegah pengulangan gagal — mengarahkan agent ganti strategi…")
                            } else if (postDoom.action == DoomLoopAction.ABORT) {
                                execOutput.json.put("harnessWarning", postDoom.reason)
                                hitDoomLoopAbort = postDoom.reason
                            }
                        }

                        if (readOnlyTools.contains(fc.name) && execOutput.ok) {
                            readCache[item.cacheKey] = execOutput.json
                        }
                        scratchpad.recordToolOutcome(fc.name, fc.args, execOutput, currentWorkspace)
                        verificationTracker.recordToolOutcome(fc.name, fc.args, execOutput, mutatingTools)

                        val duration = System.currentTimeMillis() - item.startedAt
                        val summaryText = execOutput.json.optString("summary")
                            .ifBlank { if (execOutput.ok) "Selesai" else execOutput.json.optString("error", "Gagal") }
                        callbacks.onToolEvent(
                            item.trace.copy(
                                status = if (execOutput.ok) "done" else "error",
                                resultSummary = summaryText.take(140),
                                durationMs = duration,
                            ),
                        )

                        responseParts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject()
                                    .put("name", fc.name)
                                    .put("response", JSONObject().put("result", execOutput.json)),
                            ),
                        )
                    }
                    continue
                }

                for (fc in segCalls) {
                    coroutineContext.ensureActive()
                    val toolId = StudioFormatUtils.generateId()
                    val argsSummary = summarizeToolArgs(fc.name, fc.args)
                    var trace = ToolTraceItem(
                        id = toolId,
                        name = fc.name,
                        argsSummary = argsSummary,
                        status = "running",
                        startedAt = System.currentTimeMillis(),
                    )
                    callbacks.onToolEvent(trace)

                    val prevFilesSnapshot = when (fc.name) {
                        "workspace_write_file", "workspace_patch_file" -> {
                            val singlePath = WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                            if (singlePath.isNotBlank()) mapOf(singlePath to currentWorkspace?.files?.get(singlePath)?.content) else emptyMap()
                        }
                        "workspace_write_files", "workspace_patch_files" -> {
                            val arr = fc.args.optJSONArray("files")
                            buildMap {
                                if (arr != null) {
                                    for (i in 0 until minOf(arr.length(), 16)) {
                                        val p = WorkspaceEngine.normalizeWorkspacePath(arr.optJSONObject(i)?.optString("path").orEmpty())
                                        if (p.isNotBlank()) put(p, currentWorkspace?.files?.get(p)?.content)
                                    }
                                }
                            }
                        }
                        else -> emptyMap()
                    }

                    val cacheKey = "${fc.name}::${fc.args}"
                    val startedAt = System.currentTimeMillis()
                    val qaGroupOverride = if (fc.name == "sandbox_capture_screenshot" && fc.args.optString("comparisonGroup").isBlank()) {
                        val phase = fc.args.optString("phase", "check").trim().lowercase().ifBlank { "check" }
                        val proj = currentWorkspace?.projectId?.takeIf { it.isNotBlank() } ?: "app"
                        when (phase) {
                            "before" -> {
                                qaPairSeq += 1
                                "qa-$proj-$runTag-r$qaPairSeq"
                            }
                            "after" -> {
                                val roundNo = qaPairSeq.coerceAtLeast(1)
                                "qa-$proj-$runTag-r$roundNo"
                            }
                            else -> {
                                qaCheckSeq += 1
                                "qa-$proj-$runTag-chk$qaCheckSeq"
                            }
                        }
                    } else {
                        null
                    }
                    val priorAbort = hitDoomLoopAbort
                    val preDoom = if (priorAbort != null) {
                        DoomLoopDecision(DoomLoopAction.ABORT, priorAbort)
                    } else {
                        doomLoopTracker.checkBeforeExecution(fc.name, fc.args)
                    }
                    val execOutput: AgentToolResult = when (preDoom.action) {
                        DoomLoopAction.ABORT -> {
                            if (hitDoomLoopAbort == null) hitDoomLoopAbort = preDoom.reason
                            AgentToolResult(
                                false,
                                JSONObject()
                                    .put("ok", false)
                                    .put("doomLoopAborted", true)
                                    .put("error", preDoom.reason)
                                    .put("summary", "Doom-loop dihentikan"),
                            )
                        }
                        DoomLoopAction.FORCE_PIVOT -> {
                            callbacks.onStatus("Mencegah pengulangan identik pada `${fc.name}`…")
                            AgentToolResult(
                                false,
                                JSONObject()
                                    .put("ok", false)
                                    .put("doomLoopBlocked", true)
                                    .put("error", preDoom.reason)
                                    .put("summary", "Wajib ubah pendekatan"),
                            )
                        }
                        DoomLoopAction.ALLOW -> {
                            if (readOnlyTools.contains(fc.name) && readCache.containsKey(cacheKey)) {
                                AgentToolResult(true, readCache[cacheKey]!!)
                            } else {
                                executeAgentTool(
                                    name = fc.name,
                                    args = fc.args,
                                    workspace = currentWorkspace,
                                    githubProject = githubProject,
                                    attachmentFiles = attachmentFiles,
                                    settings = settings,
                                    latestUserPrompt = latestUserPrompt,
                                    isResumeTurn = isResumeTurn,
                                    explicitResetRequested = explicitResetRequested,
                                    qaComparisonGroupOverride = qaGroupOverride,
                                    preferredModel = activeModel,
                                    checkpointStore = checkpointStore,
                                    vmBuildPassed = verificationTracker.vmBuildPassedInRun,
                                    onUsage = { usage -> callbacks.onUsage(usage) },
                                    onWorkspaceUpdate = { nextWs ->
                                        val synced = syncCheckpointsToWorkspace(nextWs) ?: nextWs
                                        currentWorkspace = synced
                                        callbacks.onWorkspaceChanged(synced)
                                    },
                                    onClarification = { clar ->
                                        clarificationEmitted = true
                                        callbacks.onClarification(clar)
                                    },
                                    onPlan = { plan ->
                                        callbacks.onPlan(plan)
                                    },
                                    onScreenshotCaptured = { mime, b64, fileName, badge, viewport, group ->
                                        callbacks.onGeneratedImage(
                                            mimeType = mime,
                                            base64Data = b64,
                                            fileName = fileName,
                                            badgeLabel = badge,
                                            viewport = viewport,
                                            comparisonGroup = group,
                                        )
                                    },
                                    onScreenshotCapturedWithMeta = { mime, b64, fileName, badge, viewport, group, qaRoute, qaTarget, qaRoundLabel, qaMetricsSummary ->
                                        callbacks.onGeneratedImage(
                                            mimeType = mime,
                                            base64Data = b64,
                                            fileName = fileName,
                                            badgeLabel = badge,
                                            viewport = viewport,
                                            comparisonGroup = group,
                                            qaRoute = qaRoute,
                                            qaTarget = qaTarget,
                                            qaRoundLabel = qaRoundLabel,
                                            qaMetricsSummary = qaMetricsSummary,
                                        )
                                    },
                                    onStatus = { msg -> callbacks.onStatus(msg) },
                                    onToolEvent = { subTrace -> callbacks.onToolEvent(subTrace) },
                                )
                            }
                        }
                    }
                    coroutineContext.ensureActive()

                    if (fc.name in setOf("workspace_checkpoint", "workspace_verify_project", "workspace_rollback", "workspace_init_project", "sandbox_clone_github")) {
                        val synced = syncCheckpointsToWorkspace(currentWorkspace)
                        if (synced != null && synced != currentWorkspace) {
                            currentWorkspace = synced
                            callbacks.onWorkspaceChanged(synced)
                        }
                    }

                    if (preDoom.action == DoomLoopAction.ALLOW) {
                        val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOutput.ok)
                        if (postDoom.action == DoomLoopAction.FORCE_PIVOT) {
                            execOutput.json.put("harnessWarning", postDoom.reason)
                            callbacks.onStatus("Mencegah pengulangan gagal — mengarahkan agent ganti strategi…")
                        } else if (postDoom.action == DoomLoopAction.ABORT) {
                            execOutput.json.put("harnessWarning", postDoom.reason)
                            hitDoomLoopAbort = postDoom.reason
                        }
                    }

                    scratchpad.recordToolOutcome(fc.name, fc.args, execOutput, currentWorkspace)
                    verificationTracker.recordToolOutcome(fc.name, fc.args, execOutput, mutatingTools)

                    if (fc.name in setOf("workspace_verify_project", "sandbox_check_project", "sandbox_e2e_verify")) {
                        lastVerifyFailureHint = if (execOutput.ok) {
                            null
                        } else {
                            execOutput.json.optString("summary")
                                .ifBlank { execOutput.json.optString("error") }
                                .take(200)
                                .takeIf { it.isNotBlank() }
                        }
                    }

                    if (readOnlyTools.contains(fc.name) && execOutput.ok) {
                        readCache[cacheKey] = execOutput.json
                    }
                    val subAgentStaged = fc.name == "delegate_subagent" && (
                        execOutput.json.optInt("stagedFileCount", 0) > 0 ||
                            execOutput.json.optBoolean("workspaceUpdated", false)
                        )
                    val isDynamicMutating = isActionAwareMutatingToolCall(fc.name, fc.args, mutatingTools)
                    if (isDynamicMutating || fc.name in setOf("project_memory_update", "generate_web_asset", "sandbox_e2e_verify", "sandbox_process_control", "sandbox_start_preview") || subAgentStaged) {
                        val mutatedPaths = GranularReadCacheHelper.extractMutatedPaths(fc.name, fc.args, execOutput)
                        GranularReadCacheHelper.invalidate(readCache, mutatedPaths)
                    }

                    var diffLinesAgg: List<String>? = null
                    var diffAddedAgg = 0
                    var diffRemovedAgg = 0
                    if (execOutput.ok && prevFilesSnapshot.isNotEmpty()) {
                        val combinedDiff = mutableListOf<String>()
                        for ((p, prevContent) in prevFilesSnapshot) {
                            val nextContent = currentWorkspace?.files?.get(p)?.content
                            if (nextContent != null && nextContent != prevContent) {
                                val d = WorkspaceGitEngine.generateUnifiedFileDiff(
                                    path = p,
                                    originalText = prevContent.orEmpty(),
                                    modifiedText = nextContent,
                                    status = if (prevContent == null) "added" else "modified",
                                    maxDisplayLines = if (prevFilesSnapshot.size > 1) 24 else 70,
                                )
                                diffAddedAgg += d.addedLines
                                diffRemovedAgg += d.removedLines
                                if (combinedDiff.size < 72 && d.diffLines.isNotEmpty()) {
                                    combinedDiff.addAll(d.diffLines.take(72 - combinedDiff.size))
                                }
                            }
                        }
                        if (combinedDiff.isNotEmpty()) diffLinesAgg = combinedDiff
                    }

                    val duration = System.currentTimeMillis() - startedAt
                    val summaryText = execOutput.json.optString("summary")
                        .ifBlank { if (execOutput.ok) "Selesai" else execOutput.json.optString("error", "Gagal") }
                    trace = trace.copy(
                        status = if (execOutput.ok) "done" else "error",
                        resultSummary = summaryText.take(140),
                        durationMs = duration,
                        diffLines = diffLinesAgg,
                        diffAdded = diffAddedAgg,
                        diffRemoved = diffRemovedAgg,
                    )
                    callbacks.onToolEvent(trace)

                    responseParts.put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject()
                                .put("name", fc.name)
                                .put("response", JSONObject().put("result", execOutput.json)),
                        ),
                    )
                    execOutput.multimodalImages.forEach { img ->
                        responseParts.put(JSONObject().put("text", img.caption))
                        responseParts.put(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", img.mimeType)
                                    .put("data", img.base64Data),
                            ),
                        )
                    }
                }
            }

            val userToolTurnIdx = workingContents.length()
            workingContents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", responseParts),
            )
            toolTurnIndexPairs.add(modelTurnIdx to userToolTurnIdx)

            if (hitDoomLoopAbort != null) {
                break
            }
            if (clarificationEmitted) {
                // One more round with tools disabled to let model emit a concise intro
                continue
            }
            if (round == maxRounds - 1) {
                hitMaxRounds = true
            }
        }

        val finalSyncedWs = syncCheckpointsToWorkspace(currentWorkspace)
        if (finalSyncedWs != null && finalSyncedWs != currentWorkspace) {
            currentWorkspace = finalSyncedWs
            callbacks.onWorkspaceChanged(finalSyncedWs)
        }

        val currentWsSnapshot = currentWorkspace
        val currentPlanSnapshot = currentWsSnapshot?.plan
        val wroteFilesInRun = verificationTracker.wroteFilesInRun
        val verifiedSuccessfullyInRun = verificationTracker.staticOrBuildVerified
        val missingFinalReqs = verificationTracker.missingGateRequirements(daytonaActive, currentWsSnapshot)
        val verificationRequiredButMissing = missingFinalReqs.isNotEmpty()
        if (!clarificationEmitted && currentPlanSnapshot != null && currentPlanSnapshot.tasks.isNotEmpty()) {
            val allCompleted = currentPlanSnapshot.tasks.all { it.status == "completed" }
            val reconciledTasks = if (!allCompleted && wroteFilesInRun && !verificationRequiredButMissing && !hitMaxRounds && finalFinishReason == "STOP") {
                val activeOnlyOneOrLast = currentPlanSnapshot.tasks.count { it.status == "in_progress" } == 1 &&
                    currentPlanSnapshot.tasks.none { it.status == "pending" }
                if (activeOnlyOneOrLast) {
                    currentPlanSnapshot.tasks.map { t ->
                        if (t.status == "in_progress") t.copy(status = "completed") else t
                    }
                } else {
                    currentPlanSnapshot.tasks
                }
            } else {
                currentPlanSnapshot.tasks
            }
            val nowDone = reconciledTasks.all { it.status == "completed" }
            val targetPlanStatus = when {
                verificationRequiredButMissing -> "verifying"
                nowDone -> "ready"
                reconciledTasks.any { it.status == "failed" } && reconciledTasks.none { it.status == "in_progress" } -> "error"
                else -> currentPlanSnapshot.status
            }
            if (reconciledTasks != currentPlanSnapshot.tasks || targetPlanStatus != currentPlanSnapshot.status) {
                val reconciledPlan = currentPlanSnapshot.copy(
                    tasks = reconciledTasks,
                    status = targetPlanStatus,
                    updatedAt = System.currentTimeMillis(),
                )
                val updatedWs = syncCheckpointsToWorkspace(WorkspaceEngine.updateWorkspacePlan(currentWsSnapshot, reconciledPlan))
                    ?: WorkspaceEngine.updateWorkspacePlan(currentWsSnapshot, reconciledPlan)
                currentWorkspace = updatedWs
                callbacks.onPlan(reconciledPlan)
                callbacks.onWorkspaceChanged(updatedWs)
            }
        }

        val hasGreenHint = if (checkpointStore.hasVerifiedGreenCheckpoint()) {
            " (tersedia pemulihan cepat via checkpoint 'last_verified_green')"
        } else {
            ""
        }
        val finalPlan = currentWorkspace?.plan
        val incompleteTaskCount = finalPlan?.tasks?.count { it.status == "pending" || it.status == "in_progress" } ?: 0
        val doneTaskCount = finalPlan?.tasks?.count { it.status == "completed" } ?: 0
        val totalTaskCount = finalPlan?.tasks?.size ?: 0
        val incompleteInfo: Pair<String, Boolean>? = when {
            clarificationEmitted -> null
            hitDoomLoopAbort != null -> "$hitDoomLoopAbort — silakan koreksi instruksi atau lanjutkan$hasGreenHint." to true
            hitMaxRounds -> {
                val progressHint = if (totalTaskCount > 0) " (progres $doneTaskCount/$totalTaskCount tahap)" else ""
                "Batas $maxRounds langkah agent tercapai$progressHint — siap dilanjutkan." to true
            }
            finalFinishReason.equals("MAX_TOKENS", ignoreCase = true) -> {
                val progressHint = if (totalTaskCount > 0) " pada $doneTaskCount/$totalTaskCount tahap" else ""
                "Respons mencapai batas panjang token$progressHint — siap dilanjutkan." to true
            }
            finalFinishReason == null -> {
                val progressHint = if (totalTaskCount > 0) " pada $doneTaskCount/$totalTaskCount tahap" else ""
                "Stream berhenti sebelum selesai$progressHint — siap dilanjutkan." to true
            }
            isEmergent && verificationRequiredButMissing -> {
                val detailMsg = if (!verifiedSuccessfullyInRun) {
                    "Perubahan kode belum lolos verifikasi akhir (`workspace_verify_project`)$hasGreenHint — siap dilanjutkan untuk verifikasi & perbaikan."
                } else {
                    "Verifikasi lanjutan belum selesai (${missingFinalReqs.firstOrNull().orEmpty()})$hasGreenHint — siap dilanjutkan."
                }
                detailMsg to false
            }
            isEmergent && totalTaskCount > 0 && incompleteTaskCount > 0 -> {
                "Eksekusi berhenti pada $doneTaskCount/$totalTaskCount tahap Emergent Build Plan — siap dilanjutkan." to false
            }
            else -> null
        }

        if (incompleteInfo != null) {
            callbacks.onIncomplete(incompleteInfo.first, incompleteInfo.second)
        }
        callbacks.onFinish(activeModel, finalFinishReason)
    }

    internal fun compactOlderToolTurnsInPlace(
        workingContents: JSONArray,
        toolTurnIndexPairs: List<Pair<Int, Int>>,
        keepRecentToolRounds: Int = 2,
        keepRecentInlineDataRounds: Int = keepRecentToolRounds,
        keepRecentCodeReadRounds: Int = keepRecentToolRounds,
        systemInstruction: String = "",
        maxContextTokensBudget: Int = 120_000,
    ) {
        GeminiContextCompactor.compactToolTurnsWithBudget(
            workingContents = workingContents,
            toolTurnIndexPairs = toolTurnIndexPairs,
            systemInstruction = systemInstruction,
            keepRecentToolRounds = keepRecentToolRounds,
            keepRecentInlineDataRounds = keepRecentInlineDataRounds,
            keepRecentCodeReadRounds = keepRecentCodeReadRounds,
            maxContextTokensBudget = maxContextTokensBudget,
        )
    }

    // =========================================================================
    // Supporting Single-Shot Gemini Helpers
    // =========================================================================

    suspend fun countAttachmentTokensExact(
        model: String,
        attachment: Attachment,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Int? = countAttachmentTokensExactImpl(model, attachment, rawApiKeys, geminiBaseUrl)

    suspend fun generateSingleTurnText(
        prompt: String,
        preferredModel: String,
        rawApiKeys: String,
        maxTokens: Int = 2048,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = generateSingleTurnTextImpl(prompt, preferredModel, rawApiKeys, maxTokens, geminiBaseUrl)

    suspend fun enhancePrompt(
        draft: String,
        rawApiKeys: String,
        model: String,
        demoMode: Boolean = false,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = enhancePromptImpl(draft, rawApiKeys, model, demoMode, geminiBaseUrl)

    suspend fun generateCommitMessage(
        owner: String,
        repo: String,
        branch: String,
        addedPaths: List<String>,
        modifiedPaths: List<String>,
        deletedPaths: List<String>,
        detailMode: Boolean,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = generateCommitMessageImpl(
        owner, repo, branch, addedPaths, modifiedPaths, deletedPaths, detailMode, rawApiKeys, model, geminiBaseUrl
    )

    suspend fun transcribeWavAudio(
        wavBytes: ByteArray,
        rawApiKeys: String,
        model: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
    ): Result<String> = transcribeWavAudioImpl(wavBytes, rawApiKeys, model, geminiBaseUrl)

    suspend fun compactContextIncremental(
        messagesToCompact: List<ChatMessage>,
        existingSummary: String?,
        model: String,
        rawApiKeys: String,
        geminiBaseUrl: String = AppSettings.DEFAULT_GEMINI_BASE_URL,
        onProgress: (String) -> Unit,
    ): Result<String> = compactContextIncrementalImpl(messagesToCompact, existingSummary, model, rawApiKeys, geminiBaseUrl, onProgress)
}

private data class QuadPrep(
    val fc: FunctionCallItem,
    val trace: ToolTraceItem,
    val startedAt: Long,
    val preDoom: DoomLoopDecision,
    val cacheKey: String,
    val cachedJson: JSONObject?,
)

internal fun injectEphemeralScratchpadIntoContents(
    workingContents: JSONArray,
    scratchpadBlock: String,
): JSONArray {
    if (scratchpadBlock.isBlank()) return workingContents
    val copy = JSONArray()
    val len = workingContents.length()
    for (i in 0 until len) {
        val turn = workingContents.optJSONObject(i) ?: continue
        if (i == len - 1 && turn.optString("role") == "user") {
            val origParts = turn.optJSONArray("parts") ?: JSONArray()
            val nextParts = JSONArray()
            for (pIdx in 0 until origParts.length()) {
                nextParts.put(origParts.opt(pIdx))
            }
            nextParts.put(JSONObject().put("text", scratchpadBlock))
            val clonedTurn = JSONObject()
                .put("role", "user")
                .put("parts", nextParts)
            copy.put(clonedTurn)
        } else {
            copy.put(turn)
        }
    }
    val lastTurn = if (len > 0) workingContents.optJSONObject(len - 1) else null
    if (lastTurn == null || lastTurn.optString("role") != "user") {
        copy.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", scratchpadBlock))),
        )
    }
    return copy
}

internal fun isActionAwareMutatingToolCall(
    toolName: String,
    args: JSONObject,
    mutatingTools: Set<String> = setOf(
        "workspace_init_project", "workspace_write_file", "workspace_write_files",
        "workspace_patch_file", "workspace_patch_files", "workspace_delete_file", "workspace_rollback",
        "generate_web_asset",
        "sandbox_clone_github", "sandbox_install_packages",
    ),
): Boolean {
    if (toolName == "sandbox_run_command") {
        val cmd = args.optString("command", "")
        return cmd.isNotBlank() && !isReadOnlySandboxCommand(cmd)
    }
    if (toolName in mutatingTools) return true
    return when (toolName) {
        "sandbox_sync_vm" -> args.optString("direction", "pull").trim().lowercase() == "pull"
        "sandbox_env" -> args.optString("action", "list").trim().lowercase() in setOf("set", "unset")
        "sandbox_git" -> args.optString("action", "status").trim().lowercase() == "checkout"
        else -> false
    }
}

internal fun updateVerifiedStateAfterTool(
    currentVerified: Boolean,
    toolName: String,
    args: JSONObject,
    ok: Boolean,
    mutatingTools: Set<String> = setOf(
        "workspace_init_project", "workspace_write_file", "workspace_write_files",
        "workspace_patch_file", "workspace_patch_files", "workspace_delete_file", "workspace_rollback",
        "generate_web_asset",
        "sandbox_clone_github", "sandbox_install_packages",
    ),
): Boolean {
    if (ok && isActionAwareMutatingToolCall(toolName, args, mutatingTools)) {
        return false
    }
    return when (toolName) {
        "workspace_verify_project" -> ok
        "sandbox_e2e_verify" -> if (!ok) false else currentVerified
        "sandbox_check_project" -> {
            val checkType = args.optString("checkType", "all").trim().lowercase()
            when {
                !ok -> false
                checkType in setOf("all", "build", "") -> true
                else -> currentVerified
            }
        }
        else -> currentVerified
    }
}

internal fun resolveEmergentToolExposure(
    isEmergent: Boolean,
    daytonaActive: Boolean,
    hasGitHubProject: Boolean,
    hasGitHubTools: Boolean,
    workspace: VirtualWorkspace?,
): Pair<Boolean, Boolean> {
    val isRepoAlreadyClonedInVm = hasGitHubProject &&
        workspace?.vmBacked == true &&
        (workspace.files.isNotEmpty() || workspace.vmFileTree.isNotEmpty())
    val exposeGitHubApiTools = hasGitHubTools && !(isEmergent && daytonaActive)
    return isRepoAlreadyClonedInVm to exposeGitHubApiTools
}
