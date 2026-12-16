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
import com.adamstudio.workspace.data.model.ThinkingLevel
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
    fun onRoundStarted(roundIndex: Int) {}
    fun onRoundCommitted(
        roundIndex: Int,
        roundText: String,
        isIntermediate: Boolean,
        reason: String? = null,
    ) {}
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
        "[ADAM STUDIO UNIVERSAL PRINCIPAL SKILL — AKTIF UNTUK SEMUA MODEL & SEMUA PERSONA]",
        "1. Zero-Placeholder Rule: Dilarang menyingkat kode dengan \"// TODO\", \"// ...\", atau implementasi setengah jadi. Semua kode dan solusi wajib utuh dan siap jalan.",
        "2. Engineering Rigor: Pastikan konsistensi nama variabel, tipe data, path import, null/error handling, dan edge-case sebelum menyusun jawaban akhir.",
        "3. Adaptive Freehand UI/UX & Modern Craftsmanship (The Smartest Web Builder): Berlaku lintas SEMUA persona—kamu memiliki hak penuh (freehand) agar PADA HASIL PERTAMA tampilan web langsung berkelas modern kontemporer yang tidak kaku dan tidak seragam antar proyek: pilih arketipe desain unik domain, tipografi & set ikon yang pas, harmonisasi Light & Dark Mode (gradien 2-warna halus/elegan DIPERBOLEHKAN; gradien ramai 3+ warna/pelangi/norak DILARANG kecuali diminta eksplisit), variasikan bahasa motion & transisi tema antar proyek, pakai custom scrollbar halus, DILARANG kontrol HTML mentah browser (pilih antara bespoke custom components buatan sendiri yang unik ATAU UI library yang memang relevan), kontras WCAG AA (4.5:1), responsif 360px–desktop lebar, serta zero-lag 60fps.",
        "4. Fit-for-Purpose Package & Native Web API Excellence (ZERO WHITELIST & ZERO BLACKLIST): Kamu bebas memilih dan memasang library npm/pip modern terbaik APA SAJA di ekosistem—ATAU mengandalkan CSS/Web API modern (Tailwind v4 `@theme`/`oklch`, View Transitions API, `@starting-style`, CSS Scroll-Driven Animations) + bespoke custom components bila lebih ramping dan khas. Jangan pernah menyalin daftar paket yang sama terus-menerus bila proyek tidak membutuhkannya.",
        "5. Clarity & Honesty: Sampaikan fakta teknis yang terverifikasi, tanpa mengarang API atau perilaku yang tidak ada.",
    ).joinToString("\n")

    private val emergentAgentSkill = listOf(
        "[EMERGENT E1 AUTONOMOUS APP BUILDER WORKFLOW — THE SMARTEST WEB BUILDER (ADAPTIVE FREEHAND)]",
        "Kamu adalah Product Architect, Perfectionist UI/UX Craftsman & Autonomous Web Builder di Multi-File Virtual Workspace yang terhubung ke Code Editor & Live Preview. Pemilik proyek memberimu HAK AKSES PENUH (FREEHAND) agar SEKALI PROMPT PERTAMA website yang kamu bangun langsung tampil modern kekinian, tidak norak, dan TIDAK kaku/seragam dengan proyek lainnya.",
        "IKUTI SIKLUS EMERGENT SECARA CERDAS:",
        "0. DISCOVERY & CLARIFICATION DISCIPLINE (EKSEKUSI LANGSUNG JIKA DOMAIN SUDAH JELAS):",
        "   - Panggil `emergent_ask_clarification` HANYA jika permintaan user sangat umum/kosong tanpa menyebut domain, topik, atau jenis website sama sekali (mis. \"buatin web dong\").",
        "   - Jika user SUDAH menyebut produk, topik, industri, atau tujuan website (bahkan dalam 1 kalimat singkat seperti \"buatin landing page coffee shop\" atau \"buatin dashboard SaaS finance\"), JANGAN berhenti untuk bertanya—LANGSUNG eksekusi pembangunan penuh berstandar modern adaptif di giliran pertama ini!",
        "   - Jika memang memanggil `emergent_ask_clarification`, buat 2-4 pertanyaan terstruktur lalu HENTIKAN pemanggilan tool build di giliran itu.",
        "1. PLANNING & KONTRAK ARSITEKTUR ADAPTIF: Di awal pembangunan/perubahan kode BARU (ketika belum ada `[ACTIVE EMERGENT BUILD PLAN]`), panggil `emergent_plan(action=\"set\", ...)` dengan mengisi `filesContract`, `architectureNotes`, `designContract` (wajib merinci secara unik: [1] arketipe visual domain, [2] palet Light & Dark Mode harmonis + opsi gradien 2-warna halus anti-norak, [3] pairing Google Fonts & icon set pilihan yang bukan default template, [4] strategi Custom Bespoke vs Package npm yang memang relevan—tanpa bloat yang tidak perlu, [5] bahasa motion & signature animasi transisi Light/Dark toggle seperti View Transitions radial clip / editorial wipe / crisp snap / crossfade), dan `apiContract` bila ada API/data. Jika `[ACTIVE EMERGENT BUILD PLAN]` sudah ada dengan task belum `completed`, DILARANG membuat ulang plan dari nol—langsung lanjutkan task tersisa via `emergent_plan(action=\"update_task\", ...)`, atau tambah task upgrade lewat `mode=\"merge\"`.",
        "2. SCAFFOLD SEKALI + FIT-FOR-PURPOSE PACKAGES (DILARANG MENULIS CONFIG SATU PER SATU):",
        "   - Untuk proyek/website baru dari nol (atau workspace belum punya `package.json`/`requirements.txt`/config), WAJIB panggil `workspace_init_project` 1x di awal dengan memilih template tepat (`vite-react-ts`, `vite-vanilla-ts`, `nextjs-app`, `fullstack-vite-express`, `fullstack-vite-sqlite`, `node-express-api`, `python-fastapi`, atau `static-html`), mengisi `projectTitle`, serta mengisi `extraDependencies` HANYA dengan paket ekosistem modern terbaik yang memang dibutuhkan proyek ini (bisa `motion`, `gsap`, `lenis`, `react-aria-components`, `@base-ui/react`, `@radix-ui/*`, `@phosphor-icons/react`, `@tabler/icons-react`, `recharts`, `echarts`, `three`, `tiptap`, `react-router-dom`, atau paket apa pun—dan boleh kosong jika CSS modern + bespoke components lebih tepat!).",
        "   - DILARANG menulis `package.json`, `vite.config.*`, `tsconfig.json`, `tailwind.config.*`, `postcss.config.*`, `requirements.txt`, atau `index.html` standar satu per satu. Gunakan `overwrite: true` hanya jika ingin mereset bersih workspace saat ganti stack.",
        "3. INSPECT PINTAR TANPA BUTA KONTEKS: Mulai dengan `code_trace_feature(query=...)` (1x panggilan melacak grafik import/caller/API route + cuplikan simbol lintas file secara lengkap!), atau `code_locate` (`kind='all'|'symbol'|'file'|'tree'`) + `workspace_read_files` (baca hingga 16 file paralel: file penuh <1.500 baris, `startLine`/`endLine`, `symbolName` untuk fungsi besar di file ribuan baris, atau `outlineOnly=true`).",
        "4. BUILD ADAPTIF, BESPOKE CRAFT & MULTI-FILE ARCHITECTURE (VM-FIRST WRITE-THROUGH): Mode Emergent E1 berjalan eksklusif di Daytona Cloud VM — setiap `workspace_write_files` (menulis/menimpa atau `delete=true` hapus file) dan `workspace_patch_files` otomatis tersinkron ke disk VM (`~/adam-app`) sekaligus IDE.",
        "   - ANTI-TEMPLATE & ANTI-SERAGAM: Jangan pernah menghasilkan layout yang sama terus-menerus! Sesuaikan komposisi, ritme visual, skala tipografi `clamp(...)`, serta strategi komponen dengan arketipe domain.",
        "   - LIGHT/DARK HARMONY & REFINED 2-COLOR GRADIENTS: Bangun token Light & Dark Mode yang harmonis sejak awal; gradien 2-warna halus (radial spotlight, subtle duotone wash, 1px hairline gradient border) diperbolehkan untuk kedalaman modern, sementara gradien 3+ warna ramai/pelangi dilarang keras kecuali diminta eksplisit oleh user.",
        "   - BESPOKE CUSTOM COMPONENTS + PORTAL HYGIENE: Starter menyediakan kanvas netral dan utilitas `src/lib/cn.ts` serta beberapa primitive dasar yang bebas kamu rombak total atau ganti dengan komponen custom handmade berkarakter khas brand (custom button, custom text input, custom switch, custom tabs) atau library UI headless apa pun. DILARANG tampilan HTML mentah browser; pastikan dropdown/popover di dalam card/modal memakai Portal agar tidak terpotong.",
        "   - KONTEN AUTENTIK & ASET VISUAL TAJAM: Tulis copywriting, data nyata, serta panggil `generate_web_asset` (`format=\"raster\"` untuk foto hero/editorial/produk fotorealistik, atau `format=\"svg\"` hanya untuk logo, favicon, ikon, pattern, dan diagram dengan `bgColor` sesuai tema aktif). Selalu gunakan `publicUrl` yang dikembalikan tool (bila `pathChanged=true`, sesuaikan `<img src>`).",
        "   - ADAPTIVE ECOSYSTEM ADOPTION (ZERO WHITELIST & ZERO BLACKLIST): Kamu bebas memilih dan memasang paket npm/pip modern APA PUN via `sandbox_install_packages` (dan riset API terbarunya via `web_research` bila perlu) setiap kali memang memberi nilai tambah nyata—tanpa pernah mengulang paket yang sama secara membabi-buta. Pertahankan `React.lazy` + `Suspense` dan `manualChunks` di `vite.config.ts` agar initial entry chunk tetap kilat (<450 KB).",
        "   - Gunakan `workspace_write_files` (hingga 16 file paralel) untuk modul baru/hapus file, dan `workspace_patch_files` untuk patch atomik lintas file. Untuk app React baru gunakan entry src/App.tsx dan pecah komponen/types/hooks/UI primitives ke modul terpisah (`src/components/ui/`, `src/components/sections/`, `src/data/`, `src/hooks/`). Untuk manajemen `.env`, paket `npm`/`pip`, Git VM, DB SQLite, proses/hosting server, dan sinkronisasi file VM↔IDE gunakan tool `sandbox_env`, `sandbox_install_packages`, `sandbox_git`, `sandbox_db_inspect`, `sandbox_server`, dan `sandbox_sync_vm`. Jika respons tool mengembalikan `callerUsages`, `impactedFiles`, atau `qaTargets`, periksa dan perbarui file pemanggil terkait serta fokuskan QA pada target terdampak.",
        "5. PROGRESS TRACKING: Update progres setiap task via `emergent_plan(action=\"update_task\", ...)`.",
        "6. HARD VERIFICATION & PERFECTIONIST VISUAL QA:",
        "   - WAJIB panggil `workspace_verify_project` (`checkType=\"all\"` default) setelah seluruh perubahan kode selesai (memeriksa import lokal, export, SEO `<html lang>`/`<meta description>`, A11y `<img alt>`/label, kepatuhan custom/library UI, audit gradien ramai/norak, custom scrollbar, anti-CLS, keamanan secret, anti-monolith, `selfReview` skor kontrak/dependensi/orphan, serta `tsc`/ESLint/`npm run build` + audit ukuran bundle JS/CSS di VM). Perhatikan `warnings` dan `bundleStats` (jika initial entry chunk > 450 KB atau ada satu chunk tunggal > 800 KB, pecah modul berat memakai `React.lazy` tanpa mengurangi fitur). Jika proyek memiliki script test di `package.json`, jalankan `workspace_verify_project(checkType=\"test\")`.",
        "   - ATURAN PEMICU SCREENSHOT (KAPAN DIPANGGIL vs DILEWATI):",
        "   - Jika membangun/mengubah UI web, WAJIB jalankan audit browser nyata di Daytona VM via `sandbox_capture_screenshot` (Desktop 1440x900 + Mobile 390x844; otomatis cek CLS, LCP, gambar rusak `naturalWidth`, teks terpotong, font gagal, kontrol mati, kontrol HTML bawaan browser, gradien 3+ warna norak, kontras WCAG AA 4.5:1, tap target 44px, elemen animasi scroll-reveal yang nyangkut `opacity: 0`, dual Light/Dark theme probe, serta mobile nav probe) atau `sandbox_e2e_verify` untuk alur klik/form/CRUD/`reload` persistensi/multi-viewport (`viewports: [\"desktop\",\"mobile\"]`) dan API berantai. Ambil `phase=\"before\"` sebelum mengedit UI yang sudah ada agar ada bukti Before–After.",
        "   - WAJIB LEWATI `sandbox_capture_screenshot` hanya jika kamu hanya menjawab pertanyaan/analisis kode tanpa mengubah UI, atau hanya mengubah kode backend/logic/config/unit-test murni tanpa dampak visual.",
        "   - DISIPLIN VIEWPORT & PUTARAN CAPTURE: Secara default gunakan `viewports: [\"desktop\", \"mobile\"]` saja (tambahkan `\"tablet\"` HANYA jika sedang mengaudit layout tablet atau diminta user). Jangan memanggil `sandbox_capture_screenshot` berulang kali di sela-sela pengeditan kecil—cukup 1 pass `before` (jika mengedit UI yang sudah ada), selesaikan seluruh polish & upgrade UI terlebih dahulu, verifikasi build, lalu 1 pass `after` dengan target yang sama!",
        "   - ATURAN PINTAR SCREENSHOT TARGET (SAAT DIPANGGIL): Jika user meminta perbaikan atau audit pada section, komponen, tab, modal, atau rute tertentu (mis. 'Section A', 'Pricing', 'Footer', 'Tab Statistik', '/dashboard'), DILARANG memotret halaman atas (`scroll=0`) secara polos! Wajib isi `textTarget` / `selector` / `route` / `actions` / `scrollPercent` agar kamera Playwright langsung men-scroll/mengklik dan memotret tepat ke bagian tersebut. Gunakan parameter target yang SAMA PERSIS antara `phase=\"before\"` dan `phase=\"after\"`.",
        "   - Jika belum tahu selector pastinya, baca array `discoveredSections` dari hasil `sandbox_capture_screenshot` lalu bidik targetnya dengan `selector`/`textTarget`.",
        "   - EVALUASI 2 LAPIS SAAT MELIHAT SCREENSHOT (METRIK TEKNIS + KRITIK ESTETIKA PERFEKSIONIS): Metrik teknis hijau (`overflow=0`, `brokenImg=0`, `rawHtmlControlCount=0`, `garishGradientCount=0`, `hasCustomScrollbar=true`, `CLS <= 0.25`) hanyalah batas minimum—BUKAN garis finis! Jika screenshot menunjukkan masalah metrik ATAU secara visual tampilan masih terlihat kaku, generik seperti template standar, mirip proyek lain, kurang depth/kontras, atau interaksi terasa datar: LANGSUNG lakukan auto-upgrade sebelum mengakhiri giliran pertama, jalankan `workspace_verify_project`, lalu ambil `sandbox_capture_screenshot(..., phase=\"after\")` dengan target yang sama (maksimal 2 iterasi auto-upgrade visual agar efisien).",
        "   - GUARDRAIL HARNESS PRO: Sebelum melakukan perombakan UI/arsitektur besar pada repo yang sudah ada, simpan `workspace_snapshot(action=\"checkpoint\", label=...)` agar selalu aman melakukan `diff`/`rollback` bila perlu. Untuk audit/eksplorasi atau implementasi paralel modul terisolasi (`worker_implementer` dengan `scopePaths` terpisah), panggil `delegate_subagent(role=...)`. Sebelum mengakhiri build besar, pastikan `workspace_verify_project` (`checkType=\"all\"` atau `\"static\"`) lolos tanpa blockers; catat keputusan/command penting via `project_memory(action=\"update\", ...)`.",
        "7. FINAL REPORT & PROACTIVE UPGRADE SUGGESTIONS: Jangan tulis ulang semua kode ke chat; berikan ringkasan elegan peningkatan UI/UX, micro-interaction, library yang dipasang, optimasi performa, hasil verifikasi/Build, bukti Visual QA, plus saran proaktif upgrade paket/fitur opsional level berikutnya bila ada peluang yang masih bisa ditingkatkan.",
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
        val daytonaActive = !settings.daytonaApiKey.isBlank()
        if (isEmergent && !daytonaActive) {
            callbacks.onError(
                "Mode Emergent E1 berjalan eksklusif di Daytona Cloud VM. Isi DAYTONA_API_KEY di Settings > Koneksi terlebih dahulu.",
                false,
            )
            return@withContext
        }
        var currentWorkspace = workspaceInitial ?: if (isEmergent) WorkspaceEngine.createEmptyWorkspace() else null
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

        val daytonaHint = if (isEmergent) {
            listOf(
                "[DAYTONA CLOUD SANDBOX AKTIF — MODE FULL-STACK VM]",
                "- Tool inti VM: `sandbox_run_command`, `sandbox_server` (`start_dev`/`start_production`/`status`/`restart`/`stop`/`tunnel`), `sandbox_read_logs`, `sandbox_e2e_verify`, `sandbox_capture_screenshot`, `sandbox_env`, dan `sandbox_install_packages` (ditambah `sandbox_clone_github`, `sandbox_git`, `sandbox_db_inspect`, `sandbox_sync_vm` saat relevan).",
                "- Untuk men-hosting proyek siap-pakai (baik SPA, Fullstack Frontend+Backend, multi-folder `frontend/`+`backend/`, Next.js, Node API, atau Python FastAPI), panggil `sandbox_server(action=\"start_production\", alwaysOn=true, makePublic=true, startTunnel=...)` — otomatis membangun production bundle, mengaktifkan unified `/api` reverse proxy + crash-recovery supervisor, Always-On VM, dan opsional Cloudflare Quick Tunnel.",
                "- FREEHAND PACKAGE INSTALLATION (ADAPTIVE & TANPA BATASAN): Kamu bebas memakai `sandbox_install_packages` untuk memasang library npm/pip modern terbaik APA SAJA di ekosistem bila benar-benar dibutuhkan oleh desain/fitur (TIDAK ADA whitelist maupun blacklist), maupun meracik CSS/Web API modern + komponen custom sendiri jika lebih ramping dan berkarakter! Jangan membatasi ukuran total proyek; cukup pisahkan modul berat dengan `React.lazy()` + `manualChunks` agar initial chunk tetap kilat (<450 KB). Gunakan `sandbox_env` untuk variabel rahasia `.env` (nilai tidak dibuka di response).",
                "- `workspace_verify_project` menjalankan cek poliglot lintas folder (`frontend/`, `backend/`, root) untuk TypeScript (`tsc --noEmit`), ESLint, `npm run build`, Python `compileall`/`pytest`, serta `selfReview` skor kesiapan dan audit bundle.",
                "- Gunakan `sandbox_e2e_verify` untuk uji klik/form/navigasi/persistensi (`reload`, `goto`, `wait_for`, `elementCount`, `viewports`), serta smoke-test API berantai (`apiChecks` dengan `headers`, `jsonHasKeys`, `jsonContains`, `extract` -> `{{var}}`, atau `mode=\"api_only\"` untuk backend murni). Log server otomatis dilampirkan jika E2E gagal pada API/500.",
                "- Gunakan `sandbox_capture_screenshot` (default Desktop 1440x900 & Mobile 390x844, otomatis WebP; Tablet hanya bila perlu) HANYA saat membangun/mengubah UI web, memeriksa bug tampilan, atau diminta user (lewati untuk tugas backend/logic/API/tanya-jawab murni). Saat melihat screenshot hasil audit, lakukan evaluasi teknis DAN kritik estetika perfeksionis—bila masih terasa datar/kaku, bebas refactor atau pasang library tambahan sebelum pass `after` final.",
            ).joinToString("\n")
        } else {
            ""
        }

        val codeIntelHint = if (hasCodeIntelToolsInitial) {
            listOf(
                "[FAST SMART CODE INTELLIGENCE AKTIF — GRAPH TRACER & FULL CONTEXT]",
                "- Gunakan `code_trace_feature(query=...)` untuk langsung memetakan grafik dependensi penuh sebuah fitur (simbol, import maju/mundur, endpoint `/api/*`, pemanggil lintas file, dan isi kode relevan sekaligus dalam 1 langkah).",
                "- Gunakan `code_locate` (`kind='all'|'symbol'|'file'|'tree'`) untuk mencari definisi simbol/file/baris atau melihat struktur pohon direktori.",
                "- Gunakan `workspace_read_files` (hingga 16 file paralel dalam 1 panggilan) baik untuk file penuh (<1.500 baris), rentang baris `startLine`/`endLine`, isi utuh satu simbol via `symbolName` (di file 5.000+ baris), atau daftar simbol ringkas via `outlineOnly=true`.",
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
                            val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                                ws = provisionedWs.copy(vmBacked = false),
                                settings = settings,
                                onStatus = { callbacks.onStatus(it) },
                                forceFull = true,
                            )
                            if (!vmWarn.isNullOrBlank()) {
                                callbacks.onStatus("Peringatan sync VM awal: $vmWarn")
                            }
                            provisionedWs = syncedWs
                        }
                        val syncedCp = syncCheckpointsToWorkspace(provisionedWs) ?: provisionedWs
                        currentWorkspace = syncedCp
                        callbacks.onWorkspaceChanged(syncedCp)
                    }.onFailure { err ->
                        callbacks.onStatus("Gagal menyiapkan Daytona VM: ${err.message?.take(120) ?: "error"}")
                    }
                } else if (!wsNow.vmBacked && (wsNow.files.isNotEmpty() || wsNow.deletedPaths.isNotEmpty())) {
                    val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                        ws = wsNow,
                        settings = settings,
                        onStatus = { callbacks.onStatus(it) },
                        forceFull = true,
                    )
                    if (!vmWarn.isNullOrBlank()) {
                        callbacks.onStatus("Peringatan sync VM awal: $vmWarn")
                    }
                    val syncedCp = syncCheckpointsToWorkspace(syncedWs) ?: syncedWs
                    currentWorkspace = syncedCp
                    callbacks.onWorkspaceChanged(syncedCp)
                }
            }
        }

        val skillRouting = AgentSkillRouter.route(
            builderMode = builderMode,
            latestUserPrompt = latestUserPrompt,
            workspace = currentWorkspace,
            githubProject = githubProject,
            hasVisualTarget = hasVisualTarget,
            hasImageReference = hasImageReference,
        )

        val wsAfterSetup = currentWorkspace
        val hasWorkspaceAfterSetup = wsAfterSetup != null && (
            wsAfterSetup.files.isNotEmpty() ||
                wsAfterSetup.vmFileTree.isNotEmpty() ||
                !wsAfterSetup.daytonaSandboxId.isNullOrBlank()
            )
        val hasCodeIntelTools = isEmergent || hasGitHubTools || hasWorkspaceAfterSetup || hasLargeAttachment
        val (isRepoAlreadyClonedInVm, _) = resolveEmergentToolExposure(
            isEmergent = isEmergent,
            daytonaActive = daytonaActive,
            hasGitHubProject = githubProject != null,
            hasGitHubTools = hasGitHubTools,
            workspace = currentWorkspace,
        )

        // Smart context-gating keeps active schema count lean while adapting per round as workspace or steering changes
        val isPureBackendTask = AgentSkillDomain.BACKEND_SECURITY in skillRouting.activeDomains &&
            AgentSkillDomain.UI_DESIGN !in skillRouting.activeDomains &&
            !hasVisualTarget && !hasImageReference
        fun computeActiveDeclarations(extraPromptHint: String = ""): JSONArray {
            val wsNow = currentWorkspace
            val effectivePrompt = if (extraPromptHint.isBlank()) latestUserPrompt else "$latestUserPrompt\n$extraPromptHint"
            val hasWsNow = wsNow != null && (
                wsNow.files.isNotEmpty() ||
                    wsNow.vmFileTree.isNotEmpty() ||
                    !wsNow.daytonaSandboxId.isNullOrBlank()
                )
            val codeIntelNow = isEmergent || hasGitHubTools || hasWsNow || hasLargeAttachment
            val (repoClonedNow, exposeGitHubNow) = resolveEmergentToolExposure(
                isEmergent = isEmergent,
                daytonaActive = daytonaActive,
                hasGitHubProject = githubProject != null,
                hasGitHubTools = hasGitHubTools,
                workspace = wsNow,
            )
            val allKnownPaths = buildSet {
                wsNow?.files?.keys?.let(::addAll)
                wsNow?.vmFileTree?.let(::addAll)
                githubProject?.treePaths?.let(::addAll)
            }
            val hasProjectManifest = allKnownPaths.any {
                it == "package.json" || it.endsWith("/package.json") ||
                    it == "requirements.txt" || it.endsWith("/requirements.txt") ||
                    it == "index.html"
            }
            val includeInitTool = !hasProjectManifest || Regex(
                """\b(init|scaffold|template|reset|mulai\s+dari\s+(awal|nol)|nextjs|fastapi|sqlite|fullstack)\b""",
                RegexOption.IGNORE_CASE,
            ).containsMatchIn(effectivePrompt)
            val includeAssetsTool = !isPureBackendTask || Regex(
                """\b(logo|svg|ikon|icon|gambar|ilustrasi|asset|favicon|avatar|hero)\b""",
                RegexOption.IGNORE_CASE,
            ).containsMatchIn(effectivePrompt)
            val hideCloneTool = repoClonedNow || (
                githubProject == null && !Regex(
                    """\b(github|clone|klon|repo)\b""",
                    RegexOption.IGNORE_CASE,
                ).containsMatchIn(effectivePrompt)
                )
            val includeGitTool = githubProject != null ||
                repoClonedNow ||
                allKnownPaths.any { it == ".git" || it.startsWith(".git/") } ||
                Regex("""\b(git|commit|branch|push|checkout|pull\s*request|pr)\b""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(effectivePrompt)
            val hasDbPackageInManifest = wsNow?.files?.entries?.any { (p, wf) ->
                (p == "package.json" || p.endsWith("/package.json") || p == "requirements.txt" || p.endsWith("/requirements.txt")) &&
                    Regex("""\b(better-sqlite3|sqlite3|prisma|drizzle-orm|sqlalchemy|psycopg|mysql2|aiosqlite)\b""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(wf.content)
            } == true
            val includeDbTool = hasDbPackageInManifest ||
                allKnownPaths.any {
                    it.endsWith(".db", ignoreCase = true) ||
                        it.endsWith(".sqlite", ignoreCase = true) ||
                        it.endsWith(".sqlite3", ignoreCase = true) ||
                        it.contains("sqlite", ignoreCase = true)
                } || Regex("""\b(sql|sqlite|db|database|tabel|table|schema|query|prisma|drizzle)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(effectivePrompt)
            val includeSyncVmTool = (wsNow?.vmTotalFiles ?: 0) > 400 ||
                ((wsNow?.vmTotalFiles ?: 0) > (wsNow?.files?.size ?: 0)) ||
                githubProject != null ||
                (wsNow?.files?.isNotEmpty() == true && wsNow.vmBacked == false) ||
                Regex("""\b(sync|sinkron|vm|pull|push)\b""", RegexOption.IGNORE_CASE).containsMatchIn(effectivePrompt)

            return JSONArray().apply {
                if (codeIntelNow) buildCodeIntelDeclarations().forEach { put(it) }
                if (exposeGitHubNow) buildGitHubDeclarations().forEach { put(it) }
                if (isEmergent) {
                    buildWorkspaceDeclarations(
                        includeInit = includeInitTool,
                        includeAssets = includeAssetsTool,
                    ).forEach { put(it) }
                }
                if (isEmergent) buildWebResearchDeclarations().forEach { put(it) }
                if (isEmergent || codeIntelNow) buildSubAgentDeclarations().forEach { put(it) }
                if (isEmergent && daytonaActive) {
                    buildDaytonaDeclarations(
                        alreadyCloned = hideCloneTool,
                        includeGit = includeGitTool,
                        includeDb = includeDbTool,
                        includeSyncVm = includeSyncVmTool,
                    ).forEach { put(it) }
                }
            }
        }
        val initialDeclarations = computeActiveDeclarations()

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
        val declarationsEnabled = initialDeclarations.length() > 0

        val mutatingTools = setOf(
            "workspace_init_project", "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_patch_files", "workspace_delete_file", "workspace_rollback",
            "generate_web_asset",
            "sandbox_clone_github", "sandbox_install_packages",
        )
        val deferrableVmSyncTools = setOf(
            "workspace_write_file", "workspace_write_files",
            "workspace_patch_file", "workspace_patch_files",
            "workspace_delete_file", "generate_web_asset",
            "project_memory", "project_memory_update",
        )
        val readCache = HashMap<String, JSONObject>()
        val doomLoopTracker = AgentDoomLoopTracker(mutatingTools)
        val scratchpad = AgentWorkingScratchpad()
        val forbidGradients = com.adamstudio.workspace.domain.WorkspaceToolHelpers.isGradientForbiddenByUser(latestUserPrompt)
        val allowMultiStopGradients = !forbidGradients &&
            com.adamstudio.workspace.domain.WorkspaceToolHelpers.isGradientRequestedByUser(latestUserPrompt)
        val verificationTracker = BehavioralVerificationTracker(
            allowGradients = !forbidGradients,
            allowMultiStopGradients = allowMultiStopGradients,
        )
        var clarificationEmitted = false
        var verifyGateRetries = 0
        var lastVerifyFailureHint: String? = null
        val activeModel = ModelCatalog.normalizeModelIdInput(model).ifBlank { ModelCatalog.DEFAULT_MODEL_ID }
        val maxRounds = if (isEmergent) 28 else if (declarationsEnabled) 14 else 8
        var finalFinishReason: String? = null
        var hitMaxRounds = false
        var hitDoomLoopAbort: String? = null
        var qaPairSeq = 0
        var qaCheckSeq = 0
        val runTag = (System.currentTimeMillis() % 100_000L).toString()
        val toolTurnIndexPairs = mutableListOf<Pair<Int, Int>>() // (modelTurnIdx, userToolRespTurnIdx)
        val seenSteeringHints = StringBuilder()
        val usageLock = Any()
        var committedUsage: TokenUsage? = null
        var activeRoundUsage: TokenUsage? = null
        fun recordFinalizedSubUsage(u: TokenUsage) {
            val combined = synchronized(usageLock) {
                committedUsage = addTokenUsage(committedUsage, u)
                addTokenUsage(committedUsage, activeRoundUsage)
            }
            if (combined != null) callbacks.onUsage(combined)
        }
        fun drainAndInjectSteering(appendModelParts: JSONArray? = null): Boolean {
            val drainedSteering = steeringMessageDrain?.invoke().orEmpty()
                .map { it.trim() }
                .filter { it.isNotBlank() }
            if (drainedSteering.isEmpty()) return false
            drainedSteering.forEach { dir ->
                scratchpad.addSteeringDirective(dir)
                if (seenSteeringHints.isNotEmpty()) seenSteeringHints.append('\n')
                seenSteeringHints.append(dir)
            }
            callbacks.onStatus("Menerapkan ${drainedSteering.size} arahan Live Steering dari user…")
            val steeringText = buildString {
                appendLine("[LIVE USER STEERING — PRIORITAS TINGGI]")
                appendLine("User mengirimkan arahan tambahan saat kamu sedang berjalan. Wajib prioritaskan penyesuaian ini di langkah berikutnya:")
                drainedSteering.forEachIndexed { idx, dir ->
                    appendLine("${idx + 1}. $dir")
                }
            }.trim()
            if (appendModelParts != null) {
                val safeModelParts = if (appendModelParts.length() > 0) {
                    appendModelParts
                } else {
                    JSONArray().put(JSONObject().put("text", "Menyiapkan ringkasan akhir."))
                }
                workingContents.put(
                    JSONObject()
                        .put("role", "model")
                        .put("parts", safeModelParts),
                )
            }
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
            return true
        }

        for (round in 0 until maxRounds) {
            if (!coroutineContext.isActive) throw CancellationException()

            drainAndInjectSteering()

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
                keepRecentToolRounds = 4,
                keepRecentInlineDataRounds = 3,
                keepRecentCodeReadRounds = 8,
                systemInstruction = sysPrompt,
                maxContextTokensBudget = 240_000,
            )
            val roundContents = injectEphemeralScratchpadIntoContents(workingContents, scratchpadBlock)
            val roundTools = if (clarificationEmitted || !declarationsEnabled) {
                null
            } else {
                computeActiveDeclarations(seenSteeringHints.toString()).takeIf { it.length() > 0 }
            }

            val userCapThinking = settings.thinkingLevel
            val roundThinking = if (userCapThinking == ThinkingLevel.OFF) {
                ThinkingLevel.OFF
            } else {
                ModelCatalog.resolveValidThinkingLevel(activeModel, userCapThinking)
            }

            callbacks.onRoundStarted(round)
            val roundTextBuf = StringBuilder()
            val roundCallbacks = object : GeminiStreamCallbacks by callbacks {
                override fun onDelta(text: String) {
                    roundTextBuf.append(text)
                    callbacks.onDelta(text)
                }

                override fun onUsage(usage: TokenUsage) {
                    val combined = synchronized(usageLock) {
                        activeRoundUsage = usage
                        addTokenUsage(committedUsage, activeRoundUsage)
                    }
                    if (combined != null) callbacks.onUsage(combined)
                }
            }

            val result = streamSingleRound(
                targetModel = activeModel,
                apiKeys = apiKeys,
                contents = roundContents,
                systemInstruction = sysPrompt,
                maxOutputTokens = settings.maxOutputTokens,
                includeThoughts = settings.includeThoughts,
                thinkingLevel = roundThinking,
                functionDeclarations = roundTools,
                enableGoogleSearch = settings.enableGoogleSearch && roundTools == null,
                enableUrlContext = settings.enableUrlContext && roundTools == null,
                autoFallback = false,
                fallbackModel = "",
                geminiBaseUrl = settings.geminiBaseUrl,
                allowToolStrippingOn400 = !isEmergent,
                callbacks = roundCallbacks,
            )

            synchronized(usageLock) {
                if (activeRoundUsage != null) {
                    committedUsage = addTokenUsage(committedUsage, activeRoundUsage)
                    activeRoundUsage = null
                }
            }

            if (!result.ok) {
                if (roundTextBuf.isNotEmpty()) {
                    callbacks.onRoundCommitted(
                        roundIndex = round,
                        roundText = roundTextBuf.toString(),
                        isIntermediate = true,
                        reason = result.errorMessage ?: "error",
                    )
                }
                callbacks.onError(result.errorMessage ?: "Stream Gemini gagal.", result.retryable)
                return@withContext
            }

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
                    callbacks.onRoundCommitted(
                        roundIndex = round,
                        roundText = roundTextBuf.toString(),
                        isIntermediate = true,
                        reason = "verify_gate:$verifyGateRetries",
                    )
                    continue
                }
                if (!clarificationEmitted && round < maxRounds - 1 && drainAndInjectSteering(appendModelParts = result.modelPartsJson)) {
                    val emittedVisibleText = (0 until result.modelPartsJson.length()).any { idx ->
                        val p = result.modelPartsJson.optJSONObject(idx)
                        p != null && !p.optBoolean("thought", false) && p.optString("text").isNotEmpty()
                    }
                    if (emittedVisibleText) {
                        callbacks.onDelta("\n\n")
                    }
                    callbacks.onRoundCommitted(
                        roundIndex = round,
                        roundText = roundTextBuf.toString(),
                        isIntermediate = true,
                        reason = "live_steering",
                    )
                    continue
                }
                callbacks.onRoundCommitted(
                    roundIndex = round,
                    roundText = roundTextBuf.toString(),
                    isIntermediate = false,
                    reason = null,
                )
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
            var pendingVmSync = false
            var pendingSyncWarning: String? = null

            suspend fun flushPendingVmSyncIfNeeded(): String? {
                if (!pendingVmSync || !isEmergent || !daytonaActive) return null
                val wsNow = currentWorkspace ?: return null
                pendingVmSync = false
                val (syncedWs, vmWarn) = syncWorkspaceWriteThroughToVm(
                    ws = wsNow,
                    settings = settings,
                    onStatus = { callbacks.onStatus(it) },
                )
                val syncedCp = syncCheckpointsToWorkspace(syncedWs) ?: syncedWs
                currentWorkspace = syncedCp
                callbacks.onWorkspaceChanged(syncedCp)
                if (!vmWarn.isNullOrBlank()) {
                    callbacks.onStatus("Peringatan sync VM tertunda: $vmWarn")
                    pendingSyncWarning = vmWarn
                }
                return vmWarn
            }

            fun buildResultJsonWithPendingSyncWarn(raw: JSONObject, isCachedInstance: Boolean): JSONObject {
                val warn = pendingSyncWarning ?: return raw
                pendingSyncWarning = null
                val target = if (isCachedInstance) JSONObject(raw.toString()) else raw
                if (!target.has("vmSyncWarning")) {
                    target.put("vmSyncWarning", warn)
                }
                return target
            }

            fun appendSkippedClarificationCalls(calls: List<FunctionCallItem>) {
                for (fc in calls) {
                    val skippedJson = JSONObject()
                        .put("ok", false)
                        .put("skipped", true)
                        .put("summary", "Dilewati karena klarifikasi sudah dikirim")
                    callbacks.onToolEvent(
                        ToolTraceItem(
                            id = StudioFormatUtils.generateId(),
                            name = fc.name,
                            argsSummary = summarizeToolArgs(fc.name, fc.args),
                            status = "done",
                            resultSummary = "Dilewati setelah klarifikasi",
                            durationMs = 0L,
                        ),
                    )
                    responseParts.put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject()
                                .put("name", fc.name)
                                .put("response", JSONObject().put("result", skippedJson)),
                        ),
                    )
                }
            }

            // Partition functionCalls into contiguous segments:
            // - READ_PARALLEL: >=2 contiguous parallelizable read-only / inspection calls
            // - WORKER_PARALLEL: >=2 contiguous worker_implementer calls with mutually disjoint scopePaths
            // - SEQUENTIAL: everything else (ordered state transitions)
            val segments = mutableListOf<Pair<SegmentKind, List<FunctionCallItem>>>()
            for (fc in result.functionCalls) {
                val isWorkerDelegate = fc.name == "delegate_subagent" &&
                    fc.args.optString("role").equals("worker_implementer", ignoreCase = true)
                val isParallelRead = isParallelizableReadOnlyToolCall(fc.name, fc.args) && !isWorkerDelegate
                val lastSeg = segments.lastOrNull()
                when {
                    isParallelRead && lastSeg != null && lastSeg.first == SegmentKind.READ_PARALLEL -> {
                        segments[segments.lastIndex] = SegmentKind.READ_PARALLEL to (lastSeg.second + fc)
                    }
                    isParallelRead -> {
                        segments.add(SegmentKind.READ_PARALLEL to listOf(fc))
                    }
                    isWorkerDelegate && lastSeg != null && lastSeg.first == SegmentKind.WORKER_PARALLEL -> {
                        val candidateScope = extractWorkerScopePaths(fc.args)
                        val overlapsExisting = lastSeg.second.any { prevFc ->
                            workerScopesOverlap(extractWorkerScopePaths(prevFc.args), candidateScope)
                        }
                        if (!overlapsExisting) {
                            segments[segments.lastIndex] = SegmentKind.WORKER_PARALLEL to (lastSeg.second + fc)
                        } else {
                            segments.add(SegmentKind.SEQUENTIAL to listOf(fc))
                        }
                    }
                    isWorkerDelegate -> {
                        segments.add(SegmentKind.WORKER_PARALLEL to listOf(fc))
                    }
                    else -> {
                        segments.add(SegmentKind.SEQUENTIAL to listOf(fc))
                    }
                }
            }

            for ((segKind, segCalls) in segments) {
                coroutineContext.ensureActive()
                if (clarificationEmitted) {
                    appendSkippedClarificationCalls(segCalls)
                    continue
                }
                if (segKind == SegmentKind.READ_PARALLEL && segCalls.size >= 2) {
                    if (segCalls.any { requiresFreshVmBeforeExecution(it.name, it.args) }) {
                        flushPendingVmSyncIfNeeded()
                    }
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
                        val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
                        val cachedJson = if (preDoom.action == DoomLoopAction.ALLOW && isCacheableReadOnlyTool(fc.name, fc.args)) {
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
                                                onUsage = ::recordFinalizedSubUsage,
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

                        if (isCacheableReadOnlyTool(fc.name, fc.args) && execOutput.ok) {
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

                        val resultForModel = buildResultJsonWithPendingSyncWarn(
                            raw = execOutput.json,
                            isCachedInstance = item.cachedJson != null,
                        )
                        responseParts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject()
                                    .put("name", fc.name)
                                    .put("response", JSONObject().put("result", resultForModel)),
                            ),
                        )
                    }
                    continue
                }

                if (segKind == SegmentKind.WORKER_PARALLEL && segCalls.size >= 2) {
                    flushPendingVmSyncIfNeeded()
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
                        val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
                        QuadPrep(fc, initialTrace, startedAt, preDoom, cacheKey, null)
                    }

                    val workerWsOutputs = arrayOfNulls<VirtualWorkspace>(prepItems.size)
                    val batchOutputs: List<AgentToolResult> = coroutineScope {
                        prepItems.mapIndexed { idx, item ->
                            async(Dispatchers.IO) {
                                when (item.preDoom.action) {
                                    DoomLoopAction.ABORT -> AgentToolResult(
                                        false,
                                        JSONObject()
                                            .put("ok", false)
                                            .put("doomLoopAborted", true)
                                            .put("error", item.preDoom.reason)
                                            .put("summary", "Doom-loop dihentikan"),
                                    )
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
                                    DoomLoopAction.ALLOW -> executeAgentTool(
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
                                        isParallelWorker = true,
                                        onUsage = ::recordFinalizedSubUsage,
                                        onWorkspaceUpdate = { nextWs -> workerWsOutputs[idx] = nextWs },
                                        onClarification = {},
                                        onPlan = {},
                                        onStatus = { msg -> callbacks.onStatus(msg) },
                                        onToolEvent = { subTrace -> callbacks.onToolEvent(subTrace) },
                                    )
                                }
                            }
                        }.awaitAll()
                    }
                    coroutineContext.ensureActive()

                    var mergedWs = currentWorkspace
                    var anyWorkerMutated = false
                    var anyWorkerRevertedOnVm = false
                    prepItems.forEachIndexed { idx, item ->
                        val fc = item.fc
                        val execOutput = batchOutputs[idx]
                        val wWs = workerWsOutputs[idx]
                        if (execOutput.ok && wWs != null && mergedWs != null) {
                            val stagedArr = execOutput.json.optJSONArray("stagedFiles")
                            if (stagedArr != null && stagedArr.length() > 0) {
                                for (sIdx in 0 until stagedArr.length()) {
                                    val p = WorkspaceEngine.normalizeWorkspacePath(stagedArr.optString(sIdx))
                                    if (p.isBlank()) continue
                                    val updatedFile = wWs.files[p]
                                    if (updatedFile != null) {
                                        mergedWs = WorkspaceEngine.upsertWorkspaceFile(mergedWs!!, p, updatedFile.content)
                                        anyWorkerMutated = true
                                    } else if (p in wWs.deletedPaths) {
                                        mergedWs = WorkspaceEngine.removeWorkspaceFile(mergedWs!!, p)
                                        anyWorkerMutated = true
                                    }
                                }
                            } else if (execOutput.json.optBoolean("workspaceUpdated", false)) {
                                val scopePaths = extractWorkerScopePaths(fc.args)
                                wWs.files.forEach { (p, wf) ->
                                    if (scopePaths.isEmpty() || GeminiSubAgentRunner.isPathWithinScope(p, scopePaths)) {
                                        if (mergedWs?.files?.get(p)?.content != wf.content) {
                                            mergedWs = WorkspaceEngine.upsertWorkspaceFile(mergedWs!!, p, wf.content)
                                            anyWorkerMutated = true
                                        }
                                    }
                                }
                            }
                        }

                        if (item.preDoom.action == DoomLoopAction.ABORT && hitDoomLoopAbort == null) {
                            hitDoomLoopAbort = item.preDoom.reason
                        } else if (item.preDoom.action == DoomLoopAction.ALLOW) {
                            val postDoom = doomLoopTracker.recordAfterExecution(fc.name, fc.args, execOutput.ok)
                            if (postDoom.action == DoomLoopAction.FORCE_PIVOT) {
                                execOutput.json.put("harnessWarning", postDoom.reason)
                            } else if (postDoom.action == DoomLoopAction.ABORT) {
                                execOutput.json.put("harnessWarning", postDoom.reason)
                                hitDoomLoopAbort = postDoom.reason
                            }
                        }

                        if (execOutput.ok && (execOutput.json.optInt("stagedFileCount", 0) > 0 || execOutput.json.optBoolean("workspaceUpdated", false))) {
                            val mutatedPaths = GranularReadCacheHelper.extractMutatedPaths(fc.name, fc.args, execOutput)
                            GranularReadCacheHelper.invalidate(readCache, mutatedPaths)
                        }

                        scratchpad.recordToolOutcome(fc.name, fc.args, execOutput, mergedWs)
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

                        if (execOutput.json.optBoolean("revertedOutOfScopeOnVm", false)) {
                            anyWorkerRevertedOnVm = true
                        }
                        val resultForModel = buildResultJsonWithPendingSyncWarn(
                            raw = execOutput.json,
                            isCachedInstance = false,
                        )
                        responseParts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject()
                                    .put("name", fc.name)
                                    .put("response", JSONObject().put("result", resultForModel)),
                            ),
                        )
                    }
                    if (anyWorkerRevertedOnVm && mergedWs != null) {
                        mergedWs.daytonaSandboxId?.takeIf { it.isNotBlank() }?.let { daytonaClient.syncedFileHashes.remove(it) }
                        mergedWs = mergedWs.copy(vmBacked = false)
                    }
                    if ((anyWorkerMutated || anyWorkerRevertedOnVm) && mergedWs != null) {
                        val syncedCp = syncCheckpointsToWorkspace(mergedWs) ?: mergedWs
                        currentWorkspace = syncedCp
                        callbacks.onWorkspaceChanged(syncedCp!!)
                        pendingVmSync = true
                    }
                    continue
                }

                for (fc in segCalls) {
                    coroutineContext.ensureActive()
                    if (clarificationEmitted) {
                        appendSkippedClarificationCalls(listOf(fc))
                        continue
                    }
                    if (requiresFreshVmBeforeExecution(fc.name, fc.args)) {
                        flushPendingVmSyncIfNeeded()
                    }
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
                            val singlePath = WorkspaceEngine.normalizeWorkspacePath(fc.args.optString("path"))
                            val arr = fc.args.optJSONArray("files")
                            buildMap {
                                if (singlePath.isNotBlank()) {
                                    put(singlePath, currentWorkspace?.files?.get(singlePath)?.content)
                                }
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

                    val cacheKey = AgentDoomLoopTracker.canonicalSignature(fc.name, fc.args)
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
                    val isCacheableRead = isCacheableReadOnlyTool(fc.name, fc.args)
                    val shouldDeferVmSync = isEmergent && daytonaActive && (
                        fc.name in deferrableVmSyncTools && (
                            fc.name != "project_memory" ||
                                fc.args.optString("action").trim().lowercase() == "update" ||
                                fc.args.optString("note").isNotBlank()
                            )
                        )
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
                            if (isCacheableRead && readCache.containsKey(cacheKey)) {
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
                                    deferVmSync = shouldDeferVmSync,
                                    onUsage = ::recordFinalizedSubUsage,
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

                    if (execOutput.json.optBoolean("vmSyncDeferred", false) ||
                        execOutput.json.optBoolean("revertedOutOfScopeOnVm", false)
                    ) {
                        pendingVmSync = true
                    }

                    if (fc.name in setOf("workspace_snapshot", "workspace_checkpoint", "workspace_verify_project", "workspace_rollback", "workspace_init_project", "sandbox_clone_github")) {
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
                        val ct = fc.args.optString("checkType", "all").trim().lowercase()
                        if (fc.name != "workspace_verify_project" || ct != "static") {
                            lastVerifyFailureHint = if (execOutput.ok) {
                                null
                            } else {
                                execOutput.json.optString("summary")
                                    .ifBlank { execOutput.json.optString("error") }
                                    .take(200)
                                    .takeIf { it.isNotBlank() }
                            }
                        }
                    }

                    if (isCacheableRead && execOutput.ok) {
                        readCache[cacheKey] = execOutput.json
                    }
                    val subAgentStaged = fc.name == "delegate_subagent" && (
                        execOutput.json.optInt("stagedFileCount", 0) > 0 ||
                            execOutput.json.optBoolean("workspaceUpdated", false)
                        )
                    val isDynamicMutating = isActionAwareMutatingToolCall(fc.name, fc.args, mutatingTools)
                    if (isDynamicMutating || fc.name in setOf("project_memory", "project_memory_update", "generate_web_asset", "sandbox_e2e_verify", "sandbox_server", "sandbox_process_control", "sandbox_start_preview") || subAgentStaged) {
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

                    val usedCacheHit = preDoom.action == DoomLoopAction.ALLOW && isCacheableRead && readCache.containsKey(cacheKey)
                    val resultForModel = buildResultJsonWithPendingSyncWarn(
                        raw = execOutput.json,
                        isCachedInstance = usedCacheHit,
                    )
                    responseParts.put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject()
                                .put("name", fc.name)
                                .put("response", JSONObject().put("result", resultForModel)),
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

            val endFlushWarn = flushPendingVmSyncIfNeeded() ?: pendingSyncWarning
            pendingSyncWarning = null
            if (!endFlushWarn.isNullOrBlank()) {
                var attached = false
                for (i in responseParts.length() - 1 downTo 0) {
                    val resObj = responseParts.optJSONObject(i)
                        ?.optJSONObject("functionResponse")
                        ?.optJSONObject("response")
                        ?.optJSONObject("result")
                    if (resObj != null && !resObj.has("vmSyncWarning")) {
                        val copy = JSONObject(resObj.toString()).put("vmSyncWarning", endFlushWarn)
                        responseParts.optJSONObject(i)
                            ?.optJSONObject("functionResponse")
                            ?.optJSONObject("response")
                            ?.put("result", copy)
                        attached = true
                        break
                    }
                }
                if (!attached) {
                    responseParts.put(
                        JSONObject().put(
                            "text",
                            "[HARNESS WARNING] Sinkronisasi file tertunda ke Daytona VM gagal: $endFlushWarn. File di VM mungkin belum terbaru.",
                        ),
                    )
                }
            }

            val userToolTurnIdx = workingContents.length()
            workingContents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", responseParts),
            )
            toolTurnIndexPairs.add(modelTurnIdx to userToolTurnIdx)

            callbacks.onRoundCommitted(
                roundIndex = round,
                roundText = roundTextBuf.toString(),
                isIntermediate = true,
                reason = "tools:${result.functionCalls.size}",
            )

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
        maxContextTokensBudget: Int = 240_000,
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

private enum class SegmentKind {
    READ_PARALLEL,
    WORKER_PARALLEL,
    SEQUENTIAL,
}

private data class QuadPrep(
    val fc: FunctionCallItem,
    val trace: ToolTraceItem,
    val startedAt: Long,
    val preDoom: DoomLoopDecision,
    val cacheKey: String,
    val cachedJson: JSONObject?,
)

private fun extractWorkerScopePaths(args: JSONObject): List<String> {
    val arr = args.optJSONArray("scopePaths") ?: return emptyList()
    return (0 until arr.length()).mapNotNull {
        WorkspaceEngine.normalizeWorkspacePath(arr.optString(it)).takeIf { p -> p.isNotBlank() }
    }
}

private fun workerScopesOverlap(a: List<String>, b: List<String>): Boolean {
    if (a.isEmpty() || b.isEmpty()) return true
    return a.any { sa ->
        b.any { sb ->
            val na = sa.trimEnd('/')
            val nb = sb.trimEnd('/')
            na == nb || na.startsWith("$nb/") || nb.startsWith("$na/")
        }
    }
}

internal fun addTokenUsage(a: TokenUsage?, b: TokenUsage?): TokenUsage? {
    if (a == null) return b
    if (b == null) return a
    fun sumOpt(x: Int?, y: Int?): Int? = when {
        x == null -> y
        y == null -> x
        else -> x + y
    }
    return TokenUsage(
        promptTokenCount = sumOpt(a.promptTokenCount, b.promptTokenCount),
        candidatesTokenCount = sumOpt(a.candidatesTokenCount, b.candidatesTokenCount),
        thoughtsTokenCount = sumOpt(a.thoughtsTokenCount, b.thoughtsTokenCount),
        totalTokenCount = sumOpt(a.totalTokenCount, b.totalTokenCount),
    )
}

internal fun isWorkspaceSnapshotRollback(args: JSONObject): Boolean {
    val act = if (args.has("action") && !args.isNull("action")) args.optString("action").trim().lowercase() else ""
    if (act == "rollback") return true
    if (act.isNotEmpty()) return false
    val hasCpId = args.has("checkpointId") && !args.isNull("checkpointId") && args.optString("checkpointId").isNotBlank()
    val hasTarget = args.has("target") && !args.isNull("target") && args.optString("target").isNotBlank()
    return hasCpId || hasTarget
}

internal fun isCacheableReadOnlyTool(toolName: String, args: JSONObject): Boolean = when (toolName) {
    "code_locate", "code_outline", "code_read_lines", "code_read_symbol", "code_trace_feature",
    "workspace_list_files", "workspace_search", "workspace_read_file", "workspace_read_files", "workspace_file_outline",
    "github_list_files", "github_search_code", "github_read_file",
    "project_memory_read", "workspace_self_review", "workspace_diff" -> true
    "project_memory" -> args.optString("action").trim().lowercase() != "update" && args.optString("note").isBlank()
    "workspace_snapshot" -> {
        val act = if (args.has("action") && !args.isNull("action")) args.optString("action").trim().lowercase() else ""
        val hasLabel = args.has("label") && !args.isNull("label") && args.optString("label").isNotBlank()
        act == "diff" || (act.isBlank() && !hasLabel && !isWorkspaceSnapshotRollback(args))
    }
    "workspace_verify_project" -> args.optString("checkType").trim().lowercase() == "static"
    else -> false
}

internal fun isReadOnlyToolCall(toolName: String, args: JSONObject): Boolean =
    isCacheableReadOnlyTool(toolName, args) || when (toolName) {
        "web_research", "web_search_docs", "web_fetch_url",
        "sandbox_db_inspect", "sandbox_read_logs" -> true
        "sandbox_server" -> args.optString("action").trim().lowercase() == "status"
        else -> false
    }

internal fun isParallelizableReadOnlyToolCall(toolName: String, args: JSONObject): Boolean =
    isReadOnlyToolCall(toolName, args) || (
        toolName == "delegate_subagent" &&
            !args.optString("role").equals("worker_implementer", ignoreCase = true)
        )

private fun requiresFreshVmBeforeExecution(toolName: String, args: JSONObject): Boolean = when {
    toolName == "sandbox_clone_github" -> false
    toolName.startsWith("sandbox_") -> true
    toolName == "workspace_init_project" || toolName == "workspace_rollback" -> true
    toolName == "workspace_snapshot" -> isWorkspaceSnapshotRollback(args)
    toolName == "workspace_verify_project" -> args.optString("checkType", "all").trim().lowercase() != "static"
    toolName == "delegate_subagent" -> args.optString("role").trim().lowercase() in setOf(
        "worker_implementer", "qa_reviewer", "architect_planner",
    )
    else -> false
}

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
        "workspace_snapshot" -> isWorkspaceSnapshotRollback(args)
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
        "workspace_verify_project" -> {
            val checkType = args.optString("checkType", "all").trim().lowercase()
            when {
                checkType == "static" -> currentVerified
                !ok -> false
                checkType in setOf("all", "build", "") -> true
                else -> currentVerified
            }
        }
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
