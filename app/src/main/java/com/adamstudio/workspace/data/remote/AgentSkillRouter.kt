package com.adamstudio.workspace.data.remote

import com.adamstudio.workspace.data.model.BuilderMode
import com.adamstudio.workspace.data.model.GitHubProjectContext
import com.adamstudio.workspace.data.model.VirtualWorkspace

internal enum class AgentSkillDomain(val label: String) {
    UI_DESIGN("UI & Design Craftsmanship"),
    FRONTEND_MODULAR("Frontend Modularity & A11y"),
    BACKEND_SECURITY("Backend, API & Security"),
    SURGICAL_DEBUG("Surgical Debug & Refactor"),
}

internal data class SkillRoutingResult(
    val activeDomains: Set<AgentSkillDomain>,
    val systemSection: String,
)

internal object AgentSkillRouter {

    private val uiPromptRegex = Regex(
        """\b(ui|ux|design|desain|tampilan|layout|halaman|page|landing|dashboard|komponen|component|section|card|modal|drawer|tabs?|form|tabel|table|chart|grafik|css|tailwind|html|react|frontend|web|website|rapikan|percantik|responsive|mobile|tema|warna|dark\s*mode|hero|header|footer|navbar|sidebar|tombol|button|ikon|icon|font|tipografi|typography|animasi|animation|grid|pricing|checkout|login|register)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val pureBackendOrLogicRegex = Regex(
        """\b(endpoint|rest\s*api|express|fastapi|flask|django|server|backend|database|schema|migration|sql|sqlite|postgres|jwt|auth\s*middleware|webhook|cron|cli|worker|queue|daemon|script|scraper|pipeline|microservice|grpc|redis|kafka|rabbitmq|parser|algoritma|algorithm|unit\s*test)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val debugPromptRegex = Regex(
        """\b(error|bug|fix|perbaiki|crash|gagal|broken|rusak|debug|audit|refactor|cek|kenapa|tidak\s*jalan|nggak\s*jalan|blank|overlap|kepotong|boc[ao]r|race\s*condition)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val pureQuestionOnlyRegex = Regex(
        """^(apa\s+itu|jelaskan|bagaimana\s+cara|kenapa|mengapa|what\s+is|how\s+does|explain|audit\s+saja|review\s+saja)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val frontendPathRegex = Regex("""\.(tsx|jsx|css|scss|html)$""", RegexOption.IGNORE_CASE)
    private val backendPathRegex = Regex("""(^|/)(server|api|routes|controllers|middleware|models|db|prisma|supabase|backend)/|(server|index|app)\.(ts|js|mts|cts|mjs|cjs)$""", RegexOption.IGNORE_CASE)
    private val backendPkgRegex = Regex("""\"(express|fastify|hono|@trpc/server|prisma|@prisma/client|drizzle-orm|mongoose|pg|mysql2|better-sqlite3|socket\.io)\"""")

    fun route(
        builderMode: BuilderMode,
        latestUserPrompt: String,
        workspace: VirtualWorkspace?,
        githubProject: GitHubProjectContext?,
        hasVisualTarget: Boolean = false,
        hasImageReference: Boolean = false,
    ): SkillRoutingResult {
        val prompt = latestUserPrompt.trim()
        val allPaths = buildSet {
            workspace?.files?.keys?.let(::addAll)
            workspace?.vmFileTree?.let(::addAll)
            githubProject?.treePaths?.let(::addAll)
        }

        val pkgContent = workspace?.files?.get("package.json")?.content.orEmpty()
        val hasFrontendFiles = allPaths.any { frontendPathRegex.containsMatchIn(it) } ||
            !workspace?.plan?.designContract.isNullOrBlank()
        val hasBackendFiles = allPaths.any { backendPathRegex.containsMatchIn(it) } ||
            backendPkgRegex.containsMatchIn(pkgContent) ||
            !workspace?.plan?.apiContract.isNullOrBlank()

        val asksBackend = pureBackendOrLogicRegex.containsMatchIn(prompt)
        val asksDebug = debugPromptRegex.containsMatchIn(prompt)
        val asksUi = hasVisualTarget || uiPromptRegex.containsMatchIn(prompt) || (hasImageReference && !asksBackend && !asksDebug)
        val isPureQuestion = !hasVisualTarget && pureQuestionOnlyRegex.containsMatchIn(prompt) &&
            !Regex("""\b(buat|buatkan|ubah|edit|perbaiki|fix|bangun|tambah|refactor)\b""", RegexOption.IGNORE_CASE).containsMatchIn(prompt)

        val domains = linkedSetOf<AgentSkillDomain>()

        if (builderMode == BuilderMode.EMERGENT) {
            val isPureBackendOnlyTask = asksBackend && !asksUi && !hasFrontendFiles
            if (!isPureQuestion && !isPureBackendOnlyTask && (asksUi || hasFrontendFiles || allPaths.isEmpty())) {
                domains += AgentSkillDomain.UI_DESIGN
                domains += AgentSkillDomain.FRONTEND_MODULAR
            }
            if (asksBackend || hasBackendFiles) {
                domains += AgentSkillDomain.BACKEND_SECURITY
            }
            if (asksDebug && (allPaths.isNotEmpty() || workspace?.lastBuildError != null)) {
                domains += AgentSkillDomain.SURGICAL_DEBUG
            }
            if (domains.isEmpty()) {
                domains += if (asksDebug) AgentSkillDomain.SURGICAL_DEBUG else AgentSkillDomain.FRONTEND_MODULAR
            }
        } else {
            // CHAT mode: inject concise specialized guidance only when clearly relevant
            if (asksUi && !isPureQuestion) {
                domains += AgentSkillDomain.UI_DESIGN
            }
            if (asksBackend) {
                domains += AgentSkillDomain.BACKEND_SECURITY
            }
            if (asksDebug) {
                domains += AgentSkillDomain.SURGICAL_DEBUG
            }
        }

        if (domains.isEmpty()) {
            return SkillRoutingResult(emptySet(), "")
        }

        val header = "[MODULAR ENGINEERING SKILLS AKTIF: ${domains.joinToString(" + ") { it.label }}]"
        val sections = mutableListOf(header)

        if (AgentSkillDomain.UI_DESIGN in domains) {
            sections += buildUiDesignSkill(builderMode)
        }
        if (AgentSkillDomain.FRONTEND_MODULAR in domains) {
            sections += buildFrontendModularitySkill()
        }
        if (AgentSkillDomain.BACKEND_SECURITY in domains) {
            sections += buildBackendSecuritySkill()
        }
        if (AgentSkillDomain.SURGICAL_DEBUG in domains) {
            sections += buildSurgicalDebugSkill()
        }

        return SkillRoutingResult(
            activeDomains = domains,
            systemSection = sections.joinToString("\n\n"),
        )
    }

    private fun buildUiDesignSkill(builderMode: BuilderMode): String {
        val chatArtifactNote = if (builderMode == BuilderMode.CHAT) {
            "- Bila diminta membuat UI/prototype di Mode Chat, bungkus solusi lengkap siap jalan dalam satu blok ```html (HTML + CSS + JS) agar langsung hidup di Artifact Live Preview."
        } else {
            "- Tetapkan token semantik (`--bg`, `--surface`, `--surface-elevated`, `--ink`, `--ink-muted`, `--accent`, `--border`) di CSS root & catat palet + pasangan font di `designContract` pada `emergent_plan(action=\"set\")`. Bebas memilih tema Terang/Editorial/Hangat atau Gelap sesuai domain—jangan mengunci semua web ke dark mode."
        }
        return listOf(
            "## SKILL: UI & DESIGN CRAFTSMANSHIP (THE KING WEB STANDARD)",
            "- Anti-AI-Slop: Hindari gradien ungu-biru klise yang seragam, hindari kartu grid identik tanpa variasi ritme visual, dan DILARANG memakai teks dummy seperti 'Lorem ipsum', 'Card 1', gambar palsu pecah, atau tombol/link `href=\"#\"` mati.",
            "- Hierarki, Tipografi & Kontras WCAG AA: Pilih karakter visual sesuai domain nyata (UMKM/kuliner: hangat & ramah konversi; SaaS/Fintech: bersih, padat metrik, kontras tajam; Editorial/Portofolio: tipografi display+body ekspresif via Google Fonts `preconnect` + ruang napas lega). Jaga rasio kontras teks >= 4.5:1 dan ritme spacing kelipatan 4/8px.",
            "- Kelengkapan 4 State UI: Setiap alur interaktif (fetch data, filter, pencarian, form, keranjang/CRUD) wajib memiliki state **Loading** (skeleton/indikator), **Empty** (pesan jelas + tombol aksi), **Error** (banner + retry), dan **Success**.",
            "- Responsif Mobile-First & Micro-UX: Nol overflow horizontal pada 360px–430px maupun 1440px (navigasi/drawer mobile harus benar-benar bisa dibuka-tutup, tabel responsif, target sentuh minimal 44px, serta hindari teks terpotong di tombol/kartu).",
            "- Web Performance & Anti-CLS Media: Beri `width`/`height` atau kelas `aspect-*` pada semua `<img>`/media agar CLS mendekati 0; pasang `loading=\"lazy\"` untuk gambar di bawah lipatan; sertakan `<title>` spesifik dan `<meta name=\"description\">`. Gunakan `generate_web_asset` untuk menghasilkan ilustrasi hero, logo/monogram, favicon, avatar, atau pattern SVG berlapis secara instan tanpa tautan gambar mati.",
            chatArtifactNote,
        ).joinToString("\n")
    }

    private fun buildFrontendModularitySkill(): String = listOf(
        "## SKILL: FRONTEND MODULARITY, A11Y & WEB PERFORMANCE",
        "- Batas Ukuran Modul & Code-Splitting: Jangan menumpuk ratusan baris JSX/logic di `src/App.tsx`. Pecah secara bersih menjadi `src/types/`, `src/data/` atau `src/api/`, `src/hooks/`, dan `src/components/`, serta pakai `React.lazy` + `Suspense` untuk halaman/panel berat agar chunk JS awal tetap ramping (<350 KB).",
        "- Aksesibilitas & Semantik: Gunakan landmark semantik (`header`, `nav`, `main`, `section`, `footer`), `<label>` terhubung pada input, `alt` deskriptif pada `<img>`, `aria-label` untuk tombol ikon, serta `focus-visible` ring yang jelas dan dukungan `prefers-reduced-motion`.",
        "- State & Performa Runtime: Hindari efek samping di body render, isi dependency array `useEffect` secara akurat, memoize kalkulasi berat bila perlu, dan pisahkan seed data ke modul terpisah.",
    ).joinToString("\n")

    private fun buildBackendSecuritySkill(): String = listOf(
        "## SKILL: BACKEND, API & SECURITY",
        "- Validasi Batas Input: Validasi seluruh `req.body`, `req.params`, dan `req.query` sebelum diproses; kembalikan status HTTP konsisten (`400`, `401`, `403`, `404`, `409`, `500`) dengan JSON error terstruktur.",
        "- Keamanan & Rahasia: DILARANG hardcode API key, JWT secret, atau credential di kode frontend/backend. Gunakan `process.env.*` dengan fallback aman/pesan konfigurasi jelas, serta sanitasi path/query agar bebas SQL injection atau path traversal.",
        "- Kontrak API Konsisten: Catat daftar endpoint + bentuk payload request/response pada `apiContract` di `emergent_plan(action=\"set\")` supaya frontend dan backend selalu sinkron.",
    ).joinToString("\n")

    private fun buildSurgicalDebugSkill(): String = listOf(
        "## SKILL: SURGICAL DEBUG & MULTI-FILE FEATURE TRACING",
        "- Graph Trace First: Panggil `code_trace_feature(featureQuery)` 1x untuk langsung memetakan rantai import/dependen/API/simbol relevan secara lengkap, dan gunakan `workspace_read_files(path, symbolName=...)` bila ingin mengambil fungsi besar di file ribuan baris sekaligus.",
        "- Patch Bedah Lintas File Serempak: Gunakan `workspace_patch_files` untuk menerapkan perbaikan/peningkatan pada satu atau banyak file terhubung dalam 1 putaran atomik tanpa merusak fitur yang sudah jalan.",
        "- Cek Dampak Pemanggil & QA Terarah: Periksa `callerUsages`, `impactedFiles`, serta `qaTargets` lalu perbarui semua pemanggilnya sekaligus.",
    ).joinToString("\n")
}
